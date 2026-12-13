import { buildApp } from './app';
import { loadConfig } from './config';
import { createDb, createPool } from './db';
import { DisabledMailer, ResendMailer } from './email/mailer';
import { loggerOptions } from './lib/log';
import { runMaintenance } from './services/maintenance';
import { createSupportMailClient } from './services/support-mail';

const MAINTENANCE_INTERVAL_MS = 60 * 60 * 1000;
const MAINTENANCE_FIRST_RUN_MS = 60 * 1000;
/** Retries of RevenueCat customer deletions (services/revenuecat-deletions.ts). */
const REVENUECAT_DELETION_INTERVAL_MS = 60 * 1000;
const REVENUECAT_DELETION_FIRST_RUN_MS = 20 * 1000;

const config = loadConfig();
const pool = config.DATABASE_URL ? createPool(config.DATABASE_URL, config.DB_POOL_MAX) : null;
const mailer = config.RESEND_API_KEY
  ? ResendMailer.create(config.RESEND_API_KEY, config.RESEND_FROM, config.APP_NAME)
  : new DisabledMailer();

const app = await buildApp({
  config,
  pool,
  db: pool ? createDb(pool) : null,
  mailer,
  supportMailClient: config.RESEND_API_KEY ? createSupportMailClient(config.RESEND_API_KEY) : null,
  logger: loggerOptions(config.LOG_LEVEL),
});

// Idle pool clients can error when Postgres restarts; log instead of crashing the process.
pool?.on('error', (err) => app.log.error({ err }, 'postgres pool error'));

if (!pool) app.log.warn('DATABASE_URL is not set: only /health is served (503)');
if (!mailer.enabled) {
  app.log.warn('RESEND_API_KEY is not set: email start answers 503 email_unavailable');
}
if (!config.REVENUECAT_WEBHOOK_AUTH) {
  app.log.warn('REVENUECAT_WEBHOOK_AUTH is not set: the RevenueCat webhook answers 503');
}
if (app.ctx && !app.ctx.supportMail) {
  app.log.warn('RESEND_API_KEY or SUPPORT_FORWARD_TO is not set: the Resend webhook answers 503');
} else if (app.ctx?.supportMail && !app.ctx.supportMail.signaturesChecked) {
  app.log.warn(
    'RESEND_WEBHOOK_SECRET is not set: Resend webhook signatures are not checked ' +
      '(every email is still read from Resend by id, and unsigned lookups are capped)',
  );
}
if (app.ctx && !app.ctx.revenuecatDeletions.configured) {
  const missing = ['REVENUECAT_SECRET_API_KEY', 'REVENUECAT_PROJECT_ID'].filter(
    (name) => !config[name as 'REVENUECAT_SECRET_API_KEY' | 'REVENUECAT_PROJECT_ID'],
  );
  app.log.warn(
    { missing },
    'RevenueCat customer deletion is not configured: deleted accounts are queued until it is',
  );
} else if (config.REVENUECAT_PROJECT_ID && !config.REVENUECAT_PROJECT_ID.startsWith('proj')) {
  app.log.warn('REVENUECAT_PROJECT_ID does not look like a v2 project id (proj...)');
}
if (config.ephemeralSecrets.length > 0) {
  app.log.warn(
    { secrets: config.ephemeralSecrets },
    'secrets not set: using random per-process values (sessions end on restart)',
  );
}
if (config.reviewDemo) app.log.info('App Review demo login is enabled');

let maintenanceTimer: NodeJS.Timeout | undefined;
let revenuecatTimer: NodeJS.Timeout | undefined;
const maintain = async () => {
  if (!app.ctx) return;
  try {
    await runMaintenance(app.ctx);
  } catch (err) {
    app.log.error({ err }, 'maintenance failed');
  }
};
if (app.ctx) {
  setTimeout(() => void maintain(), MAINTENANCE_FIRST_RUN_MS).unref();
  maintenanceTimer = setInterval(() => void maintain(), MAINTENANCE_INTERVAL_MS);
  maintenanceTimer.unref();
}
const retryRevenueCatDeletions = async () => {
  if (!app.ctx) return;
  try {
    await app.ctx.revenuecatDeletions.processDue();
  } catch (err) {
    app.log.error({ err }, 'revenuecat deletion pass failed');
  }
};
if (app.ctx?.revenuecatDeletions.configured) {
  setTimeout(() => void retryRevenueCatDeletions(), REVENUECAT_DELETION_FIRST_RUN_MS).unref();
  revenuecatTimer = setInterval(() => void retryRevenueCatDeletions(), REVENUECAT_DELETION_INTERVAL_MS);
  revenuecatTimer.unref();
}

let shuttingDown = false;
const shutdown = async (signal: string) => {
  if (shuttingDown) return;
  shuttingDown = true;
  app.log.info({ signal }, 'shutting down');
  clearInterval(maintenanceTimer);
  clearInterval(revenuecatTimer);
  try {
    await app.close();
    await pool?.end();
  } finally {
    process.exit(0);
  }
};
process.on('SIGTERM', () => void shutdown('SIGTERM'));
process.on('SIGINT', () => void shutdown('SIGINT'));

try {
  await app.listen({ host: config.HOST, port: config.PORT });
  app.log.info({ version: config.version }, 'telemote api started');
} catch (err) {
  app.log.error({ err }, 'listen failed');
  process.exit(1);
}
