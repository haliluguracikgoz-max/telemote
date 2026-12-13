import { eq } from 'drizzle-orm';
import { describe, expect, it } from 'vitest';

import {
  entitlements,
  loginCodes,
  refreshTokenFamilies,
  refreshTokens,
  revenuecatEvents,
  users,
} from '../src/db/schema';
import { bearer, getMe, login, postWebhook, rcWebhook, refresh, startLogin, useTestEnv } from './helpers';

describe('GET /v1/me', () => {
  const env = useTestEnv();

  it('returns the signed-in user', async () => {
    const t = env();
    const session = await login(t, 'me@example.com');
    const res = await getMe(t, session.accessToken);
    expect(res.statusCode).toBe(200);
    expect(res.json()).toEqual({
      user: {
        id: session.user.id,
        email: 'me@example.com',
        createdAt: '2026-12-13T10:00:00Z',
        firstLoginAt: '2026-12-13T10:00:00Z',
        trialEndsAt: '2026-12-14T10:00:00Z',
      },
      // login() moves the clock 61 s past the sign-in.
      serverTime: '2026-12-13T10:01:01Z',
    });
  });

  it('requires a bearer token', async () => {
    const res = await env().app.inject({ method: 'GET', url: '/v1/me' });
    expect(res.statusCode).toBe(401);
    expect(res.json().error.code).toBe('unauthorized');
  });
});

describe('DELETE /v1/me', () => {
  const env = useTestEnv();

  it('deletes the account and all its server data immediately', async () => {
    const t = env();
    const session = await login(t, 'gone@example.com');
    await login(t, 'gone@example.com'); // a second device session
    await postWebhook(t, rcWebhook({ app_user_id: session.user.id }));
    await startLogin(t, 'gone@example.com'); // a pending code for the address
    const other = await login(t, 'stay@example.com');

    const res = await t.app.inject({
      method: 'DELETE',
      url: '/v1/me',
      headers: bearer(session.accessToken),
    });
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
    // Webhook idempotency rows stay, without the link to the user.
    const events = await t.db.select().from(revenuecatEvents);
    expect(events).toHaveLength(1);
    expect(events[0]?.userId).toBeNull();
    // Only the other user's tokens remain.
    const tokens = await t.db.select().from(refreshTokens);
    expect(tokens.length).toBeGreaterThan(0);

    // The old tokens are dead.
    expect((await getMe(t, session.accessToken)).statusCode).toBe(401);
    expect((await refresh(t, session.refreshToken)).statusCode).toBe(401);
    // Other accounts are untouched.
    expect((await getMe(t, other.accessToken)).statusCode).toBe(200);
  });

  it('signing up again with the same address creates a new account', async () => {
    const t = env();
    const first = await login(t, 'again@example.com');
    await t.app.inject({ method: 'DELETE', url: '/v1/me', headers: bearer(first.accessToken) });
    const second = await login(t, 'again@example.com');
    expect(second.isNewUser).toBe(true);
    expect(second.user.id).not.toBe(first.user.id);
  });

  it('requires a bearer token', async () => {
    const res = await env().app.inject({ method: 'DELETE', url: '/v1/me' });
    expect(res.statusCode).toBe(401);
  });

  it('accepts a JSON content type with an empty body', async () => {
    const t = env();
    const session = await login(t);
    const res = await t.app.inject({
      method: 'DELETE',
      url: '/v1/me',
      headers: { ...bearer(session.accessToken), 'content-type': 'application/json' },
      payload: '',
    });
    expect(res.statusCode).toBe(204);
  });
});
