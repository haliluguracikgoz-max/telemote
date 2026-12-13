/**
 * Sessions: short-lived JWT access tokens (HS256, 15 min, `sub` = user id, `sid` = session
 * family) and opaque refresh tokens (256-bit random, stored as SHA-256, 90 days, rotated on every
 * use). Presenting an already rotated refresh token revokes its whole family, except for a retry
 * within REFRESH_REUSE_GRACE_SECONDS whose successor was never used (a lost response).
 *
 * Authenticated requests also check that the family is not revoked and the user still exists,
 * so logout, reuse detection and account deletion take effect immediately.
 */
import { and, eq, inArray, isNull } from 'drizzle-orm';
import { jwtVerify, SignJWT } from 'jose';

import type { Ctx } from '../context';
import type { Tx } from '../db';
import { refreshTokenFamilies, refreshTokens, users } from '../db/schema';
import { AppError } from '../errors';
import { newRefreshToken, sha256Hex } from '../lib/crypto';
import { addSeconds, isoSeconds } from '../lib/time';
import { toApiUser, userColumns, type ApiUser, type UserRow } from './users';

export const ACCESS_TOKEN_TTL_SECONDS = 15 * 60;
export const REFRESH_TOKEN_TTL_SECONDS = 90 * 24 * 60 * 60;
export const JWT_ISSUER = 'telemote-api';
export const JWT_AUDIENCE = 'telemote-app';

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export interface ClientInfo {
  platform?: string | undefined;
  appVersion?: string | undefined;
  build?: string | undefined;
}

/** The session object returned by verify and refresh (docs/API.md). */
export interface SessionResponse {
  accessToken: string;
  accessTokenExpiresIn: number;
  refreshToken: string;
  refreshTokenExpiresIn: number;
  user: ApiUser;
  isNewUser: boolean;
  /** When the response was made, so the app can measure its clock offset (ADR 0002). */
  serverTime: string;
}

export interface AuthContext {
  user: UserRow;
  familyId: string;
}

export const invalidRefreshToken = () =>
  new AppError(401, 'invalid_refresh_token', 'Refresh token is invalid, expired or revoked');

async function signAccessToken(ctx: Ctx, userId: string, familyId: string, now: Date) {
  const iat = Math.floor(now.getTime() / 1000);
  return new SignJWT({ sid: familyId })
    .setProtectedHeader({ alg: 'HS256', typ: 'JWT' })
    .setSubject(userId)
    .setIssuer(JWT_ISSUER)
    .setAudience(JWT_AUDIENCE)
    .setIssuedAt(iat)
    .setExpirationTime(iat + ACCESS_TOKEN_TTL_SECONDS)
    .sign(ctx.secrets.jwtKey);
}

async function buildSession(
  ctx: Ctx,
  args: { user: UserRow; familyId: string; refreshToken: string; isNewUser: boolean; now: Date },
): Promise<SessionResponse> {
  return {
    accessToken: await signAccessToken(ctx, args.user.id, args.familyId, args.now),
    accessTokenExpiresIn: ACCESS_TOKEN_TTL_SECONDS,
    refreshToken: args.refreshToken,
    refreshTokenExpiresIn: REFRESH_TOKEN_TTL_SECONDS,
    user: toApiUser(args.user),
    isNewUser: args.isNewUser,
    serverTime: isoSeconds(args.now),
  };
}

async function insertRefreshToken(tx: Tx, familyId: string, now: Date) {
  const token = newRefreshToken();
  const [row] = await tx
    .insert(refreshTokens)
    .values({
      familyId,
      tokenHash: sha256Hex(token),
      createdAt: now,
      expiresAt: addSeconds(now, REFRESH_TOKEN_TTL_SECONDS),
    })
    .returning({ id: refreshTokens.id });
  if (!row) throw new Error('refresh token insert returned no row');
  return { token, id: row.id };
}

/** Starts a new session family for a freshly verified user. */
export async function createSession(
  ctx: Ctx,
  args: { user: UserRow; isNewUser: boolean; client: ClientInfo },
): Promise<SessionResponse> {
  const now = ctx.now();
  const { familyId, token } = await ctx.db.transaction(async (tx) => {
    const [family] = await tx
      .insert(refreshTokenFamilies)
      .values({
        userId: args.user.id,
        clientPlatform: args.client.platform ?? null,
        clientAppVersion: args.client.appVersion ?? null,
        clientBuild: args.client.build ?? null,
        createdAt: now,
        lastUsedAt: now,
      })
      .returning({ id: refreshTokenFamilies.id });
    if (!family) throw new Error('session family insert returned no row');
    const refresh = await insertRefreshToken(tx, family.id, now);
    return { familyId: family.id, token: refresh.token };
  });
  ctx.log.info({ userId: args.user.id, familyId, isNewUser: args.isNewUser }, 'session created');
  return buildSession(ctx, {
    user: args.user,
    familyId,
    refreshToken: token,
    isNewUser: args.isNewUser,
    now,
  });
}

type RefreshOutcome =
  | { kind: 'ok'; user: UserRow; familyId: string; refreshToken: string; retry: boolean }
  | { kind: 'invalid' }
  | { kind: 'reuse'; userId: string; familyId: string };

/** Exchanges a refresh token for a new session (same shape as verify, `isNewUser` false). */
export async function refreshSession(ctx: Ctx, presented: string): Promise<SessionResponse> {
  const now = ctx.now();
  const graceMs = ctx.config.REFRESH_REUSE_GRACE_SECONDS * 1000;

  const outcome = await ctx.db.transaction(async (tx): Promise<RefreshOutcome> => {
    // Locks the token, its family and the user row, so refreshes within a family serialize.
    const [row] = await tx
      .select({
        tokenId: refreshTokens.id,
        familyId: refreshTokens.familyId,
        expiresAt: refreshTokens.expiresAt,
        rotatedAt: refreshTokens.rotatedAt,
        replacedById: refreshTokens.replacedById,
        revokedAt: refreshTokenFamilies.revokedAt,
        userId: users.id,
        email: users.email,
        createdAt: users.createdAt,
        firstLoginAt: users.firstLoginAt,
        trialEndsAt: users.trialEndsAt,
      })
      .from(refreshTokens)
      .innerJoin(refreshTokenFamilies, eq(refreshTokenFamilies.id, refreshTokens.familyId))
      .innerJoin(users, eq(users.id, refreshTokenFamilies.userId))
      .where(eq(refreshTokens.tokenHash, sha256Hex(presented)))
      .for('update');
    if (!row || row.revokedAt) return { kind: 'invalid' };
    const user: UserRow = {
      id: row.userId,
      email: row.email,
      createdAt: row.createdAt,
      firstLoginAt: row.firstLoginAt,
      trialEndsAt: row.trialEndsAt,
    };

    const touchFamily = () =>
      tx
        .update(refreshTokenFamilies)
        .set({ lastUsedAt: now })
        .where(eq(refreshTokenFamilies.id, row.familyId));

    if (row.rotatedAt) {
      const withinGrace = graceMs > 0 && now.getTime() - row.rotatedAt.getTime() <= graceMs;
      if (withinGrace && row.replacedById) {
        const [successor] = await tx
          .select({ rotatedAt: refreshTokens.rotatedAt, expiresAt: refreshTokens.expiresAt })
          .from(refreshTokens)
          .where(eq(refreshTokens.id, row.replacedById));
        if (successor && !successor.rotatedAt && successor.expiresAt.getTime() > now.getTime()) {
          // A retry after a lost response: retire the unused successor and issue a new one.
          const next = await insertRefreshToken(tx, row.familyId, now);
          await tx
            .update(refreshTokens)
            .set({ rotatedAt: now, replacedById: next.id })
            .where(eq(refreshTokens.id, row.replacedById));
          await touchFamily();
          return { kind: 'ok', user, familyId: row.familyId, refreshToken: next.token, retry: true };
        }
      }
      await tx
        .update(refreshTokenFamilies)
        .set({ revokedAt: now, revokedReason: 'reuse_detected' })
        .where(eq(refreshTokenFamilies.id, row.familyId));
      return { kind: 'reuse', userId: row.userId, familyId: row.familyId };
    }

    if (row.expiresAt.getTime() <= now.getTime()) return { kind: 'invalid' };

    const next = await insertRefreshToken(tx, row.familyId, now);
    await tx
      .update(refreshTokens)
      .set({ rotatedAt: now, replacedById: next.id })
      .where(eq(refreshTokens.id, row.tokenId));
    await touchFamily();
    return { kind: 'ok', user, familyId: row.familyId, refreshToken: next.token, retry: false };
  });

  if (outcome.kind === 'reuse') {
    ctx.log.warn(
      { userId: outcome.userId, familyId: outcome.familyId },
      'refresh token reuse detected; session family revoked',
    );
    throw invalidRefreshToken();
  }
  if (outcome.kind === 'invalid') throw invalidRefreshToken();
  if (outcome.retry) {
    ctx.log.info({ userId: outcome.user.id, familyId: outcome.familyId }, 'refresh retried within grace');
  }
  return buildSession(ctx, {
    user: outcome.user,
    familyId: outcome.familyId,
    refreshToken: outcome.refreshToken,
    isNewUser: false,
    now,
  });
}

/**
 * Logout: revokes the caller's own session family and, when given, the family of
 * `refreshToken` if it belongs to the same user. Idempotent.
 */
export async function logout(
  ctx: Ctx,
  auth: AuthContext,
  refreshToken: string | undefined,
): Promise<void> {
  const familyIds = new Set([auth.familyId]);
  if (refreshToken) {
    const [row] = await ctx.db
      .select({ familyId: refreshTokens.familyId })
      .from(refreshTokens)
      .innerJoin(refreshTokenFamilies, eq(refreshTokenFamilies.id, refreshTokens.familyId))
      .where(
        and(
          eq(refreshTokens.tokenHash, sha256Hex(refreshToken)),
          eq(refreshTokenFamilies.userId, auth.user.id),
        ),
      );
    if (row) familyIds.add(row.familyId);
  }
  await ctx.db
    .update(refreshTokenFamilies)
    .set({ revokedAt: ctx.now(), revokedReason: 'logout' })
    .where(
      and(
        inArray(refreshTokenFamilies.id, [...familyIds]),
        eq(refreshTokenFamilies.userId, auth.user.id),
        isNull(refreshTokenFamilies.revokedAt),
      ),
    );
  ctx.log.info({ userId: auth.user.id, families: familyIds.size }, 'logged out');
}

/** Resolves a bearer access token to its user and live session family, or null. */
export async function authenticateAccessToken(
  ctx: Ctx,
  token: string,
): Promise<AuthContext | null> {
  let payload: Record<string, unknown>;
  try {
    ({ payload } = await jwtVerify(token, ctx.secrets.jwtKey, {
      algorithms: ['HS256'],
      issuer: JWT_ISSUER,
      audience: JWT_AUDIENCE,
      currentDate: ctx.now(),
      requiredClaims: ['sub', 'sid', 'iat', 'exp'],
    }));
  } catch {
    return null;
  }
  const userId = payload.sub;
  const familyId = payload.sid;
  if (typeof userId !== 'string' || !UUID_RE.test(userId)) return null;
  if (typeof familyId !== 'string' || !UUID_RE.test(familyId)) return null;

  const [user] = await ctx.db
    .select(userColumns)
    .from(refreshTokenFamilies)
    .innerJoin(users, eq(users.id, refreshTokenFamilies.userId))
    .where(
      and(
        eq(refreshTokenFamilies.id, familyId),
        eq(refreshTokenFamilies.userId, userId),
        isNull(refreshTokenFamilies.revokedAt),
      ),
    );
  return user ? { user, familyId } : null;
}
