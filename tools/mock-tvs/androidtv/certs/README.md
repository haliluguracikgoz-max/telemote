# TEST-ONLY keys and certificates

Everything in this folder is public test data for the Android TV mock and the fixtures. The private
keys are committed on purpose. Never use them, or anything signed with them, outside tests, and never
ship them in the app.

| Files | What | Made by |
| --- | --- | --- |
| `server-a.*` | Mock TV identity, SHIELD-style subject `CN=atvremote/mocktv/mocktv/Telemote Mock TV/02:00:00:00:00:01` (default of `server.mjs`) | `generate.sh` (OpenSSL) |
| `server-b.*` | Mock TV identity, Nexus Player-style subject `dnQualifier=mockplayer/mockplayer/Telemote Mock Player, CN=atvremote/02:00:00:00:00:02` | `generate.sh` |
| `edge-2044-e17.*` | 2044-bit key with exponent 17, only for pairing-secret edge vectors | `generate.sh` |
| `client-a.*` | Fixed client identity with the Telemote certificate profile (no extensions, CN=Telemote) | key: `generate.sh`; certificate: `gen-fixtures.mjs` with `lib/x509.mjs` |
| `client-b.*` | Client identity with the tronikos/androidtvremote2 profile (SAN, basicConstraints CA:TRUE pathlen 0, serial 1000) | `generate.sh` |

The MAC addresses are locally administered placeholders (`02:00:00:00:00:0x`).

`.cer`, `.p12` and `.p8` files are git-ignored in this repository, so everything here is PEM:
`*.cert.pem` (X.509) and `*.TEST-ONLY.key.pem` (PKCS#8, unencrypted).

To replace the keys: `bash tools/mock-tvs/androidtv/certs/generate.sh`, then
`node tools/mock-tvs/androidtv/gen-fixtures.mjs` (all vectors and frames that depend on the keys
change), then `node tools/mock-tvs/androidtv/selftest.mjs`. Commit everything together.

Secret scanners may flag the `BEGIN PRIVATE KEY` blocks; they are test keys and can be allow-listed
by path (`tools/mock-tvs/androidtv/certs/`).
