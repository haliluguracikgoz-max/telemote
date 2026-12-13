/**
 * GET /v1/config: built-in defaults <- REMOTE_CONFIG_JSON (env, validated at boot) <- rows of
 * `config_overrides` for platform `*` <- rows for the requested platform. Each override is
 * applied only if the document still validates afterwards; invalid rows are skipped and logged.
 * `freeWindowHours` is not overridable: it always equals FREE_WINDOW_HOURS, the window the server
 * grants (ADR 0002). Responses carry a strong ETag over the exact body and are cached in-process
 * briefly.
 */
import { createHash } from 'node:crypto';

import { asc, inArray } from 'drizzle-orm';
import { z } from 'zod';

import type { Ctx } from '../context';
import { configOverrides } from '../db/schema';

export const KILL_SWITCH_BRANDS = [
  'samsung',
  'lg',
  'roku',
  'androidtv',
  'firetv',
  'vizio',
  'sony',
  'philips',
  'dlna',
] as const;

const versionString = z
  .string()
  .max(32)
  .regex(/^\d{1,4}(\.\d{1,4}){0,2}$/, 'must look like 1.2.3');

export const RemoteConfigSchema = z
  .object({
    minimumAppVersion: versionString,
    killSwitches: z
      .object({
        samsung: z.boolean(),
        lg: z.boolean(),
        roku: z.boolean(),
        androidtv: z.boolean(),
        firetv: z.boolean(),
        vizio: z.boolean(),
        sony: z.boolean(),
        philips: z.boolean(),
        dlna: z.boolean(),
      })
      .catchall(z.boolean()),
    features: z
      .object({ aiAssistant: z.boolean(), casting: z.boolean(), mirroring: z.boolean() })
      .catchall(z.boolean()),
  })
  .strict();

/** The operator-controlled part of the document (everything except `freeWindowHours`). */
export type RemoteConfig = z.infer<typeof RemoteConfigSchema>;

/** The document GET /v1/config serves (docs/API.md), in this key order. */
export interface ServedRemoteConfig {
  minimumAppVersion: string;
  freeWindowHours: number;
  killSwitches: RemoteConfig['killSwitches'];
  features: RemoteConfig['features'];
}

export function servedRemoteConfig(doc: RemoteConfig, freeWindowHours: number): ServedRemoteConfig {
  return {
    minimumAppVersion: doc.minimumAppVersion,
    freeWindowHours,
    killSwitches: doc.killSwitches,
    features: doc.features,
  };
}

export const DEFAULT_REMOTE_CONFIG: RemoteConfig = {
  minimumAppVersion: '0.1.0',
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

type Json = null | boolean | number | string | Json[] | { [key: string]: Json };
type JsonObject = { [key: string]: Json };

const FORBIDDEN_KEYS = new Set(['__proto__', 'constructor', 'prototype']);
const SEGMENT_RE = /^[A-Za-z][A-Za-z0-9_]{0,63}$/;

const isObject = (v: unknown): v is JsonObject =>
  typeof v === 'object' && v !== null && !Array.isArray(v);

function deepMerge(base: JsonObject, patch: JsonObject): JsonObject {
  const out: JsonObject = { ...base };
  for (const [key, value] of Object.entries(patch)) {
    if (FORBIDDEN_KEYS.has(key)) throw new Error(`forbidden key "${key}"`);
    const current = out[key];
    out[key] = isObject(current) && isObject(value) ? deepMerge(current, value) : value;
  }
  return out;
}

/** Validates a dotted override path such as `killSwitches.samsung` (1 to 3 segments). */
export function parseOverrideKey(key: string): string[] | null {
  const segments = key.split('.');
  if (segments.length < 1 || segments.length > 3) return null;
  if (segments.some((s) => !SEGMENT_RE.test(s) || FORBIDDEN_KEYS.has(s))) return null;
  return segments;
}

function setPath(doc: JsonObject, segments: string[], value: Json): JsonObject {
  const [head, ...rest] = segments;
  if (head === undefined) return doc;
  const out: JsonObject = { ...doc };
  if (rest.length === 0) {
    out[head] = value;
  } else {
    const child = out[head];
    out[head] = setPath(isObject(child) ? child : {}, rest, value);
  }
  return out;
}

/**
 * Defaults merged with REMOTE_CONFIG_JSON (a partial document). Throws with a readable message
 * when the JSON is malformed or the result does not validate (config.ts turns that into a boot
 * error).
 */
export function buildBaseRemoteConfig(json: string | undefined): RemoteConfig {
  if (!json) return structuredClone(DEFAULT_REMOTE_CONFIG);
  let patch: unknown;
  try {
    patch = JSON.parse(json);
  } catch {
    throw new Error('must be valid JSON');
  }
  if (!isObject(patch)) throw new Error('must be a JSON object');
  if ('freeWindowHours' in patch) throw new Error('freeWindowHours comes from FREE_WINDOW_HOURS');
  const merged = deepMerge(structuredClone(DEFAULT_REMOTE_CONFIG) as unknown as JsonObject, patch);
  const result = RemoteConfigSchema.safeParse(merged);
  if (!result.success) {
    const issue = result.error.issues[0];
    throw new Error(`invalid value at ${issue?.path.join('.') || '(root)'}: ${issue?.message}`);
  }
  return result.data;
}

export interface ConfigOverride {
  platform: string;
  key: string;
  value: unknown;
}

/**
 * Applies overrides in order; one that breaks validation is skipped and reported through
 * `onSkip`, so a single bad row never takes the whole document down.
 */
export function applyOverrides(
  base: RemoteConfig,
  overrides: ConfigOverride[],
  onSkip: (override: ConfigOverride, reason: string) => void,
): RemoteConfig {
  let doc = base;
  for (const override of overrides) {
    const segments = parseOverrideKey(override.key);
    if (!segments) {
      onSkip(override, 'invalid key');
      continue;
    }
    const candidate = setPath(doc as unknown as JsonObject, segments, override.value as Json);
    const result = RemoteConfigSchema.safeParse(candidate);
    if (!result.success) {
      onSkip(override, result.error.issues[0]?.message ?? 'invalid value');
      continue;
    }
    doc = result.data;
  }
  return doc;
}

export type ConfigPlatform = 'ios' | 'android';

export interface ConfigResponse {
  body: string;
  etag: string;
}

/** Builds and caches the /v1/config document per platform. */
export class RemoteConfigService {
  readonly #cache = new Map<string, { response: ConfigResponse; expiresAt: number }>();

  constructor(private readonly ctx: Pick<Ctx, 'db' | 'config' | 'now' | 'log'>) {}

  async get(platform: ConfigPlatform | undefined): Promise<ConfigResponse> {
    const cacheKey = platform ?? '*';
    const now = this.ctx.now().getTime();
    const cached = this.#cache.get(cacheKey);
    if (cached && cached.expiresAt > now) return cached.response;

    const platforms = platform ? ['*', platform] : ['*'];
    const rows = await this.ctx.db
      .select({
        platform: configOverrides.platform,
        key: configOverrides.key,
        value: configOverrides.value,
      })
      .from(configOverrides)
      .where(inArray(configOverrides.platform, platforms as ('*' | 'ios' | 'android')[]))
      .orderBy(asc(configOverrides.key));
    // `*` rows first, then the platform's own rows (which therefore win).
    const ordered = [
      ...rows.filter((r) => r.platform === '*'),
      ...rows.filter((r) => r.platform !== '*'),
    ];
    const doc = applyOverrides(this.ctx.config.remoteConfig, ordered, (override, reason) => {
      this.ctx.log.error(
        { platform: override.platform, key: override.key, reason },
        'config override skipped',
      );
    });
    const body = JSON.stringify(servedRemoteConfig(doc, this.ctx.config.FREE_WINDOW_HOURS));
    const etag = `"${createHash('sha256').update(body).digest('base64url').slice(0, 27)}"`;
    const response = { body, etag };
    const ttlMs = this.ctx.config.REMOTE_CONFIG_CACHE_SECONDS * 1000;
    if (ttlMs > 0) this.#cache.set(cacheKey, { response, expiresAt: now + ttlMs });
    return response;
  }
}

/** RFC 9110 If-None-Match evaluation (weak comparison, `*` matches any current representation). */
export function ifNoneMatchHits(header: string | undefined, etag: string): boolean {
  if (!header) return false;
  if (header.trim() === '*') return true;
  const opaque = (tag: string) => tag.trim().replace(/^W\//, '');
  const current = opaque(etag);
  return header.split(',').some((tag) => opaque(tag) === current);
}
