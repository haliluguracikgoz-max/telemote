import { eq } from 'drizzle-orm';

import type { Ctx } from '../context';
import { loginCodes, users } from '../db/schema';
import { isoSeconds } from '../lib/time';

export interface UserRow {
  id: string;
  email: string;
  createdAt: Date;
}

/** `user` object of the API (docs/API.md). */
export interface ApiUser {
  id: string;
  email: string;
  createdAt: string;
}

export function toApiUser(user: UserRow): ApiUser {
  return { id: user.id, email: user.email, createdAt: isoSeconds(user.createdAt) };
}

/**
 * Finds the account for a verified address or creates it (the first successful verify creates
 * the account). Race-safe without locks: the unique email constraint decides.
 */
export async function findOrCreateUser(
  ctx: Ctx,
  args: { email: string; locale: string },
): Promise<{ user: UserRow; isNewUser: boolean }> {
  const now = ctx.now();
  for (let attempt = 0; attempt < 2; attempt++) {
    const [created] = await ctx.db
      .insert(users)
      .values({ email: args.email, locale: args.locale, createdAt: now, lastLoginAt: now })
      .onConflictDoNothing({ target: users.email })
      .returning({ id: users.id, email: users.email, createdAt: users.createdAt });
    if (created) {
      ctx.log.info({ userId: created.id }, 'user created');
      return { user: created, isNewUser: true };
    }
    const [existing] = await ctx.db
      .update(users)
      .set({ lastLoginAt: now, locale: args.locale })
      .where(eq(users.email, args.email))
      .returning({ id: users.id, email: users.email, createdAt: users.createdAt });
    if (existing) return { user: existing, isNewUser: false };
    // The account was deleted between the two statements: try the insert once more.
  }
  throw new Error('could not find or create the user');
}

export async function getUser(ctx: Ctx, userId: string): Promise<UserRow | null> {
  const [row] = await ctx.db
    .select({ id: users.id, email: users.email, createdAt: users.createdAt })
    .from(users)
    .where(eq(users.id, userId));
  return row ?? null;
}

/**
 * Deletes the account and all its server data immediately (App Store guideline 5.1.1(v)):
 * sessions and the entitlement mirror go through foreign-key cascades, pending codes for the
 * address are removed, and processed webhook events lose their link to the user.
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
