# TEST-ONLY certificate for the mock Samsung TV

Everything in this folder is public test data. The private key is committed on purpose so that the
mock can serve TLS on port 8002 without any setup. Never use this key or certificate outside tests,
never trust it anywhere, and never ship it in the app.

| File | What |
| --- | --- |
| `mock-tv.cert.pem` | Self-signed X.509 certificate, RSA 2048, SHA-256 |
| `mock-tv.TEST-ONLY.key.pem` | Its private key (PKCS#8, unencrypted) |
| `generate.sh` | Makes a new pair with OpenSSL |

Like a real TV, the certificate is self-signed with the subject common name `SmartViewSDK`, so a
client cannot validate it through a CA and has to pin it on first use (TOFU, docs §7). Other fields
make the test origin obvious:

| Field | Value |
| --- | --- |
| Subject / issuer | `CN=SmartViewSDK, O=Telemote test fixture, OU=TEST ONLY - mock Samsung TV` |
| Subject alternative name | `IP:127.0.0.1` |
| Validity | 2026-12-13 to 2036-12-10 |
| Serial | `3BA296214E0772AE50586DED8258DE97E7734B51` |
| SHA-256 of the certificate (DER) | `f81879a0ef9a39bd2050a2acf9218915ee499d810206aa0acadb4b815fa22869` |
| SHA-256 of the public key (SPKI DER), base64 | `GaYj0UVYZMMeFHrHSaz7hdkVboljWpAm8MqaJ1k5+wY=` |

Real Samsung certificates differ (issuer, key, validity; some TVs present an expired or weak
certificate, see docs §7): an adapter must pin whatever the TV presents, never these values.

To replace the pair (for example before 2036):

```bash
bash tools/mock-tvs/samsung/certs/generate.sh
```

Then update the table above and run `node tools/mock-tvs/samsung/selftest.mjs`; the self-test reads
the pin from the certificate file, so no code change is needed.

`.cer`, `.p12` and `.p8` files are git-ignored in this repository, which is why both files are PEM.
Secret scanners may flag the `BEGIN PRIVATE KEY` block: it is a test key and can be allow-listed by
path (`tools/mock-tvs/samsung/certs/`).
