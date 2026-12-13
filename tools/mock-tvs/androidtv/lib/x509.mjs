// Minimal DER/X.509 support without dependencies:
//  - buildClientCertificate(): the Telemote client certificate profile (self-signed, X.509 v3, no
//    extensions, RSA + SHA-256 PKCS#1 v1.5). This mirrors what the iOS app does with Security.framework:
//    take the PKCS#1 RSAPublicKey of a generated key, wrap it in SubjectPublicKeyInfo, build the
//    TBSCertificate by hand, sign it, and wrap it as a Certificate.
//  - parseCertificate() / rsaPublicKeyFromSpki(): an independent DER reader used to cross-check
//    Node's own certificate parsing when computing pairing secrets.
import crypto from 'node:crypto';

// ---------------------------------------------------------------- DER writer

export function derLength(length) {
  if (length < 0x80) return Buffer.from([length]);
  const bytes = [];
  for (let v = length; v > 0; v = Math.floor(v / 256)) bytes.unshift(v & 0xff);
  return Buffer.from([0x80 | bytes.length, ...bytes]);
}

export function tlv(tag, ...contents) {
  const body = Buffer.concat(contents);
  return Buffer.concat([Buffer.from([tag]), derLength(body.length), body]);
}

export const seq = (...items) => tlv(0x30, ...items);
export const set = (...items) => tlv(0x31, ...items);
export const nullValue = () => Buffer.from([0x05, 0x00]);

/** DER INTEGER from an unsigned big-endian magnitude (adds a 0x00 sign byte when needed). */
export function derUnsignedInteger(magnitude) {
  let m = Buffer.from(magnitude);
  let i = 0;
  while (i < m.length - 1 && m[i] === 0) i++;
  m = m.subarray(i);
  if (m.length === 0) m = Buffer.from([0]);
  if (m[0] & 0x80) m = Buffer.concat([Buffer.from([0]), m]);
  return tlv(0x02, m);
}

export function derSmallInteger(n) {
  if (!Number.isInteger(n) || n < 0 || n > 0x7fffffff) throw new Error('derSmallInteger: out of range');
  const bytes = [];
  let v = n;
  do { bytes.unshift(v & 0xff); v = Math.floor(v / 256); } while (v > 0);
  return derUnsignedInteger(Buffer.from(bytes));
}

export function derOid(dotted) {
  const arcs = dotted.split('.').map((a) => BigInt(a));
  const out = [Number(arcs[0] * 40n + arcs[1])];
  for (const arc of arcs.slice(2)) {
    const chunk = [];
    let v = arc;
    do { chunk.unshift(Number(v & 0x7fn)); v >>= 7n; } while (v > 0n);
    for (let i = 0; i < chunk.length - 1; i++) chunk[i] |= 0x80;
    out.push(...chunk);
  }
  return tlv(0x06, Buffer.from(out));
}

export const derUtf8String = (s) => tlv(0x0c, Buffer.from(s, 'utf8'));
export const derBitString = (bytes) => tlv(0x03, Buffer.from([0x00]), bytes);

/** RFC 5280 4.1.2.5: UTCTime for 1950-2049, GeneralizedTime otherwise; always UTC, seconds, "Z". */
export function derTime(date) {
  const year = date.getUTCFullYear();
  const p = (n, w = 2) => String(n).padStart(w, '0');
  const rest = `${p(date.getUTCMonth() + 1)}${p(date.getUTCDate())}${p(date.getUTCHours())}${p(date.getUTCMinutes())}${p(date.getUTCSeconds())}Z`;
  if (year >= 1950 && year <= 2049) return tlv(0x17, Buffer.from(`${p(year % 100)}${rest}`, 'ascii'));
  return tlv(0x18, Buffer.from(`${p(year, 4)}${rest}`, 'ascii'));
}

export const OID = Object.freeze({
  rsaEncryption: '1.2.840.113549.1.1.1',
  sha256WithRSAEncryption: '1.2.840.113549.1.1.11',
  commonName: '2.5.4.3',
  dnQualifier: '2.5.4.46',
});

/** Name with a single CN attribute (UTF8String). */
export function derNameCN(commonName) {
  return seq(set(seq(derOid(OID.commonName), derUtf8String(commonName))));
}

/** SubjectPublicKeyInfo for an RSA key, built from its PKCS#1 RSAPublicKey DER. */
export function spkiFromPkcs1RsaPublicKey(pkcs1Der) {
  return seq(seq(derOid(OID.rsaEncryption), nullValue()), derBitString(pkcs1Der));
}

/**
 * Builds the Telemote client certificate.
 * @param {object} p
 * @param {crypto.KeyObject} p.privateKey RSA private key (2048-bit in the app)
 * @param {string} p.commonName subject and issuer CN
 * @param {Buffer} p.serialNumber unsigned big-endian serial (the app uses 16 random bytes, top bit cleared)
 * @param {Date} p.notBefore
 * @param {Date} p.notAfter
 * @returns {{der: Buffer, pem: string, tbs: Buffer, signature: Buffer, spki: Buffer, pkcs1PublicKey: Buffer}}
 */
export function buildClientCertificate({ privateKey, commonName, serialNumber, notBefore, notAfter }) {
  if (privateKey.asymmetricKeyType !== 'rsa') throw new Error('RSA key required');
  if (serialNumber.length === 0 || serialNumber.length > 20) throw new Error('serial must be 1-20 bytes');
  const publicKey = crypto.createPublicKey(privateKey);
  const pkcs1PublicKey = publicKey.export({ type: 'pkcs1', format: 'der' });
  const spki = spkiFromPkcs1RsaPublicKey(pkcs1PublicKey);
  // Cross-check the hand-built SubjectPublicKeyInfo against Node's encoder.
  if (!spki.equals(publicKey.export({ type: 'spki', format: 'der' }))) throw new Error('SPKI mismatch');
  const algorithm = seq(derOid(OID.sha256WithRSAEncryption), nullValue());
  const name = derNameCN(commonName);
  const tbs = seq(
    tlv(0xa0, derSmallInteger(2)), // [0] EXPLICIT Version: v3
    derUnsignedInteger(serialNumber),
    algorithm,
    name, // issuer
    seq(derTime(notBefore), derTime(notAfter)),
    name, // subject
    spki,
  );
  const signature = crypto.sign('sha256', tbs, { key: privateKey, padding: crypto.constants.RSA_PKCS1_PADDING });
  const der = seq(tbs, algorithm, derBitString(signature));
  return { der, pem: derToPem(der), tbs, signature, spki, pkcs1PublicKey };
}

export function derToPem(der, label = 'CERTIFICATE') {
  const b64 = der.toString('base64').match(/.{1,64}/g).join('\n');
  return `-----BEGIN ${label}-----\n${b64}\n-----END ${label}-----\n`;
}

export function pemToDer(pem, label = 'CERTIFICATE') {
  const m = new RegExp(`-----BEGIN ${label}-----([A-Za-z0-9+/=\\s]+)-----END ${label}-----`).exec(pem);
  if (!m) throw new Error(`no ${label} block found`);
  return Buffer.from(m[1].replace(/\s+/g, ''), 'base64');
}

// ---------------------------------------------------------------- DER reader

export class DerError extends Error {}

/** Reads one TLV at offset. Returns { tag, start (of value), end, headerLength }. Definite lengths only. */
export function readTlv(buf, offset = 0, limit = buf.length) {
  if (offset + 2 > limit) throw new DerError('truncated TLV header');
  const tag = buf[offset];
  if ((tag & 0x1f) === 0x1f) throw new DerError('multi-byte tags are not supported');
  let len = buf[offset + 1];
  let headerLength = 2;
  if (len & 0x80) {
    const n = len & 0x7f;
    if (n === 0 || n > 4) throw new DerError('unsupported length encoding');
    if (offset + 2 + n > limit) throw new DerError('truncated length');
    len = 0;
    for (let i = 0; i < n; i++) len = len * 256 + buf[offset + 2 + i];
    if (len < 0x80 || (n > 1 && buf[offset + 2] === 0)) throw new DerError('non-minimal DER length');
    headerLength = 2 + n;
  }
  const start = offset + headerLength;
  const end = start + len;
  if (end > limit) throw new DerError('value runs past the end');
  return { tag, start, end, headerLength };
}

/** Children of a constructed TLV. */
export function readChildren(buf, node) {
  const out = [];
  let p = node.start;
  while (p < node.end) {
    const child = readTlv(buf, p, node.end);
    out.push(child);
    p = child.end;
  }
  return out;
}

function decodeOid(bytes) {
  const arcs = [];
  let v = 0n;
  for (let i = 0; i < bytes.length; i++) {
    v = (v << 7n) | BigInt(bytes[i] & 0x7f);
    if ((bytes[i] & 0x80) === 0) {
      if (arcs.length === 0) {
        const first = v < 80n ? v / 40n : 2n;
        arcs.push(first, v - first * 40n);
      } else arcs.push(v);
      v = 0n;
    }
  }
  return arcs.join('.');
}

/** Unsigned magnitude of a DER INTEGER value (strips the sign byte). Throws on negative values. */
export function integerMagnitude(bytes) {
  if (bytes.length === 0) throw new DerError('empty INTEGER');
  if (bytes[0] & 0x80) throw new DerError('negative INTEGER');
  let i = 0;
  while (i < bytes.length - 1 && bytes[i] === 0) i++;
  return Buffer.from(bytes.subarray(i));
}

function readName(buf, node) {
  const parts = [];
  for (const rdn of readChildren(buf, node)) {
    for (const atv of readChildren(buf, rdn)) {
      const [oid, value] = readChildren(buf, atv);
      parts.push({ oid: decodeOid(buf.subarray(oid.start, oid.end)), value: buf.subarray(value.start, value.end).toString('utf8') });
    }
  }
  return parts;
}

/** Splits a SubjectPublicKeyInfo of an RSA key into modulus and exponent (minimal unsigned bytes). */
export function rsaPublicKeyFromSpki(spkiDer) {
  const root = readTlv(spkiDer, 0);
  const [alg, bits] = readChildren(spkiDer, root);
  const [oid] = readChildren(spkiDer, alg);
  if (decodeOid(spkiDer.subarray(oid.start, oid.end)) !== OID.rsaEncryption) throw new DerError('not an RSA key');
  if (bits.tag !== 0x03 || spkiDer[bits.start] !== 0) throw new DerError('bad BIT STRING');
  const pkcs1 = spkiDer.subarray(bits.start + 1, bits.end);
  const rsaSeq = readTlv(pkcs1, 0);
  const [n, e] = readChildren(pkcs1, rsaSeq);
  if (n.tag !== 0x02 || e.tag !== 0x02) throw new DerError('bad RSAPublicKey');
  return { modulus: integerMagnitude(pkcs1.subarray(n.start, n.end)), exponent: integerMagnitude(pkcs1.subarray(e.start, e.end)) };
}

/** Parses the fields of an X.509 certificate needed by the tests. */
export function parseCertificate(der) {
  const root = readTlv(der, 0);
  if (root.end !== der.length) throw new DerError('trailing bytes after certificate');
  const [tbsNode, sigAlgNode, sigNode] = readChildren(der, root);
  let fields = readChildren(der, tbsNode);
  let version = 1;
  if (fields[0].tag === 0xa0) {
    const [v] = readChildren(der, fields[0]);
    version = der[v.end - 1] + 1;
    fields = fields.slice(1);
  }
  const [serial, sigAlg, issuer, validity, subject, spki, ...rest] = fields;
  const [nb, na] = readChildren(der, validity);
  const time = (node) => der.subarray(node.start, node.end).toString('ascii');
  const [sigOid] = readChildren(der, sigAlgNode);
  return {
    tbs: der.subarray(tbsNode.start - tbsNode.headerLength, tbsNode.end),
    version,
    serialNumber: integerMagnitude(der.subarray(serial.start, serial.end)),
    tbsSignatureAlgorithm: decodeOid(der.subarray(readChildren(der, sigAlg)[0].start, readChildren(der, sigAlg)[0].end)),
    issuer: readName(der, issuer),
    notBefore: time(nb),
    notAfter: time(na),
    subject: readName(der, subject),
    spki: der.subarray(spki.start - spki.headerLength, spki.end),
    hasExtensions: rest.some((n) => n.tag === 0xa3),
    signatureAlgorithm: decodeOid(der.subarray(sigOid.start, sigOid.end)),
    signature: der.subarray(sigNode.start + 1, sigNode.end),
  };
}
