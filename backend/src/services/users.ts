import { eq, sql } from 'drizzle-orm';

import type { Ctx } from '../context';
import type { Executor } from '../db';
import { deletedAccountMarkers, loginCodes, users } from '../db/schema';
import { HOUR_MS, isoSeconds } from '../lib/time';
import { isReviewDemoEmail } from './login-codes';
import { queueRevenueCatDeletion } from './revenuecat-deletions';

/** The App Review demo account always gets at least this long at each sign-in (ADR 0002). */
export const REVIEW_DEMO_MIN_WINDOW_HOURS = 24;
/** A deleted account's free-window marker is kept this long after the deletion (ADR 0003). */
export const DELETED_ACCOUNT_MARKER_MONTHS = 12;

export interface UserRow {
  id: string;
  email: string;
  createdAt: Date;
  firstLoginAt: Date;
  trialEndsAt: Date;
}

/** Columns that make up a UserRow, for selects and `returning`. */
export const userColumns = {
  id: users.id,
  email: users.email,
  createdAt: users.createdAt,
  firstLoginAt: users.firstLoginAt,
  trialEndsAt: users.trialEndsAt,
};

/** `user` object of the API (docs/API.md). */
export interface ApiUser {
  id: string;
  email: string;
  createdAt: string;
  firstLoginAt: string;
  trialEndsAt: string;
}

export function toApiUser(user: UserRow): ApiUser {
  return {
    id: user.id,
    email: user.email,
    createdAt: isoSeconds(user.createdAt),
    firstLoginAt: isoSeconds(user.firstLoginAt),
    trialEndsAt: isoSeconds(user.trialEndsAt),
  };
}

/** End of a free window of `hours` that starts at `from`. */
export function freeWindowEnd(from: Date, hours: number): Date {
  return new Date(from.getTime() + hours * HOUR_MS);
}

/** `from` plus whole calendar months, in UTC (a day that does not exist rolls over). */
export function monthsLater(from: Date, months: number): Date {
  const date = new Date(from.getTime());
  date.setUTCMonth(date.getUTCMonth() + months);
  return date;
}

/**
 * ADR 0003, at account creation: an unexpired marker of a deleted account of the same address
 * caps the new free window at the old end (`min`), so a used-up free day stays used up and one cut
 * short runs only until its old end. The marker is removed either way (the user row now carries
 * the date).
 */
async function inheritFreeWindow(
  ctx: Ctx,
  tx: Executor,
  user: UserRow,
  now: Date,
): Promise<{ user: UserRow; marker: boolean }> {
  const [marker] = await tx
    .delete(deletedAccountMarkers)
    .where(eq(deletedAccountMarkers.emailHash, ctx.secrets.deletedAccountHash(user.email)))
    .returning({
      trialEndsAt: deletedAccountMarkers.trialEndsAt,
      expiresAt: deletedAccountMarkers.expiresAt,
    });
  if (!marker || marker.expiresAt.getTime() <= now.getTime()) return { user, marker: false };
  if (marker.trialEndsAt.getTime() >= user.trialEndsAt.getTime()) return { user, marker: true };
  const [capped] = await tx
    .update(users)
    .set({ trialEndsAt: marker.trialEndsAt })
    .where(eq(users.id, user.id))
    .returning(userColumns);
  if (!capped) throw new Error('the new account disappeared inside its own transaction');
  return { user: capped, marker: true };
}

/**
 * ADR 0003, at account deletion (same transaction): keeps the address's keyed hash and the trial
 * end for DELETED_ACCOUNT_MARKER_MONTHS. A marker still in force keeps the earlier end; an expired
 * one is replaced.
 */
async function keepFreeWindowMarker(
  ctx: Ctx,
  tx: Executor,
  user: { email: string; trialEndsAt: Date },
  now: Date,
): Promise<void> {
  const nowSql = sql`${now.toISOString()}::timestamptz`;
  await tx
    .insert(deletedAccountMarkers)
    .values({
      emailHash: ctx.secrets.deletedAccountHash(user.email),
      trialEndsAt: user.trialEndsAt,
      expiresAt: monthsLater(now, DELETED_ACCOUNT_MARKER_MONTHS),
    })
    .onConflictDoUpdate({
      target: deletedAccountMarkers.emailHash,
      set: {
        trialEndsAt: sql`case when ${deletedAccountMarkers.expiresAt} > ${nowSql}
          then least(${deletedAccountMarkers.trialEndsAt}, excluded.trial_ends_at)
          else excluded.trial_ends_at end`,
        expiresAt: sql`excluded.expires_at`,
      },
    });
}

/**
 * Finds the account for a verified address or creates it (the first successful verify creates
 * the account, so its creation time is the first login and starts the free window). A new
 * account inherits the earlier end of a deleted account of the same address (ADR 0003), so its
 * window may already be over. The review demo account gets a fresh window at every sign-in and
 * never uses markers. Race-safe without locks: the unique email constraint decides.
 */
export async function findOrCreateUser(
  ctx: Ctx,
  args: { email: string; locale: string; reviewDemo?: boolean },
): Promise<{ user: UserRow; isNewUser: boolean }> {
  const now = ctx.now();
  const windowHours = args.reviewDemo
    ? Math.max(ctx.config.FREE_WINDOW_HOURS, REVIEW_DEMO_MIN_WINDOW_HOURS)
    : ctx.config.FREE_WINDOW_HOURS;
  const trialEndsAt = freeWindowEnd(now, windowHours);
  for (let attempt = 0; attempt < 2; attempt++) {
    const created = await ctx.db.transaction(async (tx) => {
      const [row] = await tx
        .insert(users)
        .values({
          email: args.email,
          locale: args.locale,
          createdAt: now,
          lastLoginAt: now,
          firstLoginAt: now,
          trialEndsAt,
        })
        .onConflictDoNothing({ target: users.email })
        .returning(userColumns);
      if (!row) return null;
      if (args.reviewDemo) return { user: row, marker: false };
      return inheritFreeWindow(ctx, tx, row, now);
    });
    if (created) {
      ctx.log.info(
        { userId: created.user.id, ...(created.marker ? { freeWindowMarker: true } : {}) },
        'user created',
      );
      return { user: created.user, isNewUser: true };
    }
    const [existing] = await ctx.db
      .update(users)
      .set({
        lastLoginAt: now,
        locale: args.locale,
        ...(args.reviewDemo ? { trialEndsAt } : {}),
      })
      .where(eq(users.email, args.email))
      .returning(userColumns);
    if (existing) return { user: existing, isNewUser: false };
    // The account was deleted between the two statements: try the insert once more.
  }
  throw new Error('could not find or create the user');
}

export async function getUser(ctx: Ctx, userId: string): Promise<UserRow | null> {
  const [row] = await ctx.db.select(userColumns).from(users).where(eq(users.id, userId));
  return row ?? null;
}

/**
 * Deletes the account and all its server data immediately (App Store guideline 5.1.1(v)), by id
 * (DELETE /v1/me) or by address (deletion confirmed on the website): sessions and the
 * entitlement mirror go through foreign-key cascades, pending codes for the address are removed,
 * processed webhook events lose their link to the user, and the RevenueCat customer is queued for
 * deletion (services/revenuecat-deletions.ts), then deleted in the background. In the same
 * transaction a free-window marker is kept for 12 months (ADR 0003: a keyed hash of the address
 * and the trial end, nothing else; never for the App Review demo address), so signing up again
 * does not give a new free window. Returns whether an account was deleted.
 */
export async function deleteUser(
  ctx: Ctx,
  target: { id: string } | { email: string },
): Promise<boolean> {
  const now = ctx.now();
  const deleted = await ctx.db.transaction(async (tx) => {
    const [user] = await tx
      .delete(users)
      .where('id' in target ? eq(users.id, target.id) : eq(users.email, target.email))
      .returning({ id: users.id, email: users.email, trialEndsAt: users.trialEndsAt });
    if (!user) return null;
    await tx.delete(loginCodes).where(eq(loginCodes.emailHash, ctx.secrets.emailHash(user.email)));
    const marker = !isReviewDemoEmail(ctx, user.email);
    if (marker) await keepFreeWindowMarker(ctx, tx, user, now);
    await queueRevenueCatDeletion(tx, user.id, now);
    return { id: user.id, marker };
  });
  if (!deleted) return false;
  ctx.log.info({ userId: deleted.id, freeWindowMarker: deleted.marker }, 'account deleted');
  ctx.revenuecatDeletions.attemptSoon(deleted.id);
  return true;
}
