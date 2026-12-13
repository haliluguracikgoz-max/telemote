import type { FastifyInstance } from 'fastify';

import type { Ctx } from '../context';
import { registerAuthRoutes } from './auth';
import { registerConfigRoutes } from './config';
import { requireAuthFor } from './guard';
import { registerMeRoutes } from './me';
import { registerWebhookRoutes } from './webhooks';

export function registerRoutes(app: FastifyInstance, ctx: Ctx): void {
  app.decorateRequest('auth', null);
  const requireAuth = requireAuthFor(ctx);
  registerAuthRoutes(app, ctx, requireAuth);
  registerMeRoutes(app, ctx, requireAuth);
  registerConfigRoutes(app, ctx);
  registerWebhookRoutes(app, ctx);
}
