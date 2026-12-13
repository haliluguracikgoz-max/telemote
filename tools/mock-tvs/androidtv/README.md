# Mock Android TV (Android TV Remote protocol v2)

A local stand-in for an Android TV / Google TV device, for developing and testing the Telemote
Android TV adapter without a TV. It speaks the same protocol as the TV's "Android TV Remote Service":
pairing on TLS port 6467 and remote control on TLS port 6466. Protocol notes and sources:
[`docs/protocols/androidtv.md`](../../../docs/protocols/androidtv.md).

Node.js 22 or newer, no npm packages (only `node:` built-ins). Protobuf encoding is hand-written and
reads its schema from [`shared/proto/androidtv/`](../../../shared/proto/androidtv/).
The certificates in [`certs/`](certs/) are TEST-ONLY.

## Run it

```sh
node tools/mock-tvs/androidtv/server.mjs
```

It listens on `127.0.0.1:6467` (pairing) and `127.0.0.1:6466` (remote) and prints
`READY {"host":..,"pairingPort":..,"remotePort":..,"serverSpkiSha256":..}`. When a client pairs it
prints `PAIRING CODE (test only): XXXXXX`, the code a real TV would show on screen.

From the iOS Simulator use the TV address `127.0.0.1` (the Simulator shares the Mac's network
stack). For a phone, run with `--host 0.0.0.0` and enter the computer's LAN address; only do that on a
network you trust. The mock does not advertise itself over mDNS, so add it by IP address.

Useful options (`--help` lists all): `--nonce beef` (fixed code), `--state paired.json` (remember
paired clients across restarts), `--features 631` (announce no VOICE), `--volume-max 0` (TV reports no
volume), `--ping-interval 1000`, `--lenient` (accept keys outside the TV key table and stale IME
counters), `--cert server-b`.

Commands typed while it runs:

| Command | Effect |
| --- | --- |
| `status` | print TV state, paired clients and sessions |
| `power on` / `power off` | change power; sends `remote_start` |
| `volume <n>` / `mute` | change volume; sends `remote_set_volume_level` |
| `app <package>` | change the foreground app; sends `remote_ime_key_inject` |
| `text [label]` | focus a text field (keyboard opens); sends key inject with counters |
| `hide-text` | close the keyboard |
| `error` | send a `remote_error` |
| `drop` | close every remote connection (TV restart, Wi-Fi loss) |
| `unpair` | forget all paired clients (like clearing the Remote Service storage) |
| `quit` | stop |

## What it simulates

- Pairing state machine: `PairingRequest` -> ack, `Options` -> options (HEXADECIMAL, 6 digits),
  `Configuration` -> ack and code on the console, `Secret` -> `SecretAck` (echo of alpha) or
  `STATUS_BAD_SECRET`. Wrong order or undecodable messages get `STATUS_ERROR`. The client certificate
  is requested but not validated, like on TVs.
- Remote port: only clients paired before are accepted; others fail the TLS handshake (with TLS 1.3
  the client sees a completed handshake followed by a close).
- Session: `remote_configure` (features 639 and device info), a second `remote_configure` with only
  the features, empty `remote_set_active`, then `remote_start`, volume report and current app. A ping
  every 5 s; after 3 unanswered pings the mock closes the connection.
- Keys: only the 68 key codes of AOSP `TvKeys.h` are accepted (others are dropped, as on TVs).
  `POWER` toggles power, volume keys change volume, `HOME` returns to the launcher, `SEARCH` opens a
  voice session when VOICE is active, otherwise a search field.
- Text input: edits must carry `ime_counter` = `app_info.counter` and `field_counter` = the latest
  `counter_field`; edits with other counters are ignored silently. Accepted text is inserted at the
  cursor and echoed with `remote_ime_show_request` and a new `counter_field`. Right after a field gets
  focus the mock also sends a `remote_ime_batch_edit` with the misleading counters TVs send.
- App links: `market://launch?id=<package>` and a few known deep links change the current app;
  unknown links do nothing.
- Voice: `remote_voice_begin` after `SEARCH`, then it counts audio, warns about chunks that are not
  20480 bytes, reports end of speech (`remote_voice_payload` with only the session id) after 3 s of
  audio, and reports a session ended before that as cancelled.

Mock choices (real TV behaviour unknown, see the doc's open questions): `STATUS_ERROR` for a
`protocol_version` other than 2; closing the connection on an undecodable remote message; ignoring
messages before set-active, unsupported messages and keys with direction `UNKNOWN_DIRECTION`.

## Tests and fixtures

```sh
node tools/mock-tvs/androidtv/selftest.mjs        # end-to-end: fixtures, pairing, control, fuzz (about 3 s)
python tools/mock-tvs/androidtv/crosscheck_secret.py  # independent check of the secret vectors
node tools/mock-tvs/androidtv/gen-fixtures.mjs    # regenerate shared/protocol-fixtures/androidtv
node tools/mock-tvs/androidtv/gen-fixtures.mjs --check
```

The self-test runs only on `127.0.0.1` with ephemeral ports. It checks that every fixture decodes,
re-encodes and frames as recorded, recomputes the pairing secrets, rebuilds the client certificate
byte for byte, pairs over TLS and compares every byte sent and received with the fixtures, then
exercises keys, long press, power, volume, text input, app links, voice, unpaired clients, TOFU
pinning, ping timeouts, malformed frames and persisted pairings.

## Files

| Path | Purpose |
| --- | --- |
| `server.mjs` | command-line mock TV |
| `selftest.mjs` | end-to-end self-test |
| `gen-fixtures.mjs` | writes `shared/protocol-fixtures/androidtv/**` and `certs/client-a.cert.pem` |
| `crosscheck_secret.py` | pairing secret recomputed with Python's standard library (tronikos algorithm) |
| `lib/proto-schema.mjs` | minimal `.proto` parser |
| `lib/protobuf.mjs` | strict protobuf binary codec |
| `lib/framing.mjs` | varint length-prefix framing with size limits |
| `lib/pairing-secret.mjs` | pairing code and secret |
| `lib/x509.mjs` | DER builder for the client certificate, small DER reader |
| `lib/protocol.mjs` | schema, constants (features, TV key table), message builders |
| `lib/mock-tv.mjs` | the mock TV |
| `lib/client.mjs` | reference client (model of the iOS adapter's behaviour) |
| `certs/` | TEST-ONLY keys and certificates |
