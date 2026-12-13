# TEST-ONLY TLS certificate for the LG mock TV

`mock-tv.cert.pem` and `mock-tv.TEST-ONLY.key.pem` exist only so the mock TV can serve `wss://` on loopback or
a development network. They are **not** LG certificates, they protect nothing, and the private key
is public on purpose (it is committed). Never use them outside tests, never install the certificate
as trusted anywhere, and never reuse the key.

Real LG TVs serve a fleet-wide LG certificate (`CN=LGE TV SSG`, see
[`docs/protocols/lg.md`](../../../../docs/protocols/lg.md) section 3.2); Telemote pins whatever
certificate a TV presents on first use (TOFU), so the mock's certificate exercises the same code path.

Generated with OpenSSL (Git for Windows build) on 2026-12-13:

```sh
openssl req -x509 -newkey rsa:2048 -sha256 -days 3650 -noenc \
  -keyout mock-tv.TEST-ONLY.key.pem -out mock-tv.cert.pem \
  -subj "/CN=Telemote mock LG TV (TEST ONLY - not an LG certificate)" \
  -addext "subjectAltName=IP:127.0.0.1,IP:::1,DNS:localhost"
```

- Subject: `CN=Telemote mock LG TV (TEST ONLY - not an LG certificate)`
- Valid: 2026-12-13 to 2036-12-10
- SHA-256 fingerprint:
  `CE:6C:29:AA:64:E8:6B:80:1B:F4:CC:AE:C8:7C:4F:55:94:EF:C4:25:3C:AE:74:E7:AC:75:F6:39:5E:6C:28:A3`

The self-test checks that the mock serves exactly this certificate. To replace it, run the command
above in this folder, update the fingerprint here, and rerun `node tools/mock-tvs/lg/selftest.mjs`.
A secret scanner may flag `mock-tv.TEST-ONLY.key.pem`: it is intentional, public test material (the
Samsung mock does the same). Node cannot create X.509 certificates without a dependency, so the pair
is committed instead of being generated at test time.
