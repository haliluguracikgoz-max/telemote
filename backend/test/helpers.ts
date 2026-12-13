import { randomBytes, randomUUID } from 'node:crypto';
import { fileURLToPath } from 'node:url';

import { PGlite } from '@electric-sql/pglite';
import { drizzle as drizzlePg } from 'drizzle-orm/node-postgres';
import { drizzle as drizzlePglite } from 'drizzle-orm/pglite';
import { migrate as migratePglite } from 'drizzle-orm/pglite/migrator';
import type { FastifyInstance, FastifyServerOptions } from 'fastify';
import pg from 'pg';
import { afterAll, beforeEach, expect } from 'vitest';

import { buildApp, type DbProbe } from '../src/app';
import { loadConfig, type Config } from '../src/config';
import type { Ctx } from '../src/context';
import type { Db } from '../src/db';
import * as schema from '../src/db/schema';
import { DisabledMailer, type LoginCodeMessage, type Mailer } from '../src/email/mailer';
import type { SessionResponse } from '../src/services/sessions';
import { FakeRevenueCat } from './revenuecat-fake';
import { FakeResend } from './resend-fake';

export const TEST_DATABASE_URL = process.env.TEST_DATABASE_URL;
const MIGRATIONS = fileURLToPath(new URL('../drizzle', import.meta.url));

export const SECRETS = {
  JWT_SECRET: 'test-jwt-secret-0123456789-abcdefghijklmnop',
  CODE_HMAC_SECRET: 'test-code-hmac-secret-0123456789-abcdefghij',
  REVENUECAT_WEBHOOK_AUTH: 'test-revenuecat-webhook-auth-0123456789',
};
export const REVIEW = { email: 'review@example.com', code: '246810' };
export const T0 = new Date('2026-12-13T10:00:00.000Z');

export class ManualClock {
  #t: number;
  constructor(start: Date = T0) {
    this.#t = start.getTime();
  }
  now = (): Date => new Date(this.#t);
  advanceSeconds(s: number): void {
    this.#t += s * 1000;
  }
  advanceDays(d: number): void {
    this.#t += d * 86_400_000;
  }
}

/**
 * RevenueCat API settings for tests: a key generated at run time (no secret-like literal in the
 * repository) and a project id in the documented format.
 */
export const REVENUECAT_API = {
  REVENUECAT_SECRET_API_KEY: `sk_${randomBytes(16).toString('hex')}`,
  REVENUECAT_PROJECT_ID: 'proj1ab2c3d4',
};

export class MemoryMailer implements Mailer {
  enabled = true;
  fail = false;
  sent: LoginCodeMessage[] = [];
  deletionSent: LoginCodeMessage[] = [];
  async sendLoginCode(message: LoginCodeMessage): Promise<void> {
    if (this.fail) throw new Error(`resend: validation_error: cannot send to ${message.to}`);
    this.sent.push(message);
  }
  async sendAccountDeletionCode(message: LoginCodeMessage): Promise<void> {
    if (this.fail) throw new Error(`resend: validation_error: cannot send to ${message.to}`);
    this.deletionSent.push(message);
  }
  lastCode(email: string): string {
    const message = [...this.sent].reverse().find((m) => m.to === email);
    if (!message) throw new Error('no code was sent to that address');
    return message.code;
  }
  lastDeletionCode(email: string): string {
    const message = [...this.deletionSent].reverse().find((m) => m.to === email);
    if (!message) throw new Error('no deletion code was sent to that address');
    return message.code;
  }
}

interface TestDb {
  db: Db;
  probe: DbProbe;
  truncate(): Promise<void>;
  close(): Promise<void>;
}

const TABLES = [
  'users',
  'login_codes',
  'refresh_token_families',
  'refresh_tokens',
  'entitlements',
  'revenuecat_events',
  'config_overrides',
  'forwarded_emails',
  'revenuecat_deletions',
  'deleted_account_markers',
  'analytics_events',
  'diagnostic_reports',
];

async function openTestDb(): Promise<TestDb> {
  if (TEST_DATABASE_URL) {
    const pool = new pg.Pool({ connectionString: TEST_DATABASE_URL, max: 5 });
    return {
      db: drizzlePg(pool, { schema }),
      probe: pool,
      truncate: async () => {
        await pool.query(`truncate ${TABLES.join(', ')} cascade`);
      },
      close: () => pool.end(),
    };
  }
  const client = new PGlite();
  const db = drizzlePglite(client, { schema });
  await migratePglite(db, { migrationsFolder: MIGRATIONS });
  return {
    db,
    probe: client,
    truncate: async () => {
      await client.exec(`truncate ${TABLES.join(', ')} cascade`);
    },
    close: () => client.close(),
  };
}

export function testConfig(env: Record<string, string> = {}): Config {
  return loadConfig({
    NODE_ENV: 'test',
    TRUST_PROXY_HOPS: '0',
    ...SECRETS,
    REVIEW_DEMO_EMAIL: REVIEW.email,
    REVIEW_DEMO_CODE: REVIEW.code,
    ...env,
  });
}

export interface TestEnv {
  app: FastifyInstance;
  ctx: Ctx;
  db: Db;
  clock: ManualClock;
  mailer: MemoryMailer;
  /** Resend for support mail forwarding (used when the env sets SUPPORT_FORWARD_TO). */
  resend: FakeResend;
  /** RevenueCat REST API (called when the env sets REVENUECAT_API). */
  revenuecat: FakeRevenueCat;
  config: Config;
}

export interface TestEnvOptions {
  env?: Record<string, string>;
  /** Build the app with the DisabledMailer (no RESEND_API_KEY). */
  emailDisabled?: boolean;
  logger?: FastifyServerOptions['logger'];
}

/** Registers per-test truncation and returns a getter for a fresh app per test. */
export function useTestEnv(options: TestEnvOptions = {}): () => TestEnv {
  let testDb: TestDb | null = null;
  let current: TestEnv | null = null;
  beforeEach(async () => {
    await current?.app.close();
    testDb ??= await openTestDb();
    await testDb.truncate();
    const clock = new ManualClock();
    const mailer = new MemoryMailer();
    const resend = new FakeResend();
    const revenuecat = new FakeRevenueCat();
    const config = testConfig(options.env);
    const app = await buildApp({
      config,
      pool: testDb.probe,
      db: testDb.db,
      mailer: options.emailDisabled ? new DisabledMailer() : mailer,
      supportMailClient: resend,
      download: resend.download,
      revenuecatFetch: revenuecat.fetch,
      clock: clock.now,
      logger: options.logger ?? false,
    });
    if (!app.ctx) throw new Error('test app has no context');
    current = { app, ctx: app.ctx, db: testDb.db, clock, mailer, resend, revenuecat, config };
  });
  afterAll(async () => {
    await current?.app.close();
    await testDb?.close();
  });
  return () => {
    if (!current) throw new Error('test env not ready');
    return current;
  };
}

export const bearer = (token: string) => ({ authorization: `Bearer ${token}` });

export function startLogin(
  t: TestEnv,
  email: string,
  opts: { locale?: string; ip?: string } = {},
) {
  return t.app.inject({
    method: 'POST',
    url: '/v1/auth/email/start',
    payload: { email, locale: opts.locale ?? 'en' },
    remoteAddress: opts.ip ?? '203.0.113.10',
  });
}

export function verifyLogin(t: TestEnv, email: string, code: string, opts: { ip?: string } = {}) {
  return t.app.inject({
    method: 'POST',
    url: '/v1/auth/email/verify',
    payload: { email, code, client: { platform: 'ios', appVersion: '0.1.0', build: '1' } },
    remoteAddress: opts.ip ?? '203.0.113.10',
  });
}

/** Full email sign-in; advances the clock past the resend cooldown afterwards. */
export async function login(t: TestEnv, email = 'user@example.com'): Promise<SessionResponse> {
  const start = await startLogin(t, email);
  expect(start.statusCode, start.body).toBe(202);
  const normalized = email.trim().toLowerCase();
  const code = normalized === REVIEW.email ? REVIEW.code : t.mailer.lastCode(normalized);
  const res = await verifyLogin(t, email, code);
  expect(res.statusCode, res.body).toBe(200);
  t.clock.advanceSeconds(61);
  return res.json<SessionResponse>();
}

export const WEBSITE_ORIGIN = 'https://www.telemote.help';

export function startDeletion(
  t: TestEnv,
  email: string,
  opts: { locale?: string; ip?: string; origin?: string } = {},
) {
  return t.app.inject({
    method: 'POST',
    url: '/v1/account/deletion/start',
    payload: { email, locale: opts.locale ?? 'en' },
    headers: opts.origin ? { origin: opts.origin } : {},
    remoteAddress: opts.ip ?? '198.51.100.20',
  });
}

export function confirmDeletion(
  t: TestEnv,
  email: string,
  code: string,
  opts: { ip?: string; origin?: string } = {},
) {
  return t.app.inject({
    method: 'POST',
    url: '/v1/account/deletion/confirm',
    payload: { email, code },
    headers: opts.origin ? { origin: opts.origin } : {},
    remoteAddress: opts.ip ?? '198.51.100.20',
  });
}

export function refresh(t: TestEnv, refreshToken: string) {
  return t.app.inject({ method: 'POST', url: '/v1/auth/refresh', payload: { refreshToken } });
}

export function getMe(t: TestEnv, accessToken: string) {
  return t.app.inject({ method: 'GET', url: '/v1/me', headers: bearer(accessToken) });
}

/** A RevenueCat webhook body (fields as documented by RevenueCat). */
export function rcWebhook(event: Record<string, unknown>) {
  return {
    api_version: '1.0',
    event: {
      id: randomUUID().toUpperCase(),
      type: 'INITIAL_PURCHASE',
      event_timestamp_ms: T0.getTime(),
      app_id: 'app1234567890',
      aliases: [],
      entitlement_ids: ['premium'],
      entitlement_id: null,
      product_id: 'telemote_annual',
      period_type: 'TRIAL',
      purchased_at_ms: T0.getTime(),
      expiration_at_ms: T0.getTime() + 3 * 86_400_000,
      environment: 'SANDBOX',
      store: 'APP_STORE',
      is_family_share: false,
      ...event,
    },
  };
}

export function postWebhook(
  t: TestEnv,
  body: unknown,
  /** null sends no Authorization header. */
  authorization: string | null = `Bearer ${SECRETS.REVENUECAT_WEBHOOK_AUTH}`,
) {
  return t.app.inject({
    method: 'POST',
    url: '/v1/webhooks/revenuecat',
    payload: body as Record<string, unknown>,
    headers: authorization === null ? {} : { authorization },
  });
}
