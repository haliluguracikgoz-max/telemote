#!/usr/bin/env bash
# Regenerates the TEST-ONLY keys and certificates of the Android TV mock with OpenSSL.
# These keys are public test data: never use them, or anything signed by them, outside tests.
#
# Running this replaces every key with a new random one, which changes all derived test vectors:
# afterwards run `node tools/mock-tvs/androidtv/gen-fixtures.mjs` (it also rebuilds client-a.cert.pem
# from client-a.TEST-ONLY.key.pem with the Telemote certificate profile) and commit the results together.
#
# Usage (Git Bash on Windows, or any POSIX shell): bash tools/mock-tvs/androidtv/certs/generate.sh
set -euo pipefail
cd "$(dirname "$0")"
export MSYS_NO_PATHCONV=1 # keep -subj values intact in Git Bash

key() { # name bits exponent
  openssl genpkey -algorithm RSA -pkeyopt "rsa_keygen_bits:$2" -pkeyopt "rsa_keygen_pubexp:$3" -out "$1.TEST-ONLY.key.pem"
}

# Mock TV, NVIDIA SHIELD-style subject: CN=atvremote/<device>/<product>/<model>/<MAC> (MAC is a locally
# administered placeholder).
key server-a 2048 65537
openssl req -x509 -new -key server-a.TEST-ONLY.key.pem -sha256 -days 7305 \
  -subj '/CN=atvremote\/mocktv\/mocktv\/Telemote Mock TV\/02:00:00:00:00:01' -out server-a.cert.pem

# Mock TV, Nexus Player-style subject: dnQualifier=<device>/<product>/<model>, CN=atvremote/<MAC>.
key server-b 2048 65537
openssl req -x509 -new -key server-b.TEST-ONLY.key.pem -sha256 -days 7305 \
  -subj '/dnQualifier=mockplayer\/mockplayer\/Telemote Mock Player/CN=atvremote\/02:00:00:00:00:02' -out server-b.cert.pem

# Edge case for pairing-secret vectors: a 2044-bit modulus (odd number of hex digits, first byte below
# 0x10) and exponent 17 (even number of hex digits). Real TVs use 2048-bit keys with exponent 65537.
key edge-2044-e17 2044 17
openssl req -x509 -new -key edge-2044-e17.TEST-ONLY.key.pem -sha256 -days 7305 \
  -subj '/CN=atvremote\/edge\/edge\/Telemote Edge Key\/02:00:00:00:00:03' -out edge-2044-e17.cert.pem

# Fixed client identity with the Telemote profile. Only the key is made here; gen-fixtures.mjs builds
# client-a.cert.pem from it with lib/x509.mjs, the way the iOS app builds its certificate.
key client-a 2048 65537

# Client identity with the profile of tronikos/androidtvremote2 certificate_generator.py:
# CN + SAN DNS name, basicConstraints CA:TRUE pathlen:0 (not critical), serial 1000, 10 years, SHA-256.
key client-b 2048 65537
openssl req -x509 -new -key client-b.TEST-ONLY.key.pem -sha256 -days 3650 -set_serial 1000 \
  -subj '/CN=telemote-test' \
  -addext 'basicConstraints=CA:TRUE,pathlen:0' -addext 'subjectAltName=DNS:telemote-test' \
  -addext 'subjectKeyIdentifier=none' -addext 'authorityKeyIdentifier=none' \
  -out client-b.cert.pem
echo "done: run node tools/mock-tvs/androidtv/gen-fixtures.mjs next"
