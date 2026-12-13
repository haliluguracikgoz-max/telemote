import type { FastifyInstance } from 'fastify';

import type { Ctx } from '../context';
import { AppError, invalidRequest, serviceUnavailable } from '../errors';
import { safeEqual } from '../lib/crypto';
import { handleRevenueCatEvent, RevenueCatWebhookSchema } from '../services/revenuecat';
import { ForwardError, WebhookSignatureError } from '../services/support-mail';

/** Resend's `email.received` body is metadata only; headroom over the global 64 KiB anyway. */
const RESEND_WEBHOOK_BODY_LIMIT = 256 * 1024;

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

  // The Svix signature covers the exact bytes Resend sent, so this route keeps the body as text.
  app.register(async (scope) => {
    scope.removeContentTypeParser('application/json');
    scope.addContentTypeParser('application/json', { parseAs: 'string' }, (_request, body, done) => {
      done(null, body);
    });

    scope.post(
      '/v1/webhooks/resend',
      {
        bodyLimit: RESEND_WEBHOOK_BODY_LIMIT,
        config: { rateLimit: { max: 120, timeWindow: '1 minute' } },
      },
      async (request, reply) => {
        const supportMail = ctx.supportMail;
        if (!supportMail) throw serviceUnavailable('Support mail forwarding');

        let event: unknown;
        try {
          const raw = typeof request.body === 'string' ? request.body : '';
          event = supportMail.readWebhook(raw, request.headers);
        } catch (err) {
          if (err instanceof WebhookSignatureError) {
            request.log.warn({ reason: err.reason }, 'resend webhook signature rejected');
            throw new AppError(401, 'unauthorized', 'Invalid webhook signature');
          }
          throw invalidRequest('Body is not valid JSON');
        }

        try {
          // Only Resend ids, outcomes and counts are logged: never addresses, subjects or names.
          const result = await supportMail.handle(event);
          request.log.info(result, 'resend webhook');
          return reply
            .code(200)
            .send(
              result.outcome === 'ignored'
                ? { outcome: result.outcome, reason: result.reason }
                : { outcome: result.outcome },
            );
        } catch (err) {
          if (!(err instanceof ForwardError)) throw err;
          const fields = {
            emailId: err.emailId,
            outcome: 'failed',
            step: err.step,
            failure: err.failure,
            resendError: err.resendError,
            status: err.status,
            count: err.count,
          };
          if (err.failure === 'transient') request.log.warn(fields, 'support forward failed');
          else request.log.error(fields, 'support forward failed');
          // Resend retries any non-2xx answer for about 27 hours, then lists the delivery as failed.
          throw new AppError(503, 'service_unavailable', 'Forwarding failed; retry later');
        }
      },
    );
  });
}
