import type { FastifyRequest } from 'fastify';

import type { Ctx } from '../context';
import { unauthorized } from '../errors';
import { authenticateAccessToken, type AuthContext } from '../services/sessions';

declare module 'fastify' {
  interface FastifyRequest {
    auth: AuthContext | null;
  }
}

const BEARER_RE = /^Bearer\s+([A-Za-z0-9._~+/=-]{20,4096})$/i;

/** The authenticated caller (set by the `requireAuth` preHandler). */
export function currentAuth(request: FastifyRequest): AuthContext {
  if (!request.auth) throw unauthorized();
  return request.auth;
}

/** preHandler for authenticated routes: resolves `Authorization: Bearer <accessToken>`. */
export function requireAuthFor(ctx: Ctx) {
  return async (request: FastifyRequest): Promise<void> => {
    const token = request.headers.authorization?.match(BEARER_RE)?.[1];
    if (!token) throw unauthorized();
    const auth = await authenticateAccessToken(ctx, token);
    if (!auth) throw unauthorized();
    request.auth = auth;
  };
}
