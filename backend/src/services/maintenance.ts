import { and, isNotNull, lt, or, sql } from 'drizzle-orm';

import type { Ctx } from '../context';
import { loginCodes, refreshTokenFamilies, refreshTokens, revenuecatEvents } from '../db/schema';
import { DAY_MS } from '../lib/time';

/** How long processed RevenueCat event ids are kept for idempotency (retries end after ~80 min). */
export const REVENUECAT_EVENT_RETENTION_DAYS = 180;
/** Revoked session families are kept this long for incident analysis, then deleted. */
export const REVOKED_FAMILY_RETENTION_DAYS = 30;

export interface MaintenanceResult {
  loginCodes: number;
  refreshTokens: number;
  families: number;
  revenuecatEvents: number;
}

/** Families without any refresh token left can never be used again. */
const hasNoToken = sql`not exists (select 1 from ${refreshTokens} where ${refreshTokens.familyId} = ${refreshTokenFamilies.id})`;

/**
 * Housekeeping, run hourly by server.ts (idempotent, safe on several replicas): login codes older
 * than a day, expired refresh tokens, families revoked long ago or left without tokens, old
 * webhook event ids.
 */
export async function runMaintenance(ctx: Ctx): Promise<MaintenanceResult> {
  const now = ctx.now().getTime();
  const codes = await ctx.db
    .delete(loginCodes)
    .where(lt(loginCodes.createdAt, new Date(now - DAY_MS)))
    .returning({ id: loginCodes.id });
  const tokens = await ctx.db
    .delete(refreshTokens)
    .where(lt(refreshTokens.expiresAt, new Date(now)))
    .returning({ id: refreshTokens.id });
  // Families are created in the same transaction as their first token, so `hasNoToken` never
  // matches a family that is still being set up.
  const families = await ctx.db
    .delete(refreshTokenFamilies)
    .where(
      or(
        and(
          isNotNull(refreshTokenFamilies.revokedAt),
          lt(refreshTokenFamilies.revokedAt, new Date(now - REVOKED_FAMILY_RETENTION_DAYS * DAY_MS)),
        ),
        hasNoToken,
      ),
    )
    .returning({ id: refreshTokenFamilies.id });
  const events = await ctx.db
    .delete(revenuecatEvents)
    .where(
      lt(revenuecatEvents.receivedAt, new Date(now - REVENUECAT_EVENT_RETENTION_DAYS * DAY_MS)),
    )
    .returning({ eventId: revenuecatEvents.eventId });
  const result = {
    loginCodes: codes.length,
    refreshTokens: tokens.length,
    families: families.length,
    revenuecatEvents: events.length,
  };
  ctx.log.info(result, 'maintenance done');
  return result;
}
