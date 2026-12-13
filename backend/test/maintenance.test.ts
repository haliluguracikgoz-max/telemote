import { describe, expect, it } from 'vitest';

import {
  forwardedEmails,
  loginCodes,
  refreshTokenFamilies,
  refreshTokens,
  revenuecatEvents,
} from '../src/db/schema';
import { FORWARDED_EMAIL_RETENTION_DAYS, runMaintenance } from '../src/services/maintenance';
import { bearer, login, postWebhook, rcWebhook, refresh, startLogin, useTestEnv } from './helpers';

describe('runMaintenance', () => {
  const env = useTestEnv();

  it('keeps everything that is still needed', async () => {
    const t = env();
    const session = await login(t);
    await startLogin(t, 'pending@example.com');
    await postWebhook(t, rcWebhook({ app_user_id: session.user.id }));
    expect(await runMaintenance(t.ctx)).toEqual({
      loginCodes: 0,
      refreshTokens: 0,
      families: 0,
      revenuecatEvents: 0,
      forwardedEmails: 0,
      deletedAccountMarkers: 0,
      analyticsEvents: 0,
      diagnosticReports: 0,
    });
    expect((await refresh(t, session.refreshToken)).statusCode).toBe(200);
  });

  it('deletes day-old codes, expired tokens, dead families and old webhook events', async () => {
    const t = env();
    const active = await login(t, 'active@example.com');
    const idle = await login(t, 'idle@example.com');
    const leaving = await login(t, 'leaving@example.com');
    await t.app.inject({
      method: 'POST',
      url: '/v1/auth/logout',
      headers: bearer(leaving.accessToken),
      payload: { refreshToken: leaving.refreshToken },
    });
    await postWebhook(t, rcWebhook({ app_user_id: active.user.id }));

    // 89 days later the active user refreshes; 2 more days later the idle user's token expired.
    t.clock.advanceDays(89);
    const kept = (await refresh(t, active.refreshToken)).json();
    t.clock.advanceDays(2);

    const result = await runMaintenance(t.ctx);
    expect(result.loginCodes).toBe(3);
    // idle + leaving + active's rotated token expired; active's new token stays.
    expect(result.refreshTokens).toBe(3);
    expect(result.families).toBe(2);
    expect(result.revenuecatEvents).toBe(0);
    expect(await t.db.select().from(loginCodes)).toHaveLength(0);
    expect(await t.db.select().from(refreshTokens)).toHaveLength(1);
    expect(await t.db.select().from(refreshTokenFamilies)).toHaveLength(1);
    expect((await refresh(t, kept.refreshToken)).statusCode).toBe(200);
    expect((await refresh(t, idle.refreshToken)).statusCode).toBe(401);

    t.clock.advanceDays(180);
    expect((await runMaintenance(t.ctx)).revenuecatEvents).toBe(1);
    expect(await t.db.select().from(revenuecatEvents)).toHaveLength(0);
  });

  it('deletes forwarded support email ids after the retention period', async () => {
    const t = env();
    const day = 86_400_000;
    const now = t.clock.now().getTime();
    await t.db.insert(forwardedEmails).values([
      { emailId: 'recent', forwardId: null, forwardedAt: new Date(now - day) },
      {
        emailId: 'old',
        forwardId: null,
        forwardedAt: new Date(now - (FORWARDED_EMAIL_RETENTION_DAYS + 1) * day),
      },
    ]);
    expect((await runMaintenance(t.ctx)).forwardedEmails).toBe(1);
    const left = await t.db.select().from(forwardedEmails);
    expect(left.map((r) => r.emailId)).toEqual(['recent']);
  });
});
