import type { FastifyInstance, FastifyReply, FastifyRequest } from 'fastify';

import type { Ctx } from '../context';
import { AppError, invalidRequest } from '../errors';
import { asObject, normalizeCode, normalizeEmail, normalizeLocale } from '../lib/validation';
import { confirmAccountDeletion, startAccountDeletion } from '../services/account-deletion';

/** The website's delete-account page: the only origin allowed to call these endpoints (CORS). */
export const ACCOUNT_DELETION_ORIGIN = 'https://www.telemote.help';
export const ACCOUNT_DELETION_START = '/v1/account/deletion/start';
export const ACCOUNT_DELETION_CONFIRM = '/v1/account/deletion/confirm';

const invalidEmail = () => new AppError(400, 'invalid_email', 'Invalid email address');

/**
 * Self-service account deletion for the website (docs/API.md, "Account deletion on the web").
 * CORS applies to these two endpoints only, and only for ACCOUNT_DELETION_ORIGIN; it is added to
 * every answer (errors and rate-limit answers included) so the page can read them. No cookies.
 */
export function registerAccountRoutes(app: FastifyInstance, ctx: Ctx): void {
  void app.register(async (scope) => {
    scope.addHook('onSend', async (request, reply, payload) => {
      void reply.header('vary', 'Origin');
      if (request.headers.origin === ACCOUNT_DELETION_ORIGIN) {
        void reply.header('access-control-allow-origin', ACCOUNT_DELETION_ORIGIN);
        void reply.header('access-control-expose-headers', 'Retry-After');
      }
      return payload;
    });

    const preflight = async (request: FastifyRequest, reply: FastifyReply) => {
      if (
        request.headers.origin === ACCOUNT_DELETION_ORIGIN &&
        request.headers['access-control-request-method'] === 'POST'
      ) {
        void reply
          .header('access-control-allow-methods', 'POST')
          .header('access-control-allow-headers', 'Content-Type')
          .header('access-control-max-age', '600');
      }
      return reply.code(204).send();
    };
    scope.options(ACCOUNT_DELETION_START, preflight);
    scope.options(ACCOUNT_DELETION_CONFIRM, preflight);

    scope.post(
      ACCOUNT_DELETION_START,
      { config: { rateLimit: { max: 10, timeWindow: '10 minutes' } } },
      async (request, reply) => {
        const body = asObject(request.body);
        const email = normalizeEmail(body.email);
        if (!email) throw invalidEmail();
        const result = await startAccountDeletion(ctx, {
          email,
          locale: normalizeLocale(body.locale),
          ip: request.ip,
        });
        return reply.code(202).send(result);
      },
    );

    scope.post(
      ACCOUNT_DELETION_CONFIRM,
      { config: { rateLimit: { max: 20, timeWindow: '10 minutes' } } },
      async (request, reply) => {
        const body = asObject(request.body);
        const email = normalizeEmail(body.email);
        if (!email) throw invalidEmail();
        const code = normalizeCode(body.code);
        if (!code) throw invalidRequest('code is required');
        await confirmAccountDeletion(ctx, { email, code });
        return reply.code(204).send();
      },
    );
  });
}
