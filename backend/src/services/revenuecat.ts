/**
 * RevenueCat webhook -> server mirror of the `premium` entitlement.
 *
 * Event handling (https://www.revenuecat.com/docs/integrations/webhooks/event-types-and-fields):
 * - INITIAL_PURCHASE, RENEWAL, UNCANCELLATION, NON_RENEWING_PURCHASE, PRODUCT_CHANGE,
 *   SUBSCRIPTION_EXTENDED, TEMPORARY_ENTITLEMENT_GRANT, REFUND_REVERSED, PURCHASE_REDEEMED:
 *   active until `expiration_at_ms` (null = no expiry, e.g. lifetime).
 * - CANCELLATION: auto-renew is off, access stays until expiry; a refund
 *   (`cancel_reason` CUSTOMER_SUPPORT) ends access immediately.
 * - EXPIRATION: access ends.
 * - TRANSFER: the entitlement moves from `transferred_from` to `transferred_to` users.
 * - BILLING_ISSUE, SUBSCRIPTION_PAUSED, TEST and everything else: acknowledged, no change
 *   (access is only removed on EXPIRATION, as RevenueCat recommends).
 *
 * Only events whose `entitlement_ids` contain `premium` change the mirror. Delivery is
 * at-least-once and unordered: events are idempotent by `id`, and an event older than the last
 * applied one (`event_timestamp_ms`) does not overwrite newer state.
 */
import { and, desc, eq, inArray, sql } from 'drizzle-orm';
import { z } from 'zod';

import type { Ctx } from '../context';
import type { Tx } from '../db';
import { entitlements, revenuecatEvents, users } from '../db/schema';

export const PREMIUM_ENTITLEMENT = 'premium';

const id = z.string().max(200);
const ids = z.array(z.string().max(200)).max(200);

export const RevenueCatWebhookSchema = z
  .object({
    api_version: z.string().max(20).nullish(),
    event: z
      .object({
        id: z.string().min(1).max(200),
        type: z.string().min(1).max(100),
        event_timestamp_ms: z.number().int().nonnegative().nullish(),
        app_user_id: id.nullish(),
        original_app_user_id: id.nullish(),
        aliases: ids.nullish(),
        entitlement_ids: ids.nullish(),
        entitlement_id: id.nullish(),
        product_id: id.nullish(),
        period_type: z.string().max(50).nullish(),
        expiration_at_ms: z.number().int().nonnegative().nullish(),
        environment: z.string().max(50).nullish(),
        store: z.string().max(50).nullish(),
        cancel_reason: z.string().max(100).nullish(),
        transferred_from: ids.nullish(),
        transferred_to: ids.nullish(),
      })
      .loose(),
  })
  .loose();

export type RevenueCatEvent = z.infer<typeof RevenueCatWebhookSchema>['event'];
export type WebhookOutcome = 'applied' | 'ignored' | 'duplicate';

const GRANT_TYPES = new Set([
  'INITIAL_PURCHASE',
  'RENEWAL',
  'UNCANCELLATION',
  'NON_RENEWING_PURCHASE',
  'PRODUCT_CHANGE',
  'SUBSCRIPTION_EXTENDED',
  'TEMPORARY_ENTITLEMENT_GRANT',
  'REFUND_REVERSED',
  'PURCHASE_REDEEMED',
]);

const NON_RENEWING_GRANT_TYPES = new Set(['NON_RENEWING_PURCHASE', 'TEMPORARY_ENTITLEMENT_GRANT']);

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** Existing users among RevenueCat app user ids (our user ids), in the given order. */
async function existingUsers(tx: Tx, candidates: (string | null | undefined)[]): Promise<string[]> {
  const uuids = [
    ...new Set(
      candidates
        .filter((c): c is string => typeof c === 'string' && UUID_RE.test(c))
        .map((c) => c.toLowerCase()),
    ),
  ];
  if (uuids.length === 0) return [];
  const rows = await tx.select({ id: users.id }).from(users).where(inArray(users.id, uuids));
  const found = new Set(rows.map((r) => r.id));
  return uuids.filter((u) => found.has(u));
}

function mentionsPremium(event: RevenueCatEvent): boolean {
  return (
    (event.entitlement_ids ?? []).includes(PREMIUM_ENTITLEMENT) ||
    event.entitlement_id === PREMIUM_ENTITLEMENT
  );
}

interface MirrorState {
  active: boolean;
  expiresAt: Date | null;
  willRenew: boolean;
  productId: string | null;
  periodType: string | null;
  store: string | null;
  environment: string | null;
}

/** Upserts the mirror unless a newer event was already applied. Returns whether it wrote. */
async function writeMirror(
  tx: Tx,
  args: { userId: string; event: RevenueCatEvent; eventAt: Date; now: Date; state: MirrorState },
): Promise<boolean> {
  const values = {
    userId: args.userId,
    entitlementId: PREMIUM_ENTITLEMENT,
    ...args.state,
    lastEventId: args.event.id,
    lastEventType: args.event.type,
    lastEventAt: args.eventAt,
    updatedAt: args.now,
  };
  const written = await tx
    .insert(entitlements)
    .values(values)
    .onConflictDoUpdate({
      target: [entitlements.userId, entitlements.entitlementId],
      set: {
        active: values.active,
        expiresAt: values.expiresAt,
        willRenew: values.willRenew,
        productId: values.productId,
        periodType: values.periodType,
        store: values.store,
        environment: values.environment,
        lastEventId: values.lastEventId,
        lastEventType: values.lastEventType,
        lastEventAt: values.lastEventAt,
        updatedAt: values.updatedAt,
      },
      setWhere: sql`${entitlements.lastEventAt} <= ${args.eventAt}`,
    })
    .returning({ userId: entitlements.userId });
  return written.length > 0;
}

function stateFromEvent(event: RevenueCatEvent, eventAt: Date): MirrorState | null {
  const base = {
    productId: event.product_id ?? null,
    periodType: event.period_type ?? null,
    store: event.store ?? null,
    environment: event.environment ?? null,
  };
  const expiresAt =
    event.expiration_at_ms === null || event.expiration_at_ms === undefined
      ? null
      : new Date(event.expiration_at_ms);
  if (GRANT_TYPES.has(event.type)) {
    // One-time purchases and temporary grants never auto-renew.
    const willRenew = !NON_RENEWING_GRANT_TYPES.has(event.type);
    return { ...base, active: true, expiresAt, willRenew };
  }
  if (event.type === 'CANCELLATION') {
    if (event.cancel_reason === 'CUSTOMER_SUPPORT') {
      // Refund: access ends now.
      return { ...base, active: false, expiresAt: eventAt, willRenew: false };
    }
    return { ...base, active: true, expiresAt, willRenew: false };
  }
  if (event.type === 'EXPIRATION') {
    return { ...base, active: false, expiresAt: expiresAt ?? eventAt, willRenew: false };
  }
  return null;
}

async function applyTransfer(
  tx: Tx,
  event: RevenueCatEvent,
  eventAt: Date,
  now: Date,
): Promise<{ applied: boolean; userId: string | null }> {
  const from = await existingUsers(tx, event.transferred_from ?? []);
  const to = await existingUsers(tx, event.transferred_to ?? []);
  let applied = false;
  const [source] =
    from.length > 0
      ? await tx
          .select()
          .from(entitlements)
          .where(
            and(
              inArray(entitlements.userId, from),
              eq(entitlements.entitlementId, PREMIUM_ENTITLEMENT),
            ),
          )
          .orderBy(desc(entitlements.lastEventAt))
          .limit(1)
      : [];
  if (source) {
    for (const userId of to) {
      const state: MirrorState = {
        active: source.active,
        expiresAt: source.expiresAt,
        willRenew: source.willRenew,
        productId: source.productId,
        periodType: source.periodType,
        store: source.store,
        environment: source.environment,
      };
      applied = (await writeMirror(tx, { userId, event, eventAt, now, state })) || applied;
    }
    for (const userId of from) {
      const state: MirrorState = {
        active: false,
        expiresAt: eventAt,
        willRenew: false,
        productId: source.productId,
        periodType: source.periodType,
        store: source.store,
        environment: source.environment,
      };
      applied = (await writeMirror(tx, { userId, event, eventAt, now, state })) || applied;
    }
  }
  return { applied, userId: to[0] ?? null };
}

export async function handleRevenueCatEvent(
  ctx: Ctx,
  event: RevenueCatEvent,
): Promise<WebhookOutcome> {
  const now = ctx.now();
  const eventAt = event.event_timestamp_ms ? new Date(event.event_timestamp_ms) : now;

  const result = await ctx.db.transaction(async (tx) => {
    const fresh = await tx
      .insert(revenuecatEvents)
      .values({
        eventId: event.id,
        type: event.type,
        environment: event.environment ?? null,
        outcome: 'ignored',
        eventAt,
        receivedAt: now,
      })
      .onConflictDoNothing({ target: revenuecatEvents.eventId })
      .returning({ eventId: revenuecatEvents.eventId });
    if (fresh.length === 0) return { outcome: 'duplicate' as const, userId: null };

    let outcome: WebhookOutcome = 'ignored';
    let userId: string | null = null;
    if (event.type === 'TRANSFER') {
      const transfer = await applyTransfer(tx, event, eventAt, now);
      userId = transfer.userId;
      if (transfer.applied) outcome = 'applied';
    } else {
      const state = mentionsPremium(event) ? stateFromEvent(event, eventAt) : null;
      [userId = null] = await existingUsers(tx, [
        event.app_user_id,
        event.original_app_user_id,
        ...(event.aliases ?? []),
      ]);
      if (state && userId && (await writeMirror(tx, { userId, event, eventAt, now, state }))) {
        outcome = 'applied';
      }
    }
    await tx
      .update(revenuecatEvents)
      .set({ outcome, userId })
      .where(eq(revenuecatEvents.eventId, event.id));
    return { outcome, userId };
  });

  ctx.log.info(
    {
      eventId: event.id,
      type: event.type,
      environment: event.environment ?? undefined,
      outcome: result.outcome,
      userId: result.userId ?? undefined,
    },
    'revenuecat event',
  );
  return result.outcome;
}
