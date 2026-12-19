# Android TV / Google TV: Android TV Remote protocol v2

Owner: androidtv brand session. Last checked: 2026-12-13.

**Status:** checked against the reference implementations and the published captures listed in §1.
Telemote has **not** tested this on a real TV yet. Our mock TV (`tools/mock-tvs/androidtv/`) implements
what is written here, so tests against it show that our code matches this document, not how TVs behave.

Related files:
- Schemas: [`shared/proto/androidtv/`](../../shared/proto/androidtv/)
- Fixtures: [`shared/protocol-fixtures/androidtv/`](../../shared/protocol-fixtures/androidtv/)
- Mock TV, self-test, fixture generator and secret cross-check: [`tools/mock-tvs/androidtv/`](../../tools/mock-tvs/androidtv/)

**How evidence is marked.** Every claim links to its source. Code links point to the commits pinned
in §1.
- *Verified*: two independent sources agree, or a source agrees with a byte capture from a real device.
- *Single source*: one implementation or one user report.
- *Unverified*: our own inference, or an open question. These are collected in §15.

## 0. Summary for the adapter

1. **Find the TV.** Browse `_androidtvremote2._tcp`, or let the user enter an IP address. The TV's
   identity is its server certificate (pinned after pairing), not its IP address and not its
   mDNS name. (§3, §9)
2. **Client identity.** Create one RSA-2048 key and self-signed certificate per install and keep
   them in the Keychain. The TV remembers this certificate. A new certificate means pairing again. (§5)
3. **Pairing** runs over TLS on port 6467 and needs the client certificate. Any server certificate is
   accepted at this stage. The messages are:
   1. `PairingRequest`
   2. `Options`
   3. `Configuration`
   4. the TV shows a 6-hex-digit code
   5. `Secret`
   6. `SecretAck`

   The first byte of the code is a check byte: verify it locally before sending, so a typo is caught
   on the phone. (§6)
4. **Control** runs over TLS on port 6466 with the same client certificate.
   1. Answer every `remote_configure`.
   2. Answer `remote_set_active`.
   3. Treat the session as ready at the first `remote_start`.
   4. Answer every ping with its `val1`.
   5. Then send keys, text and app links. (§7)
5. **What the TV reports.** Volume, power and the current app come from the TV, unasked. Volume
   changes and power toggling are done with keys. (§7.7)
6. **Capabilities** are the intersection of our feature bits and the TV's. Show a control only when
   its feature is active:

   | Feature | Controls |
   | --- | --- |
   | KEY | keys |
   | IME | keyboard, current app |
   | APP_LINK | app launcher |
   | VOLUME | volume level display |
   | POWER | power state |
   | VOICE | not used in v1: Telemote never offers it (§8) |

   (§7.2)
7. **Reconnecting.** Retry quickly with backoff. A paired TV stays paired until the user removes it
   (issue #21): only a TLS alert from the TV, which rejects our certificate, means it forgot us, and
   then Telemote reports "pairing required". A slow TV, a timeout or a dropped connection is retried,
   never taken for lost pairing, and nothing stored is deleted. A changed certificate is not lost
   pairing either: the user decides first. (§9, §16)

## 1. Sources

All code links in this document are pinned to the commits below. Nothing was copied from any source
except the two `.proto` files (§12). None of the sources is GPL, LGPL or AGPL.

| Source | Language | License | Last activity | Pinned commit | What we take from it |
| --- | --- | --- | --- | --- | --- |
| [tronikos/androidtvremote2][tronikos] | Python | Apache-2.0 | 2026-11-12 | `387de891` | Primary reference. Home Assistant's `androidtv_remote` integration depends on it (`androidtvremote2==0.3.3`, [manifest][ha-manifest]). Origin of our `.proto` files. |
| [louis49/androidtv-remote][louis49] | Node.js | MIT | 2022-02-24 | `0e82d72e` | First open v2 client; origin of the v2 `remotemessage.proto` and `pairingmessage.proto` |
| [kud/androidtv-remote][kud] | TypeScript | MIT | 2026-12-12 | `e1e32c68` | TypeScript rewrite of louis49 |
| [odyshewroman/AndroidTVRemoteControl][swiftlib] | Swift | MIT | 2026-08-17 | `32393c3d` | Swift client; byte captures from real TVs |
| [AOSP google-tv-pairing-protocol][aosp-polo] | Java | Apache-2.0 | 2017-01-18 (`polo.proto` 2016-06-05) | `c731915e` | Original Polo pairing protocol: secret algorithm, status codes |
| AOSP `frameworks/base` [TvKeys.h][aosp-tvkeys], [GamepadKeys.h][aosp-gamepad], [TvUinputBridge.cpp][aosp-uinput] | C++ | Apache-2.0 | `main`, read 2026-12-13 | (branch) | The key codes a TV can inject |
| [levhakobyan/OpenTV-Remote][opentv] | Kotlin, Swift | MIT | 2026-10-28 | `a3e9c049` | Text input handling on real TVs |
| [badugisoft/gtv-remote][badugi] | Swift | MIT | 2026-12-03 | `8463e358` | Client certificate built by hand with Security.framework on iOS |
| [drosoCode/atvremote][droso] | Go | MIT | 2022-02-06 | `967d9ff8` | v1 and v2 pairing; secret computed with a fixed exponent |
| [Legvan/tv-remote][legvan] | Python | MIT | 2026-11-16 | `6749fa34` | Uses tronikos; nothing new |
| [Aymkdn wiki: Google TV (aka Android TV) Remote Control (v2)][wiki] | prose | none stated | read 2026-12-13 | (wiki) | Byte captures. Cited as facts; no text copied. |
| [Home Assistant `androidtv_remote` docs][ha-docs] | prose | CC BY-NC-SA 4.0 | read 2026-12-13 | (site) | Device quirks. Cited only, never copied. |
| [Home Assistant core `androidtv_remote`][ha-flow] | Python | Apache-2.0 | `dev`, read 2026-12-13 | (branch) | How discovery results are handled |
| tronikos issues and PRs | — | — | — | — | [#5][t-i5], [#7][t-i7], [#11][t-i11], [#12][t-i12], [#16][t-i16], [#22][t-i22], [#28][t-i28], [#29][t-i29], [#32][t-i32], [#34][t-i34], [PR #35][t-pr35], [#46][t-i46], [#49][t-i49], [#51][t-i51], [discussion #10][t-d10], [discussion #31][t-d31] |
| Input switching reports (§7.9) | — | — | read 2026-12-13 | (see links) | Cited only: [Unfolded Circle #128][uc-128]; [Home Assistant forum, "Android TV HDMI"][ha-hdmi] posts [#51][ha-hdmi-51], [#56][ha-hdmi-56], [#78][ha-hdmi-78], [#87][ha-hdmi-87], [#91][ha-hdmi-91], [#92][ha-hdmi-92], [#107][ha-hdmi-107]; [AOSP Live TV][a-livetv-inputs] (Apache-2.0); [ha-philipsjs][philipsjs-sources] (MIT); [Google-TV-Remote-for-Windows][gtvw-inputs] (MIT) |

## 2. Scope and requirements

- **Remote Service.** The TV side of the protocol is the "Android TV Remote Service" system app
  (`com.google.android.tv.remote.service`, [Play listing][play-service]). It is the protocol the Google TV
  phone app uses. No ADB and no developer options are needed
  ([tronikos README][t-readme], [HA docs][ha-docs]). *Verified.*
- **v1 and v2.** v2 has been in use since Remote Service v5 (September 2021) ([wiki][wiki]). TVs with an
  old Remote Service advertise `_androidtvremote._tcp` and speak v1, which uses different framing and
  pairing envelopes; updating the Remote Service moves them to v2 ([#12][t-i12]). v1 framing is a
  4-byte big-endian length ([AOSP ProtobufWireAdapter][a-v1-framing]). Telemote supports v2 only.
- **Fire TV is not covered.** Fire TV has no Remote Service, and sideloading it did not work
  ([HA docs, limitations][ha-docs-limits]). Fire TV needs its own adapter, as the spec already plans.
- **Rule of thumb.** If the Google TV or Google Home phone app cannot control a device, this protocol
  cannot either ([HA docs, limitations][ha-docs-limits]).

## 3. Discovery

- **Service type.** DNS-SD service `_androidtvremote2._tcp.local.` ([HA manifest][ha-manifest],
  [#12][t-i12]). *Verified.*
- **Instance name.** The instance name is the TV's device name. Home Assistant strips the service
  suffix and uses the rest as the name ([HA config_flow L176][ha-zeroconf]).
- **TXT `bt`.** Holds a MAC address. Home Assistant requires it and uses it as the unique id
  ([HA config_flow L177-L180][ha-zeroconf]). The key name suggests the Bluetooth MAC (*unverified*), so do
  not use it for Wake-on-LAN. Treat it as an opaque hint for matching a TV that is already known.
- **Several addresses.** Some devices answer with several addresses, one of which can belong to another
  device ([HA config_flow L181-L196][ha-zeroconf]). The adapter should prefer an address whose TLS server
  key matches the pinned SPKI.
- **Ports.** We found no source that states the SRV port (probably 6466; *unverified*). Every
  implementation uses the fixed ports 6466 (remote) and 6467 (pairing)
  ([tronikos androidtv_remote.py L70-L71][t-ports], [wiki][wiki]).
- **Manual IP.** The device name and MAC can be read before pairing:
  1. Open TLS to port 6467 with our client certificate.
  2. Read the server certificate's subject ([tronikos L344-L361][t-getnamemac]).

  This TLS connection fails on some Android 9 devices ([#7][t-i7]). Subject formats
  ([tronikos `_parse_name_and_mac`][t-namemac]):
  - `CN=atvremote/<board>/<device>/<model>/<MAC>` (SHIELD style)
  - `dnQualifier=<a>/<b>/<model>, CN=atvremote/<MAC>` (Nexus Player style)
  - no MAC at all on some devices, for example `dnQualifier=HPR302-STRONG/RMQ/UHD Google TV STB`
    ([discussion #31][t-d31], [#34][t-i34])

  Fixture: `server-certificate-subjects.json`.
- **Privacy.** Device name, MAC and IP address stay on the phone and never go into analytics (CLAUDE.md).

## 4. Transport and framing

- **TLS.** Both ports use TLS. The client always presents its certificate. The TV's certificate is
  self-signed, and no reference validates it: tronikos uses `CERT_NONE` with no hostname check
  ([L53-L58][t-tls]). Telemote pins the TV's SPKI at pairing (trust on first use), and only for
  private, link-local and ULA addresses (CLAUDE.md).
- **TLS version.** Which TLS versions a TV offers is not documented anywhere. The mock accepts TLS 1.2
  and 1.3.
- **Length prefix.** Every message is a protobuf message preceded by its length as a protobuf varint.
  - tronikos ([base.py L42-L73][t-base-framing]) correctly handles a read that holds part of a message or
    several messages, even when the split falls inside the varint. The wiki byte examples show the same
    prefix ([wiki][wiki]). *Verified.*
  - louis49 and kud only process their buffer when its first byte, read as a signed 8-bit integer,
    equals the number of bytes after it ([kud remote-manager.ts L85-L88][k-read],
    [louis49 RemoteManager.js L46-L50][l-read]). So two messages in one read, or a message of 128 bytes
    or more (two-byte length), are never processed. Do not copy their read loops.
- **Telemote limits (our choice).**
  - The largest normal message is a 20480-byte voice chunk plus about 10 bytes of headers, so we cap a
    message at 65,536 bytes.
  - The length varint may be at most 5 bytes.
  - Anything else is a framing error: close the connection, because a length-prefixed stream cannot
    resynchronise.
  - Fuzz cases: `fuzz/malformed.json`. Split streams: `framing/streams.json`.
- **Message types.** Pairing messages are `polo.wire.protobuf.OuterMessage` (proto2). Control messages
  are `remote.RemoteMessage` (proto3). See §12.

## 5. Client certificate and identity

- **Key type.** The secret algorithm is defined for RSA keys only ([AOSP PoloChallengeResponse][a-alpha]),
  and every implementation uses RSA. *Verified.*
- **The TV remembers the certificate.**
  - tronikos generates one certificate and reuses it ([L212-L227][t-gencert]).
  - A TLS failure on port 6466 means "pair again" ([L271-L273][t-connect]).
  - A client with a new certificate must pair again.
- **tronikos certificate profile** ([certificate_generator.py L18-L45][t-cert]):

  | Field | Value |
  | --- | --- |
  | Key | RSA-2048, e = 65537 |
  | Signature | SHA-256 |
  | Subject | CN = client name |
  | SAN | DNS = client name |
  | Extensions | BasicConstraints CA:TRUE, pathlen 0 |
  | Serial | 1000 |
  | Validity | 10 years |
- **Telemote certificate profile** (chosen by this session; confirm on devices, see §15):

  | Field | Value |
  | --- | --- |
  | Version | X.509 v3 |
  | Key | RSA-2048, e = 65537 |
  | Serial | 16 random bytes, positive |
  | Subject and issuer | CN `Telemote` (UTF8String) |
  | Signature | `sha256WithRSAEncryption` with NULL parameters |
  | Extensions | none |
  | Validity | from now − 1 day to + 20 years (UTCTime, valid until 2049) |
- **Building it on iOS.** No OpenSSL is needed. [badugisoft CertificateManager L89-L148][b-cert] shows the
  steps:
  1. Create the key pair as a `SecKey`.
  2. Get the public key as PKCS#1.
  3. Build the SPKI and the TBSCertificate.
  4. Sign it with `SecKeyCreateSignature(.rsaSignatureMessagePKCS1v15SHA256)`.
  5. Wrap it into the DER certificate.

  Keep the key and the certificate in the Keychain, so that a `SecIdentity` can be fetched for the TLS
  client identity.
- **Fixture.** `client-certificate-vector.json` rebuilds the whole certificate byte for byte from a
  TEST-ONLY key. PKCS#1 v1.5 signatures are deterministic, so the bytes must match exactly.
- **Known problem (open).** Android 9 TVs from Sony, Philips, TCL and Humax reject tronikos clients with
  `SSLV3_ALERT_CERTIFICATE_UNKNOWN` or `HANDSHAKE_FAILURE`, while Google's phone app works on the same
  TVs ([#5][t-i5], [#7][t-i7], [#12][t-i12], [#16][t-i16]). The maintainer suspects the way the
  certificate is self-signed ([#5][t-i5]). This is unresolved. Our profile differs from tronikos (no
  extensions). Both profiles are in `tools/mock-tvs/androidtv/certs/`: `client-a` is ours, `client-b` is
  tronikos's. Try both on an Android 9 TV.

## 6. Pairing (TLS, port 6467)

### 6.1 Message sequence

Every pairing message carries `protocol_version = 2` and `status = STATUS_OK (200)`
([tronikos L30-L34][t-pair-ver]). A message with any other status is a failure
([L177-L183][t-pair-flow]). The frames below are the complete bytes on the wire: length prefix plus
payload, taken from `pairing/messages.json`. The prefix `08 02 10 c8 01` means version 2, status 200.

| # | Direction | Message | Frame (hex) | Notes |
| --- | --- | --- | --- | --- |
| 1 | client → TV | `pairing_request` (field 10): `service_name` "atvremote", `client_name` | `1c 08 02 10 c8 01 52 15 0a 09 "atvremote" 12 08 "Telemote"` | tronikos sends exactly this ([L85-L86][t-pair-req]). The TV shows `client_name` during pairing ([L66][t-pair-req]). Other clients send other service names, so the TV probably ignores it (*unverified*). |
| 2 | TV → client | `pairing_request_ack` (11), empty | `07 08 02 10 c8 01 5a 00` | Matches the wiki capture. May carry `server_name`. |
| 3 | client → TV | `options` (20): input encoding HEXADECIMAL, 6 symbols; preferred role INPUT | `10 08 02 10 c8 01 a2 01 08 0a 04 08 03 10 06 18 01` | [tronikos L188-L192][t-pair-flow]; matches the wiki capture |
| 4 | TV → client | `options` (20): output encoding HEXADECIMAL/6, role INPUT | `10 08 02 10 c8 01 a2 01 08 12 04 08 03 10 06 18 01` | Matches the wiki capture |
| 5 | client → TV | `configuration` (30): encoding HEXADECIMAL/6, client role INPUT | `10 08 02 10 c8 01 f2 01 08 0a 04 08 03 10 06 10 01` | [tronikos L193-L196][t-pair-flow]; matches the wiki capture |
| 6 | TV → client | `configuration_ack` (31) | `08 08 02 10 c8 01 fa 01 00` | The TV now shows the code. tronikos reports "pairing started" here ([L197-L200][t-pair-flow]). |
| 7 | client → TV | `secret` (40): `secret` = alpha (32 bytes) | `2a 08 02 10 c8 01 c2 02 22 0a 20 <alpha>` | Sent after the user types the code ([tronikos L132-L135][t-pair-code]) |
| 8 | TV → client | `secret_ack` (41): `secret` = alpha | `2a 08 02 10 c8 01 ca 02 22 0a 20 <alpha>` | The AOSP server echoes the client's alpha ([PairingSession L558-L561][a-session]) |

After the `secret_ack`, tronikos closes the pairing connection ([androidtv_remote.py L392-L403][t-finish])
and connects to port 6466. Telemote does the same.

**Timeouts.** tronikos waits 10 s for each TV answer ([pairing.py L26][t-pair-timeout],
[L141][t-pair-timeout2]). How long a TV waits for the user to type the code is unknown (*unverified*).
The mock waits 60 s.

### 6.2 Status codes

| Value | Name | Field 2 bytes | Meaning in AOSP ([ProtobufWireAdapter L261-L274][a-errors]) |
| --- | --- | --- | --- |
| 200 | `STATUS_OK` | `10 c8 01` | — |
| 400 | `STATUS_ERROR` | `10 90 03` | any other failure |
| 401 | `STATUS_BAD_CONFIGURATION` | `10 91 03` | no common encoding or role |
| 402 | `STATUS_BAD_SECRET` | `10 92 03` | wrong secret |

- **Bug in the Swift library.** AndroidTVRemoteControl uses `10 90 02`, `10 91 02` and `10 92 02`
  ([PairingNetwork.swift L26-L35][s-status]). Those decode to 272, 273 and 274. The fixtures use the
  correct varints.
- **Wrong secret on a v2 TV (unverified).** The AOSP server answers a wrong secret with
  `STATUS_BAD_SECRET` and ends the session. No v2 capture shows this. Expect either that status or a
  plain close.
- **v1 errors.** AOSP v1 writes `protocol_version = 1` in its error messages. Whether v2 TVs write 2 in
  theirs is *unverified*. Accept any version in an error.

### 6.3 Code and secret

- **Code layout.** The TV shows `symbol_length` = 6 hexadecimal digits:
  - digits 1-2 are a check byte, the first byte of alpha
  - digits 3-6 are a 2-byte nonce

  Every v2 client reads the code this way ([tronikos L125-L128][t-pair-code],
  [louis49 L30-L35][l-secret], [kud L83-L86][k-secret]). *Verified.*

  This is **not** the AOSP layout. AOSP splits the code into two equal halves, gamma = alpha[0 ..< k] ‖
  nonce, with k = symbol_length / 4 bytes, rounded down ([PoloChallengeResponse L148-L158][a-gamma],
  [PairingSession L526-L541][a-session]). For 6 symbols that gives a 1-byte nonce and only 4 digits.
  AOSP also requires an even `symbol_length` of at least 2 ([PairingSession L320-L323][a-symbol]).
- **The secret.**

  `alpha = SHA-256(client_modulus ‖ client_exponent ‖ server_modulus ‖ server_exponent ‖ nonce)`

  - Each RSA number is written as unsigned big-endian bytes with leading zero bytes removed
    ([AOSP L105-L135][a-alpha], [tronikos `_int_to_bytes` L37-L39 and L113-L125][t-pair-code],
    [badugisoft][b-strip]).
  - "Client" is the remote (us) and "server" is the TV, each taken from the certificates of this TLS
    connection.
  - The nonce is the 2 bytes of digits 3-6. *Verified* (tronikos, kud, louis49, badugisoft; the hash
    itself is the same as in AOSP).
- **Check before sending.** `alpha[0]` must equal the byte in digits 1-2. If it does not, the code was
  mistyped: do not send anything, and ask again ([tronikos L128-L130][t-pair-code]). tronikos also
  rejects codes that are not exactly 6 hex digits ([L102-L109][t-pair-code]). Hex digits are
  case-insensitive. The check is one byte, so 1 typo in 256 still passes; the TV then rejects the
  secret (§6.2).
- **Secret and ack.** The `Secret` message carries the full 32-byte alpha. The TV's `SecretAck` repeats
  it. AOSP clients do not check the ack's value (`VERIFY_SECRET_ACK = false`,
  [PairingSession L89-L96][a-verify-ack]); Telemote does not require it either.
- **Test vectors** (`pairing-secret-vectors.json`, cross-checked by `crosscheck_secret.py`):

  | Vector | Client cert | TV cert | Code | Secret starts with |
  | --- | --- | --- | --- | --- |
  | normal | `client-a` | `server-a` | `FCA1B2` | `fc12cd7e` |
  | tronikos-style client | `client-b` | `server-b` | `FF0F00` | `ff087687` |
  | lower-case code | `client-a` | `server-a` | `fca1b2` | same as the normal vector |
  | edge | `client-a` | `edge-2044-e17` (2044-bit modulus, e = 17) | `F2FFFF` | `f2f6be34` |

  The vectors also list invalid codes and the error each must raise.
- **Mistakes found in references** (the edge vector shows the difference):
  - louis49 ([PairingManager.js L24-L35][l-secret]) and kud ([pairing-manager.ts L75-L86][k-secret]) build
    the input from Node's certificate strings: `Hex.parse(modulus)` and `"0" + exponent.slice(2)`. This
    is only right when the modulus has an even number of hex digits and the exponent an odd number.
    That holds for 2048-bit keys with e = 65537 (`0x10001` becomes `010001`), but not in general. For
    the edge vector, their method gives `17bf4717…` instead of `f2f6be34…`.
  - drosoCode hard-codes the exponent as `01 00 01` ([secret.go L11-L25][g-secret]).

  Implement the general rule, as AOSP and tronikos do.

### 6.4 Pairing user experience

- **Code entry.** The code is 6 characters from 0-9 and A-F. Upper or lower case both work. Typos are
  caught locally by the check byte, so the app can ask again without contacting the TV. Whether the TV
  keeps waiting while the user retypes is *unverified*; the mock keeps waiting.
- **Cancel on the TV.** Whether the TV closes the connection when the user cancels on screen is
  *unverified*. Treat a close before `secret_ack` as "pairing cancelled or failed".
- **Device name on the TV.** The TV shows the client name from `PairingRequest` ([tronikos L66][t-pair-req]).
  Telemote sends "Telemote". This is protocol data, not UI text.

## 7. Control (TLS, port 6466)

### 7.1 Session start

The frames below come from `control/messages.json`. Values marked "example" are illustrative.

| # | Direction | Message | Frame (hex) | Source |
| --- | --- | --- | --- | --- |
| 1 | TV → client | `remote_configure` (field 1): `code1` = TV features; `device_info` {model, vendor, unknown1, unknown2, package_name, app_version} | example `5d 0a 5b 08 ff 04 12 56 …` (code1 639) | tronikos reads vendor, model and app_version from it ([remote.py L294-L300][t-configure]) |
| 2 | client → TV | `remote_configure`: `code1` = our features ∩ the TV's; `device_info` {unknown1 1, unknown2 "1", package_name, app_version} | `21 0a 1f 08 e7 04 12 1a 18 01 22 01 31 2a 0c "app.telemote" 32 05 "1.0.0"` (code1 615) | tronikos ([L306-L312][t-configure]) sends package_name "atvremote" and app_version "1.0.0"; wiki capture (code1 622) |
| 3 | TV → client | `remote_configure` again, `code1` only; then an empty `remote_set_active` | `05 0a 03 08 ff 04`, `02 12 00` | wiki capture. tronikos answers every configure ([L294][t-configure]). |
| 4 | client → TV | `remote_set_active` (2): `active` = negotiated features | `05 12 03 08 e7 04` | tronikos ([L313-L314][t-setactive]); wiki capture with 622 (`12 03 08 ee 04`) |
| 5 | TV → client | `remote_start` (40) {started}, `remote_set_volume_level` (50), `remote_ime_key_inject` (20) with the current app, in any order | `05 c2 02 02 08 01`, … | wiki captures. The first `remote_start` is the ready signal: tronikos's connect waits for it ([androidtv_remote.py L276-L292][t-connect], [remote.py L339-L343][t-start]). |
| 6 | TV → client | `remote_ping_request` about every 5 s | `08 42 06 08 19 10 87 ad 4b` | §7.3 |

### 7.2 Feature bits (`code1`, `active`)

| Bit | Value | Name | Meaning | Source |
| --- | --- | --- | --- | --- |
| 0 | 1 | PING | ping / pong | [tronikos `Feature` L50-L61][t-features] |
| 1 | 2 | KEY | key inject | same |
| 2 | 4 | IME | text input and current app | same; [androidtv_remote.py L85][t-ports] |
| 3 | 8 | VOICE | "Enables remote_voice_begin after sending KEYCODE_SEARCH" | same |
| 4 | 16 | UNKNOWN_1 | unknown | same |
| 5 | 32 | POWER | power state (`remote_start`) | same |
| 6 | 64 | VOLUME | volume reports | same |
| 9 | 512 | APP_LINK | app link launch | same |

- **Values in use.**
  - tronikos sends PING|KEY|POWER|VOLUME|APP_LINK = 611, plus IME (on by default) = 615, plus VOICE
    (off by default) = 623 ([L100-L108][t-features-default]).
  - louis49 and kud send 622, which has no PING (wiki capture).
  - The TV in the wiki capture announces 639, which is every bit above.
- **Missing features.** If the TV lacks KEY or APP_LINK, tronikos logs a hint to clear the Remote
  Service's storage ([L300-L305][t-configure], [L34-L38][t-errmsg]).
- **Telemote.** Request 615, plus 8 when voice is enabled. The intersection with the TV's bits drives
  the UI.

### 7.3 Ping

- **Request and answer.** About every 5 s, when no command is being sent, the TV sends
  `remote_ping_request {val1, val2}`. The client must answer `remote_ping_response {val1}` with the same
  `val1` ([tronikos L344-L346][t-ping], [comment L376-L379][t-idle]). Wiki capture of the answer:
  `04 4a 02 08 19`. *Verified.*
- **Fields.** `val2` can be missing ([Swift Ping.swift L30-L33][s-ping]). What `val1` and `val2` mean is
  unknown. `val1` is `int32`; a negative value encodes as 10 bytes
  (fixture `c2tv_ping_response_negative`).
- **Timeouts.**
  - The TV closes the connection after 3 unanswered pings ([tronikos comment L376-L379][t-idle]).
  - tronikos itself closes the connection after 16 s with no message in either direction
    ([L375-L385][t-idle]). Its sent commands reset that timer too ([L156][t-reset]), because the TV
    does not ping while commands arrive.
  - Telemote does the same, and starts watching only at the TV's first ping on a connection, so a
    TV that announces PING but never pings is not dropped (§9).
- **Wiki error.** The wiki says the pong is sent without a length prefix. That is wrong: every message
  is length-prefixed, including in its own captures.

### 7.4 Keys

- **Message.** `remote_key_inject {key_code, direction}` (field 10)
  ([tronikos L145-L170][t-key]). The direction values are:

  | Value | Name | Meaning |
  | --- | --- | --- |
  | 3 | SHORT | press and release |
  | 1 | START_LONG | press down |
  | 2 | END_LONG | release |

  Example frame: D-pad up as SHORT is `06 52 04 08 13 10 03`.
- **Long press.** Send START_LONG on touch down and END_LONG on touch up. Home Assistant sends them as
  separate events from the user's own press and release ([HA docs, press and release][ha-docs]). The
  wiki captures volume up as START_LONG then END_LONG. Whether the TV auto-repeats while a key is held
  is *unverified*.
- **Only the TvKeys table reaches the TV.** `nativeSendKey` in the TV's uinput bridge looks the code up
  in `TvKeys.h` and logs "Received an unknown keycode" for anything else
  ([TvUinputBridge.cpp L386-L399][aosp-uinput-send], [TvKeys.h][aosp-tvkeys]). The list has **68** codes;
  `control/keys.json` has SHORT, START_LONG and END_LONG frames for each:

  | Group | Key codes (number) |
  | --- | --- |
  | Navigation | HOME 3, BACK 4, DPAD_UP 19, DPAD_DOWN 20, DPAD_LEFT 21, DPAD_RIGHT 22, DPAD_CENTER 23, ENTER 66, MENU 82, SETTINGS 176, EXPLORER 64, ASSIST 219, SEARCH 84, INFO 165, GUIDE 172 |
  | Digits | 0-9 = 7-16 |
  | Volume and power | VOLUME_UP 24, VOLUME_DOWN 25, VOLUME_MUTE 164, MUTE 91 (microphone mute in Android), POWER 26 |
  | Media | MEDIA_PLAY_PAUSE 85, MEDIA_STOP 86, MEDIA_NEXT 87, MEDIA_PREVIOUS 88, MEDIA_REWIND 89, MEDIA_FAST_FORWARD 90, MEDIA_PLAY 126, MEDIA_PAUSE 127, MEDIA_RECORD 130, MEDIA_AUDIO_TRACK 222, CAPTIONS 175 |
  | TV | CHANNEL_UP 166, CHANNEL_DOWN 167, TV 170, DVR 173, TV_TELETEXT 233, PROG_RED 183, PROG_GREEN 184, PROG_YELLOW 185, PROG_BLUE 186 |
  | Text | DEL 67 |
  | Game pad | BUTTON_A 96, BUTTON_B 97, BUTTON_X 99, BUTTON_Y 100, BUTTON_MODE 110 |
  | Function | F1-F12 = 131-142 |

- **Keys that are not in the table.** WAKEUP, SLEEP, TV_INPUT, the HDMI keys and the other game pad
  buttons (L1, R1, START, SELECT, thumbs) are not there, so they are dropped. The other game pad
  buttons exist only in `GamepadKeys.h` ([source][aosp-gamepad]), which the uinput bridge uses for its
  separate game pad device ([TvUinputBridge.cpp L408-L414][aosp-uinput-send]). Nothing in the
  references sends keys to that device over Remote v2 (*unverified* whether any message does).
  One report does not fit: tronikos saw TV_INPUT_HDMI_1 act while the TV's own input menu was open
  ([discussion #10][t-d10]), so some Remote Service versions may pass on keys outside the table.
  Outside that menu, the input keys did nothing in every report (§7.9).
- **Mute.** For the TV's sound use VOLUME_MUTE (164). MUTE (91) is the microphone mute key in Android.
- **Power.** POWER toggles. A TV that is fully off leaves the network, and neither WAKEUP nor POWER can
  turn it on ([#29][t-i29], [HA docs: Xiaomi, TCL][ha-docs-limits]). The workarounds raise standby
  power use ([HA core #107649][ha-107649]).

### 7.5 Text input (IME)

**Requirements and messages.**
- Text input needs the IME feature.
- When a text field gets focus, and at session start for the current app, the TV sends
  `remote_ime_key_inject` (field 20) ([tronikos L315-L322][t-ime-state], capture in [#51][t-i51]):
  - `app_info` {counter, int2, int3, int4, label, app_package, int13}
  - `text_field_status` {counter_field, value, start, end, int5, label}
- To type, the client sends `remote_ime_batch_edit` (field 21) ([tronikos L172-L195][t-text]):
  - fields: {ime_counter, field_counter, edit_info [{insert: 1, text_field_status {start, end, value}}]}
  - example frame: `1b aa 01 18 08 05 10 44 1a 12 08 01 12 0e 08 08 10 08 1a 08 "stranger"`

**Counters.**
- `ime_counter` is `app_info.counter`.
- `field_counter` is the latest `text_field_status.counter_field`. Update it from every
  `remote_ime_show_request` (field 22) the TV sends after an edit ([tronikos L319-L326][t-ime-state],
  [#51][t-i51]).
- Right after focus, the TV also sends a `remote_ime_batch_edit` with other counters (1 and 3 in the
  #51 capture). Edits that use those values are ignored silently on Sony, Sharp and Chromecast HD
  ([#51][t-i51]).
- tronikos falls back to the batch-edit values only when the key inject has no counter
  ([L327-L331][t-ime-state]). OpenTV-Remote treats a zero batch as ambiguous for the same reason
  ([AndroidImeSession.kt L116-L127][o-ime]).
- Store the key-inject values every time one arrives, zeros included, so that the previous app's
  counters are never reused in the next app ([#51][t-i51]). Use them when they are not zero; otherwise
  fall back to the batch-edit values. tronikos does the same with `bool(counter)`
  ([L321-L331][t-ime-state]). *Verified* (tronikos and the reports in #51).

**How the text lands.**
- The text is inserted at the cursor. Sending "stranger things" to a field that already holds "stranger"
  gives "strangerstranger things" ([#51][t-i51]).
- Some apps, Spotify for example, replace the field instead, and some apps behave differently with the
  keyboard open or closed ([#32][t-i32]).
- So there is no reliable "set the whole field" or "clear" operation. Clearing needs DEL (67) key
  presses.
- The TV confirms an accepted edit with `remote_ime_show_request {remote_text_field_status {counter_field
  (new), value, start, end}}`. Its `value` can be used to show what the TV field holds.

**YouTube.** YouTube sends counter 0 and no field status, and edits only work while its own on-screen
keyboard is open ([#51][t-i51]). For search, the app link
`https://www.youtube.com/results?search_query=<text>` is more reliable
(fixture `c2tv_app_link_https`).

**`start` and `end`.** tronikos sets both to Python's `len(text)`, which counts code points. The #51
report used len − 1, and that also worked. Whether TVs read these values, and in which unit (UTF-16 or
code points), is *unverified*. Test with emoji (fixture `c2tv_ime_batch_edit_unicode`).

**Privacy.**
- The field value can be a password. Never log IME values.
- OpenTV-Remote spots private fields only by words in the label ([AndroidImeSession.kt L184][o-private]).
- Hypothesis (*unverified*): the `app_info` integers mirror Android's `EditorInfo`:

  | Field | #51 value | Possible meaning |
  | --- | --- | --- |
  | `int2` | 1 | `inputType`, TYPE_CLASS_TEXT |
  | `int3` | 134217731 = 0x08000003 | `imeOptions`, IME_FLAG_NAVIGATE_NEXT \| IME_ACTION_SEARCH |
  | `int4` | — | `privateImeOptions` |
  | `int13` | — | the view id |

  If that holds, password fields could be detected from the `inputType` variation bits.

### 7.6 App links

- **Message.** `remote_app_link_launch_request {app_link}` (field 90, needs APP_LINK)
  ([tronikos L197-L205][t-applink]). Wiki capture: `d2 05 21 0a 1f "https://www.netflix.com/title.*"`.
- **Use deep links, not package names.**
  - tronikos turns a bare package name into `market://launch?id=<package>`
    ([androidtv_remote.py L434-L445][t-applink2]).
  - That form stopped working for many apps after a Google Play change in 2026 ([#46][t-i46],
    [HA docs][ha-docs]).
  - Deep links still work: https links and app schemes. Examples from [HA docs][ha-docs] and [#46][t-i46]:

    | App | Link |
    | --- | --- |
    | YouTube | `https://www.youtube.com`, `vnd.youtube://` |
    | Netflix | `https://www.netflix.com/title/<id>?source=30` (needs `?source=30` to open the title) |
    | Prime Video | `https://app.primevideo.com` |
    | Disney+ | `https://www.disneyplus.com` |
    | Plex | `plex://` |
    | Twitch | `twitch://home` |
    | Kodi | `kodi://`, once the change in [xbmc #29072][kodi-pr] ships |
- **No catalogue APIs.** Remote v2 cannot list installed apps, app icons, channels or inputs. No
  reference has such a message, and the message list in §12 has none. *Verified* by absence in every
  reference.
- **Bug in the Swift library.** It computes the length of an app link from `url.count`, which counts
  characters, not UTF-8 bytes ([DeepLink.swift L26-L28][s-deeplink]). Links with non-ASCII characters
  then break. Encode lengths in bytes.

### 7.7 Volume, power and current app

- **Volume.**
  - The TV sends `remote_set_volume_level` (field 50) {player_model, volume_level, volume_max,
    volume_muted, unknown…} at session start and whenever the volume changes
    ([tronikos L332-L338][t-volume], wiki and Swift library captures).
  - Change the volume with VOLUME_UP, VOLUME_DOWN and VOLUME_MUTE.
  - No reference sends `remote_set_volume_level` or `remote_adjust_volume_level` from the client to set
    a level (*unverified* whether TVs accept them).
  - Captures from a Philips TPM171E and a Nexus Player have no `volume_max` (0): such TVs do not report
    a level. Hide the level display there but keep the keys.
- **TVs write explicit zeros.** Captured TV messages contain fields with default values, for example
  `unknown5: 0` and `volume_muted: false` in a volume report (`real-device-captures.json`, from the Swift
  library). Decoders must accept them. Re-encoding such a message gives different bytes, so compare
  decoded values, never bytes. Fixture `tv2c_start_off_explicit_zero` covers the same case for
  `remote_start`.
- **Power.** `remote_start.started` is true when the TV is on and false in standby
  ([tronikos L339-L343][t-start]). It is sent at connect and on every change. Toggle power with POWER.
- **Current app.** It comes from `remote_ime_key_inject.app_info.app_package`
  ([tronikos L316-L318][t-ime-state]) and needs the IME feature ("Needed for getting current_app",
  [androidtv_remote.py L85][t-ports]).

### 7.8 Errors

- **`remote_error`.** The TV can send `remote_error {value, message}` (field 3). Here `message` is a
  nested `RemoteMessage`, apparently the message that failed. tronikos only logs it
  ([L347-L351][t-error]).
- **Decoding depth.** Because of this nesting, decoders need a depth limit (SwiftProtobuf
  `BinaryDecodingOptions.messageDepthLimit`). Fixture: `remote_error_nesting_bomb` in `fuzz/malformed.json`.
- **Undecodable messages.** No reference documents how a TV reacts to a message it cannot decode.
  Telemote's choices:
  - Control port: a payload that does not decode is skipped. The framing stays in sync, so the
    session goes on (a newer TV may send a known field with another wire type).
  - A framing error (a length prefix over 5 bytes, or a frame over 64 KiB) closes the connection,
    because a length-delimited stream cannot resynchronise. The controller reports
    `.failed(.protocolViolation)`.
  - Pairing port: any malformed message ends the pairing attempt.

### 7.9 Inputs (Source button)

Re-checked on 2026-12-13 for [issue #27][tm-27]. **Result:** Telemote shows no Source button and no
input list for Android TV: `.input`, `.inputList` and `.inputSwitch` stay off. No route works on every
TV, and the one route that works on some TVs needs input ids that Remote v2 cannot read.

| Route | Finding |
| --- | --- |
| Key TV_INPUT (178), the Input key of TV remotes | Not in `TvKeys.h` (§7.4). Users report that it does nothing, on Google TV among others ([discussion #10][t-d10]). |
| Keys TV_INPUT_HDMI_1 to _4 (243-246) | Not in `TvKeys.h`. Nothing happened on two Sony sets (KD-65XF9005, XE9005 with Android TV 9), a Philips set and others ([Unfolded Circle #128][uc-128], closed on 2026-12-08 as unsupported by most makers), or on a TCL 65C845 ([HA forum #91][ha-hdmi-91]). tronikos saw HDMI_1 act only while the TV's own input menu was open ([discussion #10][t-d10]). |
| App link `content://android.media.tv/passthrough/<input id>` | **Works on some TVs.** It is the TV input framework's URI for a hardware input ([`TvContract.buildChannelUriForPassthroughInput`][a-passthrough]). The app link launch (§7.6) opens it, and the TV app switches to that input. Reports over Remote v2, all on TCL Google TVs: a 65C645 ([HA forum #92][ha-hdmi-92]), a C7K ([#107][ha-hdmi-107]) and a "Smart TV Pro" ([Google-TV-Remote-for-Windows][gtvw-inputs]). Home Assistant sends these links unchanged as app links ([remote.py L95-L109][ha-remote-turnon], [media_player.py L204-L206][ha-mp-play], [androidtv_remote.py L434-L445][t-applink2]). |
| An app link that opens the TV's input menu | None found. AOSP Live TV opens its input menu only for the action `com.android.tv.action.VIEW_INPUTS` ([manifest L139-L149][a-livetv-inputs]), which a URI cannot carry. No reference shows the Remote Service accepting `intent:` links, and TV makers ship their own TV apps. |
| Key F3 | One TCL 65QM850G owner opens the input menu with F3 from the home screen ([HA forum #87][ha-hdmi-87]). No other report confirms it, on TCL or elsewhere. |
| Long press HOME | Google TV Help ties it to the quick settings dashboard and the home panel ([Google TV Help][gtv-dashboard]). It is not the input menu. |

**Why Telemote does not use the passthrough link.**
- The input id is the maker's input service plus a hardware id. It differs by maker, chipset and model,
  even within one maker:

  | TV | HDMI 1 id (HDMI 2-4) | Sent through | Source |
  | --- | --- | --- | --- |
  | TCL C805, C7K | `com.tcl.tvinput/.TvPassThroughService/HW15` (HW16-HW18) | ADB; Remote v2 | [#78][ha-hdmi-78], [#107][ha-hdmi-107] |
  | TCL 65C645 | `com.tcl.tvinput/.passthroughinput.TvPassThroughService/HW1413744128` | Remote v2 | [#92][ha-hdmi-92] |
  | Philips 55PUS7406 | `com.mediatek.tvinput/.hdmi.HDMIInputService/HDMI100004` (HW6-HW8) | ADB | [#51][ha-hdmi-51] |
  | Philips, through its own JointSpace API | `com.mediatek.tvinput/.hdmi.HDMIInputService/HW5` (HW6-HW8) | JointSpace | [ha-philipsjs][philipsjs-sources] |
  | Hisense 65A65K | `com.hisense.tv.hitvinput/.hdmi.HdmiTvInputService/HW4` | ADB | [#56][ha-hdmi-56] |

- Remote v2 has no message that lists inputs (§7.6). Telemote cannot learn a TV's ids, the inputs'
  names or the current input. The TV's `device_info` (§7.1) gives only a model and a vendor string, and
  no report says which strings tell these schemes apart.
- No report says what a TV does with an id it does not have. A list built from guessed ids would show
  inputs that do nothing: a fake button.
- **To revisit:** a test on a real TCL or Philips Android TV (the passthrough link and F3 over
  Remote v2, and what a wrong id does), or a way to read a TV's inputs without ADB. Makers' own LAN APIs
  can switch inputs: Sony's REST API (Home Assistant's Bravia integration lists and switches inputs with
  it, [#128][uc-128]) and Philips JointSpace (ha-philipsjs sends the passthrough links above through it).
  They are separate protocols with their own setup on the TV, outside this adapter.

## 8. Voice

**Confirmed in the references** (spec §6.4 asks for this check):
- tronikos [PR #35][t-pr35] (Markus Zehnder, 2025-11-01) added `remote_voice_begin`,
  `remote_voice_payload` and `remote_voice_end`.
- Users confirmed it working on a Sharp (Android TV 11) and a Sony BRAVIA ([#49][t-i49], [#51][t-i51]).
- The maintainer has not tried it ([#49][t-i49]).
- Telemote has not tested it on a TV.

**Flow** ([tronikos `start_voice` L207-L245][t-voice], [`send_voice_chunk` L246-L266][t-voice-chunk],
[`end_voice` L268-L276][t-voice-chunk], [#49][t-i49]):
1. Negotiate VOICE (bit 8).
2. Send `KEYCODE_SEARCH`.
3. The TV answers `remote_voice_begin {session_id, package_name}` (field 30). The package is the
   voice search app, for example `com.google.android.katniss`. tronikos waits 2 s for it
   ([L42-L43][t-voice-consts]).
4. Echo `remote_voice_begin {session_id}` to the TV, as the protocol requires ([L210-L211, L238][t-voice]).
5. Stream `remote_voice_payload {session_id, samples}` (field 31).
6. At the end of speech, the TV sends `remote_voice_payload {session_id}` with no samples ([#49][t-i49]).
7. Keep streaming silence until that arrives, then send `remote_voice_end {session_id}` (field 32)
   about 3 s later. Ending the session earlier cancels the search ([#49][t-i49]).

**Audio format.**
- 16-bit PCM, mono, 8000 Hz ([voice_stream.py L34][t-voice-stream], [PR #35][t-pr35]). 16 kHz audio comes
  back empty ([#49][t-i49]).
- Byte order is little-endian (*unverified*; it is the native order of the sources).
- A TV log line in [#49][t-i49] ("Voice config for 1 is 8000 16 2 0") hints that the format could be
  configured, but nobody knows how.

**Chunk size.**
- tronikos splits audio into 20 KiB (20480-byte) messages and pads anything shorter to 8 KiB, because a
  SHIELD refused smaller chunks ([L44-L47][t-voice-consts]).
- But 8 KiB chunks give empty results on Sharp and Sony, while 20480-byte chunks work
  ([#49][t-i49], [#51][t-i51]).
- A later version that streams audio should send 20480-byte chunks, which is 1.28 s of audio each,
  padding the last one with silence, at real-time pace.

**Telemote v1 (CEO decision, 2026-12-13; spec §6.4).**
- Voice search ships for every brand as speech-to-text on the phone, typed into the TV (IME text
  input, §7.5; PLAN "Voice search"). Native voice streaming is not in v1.
- The controller never offers VOICE: its `remote_configure` and `remote_set_active` carry at most 615,
  so the TV starts no voice session.
- Voice messages a TV sends anyway are decoded and ignored, with no reply. No capability comes from
  VOICE: an Android TV never reports `voiceSearch` (test `voiceIsNeitherOfferedNorAnswered`).
- The notes in this section stay for a later version that streams audio.

**Privacy.** Audio goes only to the TV on the local network, and is never logged.

## 9. Connection lifecycle, reconnect and re-pair

**Connect.**
- tronikos treats an `ssl.SSLError` as "pair again", whether it happens during the TLS connect or
  closes the connection before `remote_start`. Other errors mean "cannot connect"
  ([androidtv_remote.py L239-L292][t-connect]).
- With TLS 1.3, a server that rejects the client certificate does so after the client already thinks
  the handshake is done, so the alert arrives on the first read.
- Our Node mock sends no alert at all. Node checks client certificates only after the handshake, then
  closes the socket, so Network.framework sees a close or reset (macOS CI run 49095636878).
- Real TVs run Java or Conscrypt TLS, which rejects a client certificate with an alert during the
  handshake. tronikos's "pair again" path depends on that alert. *Likely, unverified*: §16, check 2.
- Telemote follows tronikos: only a TLS alert means pairing lost. A connection that ends before the
  TV's first message is tried once more, then reported as `.unreachable`, and the session manager keeps
  retrying. This is the owner's decision (issue #21): a paired TV stays paired until the user removes
  it. A TV whose rejection reaches us only as a reset therefore looks unreachable, not unpaired
  (§16, check 2). Our client sends nothing before the TV's first message, which makes a reset less
  likely: a server resets when it closes with unread data.

**Ready.** The session is ready at the first `remote_start`, not when TLS connects ([L276-L292][t-connect]).

**Reconnect.**
- tronikos retries after 0.1 s, doubling the delay up to 30 s, and stops on an authentication failure
  ([L294-L323][t-reconnect]).
- The spec requires reconnecting within 2 s after the app comes to the foreground, so retry immediately
  on foreground and back off after that.

**Idle.**
- The TV pings every 5 s while no command is sent. tronikos closes the connection after 16 s without
  a message in either direction ([L375-L385][t-idle]).
- Some devices disconnect every 15 s until they are rebooted after setup ([HA docs][ha-docs-limits]).

**When pairing is needed again.**
- The TV has forgotten the client: the Remote Service storage was cleared, or the TV was factory reset.
- Our certificate changed, for example after a reinstall without the Keychain.
- The TV rejects our certificate.

If a device asks to pair again and again, clear the Remote Service storage on the TV
([HA docs][ha-docs-limits], [tronikos hint][t-errmsg]). Put this step in the troubleshooting center.

**Server identity.**
- Telemote pins the SHA-256 of the control port's certificate (`pinnedCertificateSHA256`, trust on
  first use, private addresses only). The pin is taken on the first control connection after pairing.
- The pairing port is not pinned: the code's check byte already proves that the phone and the TV
  agree on the server key (§6.3).
- A different certificate at the same address means another device, or a TV that was reset. The
  connection fails with `certificateChanged` and the user must pair again; never connect silently.
- *Unverified:* whether a factory reset creates a new TV key, and whether a TV ever renews its
  certificate with the same key (a certificate pin, unlike an SPKI pin, would then ask to pair again).

**Telemote's controller** (`ios/Packages/Protocols/Sources/AndroidTVRemote`):
- `TVDevice.port` is the control port (6466 when unknown). Pairing uses the next port (6467).
- One client certificate per install (label `AndroidTVRemoteAdapter.clientIdentityLabel`,
  `"androidtv"`), shared by every Android TV. Forgetting one TV keeps it; account deletion or a reset
  deletes it. After `SecretAck` the controller stores
  `extras["androidtv.pairing"] = "polo-v2"`, then opens the control port.
- A wrong code (wrong length, not hexadecimal, or a check byte that does not match) is asked again on
  the same connection. `STATUS_BAD_SECRET`, or the TV closing its dialog, starts a new pairing
  connection, which shows a new code. Limits per pairing: 10 codes, 5 connections, 10 s per TV reply.
- Control: ready at the first `remote_start`, within 10 s; a TV that takes longer is `.timedOut`.
- Silence: with PING negotiated, the watch starts at the TV's first ping on the connection. Then 16 s
  without a message in either direction closes the connection (checked every 2 s), and the session
  manager reconnects. Commands count, because the TV does not ping while they arrive (§7.3).
- The controller never reconnects on its own. On a drop it publishes `.disconnected` (after a framing
  error, `.failed(.protocolViolation)`), and the session manager reconnects.
- How each way of refusing or dropping this remote ends (a paired TV, with stored credentials):

  | The TV | Control connections | Result |
  | --- | --- | --- |
  | sends a TLS alert during the handshake | 1 | `.pairingRequired` |
  | sends a TLS alert after the handshake (TLS 1.3) | 1 | `.pairingRequired` |
  | drops the connection during the handshake | 2 | `.unreachable`, retried |
  | closes or resets the connection before any message | 2 | `.unreachable`, retried |
  | accepts, then sends no `remote_start` for 10 s (slow) | 1 | `.timedOut`, retried |
  | closes once, then answers (its service was restarting) | 2 | connected |
  | forgets the remote while connected | as above, on the reconnect | `.disconnected`, then as above |
  | shows another certificate on 6466 than on 6467 | 1 | connected: the 6466 certificate is the pin |
  | shows a certificate that differs from the pin | 1 | `.certificateChanged`, and no pairing until the user decides |

  Tests: suite "Android TV reconnects" in `ControllerReconnectTests.swift` (on `FakeAndroidTV`, one
  case per `FakeAndroidTV.Refusal`), and `MockTVIntegrationTests.aRefusalWithoutAnAlertIsNotLostPairing`
  against the mock TV with Network.framework TLS. The mock refuses without an alert, so that test
  expects `.unreachable`.
- No result deletes anything: the TV's credentials and the client certificate stay until a new pairing
  succeeds or the user removes the TV. The controller never deletes either.
- With a pairing screen (`connect(pairing:)`), only `.pairingRequired` (a TLS alert) pairs again in the
  same call. After `.certificateChanged` the app must clear the TV's credentials before pairing again.
- To pair again on purpose (the user's **Pair again**), the app removes this TV's credentials and
  connects with a pairing screen. Keep a copy and restore it if pairing fails or is cancelled.
  Never delete the client certificate for this: other Android TVs know it.
- `SessionManager` retries `.unreachable` and `.timedOut` (`TVError.isTransient`). It treats
  `.pairingRequired` and `.certificateChanged` as permanent and parks the session in `.failed`, so the
  user sees the re-pair flow, not a retry loop. A cancelled connect ends in `.cancelled`, whatever the
  transport reports while it closes.

## 10. Device and firmware differences

| Devices | Behaviour | Source |
| --- | --- | --- |
| Android 9 Sony, Philips, TCL, Humax | TLS handshake failures for tronikos clients; Google's app works | [#5][t-i5], [#7][t-i7], [#12][t-i12], [#16][t-i16] |
| Old Remote Service | `_androidtvremote._tcp`, protocol v1; updating the Remote Service fixes it | [#12][t-i12] |
| Fire TV | No Remote Service | [HA docs][ha-docs-limits] |
| Netflix (app) | Injected keys do not work, not even from Google's app | [HA docs][ha-docs-limits] |
| Xiaomi | Unreachable when off; cannot be turned on | [HA docs][ha-docs-limits] |
| TCL | Unreachable when off unless "Screenless service" is enabled | [HA docs][ha-docs-limits] |
| NVIDIA SHIELD | To turn it on, disable the "Simplified wake buttons" options; voice needs chunks of at least 8 KiB | [HA docs][ha-docs-limits], [tronikos L46-L47][t-voice-consts] |
| Sony BRAVIA, Sharp, Chromecast HD | IME counters must come from the key inject | [#51][t-i51] |
| Sharp (Android TV 11), Sony | Voice needs 20480-byte chunks | [#49][t-i49], [#51][t-i51] |
| Philips TPM171E, Nexus Player | No volume level in volume reports | wiki and Swift library captures (`real-device-captures.json`) |
| STRONG Leap S3 Pro | No MAC address in the certificate subject | [discussion #31][t-d31] |
| Some devices | mDNS answers with several addresses | [HA config_flow][ha-zeroconf] |
| Some devices | Disconnect every 15 s until rebooted | [HA docs][ha-docs-limits] |
| Many devices | `market://launch?id=` no longer opens apps (2026 Play Store change) | [#46][t-i46] |

**Restarting the TV** (troubleshooting step, issue #28). Menu names from Google's help pages, read
2026-12-19:

| Language | Google TV ([help][gtv-restart]) | Older Android TV ([help][atv-restart]) |
| --- | --- | --- |
| English | Settings > System > Restart | Settings > About > Restart |
| French | Paramètres > Système > Redémarrer | Paramètres > À propos > Redémarrer |
| Spanish (es-419) | Configuración > Sistema > Reiniciar | Configuración > Información > Reiniciar |
| Turkish | Ayarlar > Sistem > Yeniden başlat | Ayarlar > Hakkında > Yeniden başlat |
| Arabic | الإعدادات > النظام > إعادة التشغيل | (page in English) |

Google's streamers can also be unplugged for one minute ([help][chromecast-restart]).

## 11. Security and privacy

- **Pinning.** TOFU pinning is only for RFC 1918, link-local and ULA addresses (CLAUDE.md). Do not pair
  with a public address.
- **Never log** the pairing code, alpha, IME values, voice audio, the device name, the MAC or the IP
  address. The mock prints the code on purpose: it plays the TV screen, and it is TEST-ONLY.
- **The client key** belongs in the Keychain. Recommendation (product decision):
  `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`. The certificate identifies this phone, so a new
  phone pairs again.
- **Parsing.** Decoders must be defensive: frame size limits, a depth limit, partial decoding of proto2
  `required` fields, and validation of every field before use. A message field that a TV repeats
  merges in place, so n occurrences cost linear time. The fuzz fixtures and tests cover this (§13).

## 12. Schemas (`shared/proto/androidtv/`)

- **`polo.proto` (pairing).** AOSP `polo.proto` (Apache-2.0, Copyright 2009 Google Inc.,
  [source][a-proto]), as changed by tronikos (Apache-2.0, [source][t-proto-polo]). The change replaces the
  v1 type/payload envelope with one `OuterMessage` field per message (fields 10-41), following louis49's
  `pairingmessage.proto` (MIT).
- **`remotemessage.proto` (control).** louis49 (MIT, Copyright (c) 2021 louis49,
  [source][l-proto]), as extended by tronikos (Apache-2.0, [source][t-proto-remote]):
  - key code comments from AOSP `keycodes.h`
  - `RemoteEditInfo.insert` moved to field 1, and `RemoteImeObject` added
  - `edit_info` made repeated
  - voice fields from [PR #35][t-pr35]
- **Our changes.** Headers and comments only (marked "Telemote:"), and LF line endings. The wire format
  is unchanged.
- **Code generation notes.**
  - `polo.proto` is proto2 with `required` fields: decode with partial decoding, then validate.
  - Set `protocol_version = 2` explicitly.
  - `remotemessage.proto` is proto3: TVs write explicit defaults, and an empty submessage still has to
    be written (`12 00`).
  - `RemoteError` nests `RemoteMessage`: set a depth limit.

`RemoteMessage` fields, as seen in the references (each message sets exactly one field):

| Field | Name | Direction | Used |
| --- | --- | --- | --- |
| 1 | remote_configure | both | yes |
| 2 | remote_set_active | both | yes |
| 3 | remote_error | TV → client | logged |
| 8 / 9 | remote_ping_request / remote_ping_response | TV → client / client → TV | yes |
| 10 | remote_key_inject | client → TV | yes |
| 20 | remote_ime_key_inject | TV → client | yes |
| 21 | remote_ime_batch_edit | both | yes |
| 22 | remote_ime_show_request | TV → client | yes |
| 30 / 31 / 32 | remote_voice_begin / payload / end | both / both / client → TV | with VOICE |
| 40 | remote_start | TV → client | yes |
| 50 | remote_set_volume_level | TV → client | yes |
| 51 | remote_adjust_volume_level | — | not used by any reference |
| 60 / 61 | remote_set_preferred_audio_device / remote_reset_preferred_audio_device | — | not used by any reference |
| 90 | remote_app_link_launch_request | client → TV | yes |

## 13. Fixtures, mock and tests

- **Fixtures.** [`shared/protocol-fixtures/androidtv/README.md`](../../shared/protocol-fixtures/androidtv/README.md)
  describes them:
  - every message in both directions, as frames with decoded JSON
  - pairing-secret vectors and the client certificate vector
  - split streams and malformed input
  - published captures from real devices
- **Mock TV.** [`tools/mock-tvs/androidtv/README.md`](../../tools/mock-tvs/androidtv/README.md):
  `node tools/mock-tvs/androidtv/server.mjs` starts a mock with pairing and control on 127.0.0.1.
- **Self-test.** `node tools/mock-tvs/androidtv/selftest.mjs` runs 28 steps:
  - fixtures, pairing over TLS byte for byte against the fixtures
  - keys, long press, power, volume, IME, app links, voice
  - unpaired clients, SPKI pinning, ping timeouts, malformed frames, saved pairings

  All steps passed on 2026-12-13 (Node v27.0.0-alpha; uses only APIs stable since Node 22).
- **Secret cross-check.** `python tools/mock-tvs/androidtv/crosscheck_secret.py` recomputes the
  pairing secrets with Python's standard library, the way tronikos does. It agreed on 2026-12-13.
- **Suggested CI** (in `ci.yml`, which the CEO owns): the self-test, the cross-check and
  `node tools/mock-tvs/androidtv/gen-fixtures.mjs --check`.
- **Swift tests** (Linux CI): `swift test --package-path ios/Packages/Protocols --filter AndroidTVRemoteTests`.
  They cover the wire codec and framing, every fixture, fuzzing with fixed seeds, the pairing and
  control state machines, and the controller against a scripted fake TV, including every way a TV can
  refuse a forgotten remote (§9). All 101 tests in 13 suites passed on Linux CI on 2026-12-13.
- **Integration with the mock** (macOS only): start
  `node tools/mock-tvs/androidtv/server.mjs --nonce a1b2`, then run
  `TELEMOTE_INTEGRATION=1 swift test --package-path ios/Packages/Protocols --filter MockTVIntegrationTests`.
  One test pairs with a Keychain certificate over Network.framework TLS, sends commands, and
  reconnects with the stored pin. Another checks the mock's refusal of an unknown client, a close
  without an alert: it ends in `.unreachable`, and nothing is deleted. With them, 103 tests in 14 suites
  passed on macOS CI on 2026-12-13.
- **Kotlin twin** (`android/protocols/androidtv`, `object AndroidTvAdapter`, #39):
  `& android/gw.ps1 -Tag androidtv :protocols:androidtv:test`. It is a port of the Swift adapter. The
  files and test classes have the same names (`WireTest`, `FuzzTest`, `FuzzLimitTest`,
  `ControllerReconnectTest`, ...), so the parser table below holds for both; the certificates' RSA
  keys also come from Transport's `X509` (`DerTest`, `DerFuzzTest` in `:transport`). Differences:
  - The timers are `:protocols:support` helpers (`KeepAliveSupervisor`, `mapTVErrors`). They run on the
    adapter's scope and time source, so the controller tests use virtual time.
  - A cancelled caller gets its own `CancellationException`, not `TVError.Cancelled`. Only a connect
    that `disconnect()` ended reports `TVError.Cancelled`.
  - Sometimes a `connect()` comes while a connect that `disconnect()` cancelled is still closing (the
    app goes to the background and comes straight back). It waits for that connect to finish, then
    starts anew; Swift reports `.cancelled` there.
  - Pairing closes its connection before it waits for its reader: a read blocked on a socket ends
    only when the socket closes (`pairingEndsReadsThatWaitOnTheSocket`).
  - `MockTvIntegrationTest` (with `TELEMOTE_INTEGRATION=1`, as `android.yml` sets it) starts the mock
    itself, on two consecutive free ports with `--nonce a1b2`. It pairs, sends commands and
    reconnects, then checks the refusal without an alert. It runs over Transport's
    `SocketStreamConnector`. The mock's TEST-ONLY `client-a` and `client-b` keys come in as
    `PrivateKeyClientIdentity`.

  111 tests passed locally on 2026-12-16 with the integration tests on.
- **Parsers and their fuzz tests.** Everything that reads TV data, and what tests it. Nothing may trap,
  hang or take more than linear time.

  | Parser | Code | Tests |
  | --- | --- | --- |
  | Frame decoder: varint length of at most 5 bytes, payload of at most 65,536 bytes | `Wire/Framing.swift` | `fuzz/malformed.json` frame cases; random chunking and random streams (`FuzzTests`); boundaries (`WireTests`); the largest frame one byte at a time, and 65,536 empty frames (`FuzzLimitTests`) |
  | Protobuf reader: tags of at most 32 bits, varints of at most 10 bytes, lengths and fixed32/64 checked against the bytes left, depth of at most 32 | `Wire/ProtobufReader.swift` | `fuzz/malformed.json` payload cases; random bytes and mutations (`FuzzTests`); the depth limit exactly (`FuzzLimitTests`) |
  | Control messages: `RemoteMessage` and its sub-messages | `Messages/Remote*.swift` | every control fixture and capture (`MessageFixtureTests`); mutations (`FuzzTests`); a field repeated 200,000 times (`FuzzLimitTests`) |
  | Pairing messages: `OuterMessage`, with proto2 `required` fields | `Messages/PoloMessages.swift` | every pairing fixture; mutations (`FuzzTests`); repeated options (`FuzzLimitTests`) |
  | Control session: configure, ping, volume, IME and app reports | `Protocol/RemoteSession.swift` | `ControlProtocolTests`; mutated messages through `receive` (`FuzzLimitTests`) |
  | Pairing handshake: status and message order | `Pairing/PairingHandshake.swift` | `PairingProtocolTests`; mutated messages at every step (`FuzzLimitTests`) |
  | Pairing inbox: at most 64 buffered messages | `Pairing/MessageInbox.swift` | `MessageInboxTests` |
  | The TV's certificate, read for its RSA key (§6.3) | `PairingSecret` in `Protocol/PairingCode.swift`; DER parsing is Transport's `X509`, fuzzed in its `DERTests` | `PairingProtocolTests`; mutated certificates (`FuzzLimitTests`) |
  | The code the user types | `PairingCode` in `Protocol/PairingCode.swift` | the fixture's invalid codes (`PairingProtocolTests`) |
- **Committed test keys.** These private keys are in the repository on purpose:
  - `tools/mock-tvs/androidtv/certs/*.TEST-ONLY.key.pem`
  - the PKCS#1 key inside `client-certificate-vector.json`

  They are throwaway RSA keys, generated on 2026-12-13 by `certs/generate.sh` (OpenSSL) only for the
  mock TV and these fixtures, and used nowhere else. Never use them outside tests. Secret scanners may
  flag them: allow-list `tools/mock-tvs/androidtv/certs/` and that fixture file.

## 14. Corrections to the spec (`TV_Remote_Claude_Code_Prompt.md`)

| Spec | Says | Finding |
| --- | --- | --- |
| §6.4 | "volume level, power state" among the control messages | They are **reports from the TV**. Volume changes use keys; power is toggled with KEYCODE_POWER. Setting an absolute volume is not used by any reference (§7.7). |
| §6.4 | Voice only if confirmed in the references | **Confirmed in the references** (tronikos PR #35, user reports on Sharp and Sony); not yet tested by us. 8 kHz, 16-bit mono, 20480-byte chunks, end-of-speech handling (§8). |
| §6.4 | Covers Sony, Philips, TCL, Hisense and Xiaomi sets | Android 9 Sony, Philips and TCL sets can fail at the TLS stage (open issue); Xiaomi is unreachable when off (§10). |
| §6.4 | Port the `.proto` files after a license check | Done: Apache-2.0 and MIT, attribution in §12. |
| §4 (`Capability` enum) | `appList`, `channelList`, `inputList`, `inputSwitch` | **Not available** through Remote v2 for Android TV: no list APIs, and TV_INPUT and the HDMI keys are not in the TvKeys table (§7.4, §7.6). A passthrough app link switches inputs on some TCL sets, but the ids differ by model and cannot be read from the TV, so Telemote shows no Source button (§7.9, issue #27). |
| §5 item 3 | Fingerprint with each brand's info endpoint | Android TV has **no HTTP info endpoint**. Identify by the TLS certificate on port 6467 (needs a client certificate; fails on some Android 9 sets) (§3). |
| §5 item 1 | mDNS `_androidtvremote2._tcp` | Correct. `_androidtvremote._tcp` marks the old v1 Remote Service, which we do not support (§2). |
| §5 item 6 | "Android TV expose[s] [the MAC] via their info APIs" | There is no info API. A MAC appears only in some server certificate subjects, and the TXT `bt` value is probably Bluetooth. Wake-on-LAN for Android TV is unreliable; many sets cannot be woken over the network at all (§3, §7.4). |
| §6.7 | For Google TV Bravias, REST adds input switching and power status | Power status is already in Remote v2 (`remote_start`); only **input switching** is a real gain from REST. |
| §7.2 item 2 | Keyboard with live sync, paste, clear, enter | Text is **inserted at the cursor** in most apps and replaces in some; no reliable clear except DEL key presses; YouTube accepts text only while its own keyboard is open (§7.5). |
| §7.2 item 4 | Voice search: speech-to-text, then text injection or deep links | Native voice exists on TVs that negotiate VOICE (§8). Keep speech-to-text as the fallback. |
| §7.2 item 5 | App launcher with real app icons, Android TV deep links | **No app list or icons** come from the TV. Use a curated deep-link list. `market://launch?id=` package launch is broken since 2026 (§7.6). |
| §7.2 item 13 | Game pad layout (D-pad + A/B/X/Y) where supported | Over Remote v2 the game pad is **D-pad, A, B, X, Y and MODE only**. Other game pad buttons are not injectable (§7.4). |
| §8.1 | Android TV 6-character code entry | Correct: 6 hex digits (0-9, A-F), case-insensitive. The check byte catches typos locally (§6.3). |
| §8.3 | Android TV "Network standby" | Add "clear the Android TV Remote Service storage" for repeated pairing requests, and "Screenless service" for TCL (§9, §10). |
| — | — | Netflix ignores injected keys on Android TV, even from Google's app (§10). |

## 15. Open questions (unverified)

1. Which client certificate profile do Android 9 TVs accept (Sony, Philips, TCL, Humax; [#5][t-i5])?
   Test `client-a` (ours) against `client-b` (tronikos-style) on such a TV.
2. Does a v2 TV answer a wrong secret with `STATUS_BAD_SECRET`, or does it just close the connection?
   Does it keep waiting while the user retypes the code? How long does it wait for the code?
3. Does the TV close the connection when the user cancels pairing on screen?
4. Which TLS versions do TVs offer? Does an unpaired client see the rejection only after connecting on
   TLS 1.3 TVs?
5. What is the SRV port of `_androidtvremote2._tcp` (6466?), and what exactly is TXT `bt`?
6. Does the TV accept `remote_set_volume_level` or `remote_adjust_volume_level` from the client?
7. Do TVs read `start` and `end` in IME edits, and in which unit? Can password fields be detected from
   `app_info.int2` (our `inputType` hypothesis)?
8. Can the voice format be configured (the "Voice config … 8000 16 2 0" log line)? Is the byte order
   little-endian?
9. Does the TV auto-repeat a key held with START_LONG?
10. Is there any way to reach the game pad device (other GamepadKeys) over Remote v2?
11. Does a factory reset give the TV a new key, so that the SPKI pin changes?
12. How many paired clients does a TV keep, and does pairing Telemote ever push out Google's app?

## 16. Real-TV checks

Only a real TV can answer these. The adapter already handles every outcome below (§9), so a surprise
means a fix, not a crash. The owner's device test pass records the answer for each TV model here and in
§10. Write down only the outcome, never a certificate, its subject or its fingerprint: the subject can
hold the TV's MAC address, and this repository is public.

1. **Do ports 6466 and 6467 show the same certificate?**
   - How: from a computer on the same network, make a throwaway client certificate (both ports ask
     for one):
     `openssl req -x509 -newkey rsa:2048 -nodes -subj /CN=check -days 1 -keyout k.pem -out c.pem`.
     Then run
     `openssl s_client -connect <TV address>:6467 -cert c.pem -key k.pem </dev/null 2>/dev/null | openssl x509 -noout -fingerprint -sha256`,
     run it again with port 6466, and compare the two fingerprints. A bare TLS connection starts no
     pairing on the TV. Port 6466 refuses this certificate. Over TLS 1.3 it shows its own certificate
     first. If 6466 prints no fingerprint (TLS 1.2), the question stays open, which is fine.
   - Expected: the same certificate (*unverified*).
   - The adapter works either way: the pairing port is never pinned, and the pin is the control port's
     certificate, taken on the first control connection after pairing (test
     `theControlPortsOwnCertificateIsPinned`, both cases).
2. **How does the control connection end when the TV has forgotten this remote?**
   - How: pair Telemote and connect. Then make the TV forget it: in the TV's settings, clear the
     storage of the system app Android TV Remote Service (some TVs also list paired remotes). An open
     Telemote reconnects by itself; otherwise open it.
   - Expected: the TV refuses with a TLS alert, and Telemote shows the pairing flow within a few
     seconds.
   - If Telemote keeps reconnecting instead, the TV only closed or reset the connection, as our Node
     mock does. That is a finding: by the owner's rule (issue #21) Telemote then never asks to pair on
     its own, so the user must remove the TV and add it again.
   - Only a packet capture shows which §9 row the TV matched: a TLS alert, a FIN or a RST from port
     6466 (Wireshark on the same network). Note it if one was taken.
   - Also try a factory reset: if the TV gets a new key, Telemote shows `.certificateChanged` (§15,
     item 11).
3. **Does the TV keep pinging while idle, and in standby?**
   - How: connect, leave the remote untouched for two minutes with the screen on, then two minutes in
     standby (screen off, TV still on the network).
   - Expected: Telemote stays connected the whole time, with no "reconnecting".
   - The adapter copes either way: silence is watched only after the TV's first ping on a connection.
     A TV that stops pinging costs at most one reconnect, and the new connection is not watched until
     the TV pings again.

<!-- References -->
[tronikos]: https://github.com/tronikos/androidtvremote2
[t-readme]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/README.md
[t-pair-ver]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/pairing.py#L30-L34
[t-pair-timeout]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/pairing.py#L26
[t-pair-timeout2]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/pairing.py#L141
[t-pair-req]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/pairing.py#L56-L88
[t-pair-code]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/pairing.py#L37-L139
[t-pair-flow]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/pairing.py#L177-L210
[t-finish]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/androidtv_remote.py#L392-L403
[t-base-framing]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/base.py#L42-L73
[t-errmsg]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/remote.py#L34-L38
[t-voice-consts]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/remote.py#L42-L47
[t-features]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/remote.py#L50-L61
[t-features-default]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/remote.py#L100-L108
[t-key]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/remote.py#L145-L170
[t-text]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/remote.py#L172-L195
[t-applink]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/remote.py#L197-L205
[t-voice]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/remote.py#L207-L245
[t-voice-chunk]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/remote.py#L246-L276
[t-configure]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/remote.py#L294-L312
[t-setactive]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/remote.py#L313-L314
[t-ime-state]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/remote.py#L315-L331
[t-volume]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/remote.py#L332-L338
[t-start]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/remote.py#L339-L343
[t-ping]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/remote.py#L344-L346
[t-error]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/remote.py#L347-L351
[t-idle]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/remote.py#L375-L385
[t-reset]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/remote.py#L156
[t-voice-stream]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/voice_stream.py#L31-L45
[t-namemac]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/androidtv_remote.py#L28-L50
[t-tls]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/androidtv_remote.py#L53-L58
[t-ports]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/androidtv_remote.py#L64-L97
[t-gencert]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/androidtv_remote.py#L212-L227
[t-connect]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/androidtv_remote.py#L239-L292
[t-reconnect]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/androidtv_remote.py#L294-L323
[t-getnamemac]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/androidtv_remote.py#L344-L361
[t-applink2]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/androidtv_remote.py#L434-L445
[t-cert]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/certificate_generator.py#L18-L45
[t-proto-polo]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/polo.proto
[t-proto-remote]: https://github.com/tronikos/androidtvremote2/blob/387de891bd7d0cacf44ede7841470db153c53009/src/androidtvremote2/remotemessage.proto
[t-i5]: https://github.com/tronikos/androidtvremote2/issues/5
[t-i7]: https://github.com/tronikos/androidtvremote2/pull/7
[t-i11]: https://github.com/tronikos/androidtvremote2/issues/11
[t-i12]: https://github.com/tronikos/androidtvremote2/issues/12
[t-i16]: https://github.com/tronikos/androidtvremote2/issues/16
[t-i22]: https://github.com/tronikos/androidtvremote2/pull/22
[t-i28]: https://github.com/tronikos/androidtvremote2/issues/28
[t-i29]: https://github.com/tronikos/androidtvremote2/issues/29
[t-i32]: https://github.com/tronikos/androidtvremote2/issues/32
[t-i34]: https://github.com/tronikos/androidtvremote2/issues/34
[t-pr35]: https://github.com/tronikos/androidtvremote2/pull/35
[t-i46]: https://github.com/tronikos/androidtvremote2/issues/46
[t-i49]: https://github.com/tronikos/androidtvremote2/issues/49
[t-i51]: https://github.com/tronikos/androidtvremote2/issues/51
[t-d10]: https://github.com/tronikos/androidtvremote2/discussions/10
[t-d31]: https://github.com/tronikos/androidtvremote2/discussions/31
[louis49]: https://github.com/louis49/androidtv-remote
[l-secret]: https://github.com/louis49/androidtv-remote/blob/0e82d72ec067b6452e0e2266720ba5e023821bf6/src/pairing/PairingManager.js#L24-L35
[l-proto]: https://github.com/louis49/androidtv-remote/blob/0e82d72ec067b6452e0e2266720ba5e023821bf6/src/remote/remotemessage.proto
[l-read]: https://github.com/louis49/androidtv-remote/blob/0e82d72ec067b6452e0e2266720ba5e023821bf6/src/remote/RemoteManager.js#L46-L50
[kud]: https://github.com/kud/androidtv-remote
[k-secret]: https://github.com/kud/androidtv-remote/blob/e1e32c6846c9589a4916bf57125300b6876da64d/src/pairing/pairing-manager.ts#L75-L86
[k-read]: https://github.com/kud/androidtv-remote/blob/e1e32c6846c9589a4916bf57125300b6876da64d/src/remote/remote-manager.ts#L85-L88
[swiftlib]: https://github.com/odyshewroman/AndroidTVRemoteControl
[s-status]: https://github.com/odyshewroman/AndroidTVRemoteControl/blob/32393c3d672c285c4acbd1d42d6873e9b9a523e2/Sources/AndroidTVRemoteControl/Network/PairingNetwork/PairingNetwork.swift#L26-L35
[s-ping]: https://github.com/odyshewroman/AndroidTVRemoteControl/blob/32393c3d672c285c4acbd1d42d6873e9b9a523e2/Sources/AndroidTVRemoteControl/Network/CommandNetwork/Ping.swift#L20-L50
[s-deeplink]: https://github.com/odyshewroman/AndroidTVRemoteControl/blob/32393c3d672c285c4acbd1d42d6873e9b9a523e2/Sources/AndroidTVRemoteControl/Commands/DeepLink.swift#L26-L28
[aosp-polo]: https://android.googlesource.com/platform/external/google-tv-pairing-protocol/+/c731915e80d9e2ccb755b97e7fdd280bbea07f70
[a-proto]: https://android.googlesource.com/platform/external/google-tv-pairing-protocol/+/c731915e80d9e2ccb755b97e7fdd280bbea07f70/proto/polo.proto
[a-alpha]: https://android.googlesource.com/platform/external/google-tv-pairing-protocol/+/c731915e80d9e2ccb755b97e7fdd280bbea07f70/java/src/com/google/polo/pairing/PoloChallengeResponse.java#83
[a-gamma]: https://android.googlesource.com/platform/external/google-tv-pairing-protocol/+/c731915e80d9e2ccb755b97e7fdd280bbea07f70/java/src/com/google/polo/pairing/PoloChallengeResponse.java#148
[a-session]: https://android.googlesource.com/platform/external/google-tv-pairing-protocol/+/c731915e80d9e2ccb755b97e7fdd280bbea07f70/java/src/com/google/polo/pairing/PairingSession.java#480
[a-verify-ack]: https://android.googlesource.com/platform/external/google-tv-pairing-protocol/+/c731915e80d9e2ccb755b97e7fdd280bbea07f70/java/src/com/google/polo/pairing/PairingSession.java#89
[a-symbol]: https://android.googlesource.com/platform/external/google-tv-pairing-protocol/+/c731915e80d9e2ccb755b97e7fdd280bbea07f70/java/src/com/google/polo/pairing/PairingSession.java#320
[a-errors]: https://android.googlesource.com/platform/external/google-tv-pairing-protocol/+/c731915e80d9e2ccb755b97e7fdd280bbea07f70/java/src/com/google/polo/wire/protobuf/ProtobufWireAdapter.java#261
[a-v1-framing]: https://android.googlesource.com/platform/external/google-tv-pairing-protocol/+/c731915e80d9e2ccb755b97e7fdd280bbea07f70/java/src/com/google/polo/wire/protobuf/ProtobufWireAdapter.java#122
[aosp-tvkeys]: https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/jni/com_android_server_tv_TvKeys.h
[aosp-gamepad]: https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/jni/com_android_server_tv_GamepadKeys.h
[aosp-uinput]: https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/jni/com_android_server_tv_TvUinputBridge.cpp
[aosp-uinput-send]: https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/jni/com_android_server_tv_TvUinputBridge.cpp#386
[opentv]: https://github.com/levhakobyan/OpenTV-Remote
[o-ime]: https://github.com/levhakobyan/OpenTV-Remote/blob/a3e9c04977783c76ee491795406dfc14d2eb99e4/android/app/src/main/java/com/luma/remote/protocol/AndroidImeSession.kt#L116-L127
[o-private]: https://github.com/levhakobyan/OpenTV-Remote/blob/a3e9c04977783c76ee491795406dfc14d2eb99e4/android/app/src/main/java/com/luma/remote/protocol/AndroidImeSession.kt#L184
[badugi]: https://github.com/badugisoft/gtv-remote
[b-cert]: https://github.com/badugisoft/gtv-remote/blob/8463e35846bbad4f4e59bc184147823004a6a520/Sources/GTVRemote/Core/Security/CertificateManager.swift#L89-L148
[b-strip]: https://github.com/badugisoft/gtv-remote/blob/8463e35846bbad4f4e59bc184147823004a6a520/Sources/GTVRemote/Core/Network/TVConnectionManager.swift#L423-L445
[droso]: https://github.com/drosoCode/atvremote
[g-secret]: https://github.com/drosoCode/atvremote/blob/967d9ff8e74cae4b5cb149696f7a05ceb0a128c4/pkg/common/secret.go#L11-L25
[legvan]: https://github.com/Legvan/tv-remote
[wiki]: https://github.com/Aymkdn/assistant-freebox-cloud/wiki/Google-TV-(aka-Android-TV)-Remote-Control-(v2)
[ha-docs]: https://www.home-assistant.io/integrations/androidtv_remote/
[ha-docs-limits]: https://www.home-assistant.io/integrations/androidtv_remote/#limitations-and-known-issues
[ha-flow]: https://github.com/home-assistant/core/tree/dev/homeassistant/components/androidtv_remote
[ha-zeroconf]: https://github.com/home-assistant/core/blob/dev/homeassistant/components/androidtv_remote/config_flow.py#L170-L200
[ha-manifest]: https://github.com/home-assistant/core/blob/dev/homeassistant/components/androidtv_remote/manifest.json
[ha-107649]: https://github.com/home-assistant/core/issues/107649
[play-service]: https://play.google.com/store/apps/details?id=com.google.android.tv.remote.service
[kodi-pr]: https://github.com/xbmc/xbmc/pull/29072
[tm-27]: https://github.com/haliluguracikgoz-max/telemote/issues/27
[uc-128]: https://github.com/unfoldedcircle/feature-and-bug-tracker/issues/128
[ha-hdmi]: https://community.home-assistant.io/t/android-tv-hdmi/234411
[ha-hdmi-51]: https://community.home-assistant.io/t/android-tv-hdmi/234411/51
[ha-hdmi-56]: https://community.home-assistant.io/t/android-tv-hdmi/234411/56
[ha-hdmi-78]: https://community.home-assistant.io/t/android-tv-hdmi/234411/78
[ha-hdmi-87]: https://community.home-assistant.io/t/android-tv-hdmi/234411/87
[ha-hdmi-91]: https://community.home-assistant.io/t/android-tv-hdmi/234411/91
[ha-hdmi-92]: https://community.home-assistant.io/t/android-tv-hdmi/234411/92
[ha-hdmi-107]: https://community.home-assistant.io/t/android-tv-hdmi/234411/107
[a-passthrough]: https://developer.android.com/reference/android/media/tv/TvContract#buildChannelUriForPassthroughInput(java.lang.String)
[a-livetv-inputs]: https://android.googlesource.com/platform/packages/apps/TV/+/4e256ebdeb1333af4f2b9832d61078965e4a672f/AndroidManifest_common.xml#139
[ha-remote-turnon]: https://github.com/home-assistant/core/blob/cb3a9c93afeb59d5f39e2d148c6e0b8b8085dbff/homeassistant/components/androidtv_remote/remote.py#L95-L109
[ha-mp-play]: https://github.com/home-assistant/core/blob/cb3a9c93afeb59d5f39e2d148c6e0b8b8085dbff/homeassistant/components/androidtv_remote/media_player.py#L204-L206
[philipsjs-sources]: https://github.com/danielperna84/ha-philipsjs/blob/ade6feb9c792d25e82083f68cf783391f7fe5150/haphilipsjs/__init__.py#L1026-L1042
[gtvw-inputs]: https://github.com/falghamdi125/Google-TV-Remote-for-Windows/blob/a4d6609dc2afa6295a97ef61151504fd002d32cd/gtvremote/inputs.py#L34-L44
[gtv-dashboard]: https://support.google.com/googletv/answer/15158065
[gtv-restart]: https://support.google.com/googletv/answer/10070482
[atv-restart]: https://support.google.com/androidtv/answer/7308736
[chromecast-restart]: https://support.google.com/chromecast/answer/7021381
