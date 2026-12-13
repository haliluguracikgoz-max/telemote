import { randomUUID } from 'node:crypto';

import { eq } from 'drizzle-orm';
import type { LightMyRequestResponse } from 'fastify';
import { describe, expect, it } from 'vitest';

import {
  entitlements,
  loginCodes,
  type LoginCodePurpose,
  refreshTokenFamilies,
  revenuecatDeletions,
  users,
} from '../src/db/schema';
import { loggerOptions } from '../src/lib/log';
import { CODES_PER_IP_PER_HOUR } from '../src/services/login-codes';
import {
  confirmDeletion,
  getMe,
  login,
  postWebhook,
  rcWebhook,
  refresh,
  REVIEW,
  startDeletion,
  startLogin,
  T0,
  type TestEnv,
  useTestEnv,
  verifyLogin,
  WEBSITE_ORIGIN,
} from './helpers';

const START = '/v1/account/deletion/start';
const CONFIRM = '/v1/account/deletion/confirm';
const START_BODY = { resendAfterSeconds: 60, expiresInSeconds: 600, codeLength: 6 };

/** Everything a caller can observe of an answer, except values that change on every request. */
function observable(res: LightMyRequestResponse) {
  const headers: Record<string, unknown> = { ...res.headers };
  for (const name of ['date', 'x-ratelimit-reset', 'x-ratelimit-remaining']) delete headers[name];
  return { status: res.statusCode, body: res.body, headers };
}

/** Status and error of an answer, for comparing sequences of answers. */
function outcome(res: LightMyRequestResponse) {
  if (res.statusCode < 400) return { status: res.statusCode };
  const { error } = res.json<{ error: { code: string; message: string; details?: unknown } }>();
  return { status: res.statusCode, code: error.code, message: error.message, details: error.details };
}

function seedCodes(t: TestEnv, ip: string, purpose: LoginCodePurpose) {
  const now = t.clock.now();
  return t.db.insert(loginCodes).values(
    Array.from({ length: CODES_PER_IP_PER_HOUR }, (_, i) => ({
      id: randomUUID(),
      emailHash: t.ctx.secrets.emailHash(`seed-${purpose}-${i}@example.com`),
      codeHash: 'ab'.repeat(32),
      ipHash: t.ctx.secrets.ipHash(ip),
      locale: 'en',
      purpose,
      createdAt: new Date(now.getTime() - (CODES_PER_IP_PER_HOUR - i) * 60_000),
      expiresAt: new Date(now.getTime() + 600_000),
    })),
  );
}

describe('POST /v1/account/deletion/start', () => {
  const env = useTestEnv();

  it('emails a 6-digit code to an existing account, in the requested language', async () => {
    const t = env();
    await login(t, 'owner@example.com');
    const res = await startDeletion(t, '  Owner@Example.COM ', { locale: 'tr-TR' });
    expect(res.statusCode).toBe(202);
    expect(res.json()).toEqual(START_BODY);
    expect(t.mailer.deletionSent).toHaveLength(1);
    const [message] = t.mailer.deletionSent;
    expect(message).toMatchObject({ to: 'owner@example.com', locale: 'tr', expiresInMinutes: 10 });
    expect(message?.code).toMatch(/^\d{6}$/);
    // Only the sign-in code of login() went out as a sign-in email.
    expect(t.mailer.sent).toHaveLength(1);
  });

  it('answers an unknown address exactly like an existing account, without email or account', async () => {
    const t = env();
    await login(t, 'owner@example.com');
    const existing = await startDeletion(t, 'owner@example.com', { ip: '198.51.100.1' });
    const unknown = await startDeletion(t, 'nobody@example.com', { ip: '198.51.100.2' });
    expect(existing.statusCode).toBe(202);
    expect(observable(unknown)).toEqual(observable(existing));
    expect(t.mailer.deletionSent.map((m) => m.to)).toEqual(['owner@example.com']);
    expect(await t.db.select().from(users).where(eq(users.email, 'nobody@example.com'))).toHaveLength(0);
    // Both addresses got a code row, so every limit counts them the same way.
    const rows = await t.db
      .select({ emailHash: loginCodes.emailHash })
      .from(loginCodes)
      .where(eq(loginCodes.purpose, 'delete_account'));
    expect(rows.map((r) => r.emailHash).sort()).toEqual(
      [t.ctx.secrets.emailHash('owner@example.com'), t.ctx.secrets.emailHash('nobody@example.com')].sort(),
    );
  });

  it('applies the sign-in limits (60 s cooldown, 5 an hour) to existing and unknown addresses alike', async () => {
    const t = env();
    await login(t, 'owner@example.com');
    const run = async (email: string, ip: string) => {
      const seen = [outcome(await startDeletion(t, email, { ip }))];
      t.clock.advanceSeconds(20);
      seen.push(outcome(await startDeletion(t, email, { ip })));
      for (let i = 0; i < 5; i++) {
        t.clock.advanceSeconds(61);
        seen.push(outcome(await startDeletion(t, email, { ip })));
      }
      return seen;
    };
    const existing = await run('owner@example.com', '198.51.100.11');
    const unknown = await run('nobody@example.com', '198.51.100.12');
    expect(unknown).toEqual(existing);
    expect(existing.map((o) => o.status)).toEqual([202, 429, 202, 202, 202, 202, 429]);
    expect(existing[1]).toMatchObject({ code: 'rate_limited', details: { retryAfterSeconds: 40 } });
    expect(existing[6]).toMatchObject({
      code: 'rate_limited',
      message: 'Too many codes requested for this address',
    });
  });

  it('has its own per-IP database limit, apart from sign-in codes', async () => {
    const t = env();
    await seedCodes(t, '192.0.2.1', 'login');
    await seedCodes(t, '192.0.2.2', 'delete_account');
    expect((await startDeletion(t, 'a@example.com', { ip: '192.0.2.1' })).statusCode).toBe(202);
    expect((await startLogin(t, 'b@example.com', { ip: '192.0.2.1' })).statusCode).toBe(429);
    expect((await startLogin(t, 'c@example.com', { ip: '192.0.2.2' })).statusCode).toBe(202);
    const res = await startDeletion(t, 'd@example.com', { ip: '192.0.2.2' });
    expect(res.statusCode).toBe(429);
    expect(res.json().error.message).toBe('Too many codes requested from this network');
  });

  it('limits starts per IP in memory (10 per 10 minutes)', async () => {
    const t = env();
    for (let i = 0; i < 10; i++) {
      expect((await startDeletion(t, `burst${i}@example.com`, { ip: '192.0.2.60' })).statusCode).toBe(202);
    }
    const res = await startDeletion(t, 'burst10@example.com', { ip: '192.0.2.60' });
    expect(res.statusCode).toBe(429);
    expect(res.json().error.code).toBe('rate_limited');
    expect(res.headers['retry-after']).toBeDefined();
  });

  it('rejects an invalid address with 400 invalid_email', async () => {
    const t = env();
    for (const email of ['not-an-email', '', 42]) {
      const res = await t.app.inject({ method: 'POST', url: START, payload: { email } });
      expect(res.statusCode).toBe(400);
      expect(res.json().error.code).toBe('invalid_email');
    }
  });

  it('a failed email send does not show in the answer', async () => {
    const t = env();
    await login(t, 'owner@example.com');
    t.mailer.fail = true;
    const failed = await startDeletion(t, 'owner@example.com', { ip: '198.51.100.21' });
    const unknown = await startDeletion(t, 'nobody@example.com', { ip: '198.51.100.22' });
    expect(failed.statusCode).toBe(202);
    expect(observable(failed)).toEqual(observable(unknown));
  });
});

describe('POST /v1/account/deletion/start without RESEND_API_KEY', () => {
  const env = useTestEnv({ emailDisabled: true });

  it('answers 503 email_unavailable for every address alike; the App Review address still works', async () => {
    const t = env();
    await t.db.insert(users).values({ email: 'owner@example.com', firstLoginAt: T0, trialEndsAt: T0 });
    const existing = await startDeletion(t, 'owner@example.com', { ip: '198.51.100.31' });
    const unknown = await startDeletion(t, 'nobody@example.com', { ip: '198.51.100.32' });
    expect(existing.statusCode).toBe(503);
    expect(existing.json().error.code).toBe('email_unavailable');
    expect(observable(unknown)).toEqual(observable(existing));
    expect((await startDeletion(t, REVIEW.email)).statusCode).toBe(202);
  });
});

describe('POST /v1/account/deletion/confirm', () => {
  const env = useTestEnv();

  it('the emailed code deletes the account and everything DELETE /v1/me deletes', async () => {
    const t = env();
    const session = await login(t, 'gone@example.com');
    await login(t, 'gone@example.com'); // a second device session
    await postWebhook(t, rcWebhook({ app_user_id: session.user.id }));
    const other = await login(t, 'stay@example.com');

    expect((await startDeletion(t, 'gone@example.com')).statusCode).toBe(202);
    const code = t.mailer.lastDeletionCode('gone@example.com');
    const res = await confirmDeletion(t, 'Gone@Example.com', code);
    expect(res.statusCode).toBe(204);
    expect(res.body).toBe('');

    expect(await t.db.select().from(users).where(eq(users.id, session.user.id))).toHaveLength(0);
    const families = await t.db
      .select()
      .from(refreshTokenFamilies)
      .where(eq(refreshTokenFamilies.userId, session.user.id));
    expect(families).toHaveLength(0);
    expect(await t.db.select().from(entitlements)).toHaveLength(0);
    const codes = await t.db
      .select()
      .from(loginCodes)
      .where(eq(loginCodes.emailHash, t.ctx.secrets.emailHash('gone@example.com')));
    expect(codes).toHaveLength(0);
    // The RevenueCat customer is queued (RevenueCat is not configured in this suite).
    const queued = await t.db.select({ appUserId: revenuecatDeletions.appUserId }).from(revenuecatDeletions);
    expect(queued).toEqual([{ appUserId: session.user.id }]);

    expect((await getMe(t, session.accessToken)).statusCode).toBe(401);
    expect((await refresh(t, session.refreshToken)).statusCode).toBe(401);
    expect((await getMe(t, other.accessToken)).statusCode).toBe(200);
    // The code worked once.
    expect((await confirmDeletion(t, 'gone@example.com', code)).statusCode).toBe(410);
  });

  it('wrong codes: the sign-in attempt rules, for existing and unknown addresses alike', async () => {
    const t = env();
    await login(t, 'owner@example.com');
    const run = async (email: string, ip: string) => {
      expect((await startDeletion(t, email, { ip })).statusCode).toBe(202);
      const seen = [];
      // Never a valid code: the unknown address's code is random and never sent.
      for (const guess of ['abcdef', 'abcdeg', 'abcdeh', 'abcdei', 'abcdej', 'abcdek']) {
        seen.push(outcome(await confirmDeletion(t, email, guess, { ip })));
      }
      return seen;
    };
    const existing = await run('owner@example.com', '198.51.100.41');
    const unknown = await run('nobody@example.com', '198.51.100.42');
    expect(unknown).toEqual(existing);
    expect(existing.map((o) => o.status)).toEqual([400, 400, 400, 400, 429, 429]);
    expect(existing.slice(0, 4).map((o) => o.details)).toEqual([
      { attemptsRemaining: 4 },
      { attemptsRemaining: 3 },
      { attemptsRemaining: 2 },
      { attemptsRemaining: 1 },
    ]);
    expect(existing[4]).toMatchObject({ code: 'too_many_attempts' });
    // The burned code no longer works, and the account is still there.
    const code = t.mailer.lastDeletionCode('owner@example.com');
    expect((await confirmDeletion(t, 'owner@example.com', code)).statusCode).toBe(429);
    expect(await t.db.select().from(users).where(eq(users.email, 'owner@example.com'))).toHaveLength(1);
  });

  it('a well-formed wrong code counts as an attempt', async () => {
    const t = env();
    await login(t, 'owner@example.com');
    await startDeletion(t, 'owner@example.com');
    const code = t.mailer.lastDeletionCode('owner@example.com');
    const wrong = code === '000000' ? '000001' : '000000';
    const res = await confirmDeletion(t, 'owner@example.com', wrong);
    expect(res.statusCode).toBe(400);
    expect(res.json().error).toMatchObject({ code: 'invalid_code', details: { attemptsRemaining: 4 } });
    expect((await confirmDeletion(t, 'owner@example.com', code)).statusCode).toBe(204);
  });

  it('410 code_expired without a pending code, for existing and unknown addresses alike', async () => {
    const t = env();
    await login(t, 'owner@example.com');
    const existing = await confirmDeletion(t, 'owner@example.com', '123456', { ip: '198.51.100.51' });
    const unknown = await confirmDeletion(t, 'nobody@example.com', '123456', { ip: '198.51.100.52' });
    expect(existing.statusCode).toBe(410);
    expect(existing.json().error.code).toBe('code_expired');
    expect(observable(unknown)).toEqual(observable(existing));
  });

  it('a code expires after 10 minutes', async () => {
    const t = env();
    await login(t, 'owner@example.com');
    await startDeletion(t, 'owner@example.com');
    const code = t.mailer.lastDeletionCode('owner@example.com');
    t.clock.advanceSeconds(601);
    expect((await confirmDeletion(t, 'owner@example.com', code)).statusCode).toBe(410);
  });

  it('a newer code replaces the older one', async () => {
    const t = env();
    await login(t, 'owner@example.com');
    await startDeletion(t, 'owner@example.com');
    const first = t.mailer.lastDeletionCode('owner@example.com');
    t.clock.advanceSeconds(61);
    await startDeletion(t, 'owner@example.com');
    const second = t.mailer.lastDeletionCode('owner@example.com');
    if (first !== second) {
      expect((await confirmDeletion(t, 'owner@example.com', first)).json().error.code).toBe('invalid_code');
    }
    expect((await confirmDeletion(t, 'owner@example.com', second)).statusCode).toBe(204);
  });

  it('a sign-in code never confirms a deletion, and a deletion code never signs in', async () => {
    const t = env();
    await login(t, 'owner@example.com');
    expect((await startLogin(t, 'owner@example.com')).statusCode).toBe(202);
    const signInCode = t.mailer.lastCode('owner@example.com');
    expect((await startDeletion(t, 'owner@example.com')).statusCode).toBe(202);
    const deletionCode = t.mailer.lastDeletionCode('owner@example.com');
    if (signInCode !== deletionCode) {
      expect((await verifyLogin(t, 'owner@example.com', deletionCode)).json().error.code).toBe('invalid_code');
      expect((await confirmDeletion(t, 'owner@example.com', signInCode)).json().error.code).toBe('invalid_code');
    }
    // Each still works for its own purpose: one does not replace the other.
    expect((await verifyLogin(t, 'owner@example.com', signInCode)).statusCode).toBe(200);
    expect((await confirmDeletion(t, 'owner@example.com', deletionCode)).statusCode).toBe(204);
  });

  it('the App Review address: no email, and its fixed code deletes the demo account as in the app', async () => {
    const t = env();
    const first = await login(t, REVIEW.email);
    const start = await startDeletion(t, REVIEW.email);
    expect(start.statusCode).toBe(202);
    expect(start.json()).toEqual(START_BODY);
    expect(t.mailer.deletionSent).toHaveLength(0);
    expect((await confirmDeletion(t, REVIEW.email, REVIEW.code)).statusCode).toBe(204);
    expect(await t.db.select().from(users).where(eq(users.id, first.user.id))).toHaveLength(0);
    // The next demo sign-in creates the account again, like after an in-app deletion.
    const again = await login(t, REVIEW.email);
    expect(again.isNewUser).toBe(true);
  });

  it('requires an address and a code', async () => {
    const t = env();
    const noEmail = await t.app.inject({ method: 'POST', url: CONFIRM, payload: { code: '123456' } });
    expect(noEmail.json().error.code).toBe('invalid_email');
    const noCode = await t.app.inject({ method: 'POST', url: CONFIRM, payload: { email: 'a@example.com' } });
    expect(noCode.statusCode).toBe(400);
    expect(noCode.json().error.code).toBe('invalid_request');
  });
});

describe('CORS on the account deletion endpoints', () => {
  const env = useTestEnv();
  const preflight = (t: TestEnv, url: string, origin: string) =>
    t.app.inject({
      method: 'OPTIONS',
      url,
      headers: {
        origin,
        'access-control-request-method': 'POST',
        'access-control-request-headers': 'content-type',
      },
    });

  it('allows the website to POST (preflight)', async () => {
    const t = env();
    for (const url of [START, CONFIRM]) {
      const res = await preflight(t, url, WEBSITE_ORIGIN);
      expect(res.statusCode).toBe(204);
      expect(res.headers['access-control-allow-origin']).toBe(WEBSITE_ORIGIN);
      expect(res.headers['access-control-allow-methods']).toBe('POST');
      expect(res.headers['access-control-allow-headers']).toBe('Content-Type');
      expect(res.headers['access-control-max-age']).toBe('600');
      expect(res.headers.vary).toBe('Origin');
      expect(res.headers['access-control-allow-credentials']).toBeUndefined();
    }
  });

  it('allows no other origin', async () => {
    const t = env();
    const origins = ['https://telemote.help', 'http://www.telemote.help', 'https://evil.example', 'null'];
    for (const [i, origin] of origins.entries()) {
      const pre = await preflight(t, START, origin);
      expect(pre.statusCode).toBe(204);
      expect(pre.headers['access-control-allow-origin']).toBeUndefined();
      expect(pre.headers['access-control-allow-methods']).toBeUndefined();
      const res = await startDeletion(t, `x${i}@example.com`, { origin, ip: `198.51.100.${60 + i}` });
      expect(res.statusCode).toBe(202);
      expect(res.headers['access-control-allow-origin']).toBeUndefined();
    }
  });

  it('every answer to the website can be read by it: 202, 400, 410, 204 and 429', async () => {
    const t = env();
    const origin = WEBSITE_ORIGIN;
    await login(t, 'owner@example.com');
    const answers = [
      await startDeletion(t, 'owner@example.com', { origin }),
      await t.app.inject({ method: 'POST', url: START, payload: { email: 'bad' }, headers: { origin } }),
      await confirmDeletion(t, 'nobody@example.com', '123456', { origin }),
      await confirmDeletion(t, 'owner@example.com', t.mailer.lastDeletionCode('owner@example.com'), { origin }),
    ];
    for (let i = 0; i < 12; i++) {
      answers.push(await startDeletion(t, `burst${i}@example.com`, { origin, ip: '192.0.2.70' }));
    }
    expect(new Set(answers.map((r) => r.statusCode))).toEqual(new Set([202, 400, 410, 204, 429]));
    for (const res of answers) {
      expect(res.headers['access-control-allow-origin']).toBe(WEBSITE_ORIGIN);
      expect(res.headers['access-control-expose-headers']).toBe('Retry-After');
    }
  });

  it('no other endpoint sends CORS headers', async () => {
    const t = env();
    const headers = { origin: WEBSITE_ORIGIN };
    const answers = [
      await t.app.inject({ method: 'POST', url: '/v1/auth/email/start', payload: { email: 'a@example.com' }, headers }),
      await t.app.inject({ method: 'GET', url: '/v1/config', headers }),
      await t.app.inject({ method: 'GET', url: '/health', headers }),
      await preflight(t, '/v1/auth/email/start', WEBSITE_ORIGIN),
      await preflight(t, '/v1/me', WEBSITE_ORIGIN),
    ];
    for (const res of answers) {
      expect(res.headers['access-control-allow-origin']).toBeUndefined();
      expect(res.headers['access-control-allow-methods']).toBeUndefined();
    }
  });
});

describe('account deletion logs', () => {
  const lines: string[] = [];
  const stream = { write: (line: string) => void lines.push(line) };
  const env = useTestEnv({ logger: { ...(loggerOptions('trace') as object), stream } });

  it('never contain the address or the code', async () => {
    const t = env();
    const email = 'private.person@example.com';
    await login(t, email);
    lines.length = 0;
    await startDeletion(t, email, { origin: WEBSITE_ORIGIN });
    const code = t.mailer.lastDeletionCode(email);
    const wrong = code === '000000' ? '000001' : '000000';
    await confirmDeletion(t, email, wrong);
    await startDeletion(t, 'unknown.person@example.com');
    t.mailer.fail = true;
    t.clock.advanceSeconds(61);
    await startDeletion(t, email); // the send failure is logged
    t.mailer.fail = false;
    t.clock.advanceSeconds(61);
    await startDeletion(t, email);
    await confirmDeletion(t, email, t.mailer.lastDeletionCode(email));

    const output = lines.join('\n');
    for (const value of [email, 'unknown.person@example.com', code]) expect(output).not.toContain(value);
    expect(output).not.toMatch(/@example\.com/);
    expect(output).toContain('account deletion code issued');
    expect(output).toContain('account deletion code email failed');
    expect(output).toContain('account deleted');
  });
});
