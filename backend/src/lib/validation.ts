import { z } from 'zod';

import { isLocale, type Locale } from '../email/templates';

const emailSchema = z.email();

/** Trimmed, lower-cased address, or null when it is not a plausible email address. */
export function normalizeEmail(input: unknown): string | null {
  if (typeof input !== 'string') return null;
  const email = input.trim().toLowerCase();
  if (email.length < 3 || email.length > 254) return null;
  return emailSchema.safeParse(email).success ? email : null;
}

/**
 * `en|fr|es|tr|ar`; region subtags are accepted ("tr-TR", "fr_CA") and anything else falls back
 * to English instead of failing the request.
 */
export function normalizeLocale(input: unknown): Locale {
  if (typeof input !== 'string') return 'en';
  const primary = input.trim().toLowerCase().split(/[-_]/)[0] ?? '';
  return isLocale(primary) ? primary : 'en';
}

/** Codes may be pasted with spaces or hyphens ("123 456", "123-456"). */
export function normalizeCode(input: unknown): string | null {
  if (typeof input !== 'string') return null;
  const code = input.replace(/[\s-]/g, '');
  return code.length > 0 && code.length <= 32 ? code : null;
}

/** Request bodies are parsed leniently: anything that is not a JSON object counts as `{}`. */
export function asObject(body: unknown): Record<string, unknown> {
  return typeof body === 'object' && body !== null && !Array.isArray(body)
    ? (body as Record<string, unknown>)
    : {};
}
