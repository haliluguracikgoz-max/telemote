import type { FastifyInstance } from 'fastify';

import type { Ctx } from '../context';
import { AppError, serviceUnavailable } from '../errors';
import { safeEqual } from '../lib/crypto';
import { handleRevenueCatEvent, RevenueCatWebhookSchema } from '../services/revenuecat';

export function registerWebhookRoutes(app: FastifyInstance, ctx: Ctx): void {
  app.post(
    '/v1/webhooks/revenuecat',
    { config: { rateLimit: { max: 1200, timeWindow: '1 minute' } } },
    async (request, reply) => {
      const secret = ctx.config.REVENUECAT_WEBHOOK_AUTH;
      if (!secret) throw serviceUnavailable('RevenueCat webhook');
      // RevenueCat sends the configured value verbatim; accept it with or without "Bearer ".
      const presented = (request.headers.authorization ?? '').replace(/^Bearer\s+/i, '');
      if (!safeEqual(presented, secret)) {
        throw new AppError(401, 'unauthorized', 'Invalid webhook authorization');
      }
      // After successful auth the answer is always 200 unless processing fails (then RevenueCat
      // retries): a payload we cannot read would fail the same way on every retry.
      const parsed = RevenueCatWebhookSchema.safeParse(request.body);
      if (!parsed.success) {
        request.log.warn({ issues: parsed.error.issues.length }, 'revenuecat payload ignored');
        return reply.code(200).send({ outcome: 'ignored' });
      }
      return reply.code(200).send({ outcome: await handleRevenueCatEvent(ctx, parsed.data.event) });
    },
  );
}
