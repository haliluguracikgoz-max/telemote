/**
 * ISO 8601 UTC without fractional seconds ("2026-12-13T10:00:00Z"): Foundation's default
 * `JSONDecoder.DateDecodingStrategy.iso8601` rejects fractional seconds.
 */
export function isoSeconds(date: Date): string {
  return date.toISOString().replace(/\.\d{3}Z$/, 'Z');
}

export const SECOND_MS = 1_000;
export const MINUTE_MS = 60 * SECOND_MS;
export const HOUR_MS = 60 * MINUTE_MS;
export const DAY_MS = 24 * HOUR_MS;

export function addSeconds(date: Date, seconds: number): Date {
  return new Date(date.getTime() + seconds * SECOND_MS);
}
