import { createHash, createHmac, randomBytes, randomInt, timingSafeEqual } from 'node:crypto';

export function sha256Hex(value: string): string {
  return createHash('sha256').update(value).digest('hex');
}

/** Uniformly random 6-digit code (leading zeros allowed). */
export function newLoginCode(): string {
  return randomInt(0, 1_000_000).toString().padStart(6, '0');
}

/** Opaque refresh token: 256 random bits, base64url (43 characters). */
export function newRefreshToken(): string {
  return randomBytes(32).toString('base64url');
}

/** Constant-time comparison of two strings of any length (compares SHA-256 digests). */
export function safeEqual(a: string, b: string): boolean {
  const ha = createHash('sha256').update(a).digest();
  const hb = createHash('sha256').update(b).digest();
  return timingSafeEqual(ha, hb);
}

/** Constant-time comparison of two hex digests. */
function hexEqual(a: string, b: string): boolean {
  const ba = Buffer.from(a, 'hex');
  const bb = Buffer.from(b, 'hex');
  return ba.length === bb.length && ba.length > 0 && timingSafeEqual(ba, bb);
}

/**
 * Server-side keys. The HMAC key is domain-separated by prefix so one secret serves the code
 * hashes and the email / IP hashes used for lookups and rate limits.
 */
export class Secrets {
  readonly jwtKey: Uint8Array;
  readonly #hmacKey: Buffer;

  constructor(jwtSecret: string, codeHmacSecret: string) {
    this.jwtKey = new TextEncoder().encode(jwtSecret);
    this.#hmacKey = Buffer.from(codeHmacSecret, 'utf8');
  }

  #hmac(value: string): string {
    return createHmac('sha256', this.#hmacKey).update(value).digest('hex');
  }

  emailHash(normalizedEmail: string): string {
    return this.#hmac(`email:${normalizedEmail}`);
  }

  ipHash(ip: string): string {
    return this.#hmac(`ip:${ip}`);
  }

  /**
   * Key of a deleted account's free-window marker (ADR 0003). Its own purpose prefix, so it never
   * equals the login-code hash of the same address.
   */
  deletedAccountHash(normalizedEmail: string): string {
    return this.#hmac(`deleted-account:${normalizedEmail}`);
  }

  codeHash(codeId: string, code: string): string {
    return this.#hmac(`code:${codeId}:${code}`);
  }

  codeMatches(codeId: string, code: string, storedHash: string): boolean {
    return hexEqual(this.codeHash(codeId, code), storedHash);
  }
}
