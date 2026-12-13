import type { FastifyInstance, FastifyRequest } from 'fastify';

import type { Ctx } from '../context';
import { isoSeconds } from '../lib/time';
import { deleteUser, toApiUser } from '../services/users';
import { currentAuth } from './guard';

export function registerMeRoutes(
  app: FastifyInstance,
  ctx: Ctx,
  requireAuth: (request: FastifyRequest) => Promise<void>,
): void {
  app.get('/v1/me', { preHandler: requireAuth }, async (request) => ({
    user: toApiUser(currentAuth(request).user),
    serverTime: isoSeconds(ctx.now()),
  }));

  app.delete('/v1/me', { preHandler: requireAuth }, async (request, reply) => {
    await deleteUser(ctx, { id: currentAuth(request).user.id });
    return reply.code(204).send();
  });
}
