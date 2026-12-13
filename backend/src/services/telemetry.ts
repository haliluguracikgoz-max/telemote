/**
 * Consented analytics events (POST /v1/events) and MetricKit diagnostics (POST /v1/diagnostics);
 * docs/API.md, "Analytics and diagnostics".
 *
 * Nothing stored here is linked to a person. The routes take a signed-in app only to keep
 * strangers out: no user id, session, IP address or device identifier is stored or logged. The
 * apps never send IP or MAC addresses, device or network names, or TV identifiers (spec §12); as
 * a safety net the server refuses events whose properties name or look like such an identifier,
 * and masks email, IP and MAC addresses in diagnostics.
 */
import { isIPv6 } from 'node:net';

import { z } from 'zod';

import type { Ctx } from '../context';
import { analyticsEvents, diagnosticReports } from '../db/schema';
import { isLocale } from '../email/templates';
import { DAY_MS } from '../lib/time';

export const MAX_EVENTS_PER_REQUEST = 100;
export const MAX_EVENT_PROPERTIES = 20;
/** Events dated more than 30 days before the server clock or more than a day after it are refused. */
export const EVENT_MAX_AGE_MS = 30 * DAY_MS;
export const EVENT_MAX_AHEAD_MS = DAY_MS;
/** Maintenance deletes events a year after they arrived and diagnostics after 90 days. */
export const ANALYTICS_EVENT_RETENTION_DAYS = 365;
export const DIAGNOSTIC_REPORT_RETENTION_DAYS = 90;
/**
 * Containers nested deeper than this in a diagnostics payload are replaced with "[truncated]".
 * A MetricKit call stack nests two levels per frame, so this keeps about 500 frames.
 */
export const DIAGNOSTIC_MAX_DEPTH = 1024;
export const DIAGNOSTIC_KINDS = ['metrickit_diagnostic', 'metrickit_metric'] as const;

/** The app build that sends, the same for events and diagnostics. */
const ClientSchema = z.object({
  platform: z.enum(['ios', 'android']),
  appVersion: z.string().regex(/^\d{1,4}(\.\d{1,4}){0,2}$/, 'must look like 1.2.3'),
  build: z
    .string()
    .regex(/^[0-9A-Za-z.]{1,16}$/, 'must be 1 to 16 letters, digits or dots')
    .nullish(),
  osVersion: z
    .string()
    .regex(/^\d{1,4}(\.\d{1,4}){0,3}$/, 'must look like 26.1')
    .nullish(),
  /** Any language tag; stored only when its language is one of the app's. */
  locale: z.string().max(35).nullish(),
  environment: z.enum(['production', 'beta', 'development']).nullish(),
});

type Client = z.infer<typeof ClientSchema>;

const EventsRequestSchema = z.object({
  client: ClientSchema,
  // Each event is checked on its own: a bad one is refused without failing the others.
  events: z.array(z.unknown()).min(1).max(MAX_EVENTS_PER_REQUEST),
});

const DiagnosticsRequestSchema = z.object({
  client: ClientSchema,
  kind: z.enum(DIAGNOSTIC_KINDS),
  payload: z
    .record(z.string(), z.unknown())
    .refine((payload) => Object.keys(payload).length > 0, 'must not be empty'),
});

/** The columns every stored row takes from `client`. */
function clientColumns(client: Client) {
  return {
    platform: client.platform,
    appVersion: client.appVersion,
    build: client.build ?? null,
    osVersion: client.osVersion ?? null,
    environment: client.environment ?? null,
  };
}

/** The language of `client.locale` when it is one of the app's (`tr-TR` -> `tr`), else null. */
function languageOf(client: Client): string | null {
  const language = client.locale?.trim().toLowerCase().split(/[-_]/)[0] ?? '';
  return isLocale(language) ? language : null;
}

// --- Analytics events ---------------------------------------------------------------------

const EVENT_NAME_RE = /^[a-z][a-z0-9_]{0,63}$/;
const PROPERTY_KEY_RE = /^[a-z][a-z0-9_]{0,39}$/;
const PROPERTY_TEXT_RE = /^[A-Za-z0-9._-]{1,64}$/;
const EVENT_TIME_RE = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,9})?(Z|[+-]\d{2}:\d{2})$/;
const IPV4_VALUE_RE = /^\d{1,3}(\.\d{1,3}){3}$/;
const HEX_RE = /^[0-9a-f]+$/i;

/** Key segments (split on `_`) that name a personal or device identifier. */
const IDENTIFIER_KEY_SEGMENTS = new Set([
  'ip',
  'ipv4',
  'ipv6',
  'mac',
  'ssid',
  'bssid',
  'email',
  'phone',
  'address',
  'serial',
  'udid',
  'uuid',
  'idfa',
  'idfv',
  'imei',
  'token',
  'password',
  'hostname',
  'lat',
  'lng',
  'lon',
  'latitude',
  'longitude',
]);
/** `<owner>_name` and `<owner>_id` keys, such as `device_name`, `tv_id` or `user_id`. */
const OWNER_SEGMENTS = new Set([
  'user',
  'account',
  'device',
  'tv',
  'network',
  'wifi',
  'host',
  'person',
]);
const NAME_OR_ID_SEGMENTS = new Set(['name', 'id']);

export function keyNamesIdentifier(key: string): boolean {
  const parts = key.split('_');
  return parts.some(
    (part, i) =>
      IDENTIFIER_KEY_SEGMENTS.has(part) ||
      (OWNER_SEGMENTS.has(part) && NAME_OR_ID_SEGMENTS.has(parts[i + 1] ?? '')),
  );
}

/**
 * An IPv4 address, or 12 or more hex digits once `-`, `.` and `_` are removed: a MAC address, a
 * UUID, a serial number or a hash.
 */
export function valueLooksLikeIdentifier(text: string): boolean {
  if (IPV4_VALUE_RE.test(text)) return true;
  const compact = text.replace(/[-._]/g, '');
  return compact.length >= 12 && HEX_RE.test(compact);
}

export type EventRejection = 'name' | 'time' | 'properties' | 'identifier';

type PropertyValue = boolean | number | string;

interface CheckedEvent {
  name: string;
  occurredAt: Date;
  properties: Record<string, PropertyValue>;
}

function checkProperties(
  raw: unknown,
): { properties: Record<string, PropertyValue> } | { rejection: EventRejection } {
  if (raw === undefined || raw === null) return { properties: {} };
  if (typeof raw !== 'object' || Array.isArray(raw)) return { rejection: 'properties' };
  const entries = Object.entries(raw);
  if (entries.length > MAX_EVENT_PROPERTIES) return { rejection: 'properties' };
  const properties: Record<string, PropertyValue> = {};
  for (const [key, value] of entries) {
    if (!PROPERTY_KEY_RE.test(key)) return { rejection: 'properties' };
    if (keyNamesIdentifier(key)) return { rejection: 'identifier' };
    if (typeof value === 'boolean' || (typeof value === 'number' && Number.isFinite(value))) {
      properties[key] = value;
    } else if (typeof value === 'string' && PROPERTY_TEXT_RE.test(value)) {
      if (valueLooksLikeIdentifier(value)) return { rejection: 'identifier' };
      properties[key] = value;
    } else {
      return { rejection: 'properties' };
    }
  }
  return { properties };
}

/** One event of a batch, or why it is refused. */
export function checkEvent(
  raw: unknown,
  now: Date,
): { event: CheckedEvent } | { rejection: EventRejection } {
  if (typeof raw !== 'object' || raw === null || Array.isArray(raw)) return { rejection: 'name' };
  const { name, at, properties } = raw as Record<string, unknown>;
  if (typeof name !== 'string' || !EVENT_NAME_RE.test(name)) return { rejection: 'name' };
  const time = typeof at === 'string' && EVENT_TIME_RE.test(at) ? Date.parse(at) : Number.NaN;
  const nowMs = now.getTime();
  if (!(time >= nowMs - EVENT_MAX_AGE_MS && time <= nowMs + EVENT_MAX_AHEAD_MS)) {
    return { rejection: 'time' };
  }
  const checked = checkProperties(properties);
  if ('rejection' in checked) return checked;
  return { event: { name, occurredAt: new Date(time), properties: checked.properties } };
}

export interface EventsResult {
  accepted: number;
  rejected: number;
}

/**
 * Stores the valid events of a batch and counts the refused ones (never stored). A malformed
 * envelope throws a ZodError, which answers 400.
 */
export async function storeEvents(ctx: Ctx, body: unknown): Promise<EventsResult> {
  const request = EventsRequestSchema.parse(body);
  const now = ctx.now();
  const client = { ...clientColumns(request.client), locale: languageOf(request.client) };
  const rows: (typeof analyticsEvents.$inferInsert)[] = [];
  const reasons: Partial<Record<EventRejection, number>> = {};
  for (const raw of request.events) {
    const result = checkEvent(raw, now);
    if ('rejection' in result) {
      reasons[result.rejection] = (reasons[result.rejection] ?? 0) + 1;
    } else {
      rows.push({ ...client, ...result.event, receivedAt: now });
    }
  }
  if (rows.length > 0) await ctx.db.insert(analyticsEvents).values(rows);
  const result = { accepted: rows.length, rejected: request.events.length - rows.length };
  // Refused events point to an app bug; only counts and reasons are logged, never content.
  if (result.rejected > 0) ctx.log.warn({ ...result, reasons }, 'analytics events rejected');
  return result;
}

// --- Diagnostics --------------------------------------------------------------------------

type Json = null | boolean | number | string | Json[] | { [key: string]: Json };

// A payload is up to 1 MiB of client text, so every mask must take linear time. The patterns
// below match a bounded number of characters from any start, so their backtracking is bounded.
// Email addresses and tokens have no length bound, so scanners find them: a regex such as
// /[^@]+@/ backtracks quadratically over a long run without "@" (minutes for 1 MiB on Node 22).
const IPV4_IN_TEXT =
  /(?<![\d.])(?:(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)\.){3}(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)(?![\d.])/g;
const MAC_IN_TEXT = /(?<![\w:.-])[0-9a-f]{2}([:-])[0-9a-f]{2}(?:\1[0-9a-f]{2}){4}(?![\w:.-])/gi;
const DOTTED_MAC_IN_TEXT = /(?<![\w.])[0-9a-f]{4}\.[0-9a-f]{4}\.[0-9a-f]{4}(?![\w.])/gi;
/** Candidates only: a match is masked when Node reads it as an IPv6 address (not "10:00:00"). */
const IPV6_IN_TEXT = /(?<![\w:.])(?:[0-9a-f]{0,4}:){2,7}[0-9a-f]{0,4}(?![\w:])/gi;
/** NUL and unpaired surrogates, which Postgres refuses in jsonb. */
const UNSTORABLE_TEXT = /\u0000|[\ud800-\udbff](?![\udc00-\udfff])|(?<![\ud800-\udbff])[\udc00-\udfff]/g;
/** A character that cannot be part of an email address in text: `\s` and @ " ' < > ( ) [ ]. */
const EMAIL_STOP = /[\s@"'<>()[\]]/;

/** Masks parts of a text: the new text and how many parts it replaced. */
export type TextMask = (text: string) => { text: string; count: number };

function patternMask(
  pattern: RegExp,
  label: string,
  confirm?: (match: string) => boolean,
): TextMask {
  return (text) => {
    let count = 0;
    const masked = text.replace(pattern, (match) => {
      if (confirm && !confirm(match)) return match;
      count += 1;
      return label;
    });
    return { text: masked, count };
  };
}

/** Replaces the ranges [start, end) of a text, in order and not overlapping, with a label. */
function replaceRanges(text: string, ranges: readonly [number, number][], label: string) {
  const parts: string[] = [];
  let copied = 0;
  for (const [start, end] of ranges) {
    parts.push(text.slice(copied, start), label);
    copied = end;
  }
  parts.push(text.slice(copied));
  return { text: parts.join(''), count: ranges.length };
}

/**
 * Email addresses, as /[^\s@"'<>()[\]]+@[^\s@"'<>()[\]]+\.[^\s@"'<>()[\]]+/g finds them, in one
 * pass: around each "@", the run of address characters on its left (never reaching into the
 * previous match) and on its right, which must hold a "." with a character on each side. A
 * character is read at most twice: right of one "@" and left of the next.
 */
export const maskEmails: TextMask = (text) => {
  const ranges: [number, number][] = [];
  let floor = 0;
  for (let at = text.indexOf('@'); at !== -1; at = text.indexOf('@', at + 1)) {
    let start = at;
    while (start > floor && !EMAIL_STOP.test(text.charAt(start - 1))) start -= 1;
    let end = at + 1;
    let dot = -1; // the first "." with a character between it and the "@"
    while (end < text.length && !EMAIL_STOP.test(text.charAt(end))) {
      if (dot === -1 && end > at + 1 && text.charAt(end) === '.') dot = end;
      end += 1;
    }
    if (start < at && dot !== -1 && dot < end - 1) {
      ranges.push([start, end]);
      floor = end;
    }
  }
  return replaceRanges(text, ranges, '[email]');
};

/** `\w`: an ASCII letter, digit or underscore. */
const isWordChar = (code: number): boolean =>
  (code >= 48 && code <= 57) || (code >= 65 && code <= 90) || (code >= 97 && code <= 122) || code === 95;

/** Where the run of token characters (`[\w-]`) that starts at `from` ends. */
function tokenRunEnd(text: string, from: number): number {
  let end = from;
  while (end < text.length) {
    const code = text.charCodeAt(end);
    if (!isWordChar(code) && code !== 45) break;
    end += 1;
  }
  return end;
}

/**
 * JSON Web Tokens, as /\beyJ[\w-]+\.[\w-]+\.[\w-]+/g finds them, in linear time. After a failed
 * candidate the search goes on from the end of its first segment: a later "eyJ" inside that
 * segment ends at the same place, so it fails the same way.
 */
export const maskTokens: TextMask = (text) => {
  const ranges: [number, number][] = [];
  let at = text.indexOf('eyJ');
  while (at !== -1) {
    if (at > 0 && isWordChar(text.charCodeAt(at - 1))) {
      at = text.indexOf('eyJ', at + 1);
      continue;
    }
    const first = tokenRunEnd(text, at + 3);
    let end = -1;
    if (first > at + 3 && text.charAt(first) === '.') {
      const second = tokenRunEnd(text, first + 1);
      if (second > first + 1 && text.charAt(second) === '.') {
        const third = tokenRunEnd(text, second + 1);
        if (third > second + 1) end = third;
      }
    }
    if (end !== -1) ranges.push([at, end]);
    at = text.indexOf('eyJ', end !== -1 ? end : first);
  }
  return replaceRanges(text, ranges, '[token]');
};

const TEXT_MASKS: readonly TextMask[] = [
  maskEmails,
  patternMask(IPV4_IN_TEXT, '[ip]'),
  patternMask(MAC_IN_TEXT, '[mac]'),
  patternMask(DOTTED_MAC_IN_TEXT, '[mac]'),
  patternMask(IPV6_IN_TEXT, '[ip]', isIPv6),
  maskTokens,
];

export interface SanitizedPayload {
  payload: Record<string, Json>;
  /** Email, IP and MAC addresses and tokens replaced in keys and string values. */
  masked: number;
  /** Containers below DIAGNOSTIC_MAX_DEPTH replaced with "[truncated]". */
  truncated: number;
}

/**
 * A copy of a diagnostics payload that Postgres can store and that holds no email, IP or MAC
 * address. Walks without recursion and masks text in linear time, so no nesting depth or text
 * length can stall it.
 */
export function sanitizeDiagnosticPayload(input: Record<string, unknown>): SanitizedPayload {
  let masked = 0;
  let truncated = 0;
  const clean = (text: string): string => {
    let out = text.replace(UNSTORABLE_TEXT, (match) => (match === '\u0000' ? '' : '�'));
    for (const mask of TEXT_MASKS) {
      const result = mask(out);
      out = result.text;
      masked += result.count;
    }
    return out;
  };

  const root: Record<string, Json> = {};
  type Container = Record<string, unknown> | unknown[];
  const work: { source: Container; target: Record<string, Json> | Json[]; depth: number }[] = [
    { source: input, target: root, depth: 1 },
  ];
  const copy = (value: unknown, depth: number): Json => {
    if (typeof value === 'string') return clean(value);
    if (typeof value === 'number') return Number.isFinite(value) ? value : null;
    if (typeof value === 'boolean' || value === null) return value;
    if (typeof value !== 'object') return null;
    if (depth + 1 > DIAGNOSTIC_MAX_DEPTH) {
      truncated += 1;
      return '[truncated]';
    }
    const target: Record<string, Json> | Json[] = Array.isArray(value) ? [] : {};
    work.push({ source: value as Container, target, depth: depth + 1 });
    return target;
  };
  for (let item = work.pop(); item !== undefined; item = work.pop()) {
    const { source, target, depth } = item;
    if (Array.isArray(source)) {
      const list = target as Json[];
      for (const value of source) list.push(copy(value, depth));
    } else {
      const object = target as Record<string, Json>;
      for (const [key, value] of Object.entries(source)) {
        const name = clean(key);
        // The JSON parser already refuses __proto__; never let a cleaned key set a prototype.
        if (name === '__proto__') continue;
        object[name] = copy(value, depth);
      }
    }
  }
  return { payload: root, masked, truncated };
}

/** Stores one diagnostics payload. A malformed request throws a ZodError, which answers 400. */
export async function storeDiagnostics(ctx: Ctx, body: unknown): Promise<void> {
  const request = DiagnosticsRequestSchema.parse(body);
  const { payload, masked, truncated } = sanitizeDiagnosticPayload(request.payload);
  await ctx.db.insert(diagnosticReports).values({
    ...clientColumns(request.client),
    kind: request.kind,
    receivedAt: ctx.now(),
    payload,
  });
  ctx.log.info({ kind: request.kind, masked, truncated }, 'diagnostics stored');
}
