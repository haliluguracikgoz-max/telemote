import { eq } from 'drizzle-orm';
import { decodeJwt, decodeProtectedHeader } from 'jose';
import { describe, expect, it } from 'vitest';

import { refreshTokenFamilies, refreshTokens, users } from '../src/db/schema';
import { login, startLogin, useTestEnv, verifyLogin } from './helpers';

const ISO_SECONDS = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$/;

describe('POST /v1/auth/email/verify', () => {
  const env = useTestEnv();

  it('signs in with the emailed code and returns the session shape from docs/API.md', async () => {
    const t = env();
    await startLogin(t, 'new@example.com');
    const res = await verifyLogin(t, 'new@example.com', t.mailer.lastCode('new@example.com'));
    expect(res.statusCode).toBe(200);
    const body = res.json();
    expect(Object.keys(body)).toEqual([
      'accessToken',
      'accessTokenExpiresIn',
      'refreshToken',
      'refreshTokenExpiresIn',
      'user',
      'isNewUser',
      'serverTime',
    ]);
    expect(body.accessTokenExpiresIn).toBe(900);
    expect(body.refreshTokenExpiresIn).toBe(7_776_000);
    expect(body.isNewUser).toBe(true);
    expect(body.user).toEqual({
      id: expect.stringMatching(/^[0-9a-f-]{36}$/),
      email: 'new@example.com',
      createdAt: '2026-12-13T10:00:00Z',
      firstLoginAt: '2026-12-13T10:00:00Z',
      trialEndsAt: '2026-12-14T10:00:00Z',
    });
    expect(body.serverTime).toBe('2026-12-13T10:00:00Z');
    for (const value of [body.user.createdAt, body.user.firstLoginAt, body.user.trialEndsAt, body.serverTime]) {
      expect(value).toMatch(ISO_SECONDS);
    }
    // Refresh token: 256 random bits, base64url.
    expect(body.refreshToken).toMatch(/^[A-Za-z0-9_-]{43}$/);
  });

  it('issues an HS256 JWT access token: sub = user id, 15 minutes, issuer/audience, session id', async () => {
    const t = env();
    const session = await login(t, 'jwt@example.com');
    expect(decodeProtectedHeader(session.accessToken)).toEqual({ alg: 'HS256', typ: 'JWT' });
    const claims = decodeJwt(session.accessToken);
    expect(claims.sub).toBe(session.user.id);
    expect(claims.iss).toBe('telemote-api');
    expect(claims.aud).toBe('telemote-app');
    expect(claims.exp! - claims.iat!).toBe(900);
    expect(claims.sid).toMatch(/^[0-9a-f-]{36}$/);
    expect(JSON.stringify(claims)).not.toContain('jwt@example.com');
  });

  it('creates the account once: the second sign-in reports isNewUser false', async () => {
    const t = env();
    const first = await login(t, 'twice@example.com');
    const second = await login(t, 'TWICE@example.com');
    expect(first.isNewUser).toBe(true);
    expect(second.isNewUser).toBe(false);
    expect(second.user.id).toBe(first.user.id);
    expect(await t.db.select().from(users)).toHaveLength(1);
  });

  it('stores the client metadata on the session family and the refresh token only hashed', async () => {
    const t = env();
    const session = await login(t, 'meta@example.com');
    const [family] = await t.db.select().from(refreshTokenFamilies);
    expect(family).toMatchObject({ clientPlatform: 'ios', clientAppVersion: '0.1.0', clientBuild: '1' });
    const tokens = await t.db.select().from(refreshTokens);
    expect(tokens).toHaveLength(1);
    expect(JSON.stringify(tokens)).not.toContain(session.refreshToken);
  });

  it('ignores malformed client metadata instead of failing the sign-in', async () => {
    const t = env();
    await startLogin(t, 'odd@example.com');
    const res = await t.app.inject({
      method: 'POST',
      url: '/v1/auth/email/verify',
      payload: {
        email: 'odd@example.com',
        code: t.mailer.lastCode('odd@example.com'),
        client: { platform: 'x'.repeat(500) },
      },
    });
    expect(res.statusCode).toBe(200);
  });

  it('accepts a code pasted with spaces or a hyphen', async () => {
    const t = env();
    await startLogin(t, 'paste@example.com');
    const code = t.mailer.lastCode('paste@example.com');
    const res = await verifyLogin(t, 'paste@example.com', ` ${code.slice(0, 3)}-${code.slice(3)} `);
    expect(res.statusCode).toBe(200);
  });

  it('counts down attempts: 4 x invalid_code, then the 5th wrong code burns it (429)', async () => {
    const t = env();
    await startLogin(t, 'guess@example.com');
    const code = t.mailer.lastCode('guess@example.com');
    const wrong = code === '000000' ? '000001' : '000000';
    for (const remaining of [4, 3, 2, 1]) {
      const res = await verifyLogin(t, 'guess@example.com', wrong);
      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({
        error: { code: 'invalid_code', message: 'Wrong code', details: { attemptsRemaining: remaining } },
      });
    }
    const burned = await verifyLogin(t, 'guess@example.com', wrong);
    expect(burned.statusCode).toBe(429);
    expect(burned.json().error.code).toBe('too_many_attempts');
    // Even the right code is refused now; a new code is needed.
    const right = await verifyLogin(t, 'guess@example.com', code);
    expect(right.statusCode).toBe(429);
    expect(right.json().error.code).toBe('too_many_attempts');
    t.clock.advanceSeconds(61);
    await startLogin(t, 'guess@example.com');
    const fresh = await verifyLogin(t, 'guess@example.com', t.mailer.lastCode('guess@example.com'));
    expect(fresh.statusCode).toBe(200);
  });

  it('a malformed code counts as a wrong attempt', async () => {
    const t = env();
    await startLogin(t, 'shape@example.com');
    const res = await verifyLogin(t, 'shape@example.com', '12ab');
    expect(res.statusCode).toBe(400);
    expect(res.json().error.details.attemptsRemaining).toBe(4);
  });

  it('a missing code is 400 invalid_request and uses no attempt', async () => {
    const t = env();
    await startLogin(t, 'nocode@example.com');
    const res = await t.app.inject({
      method: 'POST',
      url: '/v1/auth/email/verify',
      payload: { email: 'nocode@example.com' },
    });
    expect(res.statusCode).toBe(400);
    expect(res.json().error.code).toBe('invalid_request');
    const right = await verifyLogin(t, 'nocode@example.com', t.mailer.lastCode('nocode@example.com'));
    expect(right.statusCode).toBe(200);
  });

  it('expires codes after 10 minutes (410 code_expired)', async () => {
    const t = env();
    await startLogin(t, 'late@example.com');
    const code = t.mailer.lastCode('late@example.com');
    t.clock.advanceSeconds(599);
    t.clock.advanceSeconds(1);
    const res = await verifyLogin(t, 'late@example.com', code);
    expect(res.statusCode).toBe(410);
    expect(res.json().error.code).toBe('code_expired');
  });

  it('accepts a code just before it expires', async () => {
    const t = env();
    await startLogin(t, 'ontime@example.com');
    const code = t.mailer.lastCode('ontime@example.com');
    t.clock.advanceSeconds(599);
    expect((await verifyLogin(t, 'ontime@example.com', code)).statusCode).toBe(200);
  });

  it('a code works once (410 code_expired on reuse)', async () => {
    const t = env();
    await startLogin(t, 'once@example.com');
    const code = t.mailer.lastCode('once@example.com');
    expect((await verifyLogin(t, 'once@example.com', code)).statusCode).toBe(200);
    const again = await verifyLogin(t, 'once@example.com', code);
    expect(again.statusCode).toBe(410);
    expect(again.json().error.code).toBe('code_expired');
  });

  it('answers 410 code_expired when no code was requested (same for unknown and known addresses)', async () => {
    const t = env();
    await login(t, 'known@example.com');
    const known = await verifyLogin(t, 'known@example.com', '123456');
    const unknown = await verifyLogin(t, 'nobody@example.com', '123456');
    expect(known.statusCode).toBe(410);
    expect(unknown.statusCode).toBe(410);
    expect(known.body).toBe(unknown.body);
  });

  it('rejects a malformed email with 400 invalid_email', async () => {
    const t = env();
    const res = await verifyLogin(t, 'nope', '123456');
    expect(res.statusCode).toBe(400);
    expect(res.json().error.code).toBe('invalid_email');
  });

  it('a code for one address does not work for another', async () => {
    const t = env();
    await startLogin(t, 'alice@example.com');
    await startLogin(t, 'bob@example.com');
    const aliceCode = t.mailer.lastCode('alice@example.com');
    const bobCode = t.mailer.lastCode('bob@example.com');
    if (aliceCode !== bobCode) {
      const res = await verifyLogin(t, 'bob@example.com', aliceCode);
      expect(res.statusCode).toBe(400);
    }
    expect((await verifyLogin(t, 'alice@example.com', aliceCode)).statusCode).toBe(200);
  });

  it('parallel guesses cannot exceed the 5-attempt limit', async () => {
    const t = env();
    await startLogin(t, 'race@example.com');
    const code = t.mailer.lastCode('race@example.com');
    const wrong = code === '000000' ? '000001' : '000000';
    const results = await Promise.all(
      Array.from({ length: 12 }, () => verifyLogin(t, 'race@example.com', wrong)),
    );
    const invalid = results.filter((r) => r.statusCode === 400).length;
    const burned = results.filter((r) => r.statusCode === 429).length;
    expect(invalid).toBe(4);
    expect(burned).toBe(8);
    expect((await verifyLogin(t, 'race@example.com', code)).statusCode).toBe(429);
  });

  it('limits verify calls per IP in memory (20 per 10 minutes)', async () => {
    const t = env();
    for (let i = 0; i < 20; i++) {
      const res = await verifyLogin(t, `v${i}@example.com`, '123456', { ip: '192.0.2.77' });
      expect(res.statusCode).toBe(410);
    }
    const res = await verifyLogin(t, 'v20@example.com', '123456', { ip: '192.0.2.77' });
    expect(res.statusCode).toBe(429);
    expect(res.json().error.code).toBe('rate_limited');
  });

  it('updates the account locale from the code request', async () => {
    const t = env();
    await login(t, 'lang@example.com');
    await startLogin(t, 'lang@example.com', { locale: 'ar' });
    await verifyLogin(t, 'lang@example.com', t.mailer.lastCode('lang@example.com'));
    const [user] = await t.db.select().from(users).where(eq(users.email, 'lang@example.com'));
    expect(user?.locale).toBe('ar');
  });
});
