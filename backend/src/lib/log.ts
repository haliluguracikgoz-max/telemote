import type { FastifyServerOptions } from 'fastify';

/**
 * Logs never contain email addresses, codes or tokens (docs/API.md). Request logs carry the
 * request id, method, route pattern and status only; errors go through `safeError`.
 */

const EMAIL_RE = /[^\s@"'<>()[\]]+@[^\s@"'<>()[\]]+\.[^\s@"'<>()[\]]+/g;
const JWT_RE = /\beyJ[\w-]+\.[\w-]+\.[\w-]+/g;
const LONG_TOKEN_RE = /\b[\w-]{32,}\b/g;
const DIGITS_RE = /\b\d{6}\b/g;

/** Removes anything that looks like an email address, a token or a 6-digit code. */
export function redact(text: string): string {
  return text
    .replace(EMAIL_RE, '[email]')
    .replace(JWT_RE, '[jwt]')
    .replace(LONG_TOKEN_RE, '[token]')
    .replace(DIGITS_RE, '[digits]');
}

const PG_FIELDS = ['code', 'constraint', 'table', 'column', 'routine', 'severity'] as const;

export interface SafeErrorRecord {
  [key: string]: unknown;
  type: string;
  message: string;
  stack: string;
}

/**
 * Error serializer that cannot leak personal data: drizzle's DrizzleQueryError message embeds
 * the query parameters (emails, hashes), and pg's `detail` echoes key values, so only the
 * underlying driver message (redacted) and a few pg diagnostic fields are kept.
 */
export function safeError(err: unknown): SafeErrorRecord {
  if (!(err instanceof Error)) return { type: typeof err, message: '', stack: '' };
  const isQueryError =
    typeof (err as { query?: unknown }).query === 'string' &&
    Array.isArray((err as { params?: unknown }).params);
  const cause = (err as { cause?: unknown }).cause;
  const base = isQueryError ? (cause instanceof Error ? cause : null) : err;
  const out: SafeErrorRecord = {
    type: err.name,
    message: base ? redact(base.message).slice(0, 500) : '',
    // Frames only: the first stack line repeats the (unredacted) message.
    stack: !isQueryError && err.stack ? err.stack.split('\n').slice(1, 8).join('\n') : '',
  };
  if (base) {
    if (base !== err) out.causeType = base.name;
    for (const field of PG_FIELDS) {
      const value = (base as unknown as Record<string, unknown>)[field];
      if (typeof value === 'string') out[field] = value;
    }
  }
  return out;
}

interface SerializableRequest {
  id: string;
  method: string;
  url: string;
  routeOptions?: { url?: string };
}

/** Railway reads `level` as a string severity: debug, info, warn or error. */
const RAILWAY_LEVELS: Record<string, string> = { trace: 'debug', fatal: 'error' };

/** Pino options for Fastify: no IPs, no headers, no bodies, no query strings. */
export function loggerOptions(level: string): FastifyServerOptions['logger'] {
  return {
    level,
    formatters: { level: (label: string) => ({ level: RAILWAY_LEVELS[label] ?? label }) },
    redact: { paths: ['req.headers', 'headers', 'authorization'], remove: true },
    serializers: {
      req: (req: SerializableRequest) => ({
        id: req.id,
        method: req.method,
        route: req.routeOptions?.url ?? redact(req.url.split('?')[0] ?? ''),
      }),
      res: (res: { statusCode: number }) => ({ statusCode: res.statusCode }),
      err: safeError,
    },
  };
}
