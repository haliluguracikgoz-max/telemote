import rateLimit from '@fastify/rate-limit';
import Fastify, { type FastifyInstance, type FastifyServerOptions } from 'fastify';

import type { Config } from './config';
import type { Clock, Ctx } from './context';
import type { Db } from './db';
import { DisabledMailer, type Mailer } from './email/mailer';
import { rateLimited, registerErrorHandler, serviceUnavailable } from './errors';
import { Secrets } from './lib/crypto';
import { registerRoutes } from './routes';
import { RemoteConfigService } from './services/remote-config';
import {
  type FetchLike,
  RevenueCatCustomers,
  RevenueCatDeletions,
} from './services/revenuecat-deletions';
import { type Downloader, SupportMail, type SupportMailClient } from './services/support-mail';

/** Anything that can prove the database is reachable (the pg Pool, or PGlite in tests). */
export interface DbProbe {
  query(sql: string): Promise<unknown>;
}

export interface AppDeps {
  config: Config;
  /** Health probe; null when DATABASE_URL is not configured. */
  pool: DbProbe | null;
  /** Drizzle handle; when null only /health is served and /v1 answers 503. */
  db?: Db | null;
  mailer?: Mailer;
  /** Resend client for support mail forwarding; null or absent without RESEND_API_KEY. */
  supportMailClient?: SupportMailClient | null;
  /** Attachment downloader for the forwarder (tests inject one). */
  download?: Downloader;
  /** HTTP client for the RevenueCat REST API (tests inject a fake); default: global fetch. */
  revenuecatFetch?: FetchLike;
  clock?: Clock;
  logger?: FastifyServerOptions['logger'];
}

declare module 'fastify' {
  interface FastifyInstance {
    /** Service context (null when no database is configured). */
    ctx: Ctx | null;
  }
}

const DB_PING_TIMEOUT_MS = 3_000;

async function pingDb(db: DbProbe | null): Promise<boolean> {
  if (!db) return false;
  let timer: NodeJS.Timeout | undefined;
  try {
    await Promise.race([
      db.query('select 1'),
      new Promise((_, reject) => {
        timer = setTimeout(() => reject(new Error('db ping timeout')), DB_PING_TIMEOUT_MS);
      }),
    ]);
    return true;
  } catch {
    return false;
  } finally {
    clearTimeout(timer);
  }
}

export async function buildApp(deps: AppDeps): Promise<FastifyInstance> {
  const { config } = deps;
  const app = Fastify({
    logger: deps.logger ?? false,
    // Trust exactly N proxy hops (Railway's edge), so X-Forwarded-For cannot be spoofed.
    trustProxy: (_address: string, hop: number) => hop < config.TRUST_PROXY_HOPS,
    bodyLimit: 64 * 1024,
  });
  registerErrorHandler(app);

  // Same protections as Fastify's default JSON parser, but an empty body counts as no body,
  // so clients that always send `Content-Type: application/json` work on DELETE/logout.
  const defaultJsonParser = app.getDefaultJsonParser('error', 'error');
  app.removeContentTypeParser('application/json');
  app.addContentTypeParser('application/json', { parseAs: 'string' }, (request, body, done) => {
    const text = typeof body === 'string' ? body : body.toString('utf8');
    if (text.trim() === '') {
      done(null, undefined);
      return;
    }
    defaultJsonParser(request, text, done);
  });
  // JSON only: any other body type (including Fastify's built-in text/plain) answers 415.
  app.removeContentTypeParser('text/plain');

  await app.register(rateLimit, {
    global: true,
    max: 300,
    timeWindow: '1 minute',
    keyGenerator: (request) => request.ip,
    errorResponseBuilder: (_request, context) =>
      rateLimited('Too many requests', Math.ceil(context.ttl / 1000)),
  });

  app.get('/health', { config: { rateLimit: false } }, async (request, reply) => {
    const ok = await pingDb(deps.pool);
    if (!ok) request.log.warn('health: database unreachable');
    return reply
      .code(ok ? 200 : 503)
      .header('cache-control', 'no-store')
      .send({ status: ok ? 'ok' : 'unavailable', version: config.version });
  });

  let ctx: Ctx | null = null;
  if (deps.db) {
    const base = {
      db: deps.db,
      config,
      secrets: new Secrets(config.jwtSecret, config.codeHmacSecret),
      now: deps.clock ?? (() => new Date()),
      mailer: deps.mailer ?? new DisabledMailer(),
      log: app.log,
    };
    const forward = config.supportForward;
    const supportMail =
      forward && deps.supportMailClient
        ? new SupportMail({
            client: deps.supportMailClient,
            db: deps.db,
            now: base.now,
            forwardTo: forward.to,
            forwardFrom: forward.from,
            webhookSecret: forward.webhookSecret,
            download: deps.download,
          })
        : null;
    const revenuecatDeletions = new RevenueCatDeletions({
      db: deps.db,
      now: base.now,
      log: app.log,
      client: config.revenuecatApi
        ? new RevenueCatCustomers(config.revenuecatApi, deps.revenuecatFetch)
        : null,
    });
    // Let RevenueCat calls in flight finish before the database goes away.
    app.addHook('onClose', async () => {
      await revenuecatDeletions.idle();
    });
    ctx = { ...base, remoteConfig: new RemoteConfigService(base), supportMail, revenuecatDeletions };
    registerRoutes(app, ctx);
  } else {
    app.all('/v1/*', async () => {
      throw serviceUnavailable('Database');
    });
  }
  app.decorate('ctx', ctx);
  return app;
}
