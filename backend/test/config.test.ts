import { describe, expect, it } from 'vitest';

import { loadConfig } from '../src/config';
import { DEFAULT_REMOTE_CONFIG } from '../src/services/remote-config';
import { REVENUECAT_API } from './helpers';
import { newWebhookSecret } from './resend-fake';

const SECRET = 'x'.repeat(32);

describe('loadConfig', () => {
  it('applies defaults and treats empty values as unset', () => {
    const c = loadConfig({ RESEND_API_KEY: '', DATABASE_URL: '', REVIEW_DEMO_EMAIL: '', REVIEW_DEMO_CODE: '' });
    expect(c.NODE_ENV).toBe('development');
    expect(c.PORT).toBe(3000);
    expect(c.HOST).toBe('0.0.0.0');
    expect(c.TRUST_PROXY_HOPS).toBe(1);
    expect(c.APP_NAME).toBe('Telemote');
    expect(c.RESEND_FROM).toBe('Telemote <login@telemote.help>');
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
    expect(() => loadConfig({ REVIEW_DEMO_EMAIL: 'review@example.com' })).toThrow(/set together/);
    expect(() => loadConfig({ REVIEW_DEMO_CODE: '123456' })).toThrow(/set together/);
    expect(() => loadConfig({ REVIEW_DEMO_EMAIL: 'review@example.com', REVIEW_DEMO_CODE: '12345' })).toThrow(
      /6 digits/,
    );
    expect(() => loadConfig({ REVIEW_DEMO_EMAIL: 'nope', REVIEW_DEMO_CODE: '123456' })).toThrow(/email/);
    const c = loadConfig({ REVIEW_DEMO_EMAIL: ' Review@Example.COM ', REVIEW_DEMO_CODE: '012345' });
    expect(c.reviewDemo).toEqual({ email: 'review@example.com', code: '012345' });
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

  it('reads the support mail forwarding variables', () => {
    expect(loadConfig({}).supportForward).toBeUndefined();
    expect(loadConfig({ SUPPORT_FORWARD_TO: ' owner@example.net ' }).supportForward).toEqual({
      to: 'owner@example.net',
      from: 'Telemote Support <support@telemote.help>',
      webhookSecret: undefined,
    });
    const secret = newWebhookSecret();
    expect(
      loadConfig({
        SUPPORT_FORWARD_TO: 'owner@example.net',
        SUPPORT_FORWARD_FROM: 'Help <help@telemote.help>',
        RESEND_WEBHOOK_SECRET: secret,
      }).supportForward,
    ).toEqual({ to: 'owner@example.net', from: 'Help <help@telemote.help>', webhookSecret: secret });
  });

  it('rejects a forward address that is not one address or would loop back to our domain', () => {
    for (const bad of ['owner', 'a@example.net, b@example.net', 'Owner <owner@example.net>']) {
      expect(() => loadConfig({ SUPPORT_FORWARD_TO: bad })).toThrow(/SUPPORT_FORWARD_TO/);
    }
    for (const ours of ['me@telemote.help', 'Me@Sub.Telemote.Help']) {
      expect(() => loadConfig({ SUPPORT_FORWARD_TO: ours })).toThrow(/must not be on telemote\.help/);
    }
  });

  it('accepts only a whsec_ webhook secret', () => {
    for (const bad of ['secret', 'whsec_short', `whsec_${'!'.repeat(32)}`]) {
      expect(() => loadConfig({ RESEND_WEBHOOK_SECRET: bad })).toThrow(/RESEND_WEBHOOK_SECRET/);
    }
    expect(() => loadConfig({ RESEND_WEBHOOK_SECRET: newWebhookSecret() })).not.toThrow();
  });

  it('enables RevenueCat customer deletion only with both API variables', () => {
    const key = REVENUECAT_API.REVENUECAT_SECRET_API_KEY;
    expect(loadConfig(REVENUECAT_API).revenuecatApi).toEqual({ secretKey: key, projectId: 'proj1ab2c3d4' });
    expect(loadConfig({ REVENUECAT_SECRET_API_KEY: key }).revenuecatApi).toBeUndefined();
    expect(loadConfig({ REVENUECAT_PROJECT_ID: 'proj1ab2c3d4' }).revenuecatApi).toBeUndefined();
    expect(loadConfig({}).revenuecatApi).toBeUndefined();
    // A value pasted with surrounding whitespace still works.
    expect(
      loadConfig({ REVENUECAT_SECRET_API_KEY: ` ${key}\n`, REVENUECAT_PROJECT_ID: 'proj1ab2c3d4 ' }).revenuecatApi,
    ).toEqual({ secretKey: key, projectId: 'proj1ab2c3d4' });
  });

  it('accepts only a RevenueCat secret key and a plain project id', () => {
    // A public SDK key, a too short value, or one with spaces.
    for (const bad of [`appl_${'x'.repeat(24)}`, 'sk_short', `${REVENUECAT_API.REVENUECAT_SECRET_API_KEY} x`]) {
      expect(() => loadConfig({ REVENUECAT_SECRET_API_KEY: bad })).toThrow(/REVENUECAT_SECRET_API_KEY/);
    }
    for (const bad of ['proj/1', 'proj 1', 'x'.repeat(256)]) {
      expect(() => loadConfig({ REVENUECAT_PROJECT_ID: bad })).toThrow(/REVENUECAT_PROJECT_ID/);
    }
  });

  it('derives the version from Railway variables', () => {
    expect(loadConfig({ RAILWAY_GIT_COMMIT_SHA: '0123456789abcdef' }).version).toBe('0123456');
    expect(loadConfig({ RAILWAY_DEPLOYMENT_ID: 'd3adbeef-1234-5678' }).version).toBe('d3adbeef');
  });
});
