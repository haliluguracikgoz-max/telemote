// Builders for the generated (large) cases in fuzz-payloads.json and fuzz-frames.json, plus small
// helpers shared by the mock and the self-test. The same rules are documented in
// shared/protocol-fixtures/samsung/README.md so other platforms can rebuild identical bytes.

const UTF8 = new TextDecoder('utf-8', { fatal: true });
// Keeps a leading U+FEFF, like the Swift decoder of base64 text.
const UTF8_KEEP_BOM = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true });

/**
 * Payload spec: { totalBytes?, parts: [{ text, times? } | { text, fill: true }] }.
 * Parts are concatenated in order; a `times` part repeats its text; the single `fill` part repeats
 * its text as many whole times as fit into `totalBytes` minus the UTF-8 size of the other parts.
 */
export function buildPayload(spec) {
  const parts = Array.isArray(spec?.parts) ? spec.parts : [];
  const fixedBytes = parts
    .filter((p) => !p.fill)
    .reduce((sum, p) => sum + Buffer.byteLength(p.text, 'utf8') * (p.times ?? 1), 0);
  return parts
    .map((p) => {
      if (p.fill) {
        const unit = Buffer.byteLength(p.text, 'utf8');
        const count = Math.max(0, Math.floor(((spec.totalBytes ?? 0) - fixedBytes) / unit));
        return p.text.repeat(count);
      }
      return p.text.repeat(p.times ?? 1);
    })
    .join('');
}

/** Frame spec: { parts: [{ hex, times? }] } -> Buffer (raw bytes on the wire). */
export function buildFrameBytes(spec) {
  const parts = Array.isArray(spec?.parts) ? spec.parts : [];
  return Buffer.concat(parts.map((p) => {
    const one = hexToBuffer(p.hex);
    const times = p.times ?? 1;
    return times === 1 ? one : Buffer.concat(Array.from({ length: times }, () => one));
  }));
}

export function hexToBuffer(hex) {
  const clean = String(hex).replace(/\s+/g, '');
  if (!/^(?:[0-9a-fA-F]{2})*$/.test(clean)) throw new Error(`invalid hex string: ${hex}`);
  return Buffer.from(clean, 'hex');
}

/** Strict, canonical base64 (standard alphabet, padded) holding UTF-8 text; null when invalid. */
export function decodeBase64Utf8(value) {
  if (typeof value !== 'string') return null;
  if (!/^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$/.test(value)) return null;
  const bytes = Buffer.from(value, 'base64');
  // Canonical only: the unused bits of the last group are zero, so re-encoding gives the same text.
  if (bytes.toString('base64') !== value) return null;
  try {
    return UTF8_KEEP_BOM.decode(bytes);
  } catch {
    return null;
  }
}

export function encodeBase64Utf8(text) {
  return Buffer.from(String(text), 'utf8').toString('base64');
}

/** Accepts aa:bb:cc:dd:ee:ff, aa-bb-cc-dd-ee-ff or aabbccddeeff; null for anything else. */
export function parseMac(value) {
  if (typeof value !== 'string') return null;
  const m = /^([0-9a-f]{2})([:-]?)([0-9a-f]{2})\2([0-9a-f]{2})\2([0-9a-f]{2})\2([0-9a-f]{2})\2([0-9a-f]{2})$/i.exec(value.trim());
  if (!m) return null;
  const bytes = Buffer.from([m[1], m[3], m[4], m[5], m[6], m[7]].map((h) => parseInt(h, 16)));
  if (bytes.every((b) => b === 0x00) || bytes.every((b) => b === 0xff)) return null;
  return bytes;
}

/** Wake-on-LAN magic packet: 6 x 0xFF, then the MAC 16 times (102 bytes). */
export function buildMagicPacket(mac) {
  const bytes = parseMac(mac);
  if (!bytes) throw new Error(`invalid MAC address: ${mac}`);
  return Buffer.concat([Buffer.alloc(6, 0xff), ...Array.from({ length: 16 }, () => bytes)]);
}

export function isMagicPacketFor(packet, mac) {
  const bytes = parseMac(mac);
  if (!bytes || !Buffer.isBuffer(packet) || packet.length < 102) return false;
  for (let i = 0; i < 6; i++) if (packet[i] !== 0xff) return false;
  for (let r = 0; r < 16; r++) {
    if (!packet.subarray(6 + r * 6, 12 + r * 6).equals(bytes)) return false;
  }
  return true;
}

/** Recursively sorts object keys (the TV serialises keys in ASCII order); drops undefined. */
export function sortKeys(value) {
  if (Array.isArray(value)) return value.map(sortKeys);
  if (value === null || typeof value !== 'object') return value;
  const out = {};
  for (const key of Object.keys(value).sort()) {
    if (value[key] !== undefined) out[key] = sortKeys(value[key]);
  }
  return out;
}

export function isPlainObject(value) {
  return value !== null && typeof value === 'object' && !Array.isArray(value);
}
