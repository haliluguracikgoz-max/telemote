import { randomUUID } from 'node:crypto';

import { eq } from 'drizzle-orm';
import { describe, expect, it } from 'vitest';

import { loginCodes } from '../src/db/schema';
import { CODES_PER_IP_PER_HOUR } from '../src/services/login-codes';
import {
  confirmDeletion,
  login,
  REVIEW,
  startDeletion,
  startLogin,
  useTestEnv,
  verifyLogin,
} from './helpers';

const START = '/v1/auth/email/start';

describe('POST /v1/auth/email/start', () => {
  const env = useTestEnv();

  it('answers 202 with the code parameters and emails a 6-digit code', async () => {
    const t = env();
    const res = await startLogin(t, 'a@example.com', { locale: 'tr' });
    expect(res.statusCode).toBe(202);
    expect(res.json()).toEqual({ resendAfterSeconds: 60, expiresInSeconds: 600, codeLength: 6 });
    expect(t.mailer.sent).toHaveLength(1);
    const [message] = t.mailer.sent;
    expect(message).toMatchObject({ to: 'a@example.com', locale: 'tr', expiresInMinutes: 10 });
    expect(message?.code).toMatch(/^\d{6}$/);
  });

  it('normalizes the address (trim, lower case)', async () => {
    const t = env();
    await startLogin(t, '  Mixed.Case@Example.COM ');
    expect(t.mailer.sent[0]?.to).toBe('mixed.case@example.com');
  });

  it.each([
    ['missing', {}],
    ['not a string', { email: 42 }],
    ['malformed', { email: 'not-an-email' }],
    ['too long', { email: `${'a'.repeat(250)}@example.com` }],
  ])('rejects a %s email with 400 invalid_email', async (_label, payload) => {
    const t = env();
    const res = await t.app.inject({ method: 'POST', url: START, payload });
    expect(res.statusCode).toBe(400);
    expect(res.json().error.code).toBe('invalid_email');
    expect(t.mailer.sent).toHaveLength(0);
  });

  it.each([
    [undefined, 'en'],
    ['fr', 'fr'],
    ['es', 'es'],
    ['ar', 'ar'],
    ['tr-TR', 'tr'],
    ['fr_CA', 'fr'],
    ['pt-BR', 'en'],
    [7, 'en'],
  ])('maps locale %s to %s', async (locale, expected) => {
    const t = env();
    const res = await t.app.inject({
      method: 'POST',
      url: START,
      payload: { email: 'loc@example.com', locale },
    });
    expect(res.statusCode).toBe(202);
    expect(t.mailer.sent[0]?.locale).toBe(expected);
  });

  it('answers the same for an existing account and an unknown address (no enumeration)', async () => {
    const t = env();
    await login(t, 'existing@example.com');
    const known = await startLogin(t, 'existing@example.com');
    const unknown = await startLogin(t, 'unknown@example.com');
    expect(known.statusCode).toBe(202);
    expect(unknown.statusCode).toBe(202);
    expect(known.body).toBe(unknown.body);
  });

  it('stores neither the code nor the address: only keyed hashes', async () => {
    const t = env();
    await startLogin(t, 'hash@example.com', { ip: '198.51.100.7' });
    const code = t.mailer.lastCode('hash@example.com');
    const [row] = await t.db.select().from(loginCodes);
    expect(row).toBeDefined();
    const serialized = JSON.stringify(row);
    expect(serialized).not.toContain(code);
    expect(serialized).not.toContain('hash@example.com');
    expect(serialized).not.toContain('198.51.100.7');
    expect(row?.codeHash).toMatch(/^[0-9a-f]{64}$/);
    expect(row?.codeHash).toBe(t.ctx.secrets.codeHash(row!.id, code));
    expect(row?.emailHash).toBe(t.ctx.secrets.emailHash('hash@example.com'));
    expect(row?.expiresAt.getTime()).toBe(t.clock.now().getTime() + 600_000);
  });

  it('enforces the 60 s resend cooldown per address with retryAfterSeconds', async () => {
    const t = env();
    expect((await startLogin(t, 'cool@example.com')).statusCode).toBe(202);
    t.clock.advanceSeconds(20);
    const res = await startLogin(t, 'cool@example.com');
    expect(res.statusCode).toBe(429);
    expect(res.json()).toEqual({
      error: {
        code: 'rate_limited',
        message: 'Wait before requesting another code',
        details: { retryAfterSeconds: 40 },
      },
    });
    expect(res.headers['retry-after']).toBe('40');
    // The cooldown is per address: another address from the same IP is fine.
    expect((await startLogin(t, 'other@example.com')).statusCode).toBe(202);
    t.clock.advanceSeconds(40);
    expect((await startLogin(t, 'cool@example.com')).statusCode).toBe(202);
  });

  it('allows at most 5 codes per address per hour', async () => {
    const t = env();
    for (let i = 0; i < 5; i++) {
      expect((await startLogin(t, 'hourly@example.com', { ip: `198.51.100.${i}` })).statusCode).toBe(202);
      t.clock.advanceSeconds(61);
    }
    const res = await startLogin(t, 'hourly@example.com', { ip: '198.51.100.99' });
    expect(res.statusCode).toBe(429);
    expect(res.json().error.message).toBe('Too many codes requested for this address');
    // The first code was sent 5 x 61 s ago; it leaves the window after 3600 - 305 s.
    expect(res.json().error.details.retryAfterSeconds).toBe(3600 - 305);
    t.clock.advanceSeconds(3600 - 305);
    expect((await startLogin(t, 'hourly@example.com', { ip: '198.51.100.99' })).statusCode).toBe(202);
  });

  it(`allows at most ${CODES_PER_IP_PER_HOUR} codes per IP per hour (database limit)`, async () => {
    const t = env();
    // Bypass the in-memory route limit (10 per 10 min per IP) by seeding rows directly.
    const ipHash = t.ctx.secrets.ipHash('192.0.2.1');
    const now = t.clock.now();
    await t.db.insert(loginCodes).values(
      Array.from({ length: CODES_PER_IP_PER_HOUR }, (_, i) => ({
        id: randomUUID(),
        emailHash: t.ctx.secrets.emailHash(`seed${i}@example.com`),
        codeHash: 'ab'.repeat(32),
        ipHash,
        locale: 'en',
        createdAt: new Date(now.getTime() - (CODES_PER_IP_PER_HOUR - i) * 60_000),
        expiresAt: new Date(now.getTime() + 600_000),
      })),
    );
    const res = await startLogin(t, 'fresh@example.com', { ip: '192.0.2.1' });
    expect(res.statusCode).toBe(429);
    expect(res.json().error.message).toBe('Too many codes requested from this network');
    // The oldest seeded row (30 min ago) leaves the one-hour window in 30 min.
    expect(res.json().error.details.retryAfterSeconds).toBe(30 * 60);
    expect((await startLogin(t, 'fresh@example.com', { ip: '192.0.2.2' })).statusCode).toBe(202);
  });

  it('limits starts per IP in memory (10 per 10 minutes) before touching the database', async () => {
    const t = env();
    for (let i = 0; i < 10; i++) {
      expect((await startLogin(t, `burst${i}@example.com`, { ip: '192.0.2.50' })).statusCode).toBe(202);
    }
    const res = await startLogin(t, 'burst10@example.com', { ip: '192.0.2.50' });
    expect(res.statusCode).toBe(429);
    expect(res.json().error.code).toBe('rate_limited');
    expect(res.json().error.details.retryAfterSeconds).toBeGreaterThan(0);
    expect(res.headers['retry-after']).toBeDefined();
    expect((await startLogin(t, 'burst10@example.com', { ip: '192.0.2.51' })).statusCode).toBe(202);
  });

  it('a new code replaces the previous one', async () => {
    const t = env();
    await startLogin(t, 'swap@example.com');
    const first = t.mailer.lastCode('swap@example.com');
    t.clock.advanceSeconds(61);
    await startLogin(t, 'swap@example.com');
    const second = t.mailer.lastCode('swap@example.com');
    if (first !== second) {
      const old = await verifyLogin(t, 'swap@example.com', first);
      expect(old.statusCode).toBe(400);
      expect(old.json().error.code).toBe('invalid_code');
    }
    expect((await verifyLogin(t, 'swap@example.com', second)).statusCode).toBe(200);
  });

  it('send failure: 503 email_unavailable, the old code keeps working and a retry is not throttled', async () => {
    const t = env();
    await startLogin(t, 'flaky@example.com');
    const delivered = t.mailer.lastCode('flaky@example.com');
    t.clock.advanceSeconds(61);
    t.mailer.fail = true;
    const res = await startLogin(t, 'flaky@example.com');
    expect(res.statusCode).toBe(503);
    expect(res.json().error.code).toBe('email_unavailable');
    const failed = await t.db.select().from(loginCodes).where(eq(loginCodes.consumedReason, 'send_failed'));
    expect(failed).toHaveLength(1);
    // An immediate retry is not blocked by the cooldown (that code never left).
    t.mailer.fail = false;
    expect((await startLogin(t, 'flaky@example.com')).statusCode).toBe(202);
    const latest = t.mailer.lastCode('flaky@example.com');
    if (latest !== delivered) {
      expect((await verifyLogin(t, 'flaky@example.com', delivered)).statusCode).toBe(400);
    }
    expect((await verifyLogin(t, 'flaky@example.com', latest)).statusCode).toBe(200);
  });

  it('the earlier code still works after a failed resend', async () => {
    const t = env();
    await startLogin(t, 'keep@example.com');
    const delivered = t.mailer.lastCode('keep@example.com');
    t.clock.advanceSeconds(61);
    t.mailer.fail = true;
    expect((await startLogin(t, 'keep@example.com')).statusCode).toBe(503);
    expect((await verifyLogin(t, 'keep@example.com', delivered)).statusCode).toBe(200);
  });
});

describe('POST /v1/auth/email/start without RESEND_API_KEY', () => {
  const env = useTestEnv({ emailDisabled: true });

  it('answers 503 email_unavailable and stores no code', async () => {
    const t = env();
    const res = await startLogin(t, 'nomail@example.com');
    expect(res.statusCode).toBe(503);
    expect(res.json()).toEqual({
      error: { code: 'email_unavailable', message: 'Email delivery is not configured' },
    });
    expect(await t.db.select().from(loginCodes)).toHaveLength(0);
  });

  it('still lets the App Review demo address sign in', async () => {
    const t = env();
    const start = await startLogin(t, REVIEW.email);
    expect(start.statusCode).toBe(202);
    const res = await verifyLogin(t, REVIEW.email, REVIEW.code);
    expect(res.statusCode).toBe(200);
    expect(res.json().user.email).toBe(REVIEW.email);
  });
});

describe('App Review demo account', () => {
  const env = useTestEnv();

  it('sends no email and accepts the fixed code (address matched case-insensitively)', async () => {
    const t = env();
    const start = await startLogin(t, 'Review@Example.COM');
    expect(start.statusCode).toBe(202);
    expect(start.json()).toEqual({ resendAfterSeconds: 60, expiresInSeconds: 600, codeLength: 6 });
    expect(t.mailer.sent).toHaveLength(0);
    const res = await verifyLogin(t, REVIEW.email, REVIEW.code);
    expect(res.statusCode).toBe(200);
    expect(res.json().isNewUser).toBe(true);
  });

  it('rejects any other code and keeps the attempt limit', async () => {
    const t = env();
    await startLogin(t, REVIEW.email);
    const wrong = REVIEW.code === '000000' ? '111111' : '000000';
    const res = await verifyLogin(t, REVIEW.email, wrong);
    expect(res.statusCode).toBe(400);
    expect(res.json().error.details.attemptsRemaining).toBe(4);
  });

  it('two devices sign in at the same time: a start within the cooldown shares the pending code', async () => {
    const t = env();
    const body = { resendAfterSeconds: 60, expiresInSeconds: 600, codeLength: 6 };
    const first = await startLogin(t, REVIEW.email, { ip: '198.51.100.1' });
    t.clock.advanceSeconds(13);
    const second = await startLogin(t, REVIEW.email, { ip: '198.51.100.2' });
    expect([first.statusCode, second.statusCode]).toEqual([202, 202]);
    expect(second.json()).toEqual(body);
    // No second code, so no extra attempts for someone who guesses.
    expect(await t.db.select().from(loginCodes)).toHaveLength(1);

    // Both devices get in, and so does a third that starts after the first sign-in.
    expect((await verifyLogin(t, REVIEW.email, REVIEW.code)).statusCode).toBe(200);
    expect((await verifyLogin(t, REVIEW.email, REVIEW.code)).statusCode).toBe(200);
    expect((await startLogin(t, REVIEW.email, { ip: '198.51.100.3' })).statusCode).toBe(202);
    expect((await verifyLogin(t, REVIEW.email, REVIEW.code)).statusCode).toBe(200);
    expect(await t.db.select().from(loginCodes)).toHaveLength(1);
  });

  it('the code still works on the first device after the second one asked for a new code', async () => {
    const t = env();
    await startLogin(t, REVIEW.email, { ip: '198.51.100.1' });
    t.clock.advanceSeconds(61);
    expect((await startLogin(t, REVIEW.email, { ip: '198.51.100.2' })).statusCode).toBe(202);
    expect(await t.db.select().from(loginCodes)).toHaveLength(2);
    expect((await verifyLogin(t, REVIEW.email, REVIEW.code)).statusCode).toBe(200);
    expect((await verifyLogin(t, REVIEW.email, REVIEW.code)).statusCode).toBe(200);
  });

  it('a shared code keeps its 5 attempts, and a burned one keeps the cooldown', async () => {
    const t = env();
    const wrong = REVIEW.code === '000000' ? '111111' : '000000';
    await startLogin(t, REVIEW.email);
    for (let i = 0; i < 4; i++) {
      expect((await verifyLogin(t, REVIEW.email, wrong)).statusCode).toBe(400);
      // Asking again does not give new attempts.
      expect((await startLogin(t, REVIEW.email, { ip: `198.51.100.${i}` })).statusCode).toBe(202);
    }
    expect((await verifyLogin(t, REVIEW.email, wrong)).json().error.code).toBe('too_many_attempts');
    expect((await verifyLogin(t, REVIEW.email, REVIEW.code)).json().error.code).toBe('too_many_attempts');
    expect((await startLogin(t, REVIEW.email)).statusCode).toBe(429);
    t.clock.advanceSeconds(61);
    await login(t, REVIEW.email);
  });

  it('a code works for at most 5 sign-ins, then a new start is needed', async () => {
    const t = env();
    await startLogin(t, REVIEW.email);
    for (let i = 0; i < 5; i++) {
      expect((await verifyLogin(t, REVIEW.email, REVIEW.code)).statusCode).toBe(200);
    }
    expect((await verifyLogin(t, REVIEW.email, REVIEW.code)).statusCode).toBe(429);
    expect((await startLogin(t, REVIEW.email)).statusCode).toBe(429);
    t.clock.advanceSeconds(61);
    expect((await startLogin(t, REVIEW.email)).statusCode).toBe(202);
    expect((await verifyLogin(t, REVIEW.email, REVIEW.code)).statusCode).toBe(200);
  });

  it('a code expires after 10 minutes, also when it was used', async () => {
    const t = env();
    await startLogin(t, REVIEW.email);
    expect((await verifyLogin(t, REVIEW.email, REVIEW.code)).statusCode).toBe(200);
    t.clock.advanceSeconds(600);
    expect((await verifyLogin(t, REVIEW.email, REVIEW.code)).json().error.code).toBe('code_expired');
  });

  it('skips the hourly cap', async () => {
    const t = env();
    for (let i = 0; i < 7; i++) {
      expect((await startLogin(t, REVIEW.email, { ip: `198.51.100.${i}` })).statusCode).toBe(202);
      t.clock.advanceSeconds(61);
    }
  });

  it('only sign-in codes are shared: a deletion code keeps the cooldown and works once', async () => {
    const t = env();
    // No account exists: deleting one would also delete the code this test uses twice.
    expect((await startDeletion(t, REVIEW.email)).statusCode).toBe(202);
    expect((await startDeletion(t, REVIEW.email)).statusCode).toBe(429);
    expect((await confirmDeletion(t, REVIEW.email, REVIEW.code)).statusCode).toBe(204);
    const again = await confirmDeletion(t, REVIEW.email, REVIEW.code);
    expect(again.json().error.code).toBe('code_expired');
  });

  it('an existing demo account signs in again as an existing user', async () => {
    const t = env();
    const first = await login(t, REVIEW.email);
    const second = await login(t, REVIEW.email);
    expect(second.isNewUser).toBe(false);
    expect(second.user.id).toBe(first.user.id);
  });
});
