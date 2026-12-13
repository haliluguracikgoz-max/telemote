import type { FastifyInstance } from 'fastify';

import type { Ctx } from '../context';
import { registerAccountRoutes } from './account';
import { registerAuthRoutes } from './auth';
import { registerConfigRoutes } from './config';
import { requireAuthFor } from './guard';
import { registerMeRoutes } from './me';
import { registerTelemetryRoutes } from './telemetry';
import { registerWebhookRoutes } from './webhooks';

export function registerRoutes(app: FastifyInstance, ctx: Ctx): void {
  app.decorateRequest('auth', null);
  const requireAuth = requireAuthFor(ctx);
  registerAuthRoutes(app, ctx, requireAuth);
  registerMeRoutes(app, ctx, requireAuth);
  registerAccountRoutes(app, ctx);
  registerConfigRoutes(app, ctx);
  registerTelemetryRoutes(app, ctx, requireAuth);
  registerWebhookRoutes(app, ctx);
}
