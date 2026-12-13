import { describe, expect, it } from 'vitest';

import { configOverrides } from '../src/db/schema';
import {
  applyOverrides,
  buildBaseRemoteConfig,
  DEFAULT_REMOTE_CONFIG,
  ifNoneMatchHits,
  parseOverrideKey,
} from '../src/services/remote-config';
import { useTestEnv } from './helpers';

const CONTRACT_EXAMPLE = {
  minimumAppVersion: '0.1.0',
  freeTier: { maxTVs: 1 },
  paywall: { placement: 'after_first_session', variant: 'default' },
  killSwitches: {
    samsung: false,
    lg: false,
    roku: false,
    androidtv: false,
    firetv: false,
    vizio: false,
    sony: false,
    philips: false,
    dlna: false,
  },
  features: { aiAssistant: true, casting: true, mirroring: true },
};

const URL = '/v1/config?platform=ios&appVersion=0.1.0';

describe('GET /v1/config', () => {
  const env = useTestEnv();

  it('returns the documented defaults without authentication, with a strong ETag', async () => {
    const res = await env().app.inject({ method: 'GET', url: URL });
    expect(res.statusCode).toBe(200);
    expect(res.headers['content-type']).toBe('application/json; charset=utf-8');
    expect(res.json()).toEqual(CONTRACT_EXAMPLE);
    expect(res.headers.etag).toMatch(/^"[A-Za-z0-9_-]{27}"$/);
    expect(res.headers['cache-control']).toBe('no-cache');
  });

  it('answers 304 with no body when If-None-Match matches (strong, weak, list, *)', async () => {
    const t = env();
    const first = await t.app.inject({ method: 'GET', url: URL });
    const etag = first.headers.etag as string;
    for (const header of [etag, `W/${etag}`, `"other", ${etag}`, '*']) {
      const res = await t.app.inject({ method: 'GET', url: URL, headers: { 'if-none-match': header } });
      expect(res.statusCode).toBe(304);
      expect(res.body).toBe('');
      expect(res.headers.etag).toBe(etag);
    }
    const miss = await t.app.inject({ method: 'GET', url: URL, headers: { 'if-none-match': '"stale"' } });
    expect(miss.statusCode).toBe(200);
  });

  it('applies database overrides (dotted keys), platform rows over `*` rows', async () => {
    const t = env();
    await t.db.insert(configOverrides).values([
      { platform: '*', key: 'killSwitches.samsung', value: true },
      { platform: '*', key: 'freeTier.maxTVs', value: 2 },
      { platform: 'ios', key: 'freeTier.maxTVs', value: 3 },
      { platform: 'android', key: 'paywall.variant', value: 'android_only' },
      { platform: 'ios', key: 'minimumAppVersion', value: '0.2.0' },
    ]);
    const ios = (await t.app.inject({ method: 'GET', url: URL })).json();
    expect(ios.killSwitches.samsung).toBe(true);
    expect(ios.freeTier.maxTVs).toBe(3);
    expect(ios.paywall.variant).toBe('default');
    expect(ios.minimumAppVersion).toBe('0.2.0');
    const android = (await t.app.inject({ method: 'GET', url: '/v1/config?platform=android' })).json();
    expect(android.freeTier.maxTVs).toBe(2);
    expect(android.paywall.variant).toBe('android_only');
    expect(android.minimumAppVersion).toBe('0.1.0');
    // No or unknown platform: only `*` rows.
    const neutral = (await t.app.inject({ method: 'GET', url: '/v1/config?platform=tvos' })).json();
    expect(neutral.freeTier.maxTVs).toBe(2);
  });

  it('allows new kill switches and feature flags without a deploy', async () => {
    const t = env();
    await t.db.insert(configOverrides).values([
      { platform: '*', key: 'killSwitches.panasonic', value: true },
      { platform: '*', key: 'features.voiceSearch', value: false },
    ]);
    const body = (await t.app.inject({ method: 'GET', url: URL })).json();
    expect(body.killSwitches.panasonic).toBe(true);
    expect(body.features.voiceSearch).toBe(false);
  });

  it('skips invalid overrides and keeps serving the rest', async () => {
    const t = env();
    await t.db.insert(configOverrides).values([
      { platform: '*', key: 'killSwitches.lg', value: 'yes' },
      { platform: '*', key: 'freeTier.maxTVs', value: -1 },
      { platform: '*', key: 'unknownSection', value: 1 },
      { platform: '*', key: 'constructor.prototype', value: true },
      { platform: '*', key: 'killSwitches.roku', value: true },
    ]);
    const res = await t.app.inject({ method: 'GET', url: URL });
    expect(res.statusCode).toBe(200);
    const body = res.json();
    expect(body.killSwitches.lg).toBe(false);
    expect(body.freeTier.maxTVs).toBe(1);
    expect(body).not.toHaveProperty('unknownSection');
    expect(body.killSwitches.roku).toBe(true);
    expect(({} as Record<string, unknown>).prototype).toBeUndefined();
  });

  it('changes the ETag when an override changes, once the short cache expires', async () => {
    const t = env();
    const before = await t.app.inject({ method: 'GET', url: URL });
    await t.db.insert(configOverrides).values({ platform: '*', key: 'killSwitches.vizio', value: true });
    const cached = await t.app.inject({ method: 'GET', url: URL });
    expect(cached.headers.etag).toBe(before.headers.etag);
    t.clock.advanceSeconds(31);
    const after = await t.app.inject({
      method: 'GET',
      url: URL,
      headers: { 'if-none-match': before.headers.etag as string },
    });
    expect(after.statusCode).toBe(200);
    expect(after.headers.etag).not.toBe(before.headers.etag);
    expect(after.json().killSwitches.vizio).toBe(true);
  });
});

describe('GET /v1/config with REMOTE_CONFIG_JSON', () => {
  const env = useTestEnv({
    env: { REMOTE_CONFIG_JSON: '{"killSwitches":{"sony":true},"paywall":{"variant":"b"}}' },
  });

  it('merges the env JSON over the defaults', async () => {
    const body = (await env().app.inject({ method: 'GET', url: URL })).json();
    expect(body.killSwitches.sony).toBe(true);
    expect(body.killSwitches.samsung).toBe(false);
    expect(body.paywall).toEqual({ placement: 'after_first_session', variant: 'b' });
  });
});

describe('remote config helpers', () => {
  it('buildBaseRemoteConfig validates REMOTE_CONFIG_JSON', () => {
    expect(buildBaseRemoteConfig(undefined)).toEqual(DEFAULT_REMOTE_CONFIG);
    expect(() => buildBaseRemoteConfig('nope')).toThrow('must be valid JSON');
    expect(() => buildBaseRemoteConfig('[1]')).toThrow('must be a JSON object');
    expect(() => buildBaseRemoteConfig('{"freeTier":{"maxTVs":"one"}}')).toThrow('freeTier.maxTVs');
    expect(() => buildBaseRemoteConfig('{"extra":true}')).toThrow();
    expect(() => buildBaseRemoteConfig('{"__proto__":{"x":1}}')).toThrow();
  });

  it('parseOverrideKey accepts 1-3 plain segments only', () => {
    expect(parseOverrideKey('minimumAppVersion')).toEqual(['minimumAppVersion']);
    expect(parseOverrideKey('killSwitches.samsung')).toEqual(['killSwitches', 'samsung']);
    for (const bad of ['', 'a..b', '__proto__', 'a.constructor', 'a.b.c.d', '1abc', 'a-b']) {
      expect(parseOverrideKey(bad)).toBeNull();
    }
  });

  it('applyOverrides reports skipped rows', () => {
    const skipped: string[] = [];
    const doc = applyOverrides(
      DEFAULT_REMOTE_CONFIG,
      [
        { platform: '*', key: 'features.casting', value: false },
        { platform: '*', key: 'features.casting', value: 'off' },
      ],
      (o) => skipped.push(o.key),
    );
    expect(doc.features.casting).toBe(false);
    expect(skipped).toEqual(['features.casting']);
    expect(DEFAULT_REMOTE_CONFIG.features.casting).toBe(true);
  });

  it('ifNoneMatchHits', () => {
    expect(ifNoneMatchHits(undefined, '"a"')).toBe(false);
    expect(ifNoneMatchHits('"a"', '"a"')).toBe(true);
    expect(ifNoneMatchHits('W/"a"', '"a"')).toBe(true);
    expect(ifNoneMatchHits('"b", "a"', '"a"')).toBe(true);
    expect(ifNoneMatchHits('"b"', '"a"')).toBe(false);
    expect(ifNoneMatchHits(' * ', '"a"')).toBe(true);
  });
});
