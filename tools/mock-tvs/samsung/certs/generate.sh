#!/usr/bin/env bash
# Makes a new TEST-ONLY certificate and key for the mock Samsung TV (see README.md).
# Needs OpenSSL 1.1.1 or newer (Git for Windows ships one).
set -euo pipefail

cd "$(dirname "$0")"
# Git Bash on Windows would rewrite the leading "/" of -subj into a path.
export MSYS_NO_PATHCONV=1

openssl req -x509 -newkey rsa:2048 -sha256 -days 3650 -nodes \
  -keyout mock-tv.TEST-ONLY.key.pem -out mock-tv.cert.pem \
  -subj "/CN=SmartViewSDK/O=Telemote test fixture/OU=TEST ONLY - mock Samsung TV" \
  -addext "subjectAltName=IP:127.0.0.1" \
  -addext "basicConstraints=critical,CA:FALSE" \
  -addext "keyUsage=critical,digitalSignature,keyEncipherment" \
  -addext "extendedKeyUsage=serverAuth"

openssl x509 -in mock-tv.cert.pem -noout -subject -serial -dates
node -e "
const { X509Certificate, createHash } = require('node:crypto');
const cert = new X509Certificate(require('node:fs').readFileSync('mock-tv.cert.pem'));
console.log('sha256 (DER):  ' + createHash('sha256').update(cert.raw).digest('hex'));
console.log('spki sha256:   ' + createHash('sha256').update(cert.publicKey.export({ type: 'spki', format: 'der' })).digest('base64'));
"
