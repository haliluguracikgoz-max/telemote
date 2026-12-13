import { and, isNotNull, lt, lte, or, sql } from 'drizzle-orm';

import type { Ctx } from '../context';
import {
  analyticsEvents,
  deletedAccountMarkers,
  diagnosticReports,
  forwardedEmails,
  loginCodes,
  refreshTokenFamilies,
  refreshTokens,
  revenuecatEvents,
} from '../db/schema';
import { DAY_MS } from '../lib/time';
import { ANALYTICS_EVENT_RETENTION_DAYS, DIAGNOSTIC_REPORT_RETENTION_DAYS } from './telemetry';

/** How long processed RevenueCat event ids are kept for idempotency (retries end after ~80 min). */
export const REVENUECAT_EVENT_RETENTION_DAYS = 180;
/** Revoked session families are kept this long for incident analysis, then deleted. */
export const REVOKED_FAMILY_RETENTION_DAYS = 30;
/** Ids of forwarded support emails (Resend retries for ~27 hours; replays come later). */
export const FORWARDED_EMAIL_RETENTION_DAYS = 90;

export interface MaintenanceResult {
  loginCodes: number;
  refreshTokens: number;
  families: number;
  revenuecatEvents: number;
  forwardedEmails: number;
  deletedAccountMarkers: number;
  analyticsEvents: number;
  diagnosticReports: number;
}

/** Families without any refresh token left can never be used again. */
const hasNoToken = sql`not exists (select 1 from ${refreshTokens} where ${refreshTokens.familyId} = ${refreshTokenFamilies.id})`;

/**
 * Housekeeping, run hourly by server.ts (idempotent, safe on several replicas): login codes older
 * than a day, expired refresh tokens, families revoked long ago or left without tokens, old
 * webhook event ids, old forwarded email ids, free-window markers of deleted accounts 12 months
 * after the deletion (ADR 0003; the lookup also ignores expired markers), analytics events after a
 * year and diagnostics after 90 days.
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
  const forwarded = await ctx.db
    .delete(forwardedEmails)
    .where(
      lt(forwardedEmails.forwardedAt, new Date(now - FORWARDED_EMAIL_RETENTION_DAYS * DAY_MS)),
    )
    .returning({ emailId: forwardedEmails.emailId });
  const markers = await ctx.db
    .delete(deletedAccountMarkers)
    .where(lte(deletedAccountMarkers.expiresAt, new Date(now)))
    .returning({ expiresAt: deletedAccountMarkers.expiresAt });
  const analytics = await ctx.db
    .delete(analyticsEvents)
    .where(
      lt(analyticsEvents.receivedAt, new Date(now - ANALYTICS_EVENT_RETENTION_DAYS * DAY_MS)),
    )
    .returning({ id: analyticsEvents.id });
  const diagnostics = await ctx.db
    .delete(diagnosticReports)
    .where(
      lt(diagnosticReports.receivedAt, new Date(now - DIAGNOSTIC_REPORT_RETENTION_DAYS * DAY_MS)),
    )
    .returning({ id: diagnosticReports.id });
  const result = {
    loginCodes: codes.length,
    refreshTokens: tokens.length,
    families: families.length,
    revenuecatEvents: events.length,
    forwardedEmails: forwarded.length,
    deletedAccountMarkers: markers.length,
    analyticsEvents: analytics.length,
    diagnosticReports: diagnostics.length,
  };
  ctx.log.info(result, 'maintenance done');
  return result;
}
