import { randomUUID } from 'node:crypto';

import { eq } from 'drizzle-orm';
import { describe, expect, it } from 'vitest';

import { forwardedEmails } from '../src/db/schema';
import { bareAddress, includesSupportAddress, isOnSupportDomain } from '../src/email/addresses';
import {
  buildForwardContent,
  loopReason,
  MAX_FORWARD_ATTACHMENT_BYTES,
  MAX_FORWARD_ATTACHMENTS,
  ReceivedEmailSchema,
} from '../src/email/support-forward';
import { loggerOptions } from '../src/lib/log';
import { UNSIGNED_LOOKUPS_PER_MINUTE } from '../src/services/support-mail';
import { type TestEnv, useTestEnv } from './helpers';
import { type FakeAttachment, newWebhookSecret, svixHeaders } from './resend-fake';

const OWNER = 'owner@example.net';
const SECRET = newWebhookSecret();
const SIGNED = { SUPPORT_FORWARD_TO: OWNER, RESEND_WEBHOOK_SECRET: SECRET };

/** GET /emails/receiving/{id} as Resend documents it (attachments come from the fake). */
function receivedEmail(id: string, overrides: Record<string, unknown> = {}): Record<string, unknown> {
  return {
    id,
    to: ['support@telemote.help'],
    from: 'jane@example.org',
    created_at: '2026-12-13T10:00:00.000Z',
    subject: 'Cannot pair my TV',
    bcc: [],
    cc: [],
    reply_to: [],
    received_for: ['support@telemote.help'],
    html: '<!DOCTYPE html><html><body class="x"><p>My TV <b>will not</b> pair.</p><img src="cid:shot1"></body></html>',
    text: 'My TV will not pair.',
    headers: {
      from: 'Jane Doe <jane@example.org>',
      to: 'support@telemote.help',
      date: 'Sun, 13 Dec 2026 10:00:00 +0000',
      'message-id': '<m1@example.org>',
    },
    message_id: '<m1@example.org>',
    raw: null,
    ...overrides,
  };
}

/** The email.received webhook body: metadata only, as Resend sends it. */
function receivedEvent(id: string, data: Record<string, unknown> = {}) {
  return {
    type: 'email.received',
    created_at: '2026-12-13T10:00:01.000Z',
    data: {
      email_id: id,
      created_at: '2026-12-13T10:00:00.000Z',
      from: 'jane@example.org',
      to: ['support@telemote.help'],
      bcc: [],
      cc: [],
      received_for: ['support@telemote.help'],
      message_id: '<m1@example.org>',
      subject: 'Cannot pair my TV',
      attachments: [],
      ...data,
    },
  };
}

const attachment = (overrides: Partial<FakeAttachment> = {}): FakeAttachment => {
  const content = overrides.content ?? Buffer.from([1, 2, 3, 4]);
  return {
    id: randomUUID(),
    filename: 'screenshot.png',
    content_type: 'image/png',
    content_disposition: 'inline',
    content_id: '<shot1>',
    size: content.length,
    ...overrides,
    content,
  };
};

function addEmail(t: TestEnv, overrides: Record<string, unknown> = {}, files: FakeAttachment[] = []) {
  const id = randomUUID();
  t.resend.received.set(id, receivedEmail(id, overrides));
  t.resend.attachmentsOf.set(id, files);
  return id;
}

/** Posts `body` (a string is sent as it is) from `ip`. */
function post(t: TestEnv, body: unknown, headers: Record<string, string> = {}, ip = '203.0.113.20') {
  const payload = typeof body === 'string' ? body : JSON.stringify(body);
  return t.app.inject({
    method: 'POST',
    url: '/v1/webhooks/resend',
    payload,
    headers: { 'content-type': 'application/json', ...headers },
    remoteAddress: ip,
  });
}

/** Posts `body` with a valid signature for `secret`. */
function postSigned(t: TestEnv, body: unknown, secret = SECRET) {
  const payload = JSON.stringify(body);
  return post(t, payload, svixHeaders(secret, payload));
}

const PREFACE = [
  '---------- Forwarded message ----------',
  'From: Jane Doe <jane@example.org>',
  'Date: Sun, 13 Dec 2026 10:00:00 +0000',
  'Subject: Cannot pair my TV',
  'To: support@telemote.help',
].join('\n');

describe('POST /v1/webhooks/resend: support mail forwarding', () => {
  const env = useTestEnv({ env: SIGNED });

  it('forwards a support email with its subject, body and attachments, replies going to the sender', async () => {
    const t = env();
    const log = attachment({
      filename: 'logs.txt',
      content_type: 'text/plain',
      content_disposition: 'attachment',
      content_id: null,
      content: Buffer.from('log line'),
    });
    const id = addEmail(t, {}, [attachment(), log]);

    const res = await postSigned(t, receivedEvent(id));
    expect(res.statusCode, res.body).toBe(200);
    expect(res.json()).toEqual({ outcome: 'forwarded' });

    expect(t.resend.sent).toHaveLength(1);
    const { payload, idempotencyKey, id: forwardId } = t.resend.sent[0]!;
    expect(idempotencyKey).toBe(`support-forward/${id}`);
    expect(payload.from).toBe('Telemote Support <support@telemote.help>');
    expect(payload.to).toEqual([OWNER]);
    expect(payload.replyTo).toEqual(['jane@example.org']);
    expect(payload.subject).toBe('Cannot pair my TV');
    expect(payload.headers).toEqual({ 'X-Telemote-Forwarded': '1', 'Auto-Submitted': 'auto-forwarded' });
    // The preface goes right after <body>; the original HTML follows unchanged.
    expect(payload.html).toMatch(
      /^<!DOCTYPE html><html><body class="x"><div [^>]+>---------- Forwarded message ----------<br><b>From:<\/b> Jane Doe &#60;jane@example\.org&#62;<br>/,
    );
    expect(payload.html).toContain('</div><p>My TV <b>will not</b> pair.</p><img src="cid:shot1"></body></html>');
    expect(payload.text).toBe(`${PREFACE}\n\nMy TV will not pair.`);
    expect(payload.attachments).toEqual([
      { filename: 'screenshot.png', content: Buffer.from([1, 2, 3, 4]), contentType: 'image/png', contentId: 'shot1' },
      { filename: 'logs.txt', content: Buffer.from('log line'), contentType: 'text/plain' },
    ]);
    expect(await t.db.select().from(forwardedEmails)).toEqual([
      { emailId: id, forwardId, forwardedAt: t.clock.now() },
    ]);
  });

  it('forwards exactly once: a repeated event is a duplicate, a lost write is covered by the idempotency key', async () => {
    const t = env();
    const id = addEmail(t);
    expect((await postSigned(t, receivedEvent(id))).json()).toEqual({ outcome: 'forwarded' });
    expect((await postSigned(t, receivedEvent(id))).json()).toEqual({ outcome: 'duplicate' });
    expect(t.resend.calls.get).toBe(1);
    expect(t.resend.sent).toHaveLength(1);

    // The row is lost (say the database failed after the send): Resend replays the same send.
    await t.db.delete(forwardedEmails);
    expect((await postSigned(t, receivedEvent(id))).json()).toEqual({ outcome: 'forwarded' });
    expect(t.resend.calls.send).toBe(2);
    expect(t.resend.sent).toHaveLength(1);
    expect(await t.db.select().from(forwardedEmails)).toHaveLength(1);
  });

  it('rejects missing, wrong, tampered, foreign and stale signatures with 401 before any lookup', async () => {
    const t = env();
    const id = addEmail(t);
    const body = JSON.stringify(receivedEvent(id));
    const now = Math.floor(Date.now() / 1000);
    const valid = svixHeaders(SECRET, body);
    const cases: Record<string, string>[] = [
      {},
      { 'svix-id': valid['svix-id']!, 'svix-timestamp': valid['svix-timestamp']! },
      { ...valid, 'svix-signature': 'v1,c2lnbmF0dXJl' },
      { ...valid, 'svix-signature': 'garbage' },
      svixHeaders(SECRET, body.replace('support@', 'sales@')),
      svixHeaders(newWebhookSecret(), body),
      svixHeaders(SECRET, body, { timestamp: now - 6 * 60 }),
      svixHeaders(SECRET, body, { timestamp: now + 6 * 60 }),
      { ...valid, 'svix-id': 'msg_other' },
    ];
    for (const headers of cases) {
      const res = await post(t, body, headers);
      expect(res.statusCode, JSON.stringify(headers)).toBe(401);
      expect(res.json().error.code).toBe('unauthorized');
    }
    expect(t.resend.calls.get).toBe(0);
    expect(t.resend.sent).toHaveLength(0);
  });

  it('accepts a valid signature among several (secret rotation) and within the tolerance', async () => {
    const t = env();
    const id = addEmail(t);
    const body = JSON.stringify(receivedEvent(id));
    const headers = svixHeaders(SECRET, body, { timestamp: Math.floor(Date.now() / 1000) - 4 * 60 });
    headers['svix-signature'] = `v1,b2xkIHNpZ25hdHVyZQ== ${headers['svix-signature']}`;
    const res = await post(t, body, headers);
    expect(res.statusCode, res.body).toBe(200);
    expect(res.json()).toEqual({ outcome: 'forwarded' });
  });

  it('takes bodies up to 256 KiB (the global limit is 64 KiB)', async () => {
    const t = env();
    const id = addEmail(t);
    const padded = { ...receivedEvent(id), padding: 'x'.repeat(200 * 1024) };
    expect((await postSigned(t, padded)).json()).toEqual({ outcome: 'forwarded' });
    const tooBig = { ...receivedEvent(id), padding: 'x'.repeat(300 * 1024) };
    expect((await postSigned(t, tooBig)).statusCode).toBe(413);
  });

  it('answers 400 for a correctly signed body that is not JSON', async () => {
    const t = env();
    const res = await post(t, 'not json', svixHeaders(SECRET, 'not json'));
    expect(res.statusCode).toBe(400);
    expect(res.json().error.code).toBe('invalid_request');
  });

  it('forwards mail for support@, postmaster@ (Cc) and abuse@ (Bcc, received_for) in any letter case', async () => {
    const t = env();
    const cases = [
      { to: ['Support Team <SUPPORT@Telemote.Help>'], cc: [], received_for: [] },
      { to: ['someone@example.com'], cc: ['postmaster@telemote.help'], received_for: [] },
      { to: ['someone@example.com'], cc: [], received_for: ['<Abuse@telemote.help>'] },
    ];
    for (const recipients of cases) {
      const id = addEmail(t, recipients);
      const res = await postSigned(t, receivedEvent(id, recipients));
      expect(res.json(), JSON.stringify(recipients)).toEqual({ outcome: 'forwarded' });
    }
    expect(t.resend.sent).toHaveLength(3);
  });

  it('drops mail for every other address without asking Resend', async () => {
    const t = env();
    const cases = [
      { to: ['hello@telemote.help'], cc: [], received_for: ['hello@telemote.help'] },
      { to: ['support@example.com'], cc: [], received_for: [] },
      { to: ['support@mail.telemote.help'], cc: [], received_for: [] },
      { to: ['"support@telemote.help" <x@example.com>'], cc: [], received_for: [] },
    ];
    for (const recipients of cases) {
      const id = addEmail(t, recipients);
      const res = await postSigned(t, receivedEvent(id, recipients));
      expect(res.statusCode).toBe(200);
      expect(res.json(), JSON.stringify(recipients)).toEqual({ outcome: 'ignored', reason: 'not_support_address' });
    }
    expect(t.resend.calls.get).toBe(0);
    expect(t.resend.sent).toHaveLength(0);
  });

  it('never trusts the payload: the email as Resend has it decides', async () => {
    const t = env();
    // The event claims support@, Resend says the email went elsewhere.
    const elsewhere = addEmail(t, { to: ['hello@telemote.help'], received_for: ['hello@telemote.help'] });
    expect((await postSigned(t, receivedEvent(elsewhere))).json()).toEqual({
      outcome: 'ignored',
      reason: 'not_support_address',
    });
    // An id Resend does not know is acknowledged and dropped (a retry would not change it).
    expect((await postSigned(t, receivedEvent(randomUUID()))).json()).toEqual({
      outcome: 'ignored',
      reason: 'not_found',
    });
    expect(t.resend.calls.get).toBe(2);
    // An id that could leave the API path is never looked up.
    for (const emailId of ['../domains', 'a/b', '%2e%2e', '', 'x'.repeat(129)]) {
      expect((await postSigned(t, receivedEvent(emailId))).json()).toEqual({
        outcome: 'ignored',
        reason: 'invalid_payload',
      });
    }
    expect(t.resend.calls.get).toBe(2);
    expect(t.resend.sent).toHaveLength(0);
  });

  it('acknowledges and drops other event types and malformed events', async () => {
    const t = env();
    const sent = { ...receivedEvent(randomUUID()), type: 'email.sent' };
    expect((await postSigned(t, sent)).json()).toEqual({ outcome: 'ignored', reason: 'event_type' });
    const malformed: unknown[] = [
      {},
      [],
      null,
      'email.received',
      { type: 42 },
      { type: 'email.received' },
      { type: 'email.received', data: { email_id: 7 } },
      { type: 'email.received', data: { email_id: randomUUID(), to: 'support@telemote.help' } },
    ];
    for (const body of malformed) {
      const res = await postSigned(t, body);
      expect(res.statusCode, JSON.stringify(body)).toBe(200);
      expect(res.json()).toEqual({ outcome: 'ignored', reason: 'invalid_payload' });
    }
    expect(t.resend.calls.get).toBe(0);
  });

  it('does not forward mail from our own domain, automatic replies or earlier forwards (loops)', async () => {
    const t = env();
    const plainHeaders = { from: 'Jane Doe <jane@example.org>' };
    const cases: [Record<string, unknown>, string][] = [
      [{ from: 'support@telemote.help' }, 'own_domain_sender'],
      [{ from: 'bounces@send.telemote.help' }, 'own_domain_sender'],
      [{ headers: { from: 'Telemote <login@TELEMOTE.help>' } }, 'own_domain_sender'],
      [{ headers: { ...plainHeaders, 'auto-submitted': 'auto-replied' } }, 'auto_submitted'],
      [{ headers: { ...plainHeaders, 'Auto-Submitted': 'auto-generated; owner="x"' } }, 'auto_submitted'],
      [{ headers: { ...plainHeaders, 'X-Autoreply': 'yes' } }, 'auto_submitted'],
      [{ headers: { ...plainHeaders, precedence: 'auto_reply' } }, 'auto_submitted'],
      [{ headers: { ...plainHeaders, 'x-telemote-forwarded': '1' } }, 'forward_marker'],
    ];
    for (const [overrides, reason] of cases) {
      const id = addEmail(t, overrides);
      const res = await postSigned(t, receivedEvent(id));
      expect(res.statusCode).toBe(200);
      expect(res.json(), JSON.stringify(overrides)).toEqual({ outcome: 'ignored', reason });
    }
    expect(t.resend.sent).toHaveLength(0);

    // `Auto-Submitted: no` is a person writing.
    const human = addEmail(t, { headers: { ...plainHeaders, 'Auto-Submitted': 'No' } });
    expect((await postSigned(t, receivedEvent(human))).json()).toEqual({ outcome: 'forwarded' });
  });

  it('answers 503 on a transient failure (Resend retries) and forwards on the retry', async () => {
    const t = env();
    const failures: [string, () => void][] = [
      ['lookup 500', () => t.resend.failures.get.push({ name: 'internal_server_error', statusCode: 500 })],
      ['lookup network', () => t.resend.failures.get.push({ name: 'application_error', statusCode: null })],
      ['list 429', () => t.resend.failures.list.push({ name: 'rate_limit_exceeded', statusCode: 429 })],
      ['download', () => t.resend.failures.download.push(new TypeError('fetch failed'))],
      ['send 500', () => t.resend.failures.send.push({ name: 'application_error', statusCode: 500 })],
      [
        'send concurrent',
        () => t.resend.failures.send.push({ name: 'concurrent_idempotent_requests', statusCode: 409 }),
      ],
    ];
    for (const [label, fail] of failures) {
      const id = addEmail(t, {}, [attachment()]);
      fail();
      const first = await postSigned(t, receivedEvent(id));
      expect(first.statusCode, label).toBe(503);
      expect(first.json().error.code).toBe('service_unavailable');
      expect(await t.db.select().from(forwardedEmails).where(eq(forwardedEmails.emailId, id))).toHaveLength(0);
      const retry = await postSigned(t, receivedEvent(id));
      expect(retry.json(), label).toEqual({ outcome: 'forwarded' });
    }
    expect(t.resend.sent).toHaveLength(failures.length);
  });

  it('answers 503 when the API key cannot read received mail (a sending-only key)', async () => {
    const t = env();
    const id = addEmail(t);
    t.resend.failures.get.push({ name: 'restricted_api_key', statusCode: 401, message: 'restricted' });
    const res = await postSigned(t, receivedEvent(id));
    expect(res.statusCode).toBe(503);
    expect(t.resend.sent).toHaveLength(0);
  });

  it('names attachments over the size budget in the preface instead of attaching them', async () => {
    const t = env();
    const huge = attachment({
      filename: 'huge.zip',
      content_type: 'application/zip',
      content_disposition: 'attachment',
      content_id: null,
      size: MAX_FORWARD_ATTACHMENT_BYTES + 1,
    });
    const id = addEmail(t, {}, [huge, attachment()]);
    expect((await postSigned(t, receivedEvent(id))).json()).toEqual({ outcome: 'forwarded' });
    const { payload } = t.resend.sent[0]!;
    expect(payload.attachments?.map((a) => a.filename)).toEqual(['screenshot.png']);
    const note =
      'Not attached (over 25.0 MB in total): huge.zip (25.0 MB). ' +
      'Open the email in the Resend dashboard (Emails, Receiving) to get them.';
    expect(payload.text).toBe(`${PREFACE}\n${note}\n\nMy TV will not pair.`);
    expect(payload.html).toContain(`<i>${note}</i>`);
    expect(t.resend.calls.download).toBe(1);
  });

  it(`considers the first ${MAX_FORWARD_ATTACHMENTS} attachments and says so`, async () => {
    const t = env();
    const files = Array.from({ length: MAX_FORWARD_ATTACHMENTS + 1 }, (_, i) =>
      attachment({ filename: `f${i}.txt`, content_disposition: 'attachment', content_id: null }),
    );
    const id = addEmail(t, {}, files);
    expect((await postSigned(t, receivedEvent(id))).json()).toEqual({ outcome: 'forwarded' });
    const { payload } = t.resend.sent[0]!;
    expect(payload.attachments).toHaveLength(MAX_FORWARD_ATTACHMENTS);
    expect(payload.text).toContain(`more than ${MAX_FORWARD_ATTACHMENTS} attachments`);
  });

  it('text-only mail gets a text forward; Reply-To prefers the original Reply-To', async () => {
    const t = env();
    const id = addEmail(t, { html: null, text: 'Plain words.', reply_to: ['Help Desk <desk@example.org>'] });
    expect((await postSigned(t, receivedEvent(id))).json()).toEqual({ outcome: 'forwarded' });
    const { payload } = t.resend.sent[0]!;
    expect(payload.html).toBeUndefined();
    expect(payload.text).toBe(`${PREFACE}\n\nPlain words.`);
    expect(payload.replyTo).toEqual(['desk@example.org']);
  });

  it('forwards mail without a body or a usable sender address', async () => {
    const t = env();
    const id = addEmail(t, { html: null, text: null, from: 'undisclosed', headers: {}, subject: '' });
    expect((await postSigned(t, receivedEvent(id))).json()).toEqual({ outcome: 'forwarded' });
    const { payload } = t.resend.sent[0]!;
    expect(payload.subject).toBe('(no subject)');
    expect(payload.replyTo).toBeUndefined();
    expect(payload.text).toBe(
      [
        '---------- Forwarded message ----------',
        'From: undisclosed',
        'Date: 2026-12-13T10:00:00.000Z',
        'Subject: (no subject)',
        'To: support@telemote.help',
      ].join('\n'),
    );
  });

  it('escapes header text in the HTML preface and keeps line breaks out of the subject', async () => {
    const t = env();
    const id = addEmail(t, { subject: 'Hi <script>alert(1)</script>\r\nBcc: x@example.com' });
    expect((await postSigned(t, receivedEvent(id))).json()).toEqual({ outcome: 'forwarded' });
    const { payload } = t.resend.sent[0]!;
    expect(payload.subject).toBe('Hi <script>alert(1)</script> Bcc: x@example.com');
    expect(payload.html).toContain('<b>Subject:</b> Hi &#60;script&#62;alert(1)&#60;/script&#62; Bcc: x@example.com');
    expect(payload.html).not.toContain('<script>');
  });
});

describe('POST /v1/webhooks/resend without RESEND_WEBHOOK_SECRET', () => {
  const env = useTestEnv({ env: { SUPPORT_FORWARD_TO: OWNER } });

  it('accepts unsigned events and still reads every email from Resend', async () => {
    const t = env();
    const id = addEmail(t);
    const res = await post(t, receivedEvent(id), { 'svix-signature': 'v1,ignored' });
    expect(res.json()).toEqual({ outcome: 'forwarded' });
    expect(t.resend.calls.get).toBe(1);
    expect((await post(t, 'not json')).statusCode).toBe(400);
  });

  it(`caps unsigned lookups at ${UNSIGNED_LOOKUPS_PER_MINUTE} a minute`, async () => {
    const t = env();
    for (let i = 0; i < UNSIGNED_LOOKUPS_PER_MINUTE; i += 1) {
      expect((await post(t, receivedEvent(randomUUID()))).json()).toEqual({ outcome: 'ignored', reason: 'not_found' });
    }
    expect((await post(t, receivedEvent(randomUUID()))).statusCode).toBe(503);
    // Repeated events for forwarded mail and mail for other addresses cost no lookup.
    expect((await post(t, receivedEvent(randomUUID(), { to: ['hi@telemote.help'], received_for: [] }))).statusCode).toBe(200);
    t.clock.advanceSeconds(60);
    const id = addEmail(t);
    expect((await post(t, receivedEvent(id))).json()).toEqual({ outcome: 'forwarded' });
    expect(t.resend.calls.get).toBe(UNSIGNED_LOOKUPS_PER_MINUTE + 1);
  });

  it('never answers 500 to random events (fuzz)', async () => {
    const t = env();
    const random = mulberry32(18);
    const pick = <T>(items: readonly T[]): T => items[Math.floor(random() * items.length)]!;
    const leaf = () =>
      pick<unknown>([null, true, 0, -1, 1e308, '', 'support@telemote.help', 'Support <SUPPORT@telemote.help>', '../x', 'email.received', randomUUID(), [], {}]);
    const value = (depth: number): unknown => {
      if (depth > 3 || random() < 0.4) return leaf();
      if (random() < 0.3) return Array.from({ length: Math.floor(random() * 4) }, () => value(depth + 1));
      const keys = ['type', 'data', 'email_id', 'to', 'cc', 'received_for', 'from', 'x'];
      return Object.fromEntries(keys.filter(() => random() < 0.5).map((k) => [k, value(depth + 1)]));
    };
    for (let i = 0; i < 300; i += 1) {
      const event =
        random() < 0.5
          ? { type: 'email.received', data: { email_id: pick([randomUUID(), value(2)]), to: value(2), cc: value(2), received_for: value(2) } }
          : value(0);
      // A new client address per request stays under the route's per-IP rate limit.
      const res = await post(t, JSON.stringify(event) ?? 'null', {}, `198.51.100.${i % 250}`);
      expect([200, 503], JSON.stringify(event)).toContain(res.statusCode);
    }
  });
});

describe('POST /v1/webhooks/resend without SUPPORT_FORWARD_TO', () => {
  const env = useTestEnv();

  it('answers 503 service_unavailable', async () => {
    const t = env();
    const res = await post(t, receivedEvent(randomUUID()));
    expect(res.statusCode).toBe(503);
    expect(res.json().error.code).toBe('service_unavailable');
    expect(t.resend.calls.get).toBe(0);
  });
});

describe('support mail logs', () => {
  const lines: string[] = [];
  const stream = { write: (line: string) => void lines.push(line) };
  const env = useTestEnv({ env: SIGNED, logger: { ...(loggerOptions('trace') as object), stream } });

  it('carry Resend ids and outcomes only: no addresses, subjects, file names or URLs', async () => {
    const t = env();
    lines.length = 0;
    const subject = 'A very private subject line';
    const file = attachment({ filename: 'private-name.pdf', content_disposition: 'attachment', content_id: null });
    const forwarded = addEmail(t, { subject, from: 'secret.sender@example.org', headers: {} }, [file]);
    const looped = addEmail(t, { subject, from: 'support@telemote.help' });
    const failing = addEmail(t, { subject, from: 'secret.sender@example.org' });

    await postSigned(t, receivedEvent(forwarded));
    await postSigned(t, receivedEvent(looped));
    t.resend.failures.send.push({ name: 'invalid_from_address', statusCode: 403, message: `${OWNER} refused` });
    await postSigned(t, receivedEvent(failing));
    await post(t, receivedEvent(failing), { 'svix-id': 'x', 'svix-timestamp': '1', 'svix-signature': 'v1,x' });

    const output = lines.join('\n');
    for (const secret of [OWNER, 'secret.sender@example.org', 'jane@example.org', 'support@telemote.help', subject, 'private-name.pdf', 's3cr3t', 'files.example']) {
      expect(output, secret).not.toContain(secret);
    }
    const records = lines.map((l) => JSON.parse(l) as Record<string, unknown>);
    expect(records).toContainEqual(expect.objectContaining({ msg: 'resend webhook', emailId: forwarded, outcome: 'forwarded', attachments: 1 }));
    expect(records).toContainEqual(
      expect.objectContaining({ msg: 'resend webhook', emailId: looped, outcome: 'ignored', reason: 'own_domain_sender' }),
    );
    expect(records).toContainEqual(
      expect.objectContaining({
        msg: 'support forward failed',
        level: 'error',
        emailId: failing,
        step: 'send',
        failure: 'config',
        resendError: 'invalid_from_address',
        status: 403,
      }),
    );
    expect(records).toContainEqual(
      expect.objectContaining({ msg: 'resend webhook signature rejected', reason: 'invalid' }),
    );
  });
});

describe('support mail helpers', () => {
  it('reads addresses in every header form', () => {
    expect(bareAddress('Jane Doe <Jane@Example.org>')).toBe('jane@example.org');
    expect(bareAddress('<a@b.c>')).toBe('a@b.c');
    expect(bareAddress(' a@b.c ')).toBe('a@b.c');
    for (const bad of ['', 'nobody', 'a@b@c', 'a b@c.d', 42, null, undefined, `${'x'.repeat(400)}@b.c`]) {
      expect(bareAddress(bad), String(bad)).toBeNull();
    }
    expect(isOnSupportDomain('x@telemote.help')).toBe(true);
    expect(isOnSupportDomain('x@send.TELEMOTE.help')).toBe(true);
    expect(isOnSupportDomain('x@nottelemote.help')).toBe(false);
    expect(isOnSupportDomain('x@telemote.help.example.com')).toBe(false);
    expect(includesSupportAddress(['x@example.com', 'ABUSE@telemote.help'])).toBe(true);
    expect(includesSupportAddress(['support+x@telemote.help', 'support@telemote.help.evil'])).toBe(false);
  });

  it('matches loop markers in header names of any case, single or repeated', () => {
    const email = (headers: unknown, from = 'jane@example.org') =>
      ReceivedEmailSchema.parse({ id: 'e1', from, headers });
    expect(loopReason(email({ 'AUTO-SUBMITTED': ['no', 'auto-replied'] }))).toBe('auto_submitted');
    expect(loopReason(email({ 'auto-submitted': ['no'] }))).toBeNull();
    expect(loopReason(email({ 'auto-submitted': '' }))).toBe('auto_submitted');
    expect(loopReason(email({ 'X-TELEMOTE-FORWARDED': ['1'] }))).toBe('forward_marker');
    expect(loopReason(email([['auto-submitted', 'auto-replied']]))).toBeNull();
    expect(loopReason(email(null, 'Support <support@telemote.help>'))).toBe('own_domain_sender');
  });

  it('builds the same forward for the same email (stable idempotent payload)', () => {
    const parsed = ReceivedEmailSchema.parse(receivedEmail('e1'));
    const a = buildForwardContent(parsed, [], [], false);
    const b = buildForwardContent(ReceivedEmailSchema.parse(receivedEmail('e1')), [], [], false);
    expect(JSON.stringify(a)).toBe(JSON.stringify(b));
  });
});

/** Small seeded PRNG so the fuzz cases are the same on every run. */
function mulberry32(seed: number): () => number {
  let a = seed;
  return () => {
    a = (a + 0x6d2b79f5) | 0;
    let t = Math.imul(a ^ (a >>> 15), 1 | a);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}
