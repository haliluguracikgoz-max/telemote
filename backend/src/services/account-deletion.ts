/**
 * Self-service account deletion on the website (docs/API.md, "Account deletion on the web"): a
 * code sent by email confirms the deletion, which then removes everything DELETE /v1/me removes,
 * the RevenueCat customer included (services/users.ts deleteUser).
 *
 * Nothing tells whether an account exists for an address: not the answer, not its timing, not the
 * limits. Every start stores a code row with the sign-in limits (services/login-codes.ts), holding
 * a random code that is never sent when there is no account; the email is sent in the background,
 * so the answer never waits for it; and confirm treats both kinds of rows the same. No account is
 * ever created here.
 *
 * The App Review address behaves as in the app: no email, its fixed REVIEW_DEMO_CODE confirms, and
 * the demo account is deleted like any other (the next demo sign-in creates it again).
 */
import { eq } from 'drizzle-orm';

import type { Ctx } from '../context';
import { users } from '../db/schema';
import type { Locale } from '../email/templates';
import { newLoginCode } from '../lib/crypto';
import {
  CODE_TTL_SECONDS,
  emailUnavailable,
  insertCode,
  startResult,
  type StartResult,
  verifyEmailCode,
} from './login-codes';
import { deleteUser } from './users';

export async function startAccountDeletion(
  ctx: Ctx,
  args: { email: string; locale: Locale; ip: string },
): Promise<StartResult> {
  const review = ctx.config.reviewDemo;
  const isReview = review !== undefined && review.email === args.email;
  // Independent of the address, so it reveals nothing about accounts.
  if (!isReview && !ctx.mailer.enabled) throw emailUnavailable('Email delivery is not configured');

  const [account] = await ctx.db
    .select({ id: users.id })
    .from(users)
    .where(eq(users.email, args.email));
  const code = isReview ? review.code : newLoginCode();
  const { codeId } = await insertCode(ctx, {
    purpose: 'delete_account',
    email: args.email,
    locale: args.locale,
    ip: args.ip,
    code,
    isReview,
    supersedeOlder: true,
  });

  const emailSent = account !== undefined && !isReview;
  if (emailSent) {
    // Not awaited: the answer must not take longer when an account exists. A failed send is
    // logged; the person asks again after the cooldown.
    ctx.mailer
      .sendAccountDeletionCode({
        to: args.email,
        code,
        locale: args.locale,
        expiresInMinutes: CODE_TTL_SECONDS / 60,
        idempotencyKey: codeId,
      })
      .catch((err: unknown) => ctx.log.error({ err, codeId }, 'account deletion code email failed'));
  }
  ctx.log.info({ codeId, emailSent, reviewDemo: isReview || undefined }, 'account deletion code issued');
  return startResult();
}

/** Checks the code (same attempts and errors as sign-in), then deletes the account if there is one. */
export async function confirmAccountDeletion(
  ctx: Ctx,
  args: { email: string; code: string },
): Promise<void> {
  await verifyEmailCode(ctx, { email: args.email, code: args.code, purpose: 'delete_account' });
  await deleteUser(ctx, { email: args.email });
}
