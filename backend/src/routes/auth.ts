import type { FastifyInstance, FastifyRequest } from 'fastify';
import { z } from 'zod';

import type { Ctx } from '../context';
import { AppError, invalidRequest } from '../errors';
import { asObject, normalizeCode, normalizeEmail, normalizeLocale } from '../lib/validation';
import { isReviewDemoEmail, startEmailLogin, verifyEmailCode } from '../services/login-codes';
import { createSession, logout, refreshSession, type ClientInfo } from '../services/sessions';
import { findOrCreateUser } from '../services/users';
import { currentAuth } from './guard';

const invalidEmail = () => new AppError(400, 'invalid_email', 'Invalid email address');

/** Optional client metadata on verify; never fails the sign-in. */
const ClientSchema = z
  .object({
    platform: z.string().max(16).optional(),
    appVersion: z.string().max(32).optional(),
    build: z.string().max(32).optional(),
  })
  .optional()
  .catch(undefined);

const RefreshBodySchema = z.object({ refreshToken: z.string().min(1).max(512) });
const LogoutBodySchema = z.object({ refreshToken: z.string().min(1).max(512).optional() });

export function registerAuthRoutes(
  app: FastifyInstance,
  ctx: Ctx,
  requireAuth: (request: FastifyRequest) => Promise<void>,
): void {
  app.post(
    '/v1/auth/email/start',
    { config: { rateLimit: { max: 10, timeWindow: '10 minutes' } } },
    async (request, reply) => {
      const body = asObject(request.body);
      const email = normalizeEmail(body.email);
      if (!email) throw invalidEmail();
      const result = await startEmailLogin(ctx, {
        email,
        locale: normalizeLocale(body.locale),
        ip: request.ip,
      });
      return reply.code(202).send(result);
    },
  );

  app.post(
    '/v1/auth/email/verify',
    { config: { rateLimit: { max: 20, timeWindow: '10 minutes' } } },
    async (request, reply) => {
      const body = asObject(request.body);
      const email = normalizeEmail(body.email);
      if (!email) throw invalidEmail();
      const code = normalizeCode(body.code);
      if (!code) throw invalidRequest('code is required');
      const { locale } = await verifyEmailCode(ctx, { email, code });
      const reviewDemo = isReviewDemoEmail(ctx, email);
      const { user, isNewUser } = await findOrCreateUser(ctx, { email, locale, reviewDemo });
      if (reviewDemo) ctx.log.warn({ userId: user.id }, 'review demo login');
      const client: ClientInfo = ClientSchema.parse(body.client) ?? {};
      return reply.code(200).send(await createSession(ctx, { user, isNewUser, client }));
    },
  );

  app.post(
    '/v1/auth/refresh',
    { config: { rateLimit: { max: 60, timeWindow: '1 minute' } } },
    async (request, reply) => {
      const parsed = RefreshBodySchema.safeParse(asObject(request.body));
      if (!parsed.success) throw invalidRequest('refreshToken is required');
      return reply.code(200).send(await refreshSession(ctx, parsed.data.refreshToken));
    },
  );

  app.post('/v1/auth/logout', { preHandler: requireAuth }, async (request, reply) => {
    const parsed = LogoutBodySchema.safeParse(asObject(request.body));
    await logout(ctx, currentAuth(request), parsed.success ? parsed.data.refreshToken : undefined);
    return reply.code(204).send();
  });
}
