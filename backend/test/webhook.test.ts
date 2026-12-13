import { eq } from 'drizzle-orm';
import { describe, expect, it } from 'vitest';

import { entitlements, revenuecatEvents } from '../src/db/schema';
import { login, postWebhook, rcWebhook, SECRETS, T0, type TestEnv, useTestEnv } from './helpers';

const DAY = 86_400_000;

async function premiumOf(t: TestEnv, userId: string) {
  const [row] = await t.db.select().from(entitlements).where(eq(entitlements.userId, userId));
  return row;
}

describe('POST /v1/webhooks/revenuecat', () => {
  const env = useTestEnv();

  it('rejects a missing or wrong Authorization header with 401', async () => {
    const t = env();
    for (const auth of [null, 'Bearer wrong-secret-wrong-secret', `Basic ${SECRETS.REVENUECAT_WEBHOOK_AUTH}`]) {
      const res = await postWebhook(t, rcWebhook({}), auth);
      expect(res.statusCode).toBe(401);
      expect(res.json().error.code).toBe('unauthorized');
    }
    expect(await t.db.select().from(revenuecatEvents)).toHaveLength(0);
  });

  it('accepts the secret with or without the Bearer prefix', async () => {
    const t = env();
    expect((await postWebhook(t, rcWebhook({}))).statusCode).toBe(200);
    expect((await postWebhook(t, rcWebhook({}), SECRETS.REVENUECAT_WEBHOOK_AUTH)).statusCode).toBe(200);
  });

  it('INITIAL_PURCHASE grants premium until expiration_at_ms', async () => {
    const t = env();
    const { user } = await login(t);
    const body = rcWebhook({ app_user_id: user.id, original_app_user_id: user.id });
    const res = await postWebhook(t, body);
    expect(res.statusCode).toBe(200);
    expect(res.json()).toEqual({ outcome: 'applied' });
    expect(await premiumOf(t, user.id)).toMatchObject({
      entitlementId: 'premium',
      active: true,
      willRenew: true,
      expiresAt: new Date(T0.getTime() + 3 * DAY),
      productId: 'telemote_annual',
      periodType: 'TRIAL',
      store: 'APP_STORE',
      environment: 'SANDBOX',
      lastEventId: body.event.id,
    });
  });

  it('is idempotent by event id', async () => {
    const t = env();
    const { user } = await login(t);
    const body = rcWebhook({ app_user_id: user.id });
    expect((await postWebhook(t, body)).json()).toEqual({ outcome: 'applied' });
    expect((await postWebhook(t, body)).json()).toEqual({ outcome: 'duplicate' });
    expect(await t.db.select().from(revenuecatEvents)).toHaveLength(1);
  });

  it('finds the user through aliases when app_user_id is anonymous', async () => {
    const t = env();
    const { user } = await login(t);
    const res = await postWebhook(
      t,
      rcWebhook({ app_user_id: '$RCAnonymousID:abc', original_app_user_id: '$RCAnonymousID:abc', aliases: ['$RCAnonymousID:abc', user.id.toUpperCase()] }),
    );
    expect(res.json()).toEqual({ outcome: 'applied' });
    expect((await premiumOf(t, user.id))?.active).toBe(true);
  });

  it('RENEWAL extends, CANCELLATION keeps access until expiry, EXPIRATION ends it', async () => {
    const t = env();
    const { user } = await login(t);
    await postWebhook(t, rcWebhook({ app_user_id: user.id }));
    await postWebhook(
      t,
      rcWebhook({
        type: 'RENEWAL',
        app_user_id: user.id,
        period_type: 'NORMAL',
        event_timestamp_ms: T0.getTime() + 3 * DAY,
        expiration_at_ms: T0.getTime() + 368 * DAY,
      }),
    );
    expect(await premiumOf(t, user.id)).toMatchObject({
      active: true,
      periodType: 'NORMAL',
      expiresAt: new Date(T0.getTime() + 368 * DAY),
    });
    await postWebhook(
      t,
      rcWebhook({
        type: 'CANCELLATION',
        cancel_reason: 'UNSUBSCRIBE',
        app_user_id: user.id,
        event_timestamp_ms: T0.getTime() + 10 * DAY,
        expiration_at_ms: T0.getTime() + 368 * DAY,
      }),
    );
    expect(await premiumOf(t, user.id)).toMatchObject({ active: true, willRenew: false });
    await postWebhook(
      t,
      rcWebhook({
        type: 'EXPIRATION',
        expiration_reason: 'UNSUBSCRIBE',
        app_user_id: user.id,
        event_timestamp_ms: T0.getTime() + 368 * DAY,
        expiration_at_ms: T0.getTime() + 368 * DAY,
      }),
    );
    expect(await premiumOf(t, user.id)).toMatchObject({ active: false, willRenew: false });
  });

  it('a refund (CANCELLATION with CUSTOMER_SUPPORT) ends access immediately', async () => {
    const t = env();
    const { user } = await login(t);
    await postWebhook(t, rcWebhook({ app_user_id: user.id }));
    const refundAt = T0.getTime() + DAY;
    await postWebhook(
      t,
      rcWebhook({
        type: 'CANCELLATION',
        cancel_reason: 'CUSTOMER_SUPPORT',
        app_user_id: user.id,
        event_timestamp_ms: refundAt,
      }),
    );
    expect(await premiumOf(t, user.id)).toMatchObject({
      active: false,
      expiresAt: new Date(refundAt),
    });
  });

  it('a lifetime purchase (NON_RENEWING_PURCHASE, no expiry) stays active', async () => {
    const t = env();
    const { user } = await login(t);
    await postWebhook(
      t,
      rcWebhook({
        type: 'NON_RENEWING_PURCHASE',
        app_user_id: user.id,
        product_id: 'telemote_lifetime',
        period_type: 'NORMAL',
        expiration_at_ms: null,
      }),
    );
    expect(await premiumOf(t, user.id)).toMatchObject({
      active: true,
      expiresAt: null,
      willRenew: false,
    });
  });

  it('ignores an event older than the last applied one (out-of-order delivery)', async () => {
    const t = env();
    const { user } = await login(t);
    await postWebhook(
      t,
      rcWebhook({
        type: 'EXPIRATION',
        app_user_id: user.id,
        event_timestamp_ms: T0.getTime() + 5 * DAY,
        expiration_at_ms: T0.getTime() + 5 * DAY,
      }),
    );
    const late = await postWebhook(
      t,
      rcWebhook({ type: 'RENEWAL', app_user_id: user.id, event_timestamp_ms: T0.getTime() + DAY }),
    );
    expect(late.json()).toEqual({ outcome: 'ignored' });
    expect((await premiumOf(t, user.id))?.active).toBe(false);
  });

  it('BILLING_ISSUE and SUBSCRIPTION_PAUSED do not remove access', async () => {
    const t = env();
    const { user } = await login(t);
    await postWebhook(t, rcWebhook({ app_user_id: user.id }));
    for (const type of ['BILLING_ISSUE', 'SUBSCRIPTION_PAUSED']) {
      const res = await postWebhook(
        t,
        rcWebhook({ type, app_user_id: user.id, event_timestamp_ms: T0.getTime() + DAY }),
      );
      expect(res.json()).toEqual({ outcome: 'ignored' });
    }
    expect((await premiumOf(t, user.id))?.active).toBe(true);
  });

  it('TRANSFER moves the entitlement to the receiving user', async () => {
    const t = env();
    const from = (await login(t, 'from@example.com')).user;
    const to = (await login(t, 'to@example.com')).user;
    await postWebhook(t, rcWebhook({ app_user_id: from.id }));
    const res = await postWebhook(
      t,
      rcWebhook({
        type: 'TRANSFER',
        app_user_id: undefined,
        entitlement_ids: undefined,
        transferred_from: [from.id],
        transferred_to: [to.id],
        event_timestamp_ms: T0.getTime() + DAY,
      }),
    );
    expect(res.json()).toEqual({ outcome: 'applied' });
    expect((await premiumOf(t, to.id))?.active).toBe(true);
    expect((await premiumOf(t, from.id))?.active).toBe(false);
    const [event] = await t.db.select().from(revenuecatEvents).where(eq(revenuecatEvents.type, 'TRANSFER'));
    expect(event?.userId).toBe(to.id);
  });

  it('ignores TEST events, other entitlements, unknown users and unreadable payloads (200)', async () => {
    const t = env();
    const { user } = await login(t);
    const cases = [
      rcWebhook({ type: 'TEST', app_user_id: user.id }),
      rcWebhook({ app_user_id: user.id, entitlement_ids: ['other'] }),
      rcWebhook({ app_user_id: user.id, entitlement_ids: null }),
      rcWebhook({ app_user_id: '0b0e3a52-9a0e-4bd6-9a33-4a8f8e5b1c11' }),
      rcWebhook({ app_user_id: 'not-a-uuid' }),
    ];
    for (const body of cases) {
      const res = await postWebhook(t, body);
      expect(res.statusCode).toBe(200);
      expect(res.json()).toEqual({ outcome: 'ignored' });
    }
    expect(await premiumOf(t, user.id)).toBeUndefined();
    const unreadable = await postWebhook(t, { hello: 'world' });
    expect(unreadable.statusCode).toBe(200);
    expect(unreadable.json()).toEqual({ outcome: 'ignored' });
  });

  it('accepts the deprecated entitlement_id field', async () => {
    const t = env();
    const { user } = await login(t);
    const res = await postWebhook(
      t,
      rcWebhook({ app_user_id: user.id, entitlement_ids: null, entitlement_id: 'premium' }),
    );
    expect(res.json()).toEqual({ outcome: 'applied' });
  });
});

describe('POST /v1/webhooks/revenuecat without REVENUECAT_WEBHOOK_AUTH', () => {
  const env = useTestEnv({ env: { REVENUECAT_WEBHOOK_AUTH: '' } });

  it('answers 503 service_unavailable', async () => {
    const res = await postWebhook(env(), rcWebhook({}));
    expect(res.statusCode).toBe(503);
    expect(res.json().error.code).toBe('service_unavailable');
  });
});
