import { eq } from 'drizzle-orm';
import { decodeJwt, SignJWT } from 'jose';
import { describe, expect, it } from 'vitest';

import { refreshTokenFamilies, refreshTokens } from '../src/db/schema';
import { sha256Hex } from '../src/lib/crypto';
import { bearer, getMe, login, refresh, SECRETS, useTestEnv } from './helpers';

describe('POST /v1/auth/refresh', () => {
  const env = useTestEnv();

  it('rotates the refresh token and returns the same session shape (isNewUser false)', async () => {
    const t = env();
    const session = await login(t);
    t.clock.advanceSeconds(600);
    const res = await refresh(t, session.refreshToken);
    expect(res.statusCode).toBe(200);
    const next = res.json();
    expect(Object.keys(next)).toEqual(Object.keys(session));
    expect(next.refreshToken).not.toBe(session.refreshToken);
    expect(next.accessToken).not.toBe(session.accessToken);
    expect(next.isNewUser).toBe(false);
    expect(next.user).toEqual(session.user);
    expect(next.serverTime).toBe('2026-12-13T10:11:01Z');
    expect(decodeJwt(next.accessToken).sid).toBe(decodeJwt(session.accessToken).sid);
    expect((await getMe(t, next.accessToken)).statusCode).toBe(200);
    // The new token works for the next refresh.
    t.clock.advanceSeconds(120);
    expect((await refresh(t, next.refreshToken)).statusCode).toBe(200);
  });

  it('reuse of a rotated token revokes the whole family (refresh and access tokens)', async () => {
    const t = env();
    const session = await login(t);
    const rotated = (await refresh(t, session.refreshToken)).json();
    t.clock.advanceSeconds(61); // past the grace period
    const reuse = await refresh(t, session.refreshToken);
    expect(reuse.statusCode).toBe(401);
    expect(reuse.json().error.code).toBe('invalid_refresh_token');
    // The legitimate newest token is dead too, and so are the family's access tokens.
    expect((await refresh(t, rotated.refreshToken)).statusCode).toBe(401);
    expect((await getMe(t, rotated.accessToken)).statusCode).toBe(401);
    const [family] = await t.db.select().from(refreshTokenFamilies);
    expect(family?.revokedReason).toBe('reuse_detected');
  });

  it('reuse detection only revokes the affected family', async () => {
    const t = env();
    const phone = await login(t, 'two@example.com');
    const tablet = await login(t, 'two@example.com');
    await refresh(t, phone.refreshToken);
    t.clock.advanceSeconds(61);
    expect((await refresh(t, phone.refreshToken)).statusCode).toBe(401);
    expect((await getMe(t, tablet.accessToken)).statusCode).toBe(200);
    expect((await refresh(t, tablet.refreshToken)).statusCode).toBe(200);
  });

  it('a retry within 60 s after a lost response gets a new session; the lost token is retired', async () => {
    const t = env();
    const session = await login(t);
    const lost = (await refresh(t, session.refreshToken)).json(); // response "lost"
    t.clock.advanceSeconds(30);
    const retry = await refresh(t, session.refreshToken);
    expect(retry.statusCode).toBe(200);
    const recovered = retry.json();
    expect(recovered.refreshToken).not.toBe(lost.refreshToken);
    expect((await getMe(t, recovered.accessToken)).statusCode).toBe(200);
    // The retired successor counts as reuse when presented later, and revokes the family.
    t.clock.advanceSeconds(61);
    expect((await refresh(t, lost.refreshToken)).statusCode).toBe(401);
    expect((await refresh(t, recovered.refreshToken)).statusCode).toBe(401);
  });

  it('no grace once the successor has been used', async () => {
    const t = env();
    const session = await login(t);
    const next = (await refresh(t, session.refreshToken)).json();
    t.clock.advanceSeconds(5);
    expect((await refresh(t, next.refreshToken)).statusCode).toBe(200);
    t.clock.advanceSeconds(5);
    expect((await refresh(t, session.refreshToken)).statusCode).toBe(401);
    const [family] = await t.db.select().from(refreshTokenFamilies);
    expect(family?.revokedReason).toBe('reuse_detected');
  });

  it('a second retry of the same token within the grace period is reuse', async () => {
    const t = env();
    const session = await login(t);
    await refresh(t, session.refreshToken);
    expect((await refresh(t, session.refreshToken)).statusCode).toBe(200);
    expect((await refresh(t, session.refreshToken)).statusCode).toBe(401);
  });

  it('refresh tokens expire after 90 days', async () => {
    const t = env();
    const session = await login(t);
    t.clock.advanceDays(90);
    const res = await refresh(t, session.refreshToken);
    expect(res.statusCode).toBe(401);
    expect(res.json().error.code).toBe('invalid_refresh_token');
  });

  it('each rotation extends the 90-day window (sliding)', async () => {
    const t = env();
    let token = (await login(t)).refreshToken;
    for (let i = 0; i < 3; i++) {
      t.clock.advanceDays(60);
      const res = await refresh(t, token);
      expect(res.statusCode).toBe(200);
      token = res.json().refreshToken;
    }
  });

  it('stores refresh tokens hashed and links rotations', async () => {
    const t = env();
    const session = await login(t);
    const next = (await refresh(t, session.refreshToken)).json();
    const rows = await t.db.select().from(refreshTokens);
    expect(rows).toHaveLength(2);
    const serialized = JSON.stringify(rows);
    expect(serialized).not.toContain(session.refreshToken);
    expect(serialized).not.toContain(next.refreshToken);
    const old = rows.find((r) => r.rotatedAt !== null);
    const fresh = rows.find((r) => r.rotatedAt === null);
    expect(old?.replacedById).toBe(fresh?.id);
  });

  it('unknown tokens get 401; a missing token is 400 invalid_request', async () => {
    const t = env();
    const unknown = await refresh(t, 'x'.repeat(43));
    expect(unknown.statusCode).toBe(401);
    expect(unknown.json().error.code).toBe('invalid_refresh_token');
    const missing = await t.app.inject({ method: 'POST', url: '/v1/auth/refresh', payload: {} });
    expect(missing.statusCode).toBe(400);
    expect(missing.json().error.code).toBe('invalid_request');
  });

  it('with the grace period off, any reuse revokes immediately', async () => {
    const t = env();
    const session = await login(t);
    await refresh(t, session.refreshToken);
    // Patch the config of this app only.
    (t.ctx.config as { REFRESH_REUSE_GRACE_SECONDS: number }).REFRESH_REUSE_GRACE_SECONDS = 0;
    expect((await refresh(t, session.refreshToken)).statusCode).toBe(401);
  });

  it('parallel refreshes with one token: one wins, the family survives only via the grace rule', async () => {
    const t = env();
    const session = await login(t);
    const results = await Promise.all([
      refresh(t, session.refreshToken),
      refresh(t, session.refreshToken),
    ]);
    // Within the grace period the second is treated as a retry and also succeeds.
    expect(results.map((r) => r.statusCode).sort()).toEqual([200, 200]);
    const winners = results.map((r) => r.json().refreshToken as string);
    // Only the last issued token stays usable; the first one was retired by the retry.
    const usable = [];
    for (const token of winners) {
      const [row] = await t.db
        .select({ rotatedAt: refreshTokens.rotatedAt })
        .from(refreshTokens)
        .where(eq(refreshTokens.tokenHash, sha256Hex(token)));
      if (row && row.rotatedAt === null) usable.push(token);
    }
    expect(usable).toHaveLength(1);
  });
});

describe('POST /v1/auth/logout', () => {
  const env = useTestEnv();

  it('answers 204 and ends the session (refresh and access token)', async () => {
    const t = env();
    const session = await login(t);
    const res = await t.app.inject({
      method: 'POST',
      url: '/v1/auth/logout',
      headers: bearer(session.accessToken),
      payload: { refreshToken: session.refreshToken },
    });
    expect(res.statusCode).toBe(204);
    expect(res.body).toBe('');
    expect((await refresh(t, session.refreshToken)).statusCode).toBe(401);
    expect((await getMe(t, session.accessToken)).statusCode).toBe(401);
    const [family] = await t.db.select().from(refreshTokenFamilies);
    expect(family?.revokedReason).toBe('logout');
  });

  it('works without a body and is idempotent', async () => {
    const t = env();
    const session = await login(t);
    const first = await t.app.inject({
      method: 'POST',
      url: '/v1/auth/logout',
      headers: { ...bearer(session.accessToken), 'content-type': 'application/json' },
      payload: '',
    });
    expect(first.statusCode).toBe(204);
    expect((await refresh(t, session.refreshToken)).statusCode).toBe(401);
    // The access token is now rejected, so a second logout is 401 (nothing left to end).
    const second = await t.app.inject({
      method: 'POST',
      url: '/v1/auth/logout',
      headers: bearer(session.accessToken),
    });
    expect(second.statusCode).toBe(401);
  });

  it('requires authentication (401 unauthorized)', async () => {
    const t = env();
    const session = await login(t);
    const res = await t.app.inject({
      method: 'POST',
      url: '/v1/auth/logout',
      payload: { refreshToken: session.refreshToken },
    });
    expect(res.statusCode).toBe(401);
    expect(res.json().error.code).toBe('unauthorized');
    expect((await refresh(t, session.refreshToken)).statusCode).toBe(200);
  });

  it("cannot end another user's session", async () => {
    const t = env();
    const alice = await login(t, 'alice@example.com');
    const bob = await login(t, 'bob@example.com');
    const res = await t.app.inject({
      method: 'POST',
      url: '/v1/auth/logout',
      headers: bearer(alice.accessToken),
      payload: { refreshToken: bob.refreshToken },
    });
    expect(res.statusCode).toBe(204);
    expect((await getMe(t, bob.accessToken)).statusCode).toBe(200);
    expect((await refresh(t, bob.refreshToken)).statusCode).toBe(200);
  });

  it('ends only the given device session', async () => {
    const t = env();
    const phone = await login(t, 'multi@example.com');
    const tablet = await login(t, 'multi@example.com');
    await t.app.inject({
      method: 'POST',
      url: '/v1/auth/logout',
      headers: bearer(phone.accessToken),
      payload: { refreshToken: phone.refreshToken },
    });
    expect((await getMe(t, tablet.accessToken)).statusCode).toBe(200);
  });
});

describe('access token validation', () => {
  const env = useTestEnv();

  const sign = (claims: Record<string, unknown>, secret = SECRETS.JWT_SECRET, alg = 'HS256') =>
    new SignJWT(claims)
      .setProtectedHeader({ alg })
      .sign(new TextEncoder().encode(secret));

  it('rejects a missing or malformed Authorization header', async () => {
    const t = env();
    for (const headers of [{}, { authorization: 'Basic abc' }, { authorization: 'Bearer short' }]) {
      const res = await t.app.inject({ method: 'GET', url: '/v1/me', headers });
      expect(res.statusCode).toBe(401);
      expect(res.json()).toEqual({
        error: { code: 'unauthorized', message: 'Missing, invalid or expired access token' },
      });
    }
  });

  it('rejects an expired access token (after 15 minutes)', async () => {
    const t = env();
    const session = await login(t); // login() already advanced 61 s
    t.clock.advanceSeconds(900 - 61 - 1);
    expect((await getMe(t, session.accessToken)).statusCode).toBe(200);
    t.clock.advanceSeconds(1);
    expect((await getMe(t, session.accessToken)).statusCode).toBe(401);
  });

  it('rejects tampered, foreign-key, wrong-audience and alg=none tokens', async () => {
    const t = env();
    const session = await login(t);
    const claims = decodeJwt(session.accessToken);
    const [header, payload, signature] = session.accessToken.split('.');
    const tampered = `${header}.${payload}.${signature?.slice(0, -2)}AA`;
    const foreign = await sign(claims, 'another-secret-another-secret-another-secret');
    const wrongAudience = await sign({ ...claims, aud: 'someone-else' });
    const none = `${Buffer.from('{"alg":"none","typ":"JWT"}').toString('base64url')}.${payload}.`;
    const noSid = await sign({ ...claims, sid: undefined });
    for (const token of [tampered, foreign, wrongAudience, none, noSid]) {
      expect((await getMe(t, token)).statusCode).toBe(401);
    }
    // The genuine token, re-signed with the right key and claims, is accepted.
    expect((await getMe(t, await sign(claims))).statusCode).toBe(200);
  });
});
