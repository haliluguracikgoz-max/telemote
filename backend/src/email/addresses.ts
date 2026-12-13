/**
 * Address helpers for inbound mail. Values come from email headers in any form (`a@b`,
 * `Name <a@b>`, `<a@b>`), so parsing is defensive and never throws.
 */

/** Our domain: verified in Resend for sending and receiving (README, Email). */
export const SUPPORT_DOMAIN = 'telemote.help';

/** Mailboxes on SUPPORT_DOMAIN whose mail is forwarded to SUPPORT_FORWARD_TO. */
export const SUPPORT_MAILBOXES = ['support', 'postmaster', 'abuse'] as const;

const SUPPORT_ADDRESSES: ReadonlySet<string> = new Set(
  SUPPORT_MAILBOXES.map((mailbox) => `${mailbox}@${SUPPORT_DOMAIN}`),
);

/** RFC 5321 limit for a whole address. */
const MAX_ADDRESS_LENGTH = 320;
const ADDRESS_RE = /^[^\s@<>()[\]",;:\\]+@[^\s@<>()[\]",;:\\]+$/;

/** `a@b`, `Name <a@b>` or `<a@b>` -> `a@b` in lower case; null when it holds no single address. */
export function bareAddress(value: unknown): string | null {
  if (typeof value !== 'string' || value.length > 2 * MAX_ADDRESS_LENGTH) return null;
  const angle = /<([^<>]*)>\s*$/.exec(value);
  const candidate = (angle?.[1] ?? value).trim().toLowerCase();
  if (candidate.length > MAX_ADDRESS_LENGTH || !ADDRESS_RE.test(candidate)) return null;
  return candidate;
}

/** True for an address on SUPPORT_DOMAIN or one of its subdomains (any case). */
export function isOnSupportDomain(value: unknown): boolean {
  const address = bareAddress(value);
  if (!address) return false;
  const domain = address.slice(address.lastIndexOf('@') + 1);
  return domain === SUPPORT_DOMAIN || domain.endsWith(`.${SUPPORT_DOMAIN}`);
}

/** True when one of the values is support@, postmaster@ or abuse@ SUPPORT_DOMAIN (any case). */
export function includesSupportAddress(values: readonly unknown[]): boolean {
  return values.some((value) => {
    const address = bareAddress(value);
    return address !== null && SUPPORT_ADDRESSES.has(address);
  });
}
