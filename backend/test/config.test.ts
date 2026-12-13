import { describe, expect, it } from 'vitest';

import { loadConfig } from '../src/config';
import { DEFAULT_REMOTE_CONFIG } from '../src/services/remote-config';

const SECRET = 'x'.repeat(32);

describe('loadConfig', () => {
  it('applies defaults and treats empty values as unset', () => {
    const c = loadConfig({ RESEND_API_KEY: '', DATABASE_URL: '', REVIEW_DEMO_EMAIL: '', REVIEW_DEMO_CODE: '' });
    expect(c.NODE_ENV).toBe('development');
    expect(c.PORT).toBe(3000);
    expect(c.HOST).toBe('0.0.0.0');
    expect(c.TRUST_PROXY_HOPS).toBe(1);
    expect(c.APP_NAME).toBe('Telemote');
    expect(c.RESEND_FROM).toBe('Telemote <onboarding@resend.dev>');
    expect(c.RESEND_API_KEY).toBeUndefined();
    expect(c.DATABASE_URL).toBeUndefined();
    expect(c.reviewDemo).toBeUndefined();
    expect(c.REFRESH_REUSE_GRACE_SECONDS).toBe(60);
    expect(c.REMOTE_CONFIG_CACHE_SECONDS).toBe(30);
    expect(c.remoteConfig).toEqual(DEFAULT_REMOTE_CONFIG);
    expect(c.version).toBe('dev');
  });

  it('uses random per-process secrets outside production and says so', () => {
    const a = loadConfig({});
    const b = loadConfig({});
    expect(a.ephemeralSecrets).toEqual(['JWT_SECRET', 'CODE_HMAC_SECRET']);
    expect(a.jwtSecret).not.toBe(b.jwtSecret);
    expect(a.jwtSecret.length).toBeGreaterThanOrEqual(32);
    const c = loadConfig({ JWT_SECRET: SECRET, CODE_HMAC_SECRET: SECRET });
    expect(c.ephemeralSecrets).toEqual([]);
    expect(c.jwtSecret).toBe(SECRET);
  });

  it('requires both secrets in production', () => {
    expect(() => loadConfig({ NODE_ENV: 'production' })).toThrow(/JWT_SECRET/);
    expect(() => loadConfig({ NODE_ENV: 'production', JWT_SECRET: SECRET })).toThrow(/CODE_HMAC_SECRET/);
    expect(loadConfig({ NODE_ENV: 'production', JWT_SECRET: SECRET, CODE_HMAC_SECRET: SECRET }).NODE_ENV).toBe(
      'production',
    );
  });

  it('starts in production without RESEND_API_KEY, the webhook secret and the database', () => {
    const c = loadConfig({ NODE_ENV: 'production', JWT_SECRET: SECRET, CODE_HMAC_SECRET: SECRET });
    expect(c.RESEND_API_KEY).toBeUndefined();
    expect(c.REVENUECAT_WEBHOOK_AUTH).toBeUndefined();
    expect(c.DATABASE_URL).toBeUndefined();
  });

  it('rejects short secrets', () => {
    expect(() => loadConfig({ JWT_SECRET: 'short' })).toThrow(/at least 32/);
    expect(() => loadConfig({ CODE_HMAC_SECRET: 'short' })).toThrow(/at least 32/);
    expect(() => loadConfig({ REVENUECAT_WEBHOOK_AUTH: 'short' })).toThrow(/at least 16/);
  });

  it('validates the review demo pair', () => {
    expect(() => loadConfig({ REVIEW_DEMO_EMAIL: 'review@telemote.app' })).toThrow(/set together/);
    expect(() => loadConfig({ REVIEW_DEMO_CODE: '123456' })).toThrow(/set together/);
    expect(() => loadConfig({ REVIEW_DEMO_EMAIL: 'review@telemote.app', REVIEW_DEMO_CODE: '12345' })).toThrow(
      /6 digits/,
    );
    expect(() => loadConfig({ REVIEW_DEMO_EMAIL: 'nope', REVIEW_DEMO_CODE: '123456' })).toThrow(/email/);
    const c = loadConfig({ REVIEW_DEMO_EMAIL: ' Review@Telemote.App ', REVIEW_DEMO_CODE: '012345' });
    expect(c.reviewDemo).toEqual({ email: 'review@telemote.app', code: '012345' });
  });

  it('validates REMOTE_CONFIG_JSON at boot', () => {
    expect(() => loadConfig({ REMOTE_CONFIG_JSON: '{' })).toThrow(/REMOTE_CONFIG_JSON/);
    expect(() => loadConfig({ REMOTE_CONFIG_JSON: '{"killSwitches":{"lg":1}}' })).toThrow(/REMOTE_CONFIG_JSON/);
    const c = loadConfig({ REMOTE_CONFIG_JSON: '{"killSwitches":{"lg":true}}' });
    expect(c.remoteConfig.killSwitches.lg).toBe(true);
  });

  it('reads FREE_WINDOW_HOURS (default 24, whole hours from 0 to 720)', () => {
    expect(loadConfig({}).FREE_WINDOW_HOURS).toBe(24);
    expect(loadConfig({ FREE_WINDOW_HOURS: '' }).FREE_WINDOW_HOURS).toBe(24);
    expect(loadConfig({ FREE_WINDOW_HOURS: '0' }).FREE_WINDOW_HOURS).toBe(0);
    expect(loadConfig({ FREE_WINDOW_HOURS: '72' }).FREE_WINDOW_HOURS).toBe(72);
    for (const bad of ['-1', '1.5', 'day', '721']) {
      expect(() => loadConfig({ FREE_WINDOW_HOURS: bad })).toThrow(/FREE_WINDOW_HOURS/);
    }
  });

  it('derives the version from Railway variables', () => {
    expect(loadConfig({ RAILWAY_GIT_COMMIT_SHA: '0123456789abcdef' }).version).toBe('0123456');
    expect(loadConfig({ RAILWAY_DEPLOYMENT_ID: 'd3adbeef-1234-5678' }).version).toBe('d3adbeef');
  });
});
