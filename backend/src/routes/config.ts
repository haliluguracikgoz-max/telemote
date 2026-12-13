import type { FastifyInstance } from 'fastify';

import type { Ctx } from '../context';
import { asObject } from '../lib/validation';
import { ifNoneMatchHits, type ConfigPlatform } from '../services/remote-config';

/** Unknown platform values get the platform-neutral document instead of an error. */
function platformOf(query: unknown): ConfigPlatform | undefined {
  const value = asObject(query).platform;
  return value === 'ios' || value === 'android' ? value : undefined;
}

export function registerConfigRoutes(app: FastifyInstance, ctx: Ctx): void {
  app.get(
    '/v1/config',
    { config: { rateLimit: { max: 1200, timeWindow: '1 minute' } } },
    async (request, reply) => {
      const { body, etag } = await ctx.remoteConfig.get(platformOf(request.query));
      void reply.header('etag', etag).header('cache-control', 'no-cache');
      if (ifNoneMatchHits(request.headers['if-none-match'], etag)) {
        return reply.code(304).send();
      }
      return reply.code(200).type('application/json; charset=utf-8').send(body);
    },
  );
}
