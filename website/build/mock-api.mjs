// A stand-in for the two account deletion endpoints of our API (docs/API.md, "Account deletion
// on the web"), so the deletion form can be tried locally: npm run serve -- --mock-api. It keeps
// its state in memory, sends no email and answers after a short delay. What picks an answer:
//   start    the local part of the address: "limited" -> 429 rate_limited, "unavailable" -> 503
//            email_unavailable, "offline" -> the connection drops; anything else -> 202 (again
//            within 60 seconds for the same address -> 429 rate_limited).
//   confirm  123456 deletes the account (204); 000000 -> 410 code_expired; 999999 -> 429
//            rate_limited; any other code is wrong (400 invalid_code, the 5th -> 429
//            too_many_attempts, and so is every check after it).

const DELAY_MS = 600;
const RESEND_AFTER_SECONDS = 60;
const MAX_ATTEMPTS = 5;
const EMAIL = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

/** Pending codes by address: { sentAt, attempts }. */
const pending = new Map();

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

function json(response, status, body, headers = {}) {
  response.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', ...headers });
  response.end(JSON.stringify(body));
}

function fail(response, status, code, details) {
  const headers = details?.retryAfterSeconds ? { 'Retry-After': String(details.retryAfterSeconds) } : {};
  json(response, status, { error: { code, message: `Mock API: ${code}`, ...(details ? { details } : {}) } }, headers);
}

async function readJson(request) {
  const chunks = [];
  for await (const chunk of request) chunks.push(chunk);
  try {
    return JSON.parse(Buffer.concat(chunks).toString('utf8'));
  } catch {
    return {};
  }
}

function start(body, response) {
  const email = String(body?.email ?? '').trim().toLowerCase();
  if (email.length > 254 || !EMAIL.test(email)) return fail(response, 400, 'invalid_email');
  const local = email.split('@')[0];
  if (local === 'offline') return response.destroy();
  if (local === 'limited') return fail(response, 429, 'rate_limited', { retryAfterSeconds: 300 });
  if (local === 'unavailable') return fail(response, 503, 'email_unavailable');
  const previous = pending.get(email);
  const wait = previous ? Math.ceil((previous.sentAt + RESEND_AFTER_SECONDS * 1000 - Date.now()) / 1000) : 0;
  if (wait > 0) return fail(response, 429, 'rate_limited', { retryAfterSeconds: wait });
  pending.set(email, { sentAt: Date.now(), attempts: 0 });
  return json(response, 202, { resendAfterSeconds: RESEND_AFTER_SECONDS, expiresInSeconds: 600, codeLength: 6 });
}

function confirm(body, response) {
  const email = String(body?.email ?? '').trim().toLowerCase();
  if (!EMAIL.test(email)) return fail(response, 400, 'invalid_email');
  const code = String(body?.code ?? '').replace(/[\s-]/g, '');
  if (!code) return fail(response, 400, 'invalid_request');
  if (code === '999999') return fail(response, 429, 'rate_limited', { retryAfterSeconds: 90 });
  const entry = pending.get(email);
  if (!entry || code === '000000') return fail(response, 410, 'code_expired');
  if (entry.attempts >= MAX_ATTEMPTS) return fail(response, 429, 'too_many_attempts');
  if (code === '123456') {
    pending.delete(email);
    response.writeHead(204);
    return response.end();
  }
  entry.attempts += 1;
  if (entry.attempts >= MAX_ATTEMPTS) return fail(response, 429, 'too_many_attempts');
  return fail(response, 400, 'invalid_code', { attemptsRemaining: MAX_ATTEMPTS - entry.attempts });
}

/** Answers a request for /v1/account/deletion/*; returns false for every other path. */
export async function handleMockApi(request, response) {
  const { pathname } = new URL(request.url ?? '/', 'http://localhost');
  if (!pathname.startsWith('/v1/account/deletion/')) return false;
  if (request.method !== 'POST') {
    fail(response, 405, 'method_not_allowed');
    return true;
  }
  const body = await readJson(request);
  await sleep(DELAY_MS);
  if (pathname === '/v1/account/deletion/start') start(body, response);
  else if (pathname === '/v1/account/deletion/confirm') confirm(body, response);
  else fail(response, 404, 'not_found');
  return true;
}
