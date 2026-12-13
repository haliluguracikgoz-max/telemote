import type { FastifyInstance, FastifyReply, FastifyRequest } from 'fastify';

import type { Ctx } from '../context';
import { storeDiagnostics, storeEvents } from '../services/telemetry';

/** Room for 100 events with 20 properties each. */
const EVENTS_BODY_LIMIT = 256 * 1024;
/** A MetricKit payload with the call stacks of every thread. */
const DIAGNOSTICS_BODY_LIMIT = 1024 * 1024;

/**
 * Consented analytics and diagnostics (docs/API.md). The caller must be signed in, but the
 * handlers never read who it is: nothing stored is linked to the account.
 */
export function registerTelemetryRoutes(
  app: FastifyInstance,
  ctx: Ctx,
  requireAuth: (request: FastifyRequest) => Promise<void>,
): void {
  // After the rate limit (onRequest) and before the body is read, so strangers can never make
  // the server read a large body.
  const authBeforeBody = async (request: FastifyRequest, _reply: FastifyReply, payload: unknown) => {
    await requireAuth(request);
    return payload;
  };

  app.post(
    '/v1/events',
    {
      preParsing: authBeforeBody,
      bodyLimit: EVENTS_BODY_LIMIT,
      config: { rateLimit: { max: 30, timeWindow: '10 minutes' } },
    },
    async (request, reply) => reply.code(202).send(await storeEvents(ctx, request.body)),
  );

  app.post(
    '/v1/diagnostics',
    {
      preParsing: authBeforeBody,
      bodyLimit: DIAGNOSTICS_BODY_LIMIT,
      config: { rateLimit: { max: 20, timeWindow: '1 hour' } },
    },
    async (request, reply) => {
      await storeDiagnostics(ctx, request.body);
      return reply.code(204).send();
    },
  );
}
