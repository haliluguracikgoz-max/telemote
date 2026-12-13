#!/usr/bin/env python3
# Parts of this file are adapted from tronikos/androidtvremote2, src/androidtvremote2/pairing.py at
# commit 387de891bd7d0cacf44ede7841470db153c53009:
# https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/pairing.py
# Copyright tronikos/androidtvremote2. Apache License 2.0, http://www.apache.org/licenses/LICENSE-2.0
# Adapted: _int_to_bytes (L37-L39, here int_to_bytes) and the secret and check-byte computation
# (L120-L130, here secret_for_code). Changed for Telemote: the RSA numbers come from this file's own
# DER reader instead of the cryptography package, errors are CodeError with the fixtures' error names
# instead of InvalidAuth, and names are shorter. The rest of the file is Telemote's own.
"""Independent cross-check of the Android TV pairing-secret test vectors.

Reads shared/protocol-fixtures/androidtv/pairing-secret-vectors.json, extracts the RSA modulus and
exponent of every embedded certificate with its own small DER reader (no Node code, no third-party
packages), and computes the secret the way tronikos/androidtvremote2 pairing.py does:

    h = sha256(); h.update(_int_to_bytes(client_modulus)); h.update(_int_to_bytes(client_exponent))
    h.update(_int_to_bytes(server_modulus)); h.update(_int_to_bytes(server_exponent))
    h.update(bytes.fromhex(pairing_code[2:]))
    reject if h.digest()[0] != int(pairing_code[0:2], 16)

with _int_to_bytes(v) = v.to_bytes((v.bit_length() + 7) // 8, "big").

Usage: python tools/mock-tvs/androidtv/crosscheck_secret.py   (Python 3.8+, standard library only)
"""

import base64
import hashlib
import json
import pathlib
import sys

VECTORS = (pathlib.Path(__file__).resolve().parents[3]
           / "shared" / "protocol-fixtures" / "androidtv" / "pairing-secret-vectors.json")
RSA_ENCRYPTION_OID = bytes.fromhex("2a864886f70d010101")


def read_tlv(buf, pos):
    """Return (tag, value_start, value_end) of the DER TLV at pos."""
    tag = buf[pos]
    length = buf[pos + 1]
    pos += 2
    if length & 0x80:
        n = length & 0x7F
        if n == 0 or n > 4:
            raise ValueError("unsupported DER length")
        length = int.from_bytes(buf[pos:pos + n], "big")
        pos += n
    end = pos + length
    if end > len(buf):
        raise ValueError("DER value runs past the end")
    return tag, pos, end


def children(buf, start, end):
    out = []
    pos = start
    while pos < end:
        tag, vs, ve = read_tlv(buf, pos)
        out.append((tag, vs, ve))
        pos = ve
    return out


def rsa_numbers(cert_der):
    """(modulus, exponent) as Python ints, read from Certificate.tbsCertificate.subjectPublicKeyInfo."""
    _, cs, ce = read_tlv(cert_der, 0)
    tbs = children(cert_der, cs, ce)[0]
    fields = children(cert_der, tbs[1], tbs[2])
    if fields[0][0] == 0xA0:  # [0] EXPLICIT version
        fields = fields[1:]
    spki = fields[5]  # serial, signature, issuer, validity, subject, subjectPublicKeyInfo
    alg, bits = children(cert_der, spki[1], spki[2])
    oid = children(cert_der, alg[1], alg[2])[0]
    if cert_der[oid[1]:oid[2]] != RSA_ENCRYPTION_OID:
        raise ValueError("not an RSA key")
    if bits[0] != 0x03 or cert_der[bits[1]] != 0:
        raise ValueError("bad BIT STRING")
    pkcs1 = cert_der[bits[1] + 1:bits[2]]
    _, ps, pe = read_tlv(pkcs1, 0)
    n, e = children(pkcs1, ps, pe)
    return int.from_bytes(pkcs1[n[1]:n[2]], "big"), int.from_bytes(pkcs1[e[1]:e[2]], "big")


def int_to_bytes(val):
    return val.to_bytes((val.bit_length() + 7) // 8, "big")


class CodeError(Exception):
    pass


def secret_for_code(client_der, server_der, code):
    if not code or len(code) != 6:
        raise CodeError("bad_length")
    try:
        bytes.fromhex(code)
    except ValueError as exc:
        raise CodeError("not_hex") from exc
    cn, ce = rsa_numbers(client_der)
    sn, se = rsa_numbers(server_der)
    h = hashlib.sha256()
    h.update(int_to_bytes(cn))
    h.update(int_to_bytes(ce))
    h.update(int_to_bytes(sn))
    h.update(int_to_bytes(se))
    h.update(bytes.fromhex(code[2:]))
    digest = h.digest()
    if digest[0] != int(code[0:2], 16):
        raise CodeError("check_byte_mismatch")
    return digest


def main():
    data = json.loads(VECTORS.read_text(encoding="utf-8"))
    failures = 0
    certs = {}
    for v in data["vectors"]:
        client_der = base64.b64decode(v["client_certificate_der_base64"])
        server_der = base64.b64decode(v["server_certificate_der_base64"])
        certs[v["client_certificate"]] = client_der
        certs[v["server_certificate"]] = server_der
        cn, ce = rsa_numbers(client_der)
        sn, se = rsa_numbers(server_der)
        checks = {
            "client_modulus_hex": int_to_bytes(cn).hex(),
            "client_exponent_hex": int_to_bytes(ce).hex(),
            "server_modulus_hex": int_to_bytes(sn).hex(),
            "server_exponent_hex": int_to_bytes(se).hex(),
            "secret_hex": secret_for_code(client_der, server_der, v["code"]).hex(),
        }
        for key, got in checks.items():
            if got != v[key]:
                failures += 1
                print(f"FAIL {v['id']}: {key} differs\n  python: {got}\n  vector: {v[key]}")
        print(f"ok   {v['id']}: code {v['code']} -> {checks['secret_hex'][:16]}...")
    for ic in data["invalid_codes"]:
        names = ic.get("certificates", ["client-a", "server-a"])
        try:
            secret_for_code(certs[names[0]], certs[names[1]], ic["code"])
            failures += 1
            print(f"FAIL invalid code {ic['code']!r} was accepted")
        except CodeError as err:
            if str(err) != ic["error"]:
                failures += 1
                print(f"FAIL invalid code {ic['code']!r}: python says {err}, vector says {ic['error']}")
            else:
                print(f"ok   invalid code {ic['code']!r} -> {err}")
    if failures:
        print(f"{failures} failure(s)")
        return 1
    print("all pairing-secret vectors agree with the independent Python implementation")
    return 0


if __name__ == "__main__":
    sys.exit(main())
