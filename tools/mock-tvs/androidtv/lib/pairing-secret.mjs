// Android TV Remote v2 pairing secret.
//
//   alpha = SHA-256( client_modulus || client_exponent || server_modulus || server_exponent || nonce )
//
// RSA modulus and exponent are minimal unsigned big-endian byte strings (no DER sign byte; 65537 is
// 01 00 01). The TV shows a 6-digit hexadecimal code: code[0..2] is the check byte (= alpha[0]) and
// code[2..6] is the 2-byte nonce. The client recomputes alpha from the nonce, refuses the code locally
// when alpha[0] differs from the check byte (typo), and otherwise sends alpha as Secret.secret.
//
// Cross-checked against tronikos/androidtvremote2 pairing.py (int.to_bytes of n and e, then
// bytes.fromhex(code[2:]); alpha[0] compared with int(code[0:2], 16)) and the AOSP
// google-tv-pairing-protocol PoloChallengeResponse.getAlpha (leading zero bytes removed from n and e).
import crypto from 'node:crypto';
import { rsaPublicKeyFromSpki, parseCertificate } from './x509.mjs';

export class PairingCodeError extends Error {
  constructor(code, message) {
    super(message);
    this.code = code;
  }
}

function stripLeadingZeros(buf) {
  let i = 0;
  while (i < buf.length - 1 && buf[i] === 0) i++;
  return Buffer.from(buf.subarray(i));
}

/** Modulus and exponent of the RSA key in a DER certificate, via Node's X.509 parser (JWK export). */
export function rsaPublicNumbersFromCertificate(certDer) {
  const cert = new crypto.X509Certificate(certDer);
  if (cert.publicKey.asymmetricKeyType !== 'rsa') throw new Error('certificate key is not RSA');
  const jwk = cert.publicKey.export({ format: 'jwk' });
  return {
    modulus: stripLeadingZeros(Buffer.from(jwk.n, 'base64url')),
    exponent: stripLeadingZeros(Buffer.from(jwk.e, 'base64url')),
  };
}

/** Same as rsaPublicNumbersFromCertificate, but with the independent DER reader in x509.mjs. */
export function rsaPublicNumbersFromCertificateDer(certDer) {
  return rsaPublicKeyFromSpki(parseCertificate(certDer).spki);
}

/** alpha for a nonce (both sides compute this). */
export function computeAlpha({ clientCertDer, serverCertDer, nonce }) {
  if (!Buffer.isBuffer(nonce) || nonce.length !== 2) throw new Error('nonce must be 2 bytes');
  const c = rsaPublicNumbersFromCertificate(clientCertDer);
  const s = rsaPublicNumbersFromCertificate(serverCertDer);
  return crypto.createHash('sha256')
    .update(c.modulus).update(c.exponent)
    .update(s.modulus).update(s.exponent)
    .update(nonce)
    .digest();
}

/** TV side: the code to display for a nonce. Upper-case hex, as TVs show it. */
export function codeForNonce({ clientCertDer, serverCertDer, nonce }) {
  const alpha = computeAlpha({ clientCertDer, serverCertDer, nonce });
  return { code: Buffer.concat([alpha.subarray(0, 1), nonce]).toString('hex').toUpperCase(), alpha };
}

/** Parses a code typed by the user. Accepts either case; rejects anything but 6 hex digits. */
export function parseCode(code) {
  if (typeof code !== 'string' || code.length !== 6) throw new PairingCodeError('bad_length', 'the code has 6 characters');
  if (!/^[0-9a-fA-F]{6}$/.test(code)) throw new PairingCodeError('not_hex', 'the code has only 0-9 and A-F');
  return { checkByte: parseInt(code.slice(0, 2), 16), nonce: Buffer.from(code.slice(2), 'hex') };
}

/**
 * Client side: the secret for a typed code.
 * Throws PairingCodeError('check_byte_mismatch') when the code cannot be right (send nothing then).
 */
export function secretForCode({ clientCertDer, serverCertDer, code }) {
  const { checkByte, nonce } = parseCode(code);
  const alpha = computeAlpha({ clientCertDer, serverCertDer, nonce });
  if (alpha[0] !== checkByte) {
    throw new PairingCodeError('check_byte_mismatch', 'the code does not match this TV (check byte)');
  }
  return { secret: alpha, nonce, checkByte };
}

/**
 * The hex-string algorithm of kud/androidtv-remote (src/pairing/pairing-manager.ts), reproduced to
 * document its bug. It takes Node's getCertificate()/getPeerCertificate() fields (modulus as a hex
 * string, exponent as "0x10001"), prepends "0" to the exponent digits and parses with
 * Buffer.from(hex, 'hex'), which silently drops the last nibble of an odd-length string. The result is
 * right only when the modulus has an even number of hex digits and the exponent an odd number
 * (2048-bit keys with exponent 65537 qualify). louis49/androidtv-remote builds the same strings and
 * parses them with crypto-js Hex.parse, which mishandles odd lengths too.
 */
export function hexStringStyleSecret({ clientCert, serverCert, code }) {
  const clientModulus = Buffer.from(clientCert.modulus, 'hex');
  const clientExponent = Buffer.from(`0${clientCert.exponent.slice(2)}`, 'hex');
  const serverModulus = Buffer.from(serverCert.modulus, 'hex');
  const serverExponent = Buffer.from(`0${serverCert.exponent.slice(2)}`, 'hex');
  const nonce = Buffer.from(code.slice(2), 'hex');
  return crypto.createHash('sha256')
    .update(clientModulus).update(clientExponent)
    .update(serverModulus).update(serverExponent)
    .update(nonce)
    .digest();
}
