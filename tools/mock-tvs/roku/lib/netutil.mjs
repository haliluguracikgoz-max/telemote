// Network helpers for the Roku mock. Node >= 22, no dependencies.
import net from 'node:net';
import os from 'node:os';

/** True when `host` is an IPv4 or IPv6 literal (no brackets, no port). */
export function isIpLiteral(host) {
  return net.isIP(host) !== 0;
}

/**
 * Extracts the host part of a Host header value: "192.168.1.50:8060" -> "192.168.1.50",
 * "[fe80::1]:8060" -> "fe80::1", "roku.local" -> "roku.local".
 */
export function hostFromHostHeader(value) {
  const v = String(value).trim();
  if (v.startsWith('[')) {
    const end = v.indexOf(']');
    return end > 0 ? v.slice(1, end) : v;
  }
  const first = v.indexOf(':');
  const last = v.lastIndexOf(':');
  if (first !== -1 && first === last) return v.slice(0, first);
  return v;
}

function stripMapped(address) {
  const a = String(address ?? '');
  return a.toLowerCase().startsWith('::ffff:') && net.isIPv4(a.slice(7)) ? a.slice(7) : a;
}

/**
 * Loopback, RFC 1918, link-local (169.254/16, fe80::/10) and ULA (fc00::/7) addresses.
 * Roku's "Enabled" setting only answers requests from the local network (see docs/protocols/roku.md).
 */
export function isPrivateAddress(address) {
  const a = stripMapped(address);
  if (net.isIPv4(a)) {
    const [b0, b1] = a.split('.').map(Number);
    return (
      b0 === 10 ||
      b0 === 127 ||
      (b0 === 172 && b1 >= 16 && b1 <= 31) ||
      (b0 === 192 && b1 === 168) ||
      (b0 === 169 && b1 === 254)
    );
  }
  if (net.isIPv6(a)) {
    const lower = a.toLowerCase();
    if (lower === '::1') return true;
    const firstHextet = parseInt(lower.split(':')[0] || '0', 16);
    return (firstHextet & 0xffc0) === 0xfe80 || (firstHextet & 0xfe00) === 0xfc00;
  }
  return false;
}

function ipv4ToInt(a) {
  return a.split('.').reduce((acc, part) => ((acc << 8) | Number(part)) >>> 0, 0);
}

/**
 * Picks the local IPv4 address that shares a subnet with `remote`, for the SSDP LOCATION header
 * when the mock listens on 0.0.0.0. Falls back to the first external IPv4, then 127.0.0.1.
 */
export function pickLocalAddressFor(remote) {
  const r = stripMapped(remote);
  if (!net.isIPv4(r) || r.startsWith('127.')) return '127.0.0.1';
  const remoteInt = ipv4ToInt(r);
  let fallback = null;
  for (const entries of Object.values(os.networkInterfaces())) {
    for (const entry of entries ?? []) {
      if (entry.family !== 'IPv4' && entry.family !== 4) continue;
      if (entry.internal) continue;
      fallback ??= entry.address;
      const mask = ipv4ToInt(entry.netmask);
      if ((ipv4ToInt(entry.address) & mask) === (remoteInt & mask)) return entry.address;
    }
  }
  return fallback ?? '127.0.0.1';
}

/** First non-internal IPv4 address of this machine, or 127.0.0.1. */
export function firstExternalIPv4() {
  for (const entries of Object.values(os.networkInterfaces())) {
    for (const entry of entries ?? []) {
      if ((entry.family === 'IPv4' || entry.family === 4) && !entry.internal) return entry.address;
    }
  }
  return '127.0.0.1';
}
