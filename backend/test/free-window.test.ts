/**
 * The free window (ADR 0002): starts at an account's first sign-in, lasts FREE_WINDOW_HOURS, is
 * returned as user.firstLoginAt / user.trialEndsAt with serverTime by verify, refresh and
 * GET /v1/me, and is renewed at every sign-in for the App Review demo account only. Once per email
 * address (ADR 0003): free-window-marker.test.ts.
 */
import { eq } from 'drizzle-orm';
import { describe, expect, it } from 'vitest';

import { users } from '../src/db/schema';
import { bearer, getMe, login, refresh, REVIEW, T0, useTestEnv } from './helpers';

const HOUR = 3_600_000;
const DAY = 24 * HOUR;
/** login() moves the clock this far past each sign-in. */
const AFTER_LOGIN = 61_000;
const iso = (ms: number) => new Date(ms).toISOString().replace(/\.\d{3}Z$/, 'Z');
const at = (offsetMs: number) => iso(T0.getTime() + offsetMs);

describe('free window (FREE_WINDOW_HOURS default 24)', () => {
  const env = useTestEnv();

  it('starts at the first sign-in and lasts 24 hours', async () => {
    const t = env();
    const session = await login(t, 'window@example.com');
    expect(session.user.firstLoginAt).toBe(at(0));
    expect(session.user.trialEndsAt).toBe(at(DAY));
    expect(session.serverTime).toBe(at(0));
    const [row] = await t.db.select().from(users).where(eq(users.id, session.user.id));
    expect(row?.firstLoginAt).toEqual(T0);
    expect(row?.trialEndsAt).toEqual(new Date(T0.getTime() + DAY));
  });

  it('is set once: later sign-ins, refreshes and /v1/me keep it and report the current time', async () => {
    const t = env();
    const first = await login(t, 'once@example.com');
    t.clock.advanceSeconds(5 * 3600);
    const again = await login(t, 'Once@Example.com');
    expect(again.isNewUser).toBe(false);
    expect(again.user.firstLoginAt).toBe(first.user.firstLoginAt);
    expect(again.user.trialEndsAt).toBe(first.user.trialEndsAt);
    expect(again.serverTime).toBe(at(AFTER_LOGIN + 5 * HOUR));

    t.clock.advanceDays(2); // well past the end of the window
    const refreshed = (await refresh(t, again.refreshToken)).json();
    expect(refreshed.user.firstLoginAt).toBe(first.user.firstLoginAt);
    expect(refreshed.user.trialEndsAt).toBe(first.user.trialEndsAt);
    expect(refreshed.serverTime).toBe(at(2 * AFTER_LOGIN + 5 * HOUR + 2 * DAY));

    const me = (await getMe(t, refreshed.accessToken)).json();
    expect(me.user).toEqual(refreshed.user);
    expect(me.serverTime).toBe(refreshed.serverTime);
  });

  it('stays fixed for existing accounts when FREE_WINDOW_HOURS changes', async () => {
    const t = env();
    const first = await login(t, 'fixed@example.com');
    (t.ctx.config as { FREE_WINDOW_HOURS: number }).FREE_WINDOW_HOURS = 72;
    const again = await login(t, 'fixed@example.com');
    expect(again.user.trialEndsAt).toBe(first.user.trialEndsAt);
    const fresh = await login(t, 'newcomer@example.com');
    expect(fresh.user.trialEndsAt).toBe(at(2 * AFTER_LOGIN + 72 * HOUR));
  });

  it('does not start again for a new account on the same address after deletion (ADR 0003)', async () => {
    const t = env();
    const first = await login(t, 'again@example.com');
    const del = await t.app.inject({ method: 'DELETE', url: '/v1/me', headers: bearer(first.accessToken) });
    expect(del.statusCode).toBe(204);
    t.clock.advanceDays(3);
    const second = await login(t, 'again@example.com');
    expect(second.isNewUser).toBe(true);
    expect(second.user.firstLoginAt).toBe(at(AFTER_LOGIN + 3 * DAY));
    // The used-up free day stays used up: the new account starts with its window already over.
    expect(second.user.trialEndsAt).toBe(first.user.trialEndsAt);
    expect(second.user.trialEndsAt < second.serverTime).toBe(true);
  });

  it('renews the review demo window at every sign-in, but not on refresh', async () => {
    const t = env();
    const first = await login(t, REVIEW.email);
    expect(first.user.trialEndsAt).toBe(at(DAY));
    t.clock.advanceDays(3);
    const second = await login(t, REVIEW.email);
    expect(second.isNewUser).toBe(false);
    expect(second.user.firstLoginAt).toBe(first.user.firstLoginAt);
    expect(second.user.trialEndsAt).toBe(at(AFTER_LOGIN + 4 * DAY));
    t.clock.advanceSeconds(3600);
    const refreshed = (await refresh(t, second.refreshToken)).json();
    expect(refreshed.user.trialEndsAt).toBe(second.user.trialEndsAt);
  });
});

describe('free window with FREE_WINDOW_HOURS=48', () => {
  const env = useTestEnv({ env: { FREE_WINDOW_HOURS: '48' } });

  it('gives new accounts and the review demo 48 hours', async () => {
    const t = env();
    const user = await login(t, 'long@example.com');
    expect(user.user.trialEndsAt).toBe(at(48 * HOUR));
    const demo = await login(t, REVIEW.email);
    expect(demo.user.trialEndsAt).toBe(at(AFTER_LOGIN + 48 * HOUR));
  });
});

describe('free window with FREE_WINDOW_HOURS=0', () => {
  const env = useTestEnv({ env: { FREE_WINDOW_HOURS: '0' } });

  it('has no window for new accounts, while the review demo still gets 24 hours', async () => {
    const t = env();
    const user = await login(t, 'none@example.com');
    expect(user.user.trialEndsAt).toBe(user.user.firstLoginAt);
    const demo = await login(t, REVIEW.email);
    expect(demo.user.trialEndsAt).toBe(at(AFTER_LOGIN + DAY));
  });
});
