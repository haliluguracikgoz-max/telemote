import { eq } from 'drizzle-orm';

import type { Ctx } from '../context';
import { loginCodes, users } from '../db/schema';
import { HOUR_MS, isoSeconds } from '../lib/time';

/** The App Review demo account always gets at least this long at each sign-in (ADR 0002). */
export const REVIEW_DEMO_MIN_WINDOW_HOURS = 24;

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

/**
 * Finds the account for a verified address or creates it (the first successful verify creates
 * the account, so its creation time is the first login and starts the free window). The review
 * demo account gets a fresh window at every sign-in. Race-safe without locks: the unique email
 * constraint decides.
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
    const [created] = await ctx.db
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
    if (created) {
      ctx.log.info({ userId: created.id }, 'user created');
      return { user: created, isNewUser: true };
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
 * Deletes the account and all its server data immediately (App Store guideline 5.1.1(v)):
 * sessions and the entitlement mirror go through foreign-key cascades, pending codes for the
 * address are removed, and processed webhook events lose their link to the user. No email is
 * kept, so the address gets a new free window if it signs up again (accepted in ADR 0002).
 */
export async function deleteUser(ctx: Ctx, userId: string): Promise<void> {
  await ctx.db.transaction(async (tx) => {
    const [user] = await tx
      .delete(users)
      .where(eq(users.id, userId))
      .returning({ email: users.email });
    if (!user) return;
    await tx.delete(loginCodes).where(eq(loginCodes.emailHash, ctx.secrets.emailHash(user.email)));
  });
  ctx.log.info({ userId }, 'account deleted');
}
