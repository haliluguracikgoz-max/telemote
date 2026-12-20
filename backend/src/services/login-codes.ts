/**
 * Email codes (docs/API.md, "Security rules"): passwordless sign-in, and the code that confirms an
 * account deletion on the website (services/account-deletion.ts). Each purpose has its own codes
 * and its own limits; a code of one purpose never works for the other.
 *
 * - 6 digits, 10-minute TTL, at most 5 verify attempts (the 5th wrong one burns the code).
 * - Per email: 60 s resend cooldown and at most 5 codes per hour. Per IP: at most 30 codes per
 *   hour (on top of the route-level per-IP limits in routes/auth.ts and routes/account.ts).
 * - Stored only as HMAC-SHA256; the email address and IP are stored as keyed hashes.
 * - The App Review address (REVIEW_DEMO_EMAIL) gets the fixed REVIEW_DEMO_CODE and no email, and
 *   skips the per-email hourly cap. App Review signs in on several devices at the same time, so
 *   its sign-in code is shared: a start within the cooldown answers 202 with the code that is
 *   already pending (no new code, no new attempts), and the code stays usable after a sign-in until
 *   it expires or its 5 attempts are used up. Guessing it stays as limited as before.
 * - The answer is the same whether or not an account exists for the address.
 */
import { randomUUID } from 'node:crypto';

import { and, desc, eq, gt, isNull, ne, or, sql } from 'drizzle-orm';

import type { Ctx } from '../context';
import type { Executor } from '../db';
import { loginCodes, type LoginCodePurpose } from '../db/schema';
import type { Locale } from '../email/templates';
import { AppError, rateLimited } from '../errors';
import { newLoginCode } from '../lib/crypto';
import { addSeconds, HOUR_MS } from '../lib/time';

export const CODE_LENGTH = 6;
export const CODE_TTL_SECONDS = 10 * 60;
export const CODE_MAX_ATTEMPTS = 5;
export const CODE_RESEND_SECONDS = 60;
export const CODES_PER_EMAIL_PER_HOUR = 5;
export const CODES_PER_IP_PER_HOUR = 30;

export interface StartResult {
  resendAfterSeconds: number;
  expiresInSeconds: number;
  codeLength: number;
}

export const emailUnavailable = (message: string) =>
  new AppError(503, 'email_unavailable', message);
const codeExpired = () =>
  new AppError(410, 'code_expired', 'No valid code for this address; request a new one');
const tooManyAttempts = () =>
  new AppError(429, 'too_many_attempts', 'Too many wrong codes; request a new one');

export function isReviewDemoEmail(ctx: Ctx, email: string): boolean {
  return ctx.config.reviewDemo?.email === email;
}

/** Rows that count for the per-email limits: everything except codes whose email never left. */
const countsForEmailLimits = or(
  isNull(loginCodes.consumedReason),
  ne(loginCodes.consumedReason, 'send_failed'),
);

export const startResult = (): StartResult => ({
  resendAfterSeconds: CODE_RESEND_SECONDS,
  expiresInSeconds: CODE_TTL_SECONDS,
  codeLength: CODE_LENGTH,
});

/** Older pending codes of the same purpose stop working once a newer one exists. */
async function supersedeOlderCodes(
  db: Executor,
  args: { emailHash: string; purpose: LoginCodePurpose; keepId: string; now: Date },
): Promise<void> {
  await db
    .update(loginCodes)
    .set({ consumedAt: args.now, consumedReason: 'superseded' })
    .where(
      and(
        eq(loginCodes.emailHash, args.emailHash),
        eq(loginCodes.purpose, args.purpose),
        isNull(loginCodes.consumedAt),
        ne(loginCodes.id, args.keepId),
      ),
    );
}

/**
 * Stores a new code for `email` once the per-email and per-IP limits of its purpose allow it
 * (throws 429 rate_limited otherwise). Starts for one address are serialized, so the limits cannot
 * be raced. With `supersedeOlder` the older pending codes stop working in the same transaction.
 * With `sharePending` a start within the cooldown returns the pending code (`isNew` false) instead
 * of the 429, as long as that code still works.
 */
export async function insertCode(
  ctx: Ctx,
  args: {
    purpose: LoginCodePurpose;
    email: string;
    locale: Locale;
    ip: string;
    code: string;
    isReview: boolean;
    supersedeOlder: boolean;
    sharePending?: boolean;
  },
): Promise<{ codeId: string; emailHash: string; now: Date; isNew: boolean }> {
  const now = ctx.now();
  const emailHash = ctx.secrets.emailHash(args.email);
  const ipHash = ctx.secrets.ipHash(args.ip);
  const hourAgo = new Date(now.getTime() - HOUR_MS);
  const codeId = randomUUID();
  const ofPurpose = eq(loginCodes.purpose, args.purpose);

  const pendingId = await ctx.db.transaction(async (tx) => {
    // Serialize starts for the same address so the limits below cannot be raced.
    await tx.execute(sql`select pg_advisory_xact_lock(hashtextextended(${emailHash}, 7310))`);

    const recent = await tx
      .select({
        id: loginCodes.id,
        createdAt: loginCodes.createdAt,
        consumedAt: loginCodes.consumedAt,
        attempts: loginCodes.attempts,
      })
      .from(loginCodes)
      .where(
        and(
          eq(loginCodes.emailHash, emailHash),
          ofPurpose,
          gt(loginCodes.createdAt, hourAgo),
          countsForEmailLimits,
        ),
      )
      .orderBy(desc(loginCodes.createdAt))
      .limit(CODES_PER_EMAIL_PER_HOUR);
    const last = recent[0];
    if (last) {
      const wait = CODE_RESEND_SECONDS - (now.getTime() - last.createdAt.getTime()) / 1000;
      if (wait > 0) {
        const stillWorks = last.consumedAt === null && last.attempts < CODE_MAX_ATTEMPTS;
        if (args.sharePending && stillWorks) return last.id;
        throw rateLimited('Wait before requesting another code', wait);
      }
    }
    const oldestInWindow = recent[CODES_PER_EMAIL_PER_HOUR - 1];
    if (!args.isReview && oldestInWindow) {
      const wait = (oldestInWindow.createdAt.getTime() + HOUR_MS - now.getTime()) / 1000;
      throw rateLimited('Too many codes requested for this address', wait);
    }

    const perIp = await tx
      .select({ createdAt: loginCodes.createdAt })
      .from(loginCodes)
      .where(and(eq(loginCodes.ipHash, ipHash), ofPurpose, gt(loginCodes.createdAt, hourAgo)))
      .orderBy(desc(loginCodes.createdAt))
      .limit(CODES_PER_IP_PER_HOUR);
    const oldestForIp = perIp[CODES_PER_IP_PER_HOUR - 1];
    if (oldestForIp) {
      const wait = (oldestForIp.createdAt.getTime() + HOUR_MS - now.getTime()) / 1000;
      throw rateLimited('Too many codes requested from this network', wait);
    }

    await tx.insert(loginCodes).values({
      id: codeId,
      emailHash,
      codeHash: ctx.secrets.codeHash(codeId, args.code),
      ipHash,
      locale: args.locale,
      purpose: args.purpose,
      createdAt: now,
      expiresAt: addSeconds(now, CODE_TTL_SECONDS),
    });
    if (args.supersedeOlder) {
      await supersedeOlderCodes(tx, { emailHash, purpose: args.purpose, keepId: codeId, now });
    }
    return undefined;
  });
  return { codeId: pendingId ?? codeId, emailHash, now, isNew: pendingId === undefined };
}

export async function startEmailLogin(
  ctx: Ctx,
  args: { email: string; locale: Locale; ip: string },
): Promise<StartResult> {
  const review = ctx.config.reviewDemo;
  const isReview = review !== undefined && review.email === args.email;
  if (!isReview && !ctx.mailer.enabled) {
    throw emailUnavailable('Email delivery is not configured');
  }

  const code = isReview ? review.code : newLoginCode();
  const { codeId, emailHash, now, isNew } = await insertCode(ctx, {
    purpose: 'login',
    email: args.email,
    locale: args.locale,
    ip: args.ip,
    code,
    isReview,
    supersedeOlder: false,
    sharePending: isReview,
  });
  if (!isNew) {
    ctx.log.info({ codeId, reviewDemo: true }, 'pending login code shared');
    return startResult();
  }

  if (!isReview) {
    try {
      await ctx.mailer.sendLoginCode({
        to: args.email,
        code,
        locale: args.locale,
        expiresInMinutes: CODE_TTL_SECONDS / 60,
        idempotencyKey: codeId,
      });
    } catch (err) {
      ctx.log.error({ err, codeId }, 'login code email failed');
      await ctx.db
        .update(loginCodes)
        .set({ consumedAt: now, consumedReason: 'send_failed' })
        .where(eq(loginCodes.id, codeId));
      throw emailUnavailable('Could not send the email; try again later');
    }
  }

  // Only now that the new code is on its way do older pending codes stop working.
  await supersedeOlderCodes(ctx.db, { emailHash, purpose: 'login', keepId: codeId, now });

  ctx.log.info({ codeId, reviewDemo: isReview || undefined }, 'login code issued');
  return startResult();
}

/**
 * Checks `code` against the newest code of `purpose` (default: sign-in) for `email`. Every check
 * uses one attempt (taken atomically before comparing, so parallel guesses cannot exceed the
 * limit). Returns the locale the code was requested with.
 */
export async function verifyEmailCode(
  ctx: Ctx,
  args: { email: string; code: string; purpose?: LoginCodePurpose },
): Promise<{ locale: string }> {
  const now = ctx.now();
  const emailHash = ctx.secrets.emailHash(args.email);
  const purpose = args.purpose ?? 'login';

  const [latest] = await ctx.db
    .select()
    .from(loginCodes)
    .where(
      and(eq(loginCodes.emailHash, emailHash), eq(loginCodes.purpose, purpose), countsForEmailLimits),
    )
    .orderBy(desc(loginCodes.createdAt))
    .limit(1);
  if (!latest) throw codeExpired();
  if (latest.consumedReason === 'too_many_attempts') throw tooManyAttempts();
  if (latest.consumedAt || latest.expiresAt.getTime() <= now.getTime()) throw codeExpired();

  const [attempt] = await ctx.db
    .update(loginCodes)
    .set({ attempts: sql`${loginCodes.attempts} + 1` })
    .where(
      and(
        eq(loginCodes.id, latest.id),
        isNull(loginCodes.consumedAt),
        sql`${loginCodes.attempts} < ${CODE_MAX_ATTEMPTS}`,
        gt(loginCodes.expiresAt, now),
      ),
    )
    .returning({ attempts: loginCodes.attempts });
  if (!attempt) {
    // Lost a race with another check: report what happened to the code.
    const [row] = await ctx.db
      .select({ consumedReason: loginCodes.consumedReason, attempts: loginCodes.attempts })
      .from(loginCodes)
      .where(eq(loginCodes.id, latest.id));
    if (row?.consumedReason === 'too_many_attempts' || (row?.attempts ?? 0) >= CODE_MAX_ATTEMPTS) {
      throw tooManyAttempts();
    }
    throw codeExpired();
  }

  const wellFormed = /^\d{6}$/.test(args.code);
  if (!wellFormed || !ctx.secrets.codeMatches(latest.id, args.code, latest.codeHash)) {
    const remaining = CODE_MAX_ATTEMPTS - attempt.attempts;
    if (remaining <= 0) {
      await ctx.db
        .update(loginCodes)
        .set({ consumedAt: now, consumedReason: 'too_many_attempts' })
        .where(and(eq(loginCodes.id, latest.id), isNull(loginCodes.consumedAt)));
      ctx.log.warn({ codeId: latest.id, purpose }, 'code burned after too many attempts');
      throw tooManyAttempts();
    }
    throw new AppError(400, 'invalid_code', 'Wrong code', { attemptsRemaining: remaining });
  }

  // App Review's other devices sign in with the same code: it works until it expires.
  if (purpose === 'login' && isReviewDemoEmail(ctx, args.email)) return { locale: latest.locale };

  const consumed = await ctx.db
    .update(loginCodes)
    .set({ consumedAt: now, consumedReason: 'verified' })
    .where(and(eq(loginCodes.id, latest.id), isNull(loginCodes.consumedAt)))
    .returning({ id: loginCodes.id });
  if (consumed.length === 0) throw codeExpired();
  return { locale: latest.locale };
}
