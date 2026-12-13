import { randomBytes } from 'node:crypto';

import { z } from 'zod';

import { isOnSupportDomain, SUPPORT_DOMAIN } from './email/addresses';
import { buildBaseRemoteConfig, type RemoteConfig } from './services/remote-config';

/**
 * All runtime configuration comes from environment variables (see `.env.example`).
 *
 * The service boots without RESEND_API_KEY (email start then answers 503 email_unavailable,
 * the App Review demo address keeps working), without REVENUECAT_WEBHOOK_AUTH (the webhook answers
 * 503), without SUPPORT_FORWARD_TO (the Resend webhook answers 503), without
 * REVENUECAT_SECRET_API_KEY / REVENUECAT_PROJECT_ID (RevenueCat customers of deleted accounts wait
 * in an outbox) and without DATABASE_URL (only /health is served, reporting 503). JWT_SECRET and
 * CODE_HMAC_SECRET are required in production; elsewhere a random per-process value is used.
 */
const optional = z.string().optional();
/** For values that never contain whitespace, so a pasted trailing newline does not block a deploy. */
const trimmed = z.string().trim().optional();

const secret = optional.refine((v) => v === undefined || v.length >= 32, {
  message: 'must be at least 32 characters',
});

const EnvSchema = z
  .object({
    NODE_ENV: z.enum(['development', 'test', 'production']).default('development'),
    HOST: z.string().default('0.0.0.0'),
    PORT: z.coerce.number().int().positive().default(3000),
    LOG_LEVEL: z.enum(['fatal', 'error', 'warn', 'info', 'debug', 'trace', 'silent']).default('info'),
    /** Reverse-proxy hops in front of the API (Railway edge = 1). Used for client IPs. */
    TRUST_PROXY_HOPS: z.coerce.number().int().min(0).max(5).default(1),

    DATABASE_URL: optional,
    DB_POOL_MAX: z.coerce.number().int().min(2).max(100).default(10),

    /** HS256 key for access tokens. Rotating it only forces every client to refresh once. */
    JWT_SECRET: secret,
    /** HMAC-SHA256 key for login codes and the email / IP hashes used for rate limits. */
    CODE_HMAC_SECRET: secret,

    RESEND_API_KEY: optional,
    /** Sender of code emails; must be on a domain verified in Resend (telemote.help, see README). */
    RESEND_FROM: z.string().min(3).default('Telemote <login@telemote.help>'),
    /** Product name shown in emails. */
    APP_NAME: z.string().min(1).max(60).default('Telemote'),

    /**
     * Inbox that receives mail sent to support@, postmaster@ and abuse@ our domain (Resend
     * `email.received` webhook, docs/API.md). Never logged. Without it the webhook answers 503.
     */
    SUPPORT_FORWARD_TO: optional,
    /** Sender of the forwards; must be on our domain, which is verified in Resend. */
    SUPPORT_FORWARD_FROM: z.string().min(3).default('Telemote Support <support@telemote.help>'),
    /**
     * Signing secret of the Resend webhook (`whsec_...`). Without it signatures are not checked;
     * every email is still read from Resend by id, so a forged event cannot inject content.
     */
    RESEND_WEBHOOK_SECRET: optional.refine(
      (v) => v === undefined || /^whsec_[A-Za-z0-9+/]{16,}={0,2}$/.test(v),
      { message: 'must be whsec_ followed by base64' },
    ),

    /** Exact secret RevenueCat sends as `Authorization: Bearer <secret>`. */
    REVENUECAT_WEBHOOK_AUTH: optional.refine((v) => v === undefined || v.length >= 16, {
      message: 'must be at least 16 characters',
    }),
    /**
     * RevenueCat REST API v2 secret key with only the permission
     * `customer_information:customers:read_write`: deletes the RevenueCat customer of a deleted
     * account. Set by the owner (backend/README.md). Never logged.
     */
    REVENUECAT_SECRET_API_KEY: trimmed.refine((v) => v === undefined || /^sk_[^\s]{16,}$/.test(v), {
      message: 'must be a RevenueCat secret API key (sk_...)',
    }),
    /** RevenueCat project id for API v2 (Project settings > General > Project ID). */
    REVENUECAT_PROJECT_ID: trimmed.refine(
      (v) => v === undefined || /^[A-Za-z0-9_-]{1,255}$/.test(v),
      { message: 'must be the Project ID from Project settings > General' },
    ),

    /** App Review login: this address accepts this fixed code and no email is sent. */
    REVIEW_DEMO_EMAIL: optional,
    REVIEW_DEMO_CODE: optional.refine((v) => v === undefined || /^\d{6}$/.test(v), {
      message: 'must be 6 digits',
    }),

    /**
     * Length of the free window that starts at an account's first sign-in (ADR 0002). Fixed per
     * account when it is created; a change applies to new accounts only. Served as
     * `freeWindowHours` by GET /v1/config.
     */
    FREE_WINDOW_HOURS: z.coerce.number().int().min(0).max(720).default(24),

    /** Optional JSON merged over the built-in remote config defaults (see README). */
    REMOTE_CONFIG_JSON: optional,
    /** How long a computed /v1/config response is reused in this process. */
    REMOTE_CONFIG_CACHE_SECONDS: z.coerce.number().int().min(0).max(3600).default(30),
    /**
     * A rotated refresh token presented again within this many seconds (a retry after a lost
     * response) gets a new session, provided the token issued by the first rotation is unused.
     * 0 turns the grace period off.
     */
    REFRESH_REUSE_GRACE_SECONDS: z.coerce.number().int().min(0).max(300).default(60),

    RAILWAY_GIT_COMMIT_SHA: optional,
    RAILWAY_DEPLOYMENT_ID: optional,
  })
  .superRefine((c, ctx) => {
    if (c.NODE_ENV === 'production') {
      for (const name of ['JWT_SECRET', 'CODE_HMAC_SECRET'] as const) {
        if (!c[name]) ctx.addIssue({ code: 'custom', path: [name], message: 'required in production' });
      }
    }
    if (Boolean(c.REVIEW_DEMO_EMAIL) !== Boolean(c.REVIEW_DEMO_CODE)) {
      ctx.addIssue({
        code: 'custom',
        path: ['REVIEW_DEMO_EMAIL'],
        message: 'REVIEW_DEMO_EMAIL and REVIEW_DEMO_CODE must be set together',
      });
    }
    if (c.REVIEW_DEMO_EMAIL && !z.email().safeParse(c.REVIEW_DEMO_EMAIL.trim()).success) {
      ctx.addIssue({ code: 'custom', path: ['REVIEW_DEMO_EMAIL'], message: 'must be an email address' });
    }
    if (c.SUPPORT_FORWARD_TO !== undefined) {
      const to = c.SUPPORT_FORWARD_TO.trim();
      if (!z.email().safeParse(to).success) {
        ctx.addIssue({ code: 'custom', path: ['SUPPORT_FORWARD_TO'], message: 'must be one email address' });
      } else if (isOnSupportDomain(to)) {
        // Mail to our domain comes back through the webhook, where loop protection drops it.
        ctx.addIssue({
          code: 'custom',
          path: ['SUPPORT_FORWARD_TO'],
          message: `must not be on ${SUPPORT_DOMAIN}`,
        });
      }
    }
  })
  .transform((c, ctx) => {
    let remoteConfig: RemoteConfig;
    try {
      remoteConfig = buildBaseRemoteConfig(c.REMOTE_CONFIG_JSON);
    } catch (err) {
      ctx.addIssue({
        code: 'custom',
        path: ['REMOTE_CONFIG_JSON'],
        message: err instanceof Error ? err.message : 'invalid remote config JSON',
      });
      return z.NEVER;
    }
    const ephemeralSecrets: string[] = [];
    const orEphemeral = (name: string, value: string | undefined) => {
      if (value) return value;
      ephemeralSecrets.push(name);
      return randomBytes(32).toString('base64url');
    };
    return {
      ...c,
      jwtSecret: orEphemeral('JWT_SECRET', c.JWT_SECRET),
      codeHmacSecret: orEphemeral('CODE_HMAC_SECRET', c.CODE_HMAC_SECRET),
      /** Names of secrets replaced by a random per-process value (never in production). */
      ephemeralSecrets,
      reviewDemo:
        c.REVIEW_DEMO_EMAIL && c.REVIEW_DEMO_CODE
          ? { email: c.REVIEW_DEMO_EMAIL.trim().toLowerCase(), code: c.REVIEW_DEMO_CODE }
          : undefined,
      supportForward: c.SUPPORT_FORWARD_TO
        ? {
            to: c.SUPPORT_FORWARD_TO.trim(),
            from: c.SUPPORT_FORWARD_FROM,
            webhookSecret: c.RESEND_WEBHOOK_SECRET,
          }
        : undefined,
      /** RevenueCat customer deletion; undefined until both variables are set. */
      revenuecatApi:
        c.REVENUECAT_SECRET_API_KEY && c.REVENUECAT_PROJECT_ID
          ? { secretKey: c.REVENUECAT_SECRET_API_KEY, projectId: c.REVENUECAT_PROJECT_ID }
          : undefined,
      remoteConfig,
      version: c.RAILWAY_GIT_COMMIT_SHA?.slice(0, 7) ?? c.RAILWAY_DEPLOYMENT_ID?.slice(0, 8) ?? 'dev',
    };
  });

export type Config = z.output<typeof EnvSchema>;

export function loadConfig(env: NodeJS.ProcessEnv = process.env): Config {
  // An empty value (as copied from .env.example) means "use the default", not "".
  return EnvSchema.parse(Object.fromEntries(Object.entries(env).filter(([, v]) => v !== '')));
}
