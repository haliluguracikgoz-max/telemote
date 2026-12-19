# LG webOS (2014+): SSAP protocol notes

Owner: LG brand session. Status: researched 2026-12-13 against current reference implementations
and public on-device logs; the iOS adapter implements it (section 17). **No real TV was contacted**
for this document; everything below comes from the sources linked inline (section 1 lists them
with licenses). Fixtures live in [`shared/protocol-fixtures/lg/`](../../shared/protocol-fixtures/lg/README.md),
the mock TV in [`tools/mock-tvs/lg/`](../../tools/mock-tvs/lg/README.md).

Evidence tags used throughout:

- **[verified]**: LG's own Apache-2.0 code (Connect SDK) or at least two independent sources, at
  least one of them an on-device capture or a maintainer's hardware test.
- **[single source]**: one credible source (a capture, a maintainer's test or a reference client).
- **[unverified]**: inferred, contradictory or not observed; needs a test on real hardware.

## 0. Adapter checklist (TL;DR)

1. Discover via SSDP `urn:lge-com:service:webos-second-screen:1` (multicast entitlement) or a
   unicast TCP probe of 3001 then 3000 (section 2).
2. Connect `wss://<ip>:3001/` first, `ws://<ip>:3000/` only as a fallback after a refused
   connection, TLS failure or a 10 s handshake timeout; remember the working scheme per TV
   (section 3). Hostname verification off, TOFU pin of the TV certificate, only for RFC 1918 /
   link-local / ULA addresses. Send no `Origin` header.
3. Send `{"id":…,"type":"hello","payload":{}}` (the `payload` key is mandatory), then
   `ssap://system/getSystemInfo`, then `register` with **our unsigned manifest** (section 6) and
   the stored `client-key` if any (section 5).
4. Handle: `response` with `pairingType:"PROMPT"` (prompt shown, wait up to 130 s), `registered`
   (store `client-key`, Keychain, keyed by the hello `deviceUUID`), `error` `403 cancelled`
   (user declined or 120 s timeout), `400 prevent registering…` (TV booting: retry), and
   `403 Pairing rejected: blacklisted certificate detected` (only signed manifests: we never send one).
5. Unique ids per connection; correlate by id; treat `returnValue:false` and `type:"error"` as
   failures; parse defensively (section 4).
6. Request `getPointerInputSocket` and open the returned `socketPath` for buttons, pointer move,
   click and scroll (section 9). Volume, launch, inputs, channels, IME, power and screen use SSAP
   requests (section 7).
7. Subscribe to volume, foreground app and power state (section 8). Keepalive: WebSocket ping
   every 10 s, drop after no pong for 5 s.
8. Power on is Wake-on-LAN only (webOS 3.0+, setting must be on), with both wired and Wi-Fi MACs
   learned from `com.webos.service.connectionmanager/getinfo` (section 11).

## 1. References

Learned from (permissive licenses only; GPL/LGPL/AGPL code was never read for copying):

| Project | Lang | License | Last activity (pushed) | Used for |
| --- | --- | --- | --- | --- |
| [ConnectSDK/Connect-SDK-Android-Core](https://github.com/ConnectSDK/Connect-SDK-Android-Core) | Java | Apache-2.0 ("Copyright (c) 2014 LG Electronics") | 2026-01-02 | LG's own client: unsigned manifest, permission groups, pointer socket, IME, envelopes |
| [ConnectSDK/Connect-SDK-iOS](https://github.com/ConnectSDK/Connect-SDK-iOS) (core in submodule Connect-SDK-iOS-Core) | Obj-C | Apache-2.0 | 2026-03-03 | cross-check of the Android core |
| [home-assistant-libs/aiowebostv](https://github.com/home-assistant-libs/aiowebostv) | Python | Apache-2.0 | 2026-12-12 | Home Assistant's library: handshake order, timeouts, quirks, power state logic |
| [home-assistant/core `webostv`](https://github.com/home-assistant/core/tree/dev/homeassistant/components/webostv) | Python | Apache-2.0 | daily | SSDP matcher, user logs in issues |
| [hobbyquaker/lgtv2](https://github.com/hobbyquaker/lgtv2) | Node | MIT | 2026-11-25 | scheme fallback, keepalive, webOS 26 unsigned fallback, cert facts, endpoint notes |
| [chros73/bscpylgtv](https://github.com/chros73/bscpylgtv) (maintained fork of aiopylgtv) | Python | MIT | 2026-09-30 | PIN / COMBINED / LGSWITCH-PIN pairing, webOS 26 compatibility manifest, button list |
| [bendavid/aiopylgtv](https://github.com/bendavid/aiopylgtv) | Python | MIT | 2022-04-12 (stale) | history only |
| [supersaiyanmode/PyWebOSTV](https://github.com/supersaiyanmode/PyWebOSTV) | Python | MIT | 2025-09-30 | IME and pointer payloads |
| [klattimer/LGWebOSRemote](https://github.com/klattimer/LGWebOSRemote) | Python | MIT | 2026-11-10 | SSDP scan, commands |
| [jareksedy/WebOSClient](https://github.com/jareksedy/WebOSClient) | Swift | MIT | 2026-11-06 | a Swift client on `URLSessionWebSocketTask` (screen-off payload, webOS 26 failure report) |
| [Tenzer/alga](https://github.com/Tenzer/alga) | Python | MIT | 2026-12-11 | webOS 26 unsigned migration, permissions that stay unavailable |
| [JPersson77/LGTVCompanion](https://github.com/JPersson77/LGTVCompanion) | C++ | MIT | 2026-12-13 | webOS 26 evidence (unsigned prompt, pointer socket permission) |
| [Orishas/webostv-webos26-fix](https://github.com/Orishas/webostv-webos26-fix) | Python | Apache-2.0 | 2026 | list of calls that work unsigned on webOS 26 |
| [Seagey/couch-tv](https://github.com/Seagey/couch-tv) | JavaScript, Python | MIT | 2026-12-13 | real-TV reports from releases 4.10.2 to 11.2.0 ([docs/LG.md](https://github.com/Seagey/couch-tv/blob/HEAD/docs/LG.md)); `INPUT_HUB` over the pointer socket ([bridge/lg.py](https://github.com/Seagey/couch-tv/blob/HEAD/bridge/lg.py)) |

Observation sources (issues, logs; facts cited, nothing copied): Home Assistant core issues
[#131981](https://github.com/home-assistant/core/issues/131981),
[#147557](https://github.com/home-assistant/core/issues/147557),
[#172703](https://github.com/home-assistant/core/issues/172703),
[#178294](https://github.com/home-assistant/core/issues/178294),
[#179669](https://github.com/home-assistant/core/issues/179669),
[#180025](https://github.com/home-assistant/core/issues/180025),
[#182486](https://github.com/home-assistant/core/issues/182486),
[#183602](https://github.com/home-assistant/core/issues/183602),
[#193097](https://github.com/home-assistant/core/issues/193097);
aiowebostv issues/PRs linked inline;
[LGTVCompanion#347](https://github.com/JPersson77/LGTVCompanion/issues/347),
[#351](https://github.com/JPersson77/LGTVCompanion/issues/351);
[lgtv2#52](https://github.com/hobbyquaker/lgtv2/issues/52);
[alga#616](https://github.com/Tenzer/alga/pull/616), [alga#648](https://github.com/Tenzer/alga/issues/648);
[WebOSClient#12](https://github.com/jareksedy/WebOSClient/issues/12);
[async_upnp_client#154](https://github.com/StevenLooman/async_upnp_client/issues/154);
[openhab-addons#7243](https://github.com/openhab/openhab-addons/issues/7243) (binding is EPL-2.0: log
only); [homebridge-lgwebos-tv#101](https://github.com/grzegorz914/homebridge-lgwebos-tv/issues/101);
[PyWebOSTV#29](https://github.com/supersaiyanmode/PyWebOSTV/issues/29);
[LGWebOSRemote#71](https://github.com/klattimer/LGWebOSRemote/issues/71);
[couch-tv#89](https://github.com/Seagey/couch-tv/issues/89), [#136](https://github.com/Seagey/couch-tv/issues/136);
[omarchytv#173](https://github.com/piermark/omarchytv/issues/173) (no license: observation only).

Not used: GPL-3.0 projects (for example canapestudio/webmote) were at most used to find primary
sources and were never copied. LG's "Network IP Control" (TCP 9761, AES, 8-digit key from the TV's
menu) is a different, opt-in protocol and out of scope.

## 2. Discovery

### 2.1 SSDP [verified]

- Search target: `urn:lge-com:service:webos-second-screen:1`. Connect SDK's discovery filter uses
  it ([WebOSTVService.java](https://github.com/ConnectSDK/Connect-SDK-Android-Core/blob/HEAD/src/com/connectsdk/service/WebOSTVService.java),
  `discoveryFilter`), and Home Assistant's `webostv/manifest.json` matches `st` on it.
- M-SEARCH (multicast `239.255.255.250:1900`, or unicast to `<ip>:1900` when the multicast
  entitlement is missing, spec §5):

  ```
  M-SEARCH * HTTP/1.1
  HOST: 239.255.255.250:1900
  MAN: "ssdp:discover"
  MX: 2
  ST: urn:lge-com:service:webos-second-screen:1
  ```
- Real response captured from a webOS 4.1 TV
  ([async_upnp_client#154](https://github.com/StevenLooman/async_upnp_client/issues/154)), values redacted:

  ```
  HTTP/1.1 200 OK
  Location: http://192.168.1.50:1048/
  Cache-Control: max-age=1800
  Server: WebOS/4.1.0 UPnP/1.0
  EXT:
  USN: uuid:<uuid>::urn:lge-com:service:webos-second-screen:1
  ST: urn:lge-com:service:webos-second-screen:1
  Date: <date>
  ```
- The LOCATION port differs per announced service and is not fixed (one TV in that capture used
  1048, 1492, 1760 and 1792 for its different services): never hard-code it. The description XML behind LOCATION was not captured in any source:
  `friendlyName`/`modelName` fields there are **[unverified]**; use hello + `getSystemInfo` instead.
- The same TV also answers as a DLNA MediaRenderer, with `Server: Linux/i686 UPnP/1,0 DLNADOC/1.50 LGE WebOS TV/Version 0.9`
  and a header `DLNADeviceName.lge.com: %5bLG%5d%20webOS%20TV%20SM8200PLA` (URL-encoded TV name),
  captured in the same issue; the [LGWebOSRemote scanner](https://github.com/klattimer/LGWebOSRemote/blob/HEAD/LGTV/scan.py)
  reads that header for the TV name **[verified]**. Handy for the device list.
- The second-screen service and the DLNA renderer announce **different** USN uuids on the same TV
  (same capture). Persist the SSDP uuid only as a discovery hint; the identity key is the hello
  `deviceUUID` (section 5.1). **[unverified]** whether `deviceUUID` equals the second-screen uuid.

### 2.2 Unicast probe and manual IP

- Without SSDP: TCP-connect `<ip>:3001` (then `:3000`) with a 2 s timeout (aiowebostv's
  `CONNECT_TIMEOUT`), then do the WebSocket upgrade + `hello`; a `hello` reply with
  `"deviceOS":"webOS"` confirms an LG TV. Port 3000 on some firmware accepts TCP and then closes
  or hangs the upgrade ([aiowebostv#783](https://github.com/home-assistant-libs/aiowebostv/pull/783)),
  so a TCP connect alone does not prove the service is there.
- mDNS: no reference implementation discovers LG TVs through mDNS. AirPlay-capable LG TVs (2018+)
  advertise `_airplay._tcp` and HomeKit models `_hap._tcp`, which could serve as hints only
  **[unverified]**; do not rely on them.

## 3. Transport

### 3.1 Ports and schemes [verified]

| Port | Scheme | Notes |
| --- | --- | --- |
| 3001 | `wss` | Present since the 2018 models (the LG certificate below is valid from 2018-03-12); required by webOS 22 firmware ([aiowebostv#112](https://github.com/home-assistant-libs/aiowebostv/pull/112)) and "2023+ firmware" ([lgtv2 1.7.0 notes](https://github.com/hobbyquaker/lgtv2/blob/HEAD/CHANGELOG.md)). |
| 3000 | `ws` | Legacy; the only option on pre-2018 TVs (webOS ≤ 3.5, lgtv2 1.7.0 notes) **[single source]**. Closed or broken on recent firmware: a webOS 26 C6 (43.21.60) accepts TCP and closes ([aiowebostv#783](https://github.com/home-assistant-libs/aiowebostv/pull/783)). |

Connection algorithm, matching aiowebostv (since #783) and lgtv2 (since 1.7.0): try `wss://ip:3001/`
first; on connection refused, TLS failure or no upgrade/hello within 10 s, try `ws://ip:3000/`;
remember which one worked per TV and start with it next time. The WebSocket path is `/`.

### 3.2 TLS certificate (TOFU) [verified]

- The TV does **not** present a per-device self-signed certificate. lgtv2's maintainer documented
  (CHANGELOG 1.8.0, `verifyCert: 'lg' | 'tofu'`) that 2018–2023 models (firmware up to late 2025)
  all serve the same leaf certificate `CN=LGE TV SSG` (serial 0x2001), issued by
  `LGE SSG Intermediate CA` (serial 0x1007) under `LG webOS TV Root CA`, valid
  2018-03-12 … 2034-08-15. Fingerprints (SHA-256), verified on an OLED65C17LB:
  intermediate `E2:BD:64:64:D3:F5:1C:1B:95:B7:69:7D:9D:67:73:C3:3D:94:12:EB:A0:29:9C:56:8C:34:93:7D:3F:E6:8A:A0`,
  leaf `11:C5:B1:C5:90:77:50:AB:B9:DA:2A:66:65:CC:CE:2B:B2:88:A5:83:F4:5A:33:39:E7:1F:87:BF:2F:80:85:52`.
- Consequence: the certificate's private key is on every TV of that generation, so the certificate
  does not authenticate an individual TV. The CN never matches the IP, so hostname verification
  must be disabled. aiowebostv (`ssl=False`), bscpylgtv (`CERT_NONE`) and Connect SDK (custom trust
  manager) all disable normal validation.
- Connect SDK (2018 change "PLAT-38706") compares the certificate's public key with an LG key
  bundled in the SDK and then sends an extra frame
  `{"type":"verification","id":N,"payload":{"public-key":1|-1,"validity":1|-1}}` after `registered`
  ([WebOSTVServiceSocketClient.java](https://github.com/ConnectSDK/Connect-SDK-Android-Core/blob/HEAD/src/com/connectsdk/service/webos/WebOSTVServiceSocketClient.java)).
  No other client sends it and TVs work without it: Telemote does not send it.
- Telemote policy (spec §12): pin the leaf certificate's SHA-256 (or SPKI SHA-256) per TV on first
  use, only when the TV address is RFC 1918 / link-local / ULA; reject public addresses. The pin
  protects against a different device later answering on that IP, not against someone holding the
  shared key. The webOS 26 certificate was not captured anywhere: whether 2024+ models still use
  the shared leaf is **[unverified]** (open question 3).
- The pointer socket (section 9) is on the same port and certificate: apply the same pin.

### 3.3 Other transport facts

- `Origin` header: webOS 26 closes on-TV web apps' SSAP connections with close code 1008
  "invalid origin" ([omarchytv#173](https://github.com/piermark/omarchytv/issues/173)). Clients on
  other devices that send no `Origin` (aiohttp, `ws`, `URLSessionWebSocketTask` defaults) work. Do
  not set one. **[single source]** for the 1008 behaviour.
- Message sizes: aiowebostv allows 8 MiB on the main socket ("based on channel list size") and 8 KiB
  on the pointer socket (the TV sends nothing there). Use the same limits.
- Keepalive: aiowebostv pings every 10 s (`HEARTBEAT`, "a busy TV can take over 3s to answer");
  lgtv2 pings every 10 s and drops after a 5 s grace period. The TV answers WebSocket pings
  **[verified]**. It is not known whether the TV pings the client (**[unverified]**): answer pings anyway.
- Ids: the TV does not answer a request that reuses an id already used on the same connection
  ([HA core#147557](https://github.com/home-assistant/core/issues/147557), maintainer analysis)
  **[single source]**. Use a per-connection counter.

## 4. Message envelopes

All frames on the main socket are JSON text frames. Client to TV:

```json
{"type":"hello","id":"h1","payload":{}}
{"type":"register","id":"register_0","payload":{…}}
{"type":"request","id":"5","uri":"ssap://audio/volumeUp","payload":{}}
{"type":"subscribe","id":"6","uri":"ssap://audio/getVolume","payload":{}}
{"type":"unsubscribe","id":"6","uri":"ssap://audio/getVolume"}
```

TV to client:

```json
{"type":"hello","payload":{…}}
{"type":"response","id":"5","payload":{"returnValue":true}}
{"type":"registered","id":"register_0","payload":{"client-key":"…"}}
{"type":"error","id":"5","error":"401 insufficient permissions","payload":{}}
```

Rules (all **[verified]** across Connect SDK, aiowebostv, lgtv2 unless tagged):

- `id` is chosen by the client; the TV echoes it unchanged (numbers stay numbers, strings stay
  strings: openHAB uses numbers, aiowebostv strings). Correlate by id, compare as strings.
- `payload` may be omitted in requests without arguments on most firmware, but **always send
  `"payload":{}`**: webOS 25 (fw 33.20.60) ignores a `hello` without it
  ([HA core#147557](https://github.com/home-assistant/core/issues/147557),
  [aiowebostv#500](https://github.com/home-assistant-libs/aiowebostv/pull/500)).
- Success: `type:"response"`, usually with `payload.returnValue:true`. Failure comes in two forms:
  1. `type:"error"` with `error:"<code> <text>"` (Connect SDK splits it at the first space). Seen:
     `400 prevent registering your device with TV`, `401 insufficient permissions`,
     `401 insufficient permissions (not registered)`, `403 cancelled`,
     `403 Pairing rejected: blacklisted certificate detected`, `404 no such service or method`,
     `500 Application error` (catalogue: [`errors.json`](../../shared/protocol-fixtures/lg/errors.json)).
     A `500` is how a service reports its own failure, with the details in `payload`, for example
     `{"type":"error","error":"500 Application error","payload":{"returnValue":false,"state":"Active","errorCode":"-102","errorText":"The current state must be 'Screen Off'"}}`
     (OLED55C8PLA, webOS 4.4.3, [HA core#183602](https://github.com/home-assistant/core/issues/183602))
     or `{"serviceName":"com.webos.service.update","returnValue":false,"errorCode":-1,"errorText":"com.webos.service.update is not running."}`.
     `errorCode` is a string on some services and a number on others: accept both.
  2. `type:"response"` whose payload has `returnValue:false`. lgtv2 (1.7.0 notes) and Connect SDK
     treat it as a failure; no capture of it was found **[single source]**. Handle it the same way.
- A subscription's updates all carry the subscribe id. Some firmware omits `subscribed:true`
  (webOS 6.0, and after an input switch, see section 8) **[single source]**.
- Unknown `type` values must be ignored, not treated as fatal. Unsolicited frames with an unknown
  id must be ignored.
- Defensive parsing: reject non-object JSON, non-string `type`, non-object `payload` (aiowebostv
  treats a missing payload as `{}` and a non-object payload as invalid). Never trust array
  lengths, string lengths or nesting depth; cap them.

## 5. Handshake and pairing

### 5.1 hello [verified]

```json
→ {"id":"hello","type":"hello","payload":{}}
← {"type":"hello","payload":{"protocolVersion":1,"deviceType":"tv","deviceOS":"webOS",
   "deviceOSVersion":"4.1.0","deviceOSReleaseVersion":"11.2.0",
   "deviceUUID":"<uuid>","pairingTypes":["PIN","PROMPT","COMBINED","LGSWITCH-PIN"]}}
```

- webOS 6.4 lists `["PIN","PROMPT","COMBINED"]`; the four-entry list above comes from a webOS 26
  generation TV (release 11.2.0, [HA core#172703](https://github.com/home-assistant/core/issues/172703));
  bscpylgtv v0.5.3 added "support for all available pairing types" **[single source]**.
- `deviceOSReleaseVersion` is the marketing-relevant version (for example `"11.2.0"` on
  webOS 26-generation firmware, including 2022–2025 models upgraded through webOS Re:New, seen in
  [HA core#172703](https://github.com/home-assistant/core/issues/172703)). Use it instead of
  `getCurrentSWInformation`, which needs a signed manifest (section 6).
- `deviceUUID` is the TV's stable identity: Connect SDK drops the stored client key when it changes
  ([WebOSTVServiceSocketClient.java](https://github.com/ConnectSDK/Connect-SDK-Android-Core/blob/HEAD/src/com/connectsdk/service/webos/WebOSTVServiceSocketClient.java)).
  Key the Keychain entry and the TOFU pin by it. It is a device identifier: never send it to analytics.

### 5.2 getSystemInfo before register [single source]

aiowebostv sends `ssap://system/getSystemInfo` between hello and register
("Newer webOS versions require system info to be retrieved before registration",
[aiowebostv#501](https://github.com/home-assistant-libs/aiowebostv/pull/501)) and ignores an error
reply. Response (OLED65C25LB):

```json
{"returnValue":true,"features":{"dvr":true},"receiverType":"DVB","modelName":"OLED65C25LB",
 "serialNumber":"<serial>","programMode":true}
```

Older firmware: `{"features":{"3d":true,"dvr":true},"receiverType":"dvb","modelName":"65UF950T-TA","returnValue":true}`
([homebridge-lgwebos-tv#101](https://github.com/grzegorz914/homebridge-lgwebos-tv/issues/101)).
`serialNumber` is personal data: never log it or send it anywhere.

### 5.3 register

Request (Telemote's manifest, section 6.4; `client-key` only when we have one):

```json
{"type":"register","id":"register_0","payload":{
  "forcePairing":false,"pairingType":"PROMPT","client-key":"<stored key>",
  "manifest":{"manifestVersion":1,"appVersion":"1.0","permissions":["LAUNCH", "…"]}}}
```

Outcomes:

| Situation | TV frames | Evidence |
| --- | --- | --- |
| First pairing, user accepts | `{"type":"response","id":"register_0","payload":{"pairingType":"PROMPT","returnValue":true}}` then, after the user presses Accept, `{"type":"registered","id":"register_0","payload":{"client-key":"<key>"}}` | [verified] Connect SDK, aiowebostv, lgtv2 |
| Stored key valid | `registered` immediately (no prompt, no PROMPT ack) | [verified] |
| `registered` without `client-key` | keep the stored key | [single source] [aiowebostv#737](https://github.com/home-assistant-libs/aiowebostv/pull/737) |
| User declines | `{"type":"error","id":"register_0","error":"403 cancelled","payload":{}}` | [single source] lgtv2 source comment "e.g. "403 cancelled" when the user declines on the TV" |
| No answer for 120 s | the TV removes the prompt and sends `403 cancelled` | [single source] [aiowebostv#818](https://github.com/home-assistant-libs/aiowebostv/pull/818) (OLED65C3, webOS 23) |
| TV still booting, key valid | `{"type":"error","id":"register_0","error":"400 prevent registering your device with TV","payload":{}}`: transient, reconnect after a short delay | [single source] [aiowebostv#798](https://github.com/home-assistant-libs/aiowebostv/pull/798) (webOS 4.1) |
| Signed manifest on webOS 26 | `{"type":"error","id":"register_0","error":"403 Pairing rejected: blacklisted certificate detected","payload":{}}` before any prompt | [verified] section 6.2 |
| Stored key unknown to the TV (TV reset, key removed in the TV's device list) | treated like no key: PROMPT ack and a prompt, then a new key | [unverified] (consistent with lgtv2 emitting `key` "the TV forgot the old one") |

Notes:

- The PROMPT ack is a `response` frame with the register id: a client must not treat it as the end
  of the handshake ([aiowebostv#720](https://github.com/home-assistant-libs/aiowebostv/issues/720),
  [omarchytv#173](https://github.com/piermark/omarchytv/issues/173)).
- Timeouts: hello / getSystemInfo / register first reply 10 s each (aiowebostv `RECEIVE_TIMEOUT`);
  prompt answer 130 s (`PAIRING_TIMEOUT`, "above the 120s after which the TV cancels the prompt").
- Store the `client-key` in the Keychain (shared access group, spec §4) under the TV's
  `deviceUUID`. It is a credential: never log it, never send it to the backend (ADR 0001).
  In public logs keys are 32 hex characters; treat it as an opaque string up to 256 characters.
- Requests sent before `registered` (other than hello and getSystemInfo) fail with
  `401 insufficient permissions (not registered)` ([HA core#172703](https://github.com/home-assistant/core/issues/172703#issuecomment-5333190080))
  **[single source]**.

### 5.4 PIN pairing [single source]

Advertised in `pairingTypes`. bscpylgtv 0.5.3 and Connect SDK implement it: register with
`"pairingType":"PIN"`, the TV shows a PIN and answers `{"type":"response","id":"register_0","payload":{"pairingType":"PIN","returnValue":true}}`,
then the client sends `{"type":"request","id":"register_1","uri":"ssap://pairing/setPin","payload":{"pin":"123456"}}`
and receives `registered` with the key. lgtv2's maintainer could not test PIN on hardware. Telemote
uses PROMPT (works everywhere); PIN is a fallback candidate if a firmware ever drops PROMPT.
The PIN length and the exact reply to a wrong PIN are **[unverified]**. `COMBINED` and
`LGSWITCH-PIN` semantics are **[unverified]**.

## 6. The signed manifest and permissions (licensing / IP finding)

### 6.1 What the "signed manifest" is

Most community libraries register with a manifest copied from LG's own "LG Remote App":
`appId:"com.lge.test"`, a `signed` block (its own permission list, `created`, `serial`, …) and a
`signatures` array whose `signature` is RSA-SHA256 (`{"algorithm":"RSA-SHA256","keyId":"test-signing-cert","signatureVersion":1}`
in its base64 header). That signature was produced with LG's private signing key. It is **not**
published under any license by LG: a GitHub code search finds it in no LG-owned repository, only in
third-party copies. Shipping it would mean shipping a proprietary credential extracted from LG's
app, which spec §6.9/§7.2 forbids ("Do not ship anything that depends on extracted proprietary keys
or certificates").

### 6.2 Evidence

1. **LG's own Apache-2.0 SDK never used the signature.** Connect SDK's `WebOSTVServiceSocketClient`
   builds `manifest = {"manifestVersion":1, "permissions":[…]}` (appId, vendorId, localizedAppNames
   commented out), unchanged from the initial commit (b25c7f49cf, 2014-08-15) to today. Its
   permission groups ([WebOSTVDeviceService.java](https://github.com/ConnectSDK/Connect-SDK-Android-Core/blob/HEAD/src/com/connectsdk/service/webos/WebOSTVDeviceService.java)):
   open `LAUNCH, LAUNCH_WEBAPP, APP_TO_APP, CONTROL_AUDIO, CONTROL_INPUT_MEDIA_PLAYBACK, UPDATE_FROM_REMOTE_APP`;
   protected `CONTROL_POWER, READ_INSTALLED_APPS, CONTROL_DISPLAY, CONTROL_INPUT_JOYSTICK, CONTROL_INPUT_MEDIA_RECORDING, CONTROL_INPUT_TV, READ_INPUT_DEVICE_LIST, READ_NETWORK_STATE, READ_TV_CHANNEL_LIST, WRITE_NOTIFICATION_TOAST, CONTROL_BLUETOOTH, CHECK_BLUETOOTH_DEVICE, CONTROL_USER_INFO, CONTROL_TIMER_INFO, READ_SETTINGS, CONTROL_TV_SCREEN`;
   personal activity `CONTROL_INPUT_TEXT, CONTROL_MOUSE_AND_KEYBOARD, READ_CURRENT_CHANNEL, READ_RUNNING_APPS`.
   An unsigned manifest with explicit permissions is therefore LG's own documented way to pair.
2. **webOS 26 blacklists the signed manifest.** Firmware 43.00.92+ (2026 models, for example
   43.21.60 / 43.21.62 / 43.21.71) and 2022–2025 models upgraded to release 11.2.0 (C2, G3, C5, G5),
   plus a 43UR9000PUA, answer the register with
   `403 Pairing rejected: blacklisted certificate detected` before showing any prompt:
   [HA core#172703](https://github.com/home-assistant/core/issues/172703),
   [#179669](https://github.com/home-assistant/core/issues/179669),
   [aiowebostv#718](https://github.com/home-assistant-libs/aiowebostv/issues/718),
   [LGTVCompanion#347](https://github.com/JPersson77/LGTVCompanion/issues/347),
   [lgtv2 2.0.1](https://github.com/hobbyquaker/lgtv2/blob/HEAD/CHANGELOG.md),
   [alga#648](https://github.com/Tenzer/alga/issues/648),
   [WebOSClient#12](https://github.com/jareksedy/WebOSClient/issues/12).
   A user's replay test ([HA core#172703 comment](https://github.com/home-assistant/core/issues/172703#issuecomment-5333190080),
   G5, 11.2.0) isolated the trigger: the `signatures` block alone (the appId does not matter); a
   key paired earlier plus the signed manifest still gets 403 and then
   `401 insufficient permissions (not registered)`, so affected TVs must be paired again unsigned.
3. **Unsigned pairing shows the normal prompt and grants what a remote needs** (on webOS 26 and on
   older firmware): hello/getSystemInfo, `connectionmanager/getinfo` (MACs), `getPointerInputSocket`
   and every button tried (LEFT … GUIDE, 0–9, AMAZON), volume and mute, `getPowerState`,
   foreground app, `listLaunchPoints`/`listApps`, launch, `getExternalInputList` + `switchInput`,
   `getChannelList`, `getSoundOutput`, `getSystemSettings` (read), `system/turnOff`:
   [Orishas/webostv-webos26-fix](https://github.com/Orishas/webostv-webos26-fix) (C2 on webOS 26),
   [LGTVCompanion#351](https://github.com/JPersson77/LGTVCompanion/issues/351),
   [HA core#193097](https://github.com/home-assistant/core/issues/193097),
   [#182486](https://github.com/home-assistant/core/issues/182486) (MACs still reported),
   bscpylgtv's [compatibility manifest](https://github.com/chros73/bscpylgtv/blob/HEAD/docs/manifests/manifest-comp.json)
   ("compatibility manifest for webOS26 and later versions").
4. **The pointer socket needs the right permissions in the unsigned list.** lgtv2 2.0.2 (2026-09-05):
   the webOS 26 fallback manifest must request `CONTROL_INPUT_TEXT` and `CONTROL_MOUSE_AND_KEYBOARD`,
   otherwise `getPointerInputSocket` fails with `401 insufficient permissions`
   ([lgtv2#52](https://github.com/hobbyquaker/lgtv2/issues/52); also LGTVCompanion#351).
5. **What unsigned pairing does not grant**, even when listed: `com.webos.service.update/getCurrentSWInformation`
   (`READ_UPDATE_INFO`) → `401 insufficient permissions`; `settings/setSystemSettings`
   (`WRITE_SETTINGS`, picture/sound settings) → 401 on C6, G4, C31, CX and QNED models
   ([HA core#180025](https://github.com/home-assistant/core/issues/180025),
   [#193097](https://github.com/home-assistant/core/issues/193097),
   [aiowebostv#728](https://github.com/home-assistant-libs/aiowebostv/issues/728),
   [alga#616](https://github.com/Tenzer/alga/pull/616)). The `createAlert` "luna call" trick returns
   `500 Application error … Not allowed to call method` for some methods on webOS 26.
6. On firmware that does not blacklist, a corrupted signature still registers but silently drops the
   signed-only permissions ([aiowebostv#729](https://github.com/home-assistant-libs/aiowebostv/pull/729),
   C2 33.31.68): elevated rights come from the signature, the prompt grants the outer list.

### 6.3 Permission map

Required permission per URI. Only the pointer socket and the signed-only rows are evidenced; the
others are inferred from permission names and from which lists work, and are what the mock
enforces (**[unverified]** per row, therefore Telemote requests all of them).

| URI | Permission |
| --- | --- |
| `audio/*`, `com.webos.service.apiadapter/audio/*` | `CONTROL_AUDIO` |
| `system.launcher/launch`, `system.launcher/open`, `com.webos.applicationManager/launch` | `LAUNCH` |
| `system.launcher/close` | `CLOSE` |
| `com.webos.applicationManager/listLaunchPoints`, `listApps` | `READ_INSTALLED_APPS` |
| `com.webos.applicationManager/getForegroundAppInfo`, `com.webos.media/getForegroundAppInfo` | `READ_RUNNING_APPS` |
| `tv/channelUp`, `tv/channelDown`, `tv/openChannel`, `tv/switchInput` | `CONTROL_INPUT_TV` |
| `tv/getChannelList` | `READ_TV_CHANNEL_LIST` |
| `tv/getCurrentChannel`, `tv/getChannelProgramInfo` | `READ_CURRENT_CHANNEL` |
| `tv/getExternalInputList` | `READ_INPUT_DEVICE_LIST` |
| `system/turnOff` | `CONTROL_POWER` |
| `com.webos.service.tvpower/power/turnOffScreen` / `turnOnScreen`, `com.webos.service.tv.power/*` | `CONTROL_TV_SCREEN` or `CONTROL_POWER` |
| `com.webos.service.tvpower/power/getPowerState` | `READ_POWER_STATE` |
| `com.webos.service.ime/*` | `CONTROL_INPUT_TEXT` |
| `com.webos.service.networkinput/getPointerInputSocket` | `CONTROL_MOUSE_AND_KEYBOARD` (+ `CONTROL_INPUT_TEXT`), **[verified]** 401 without |
| `media.controls/*` | `CONTROL_INPUT_MEDIA_PLAYBACK` |
| `system.notifications/createToast` | `WRITE_NOTIFICATION_TOAST` |
| `com.webos.service.connectionmanager/getinfo` | `READ_NETWORK_STATE` |
| `settings/getSystemSettings` | `READ_SETTINGS` |
| `system/getSystemInfo`, `api/getServiceList` | none (works before registration) |
| `com.webos.service.update/getCurrentSWInformation` | `READ_UPDATE_INFO`: signed only, **[verified]** 401 unsigned |
| `settings/setSystemSettings` | `WRITE_SETTINGS`: signed only, **[verified]** 401 unsigned |

### 6.4 Recommendation (compliant approach)

1. Ship **only our own unsigned manifest**: no `signed`, no `signatures`, no `appId:"com.lge.test"`,
   nothing copied from LG's app. Exact bytes:
   [`manifest.json`](../../shared/protocol-fixtures/lg/manifest.json):

   ```json
   {"manifestVersion":1,"appVersion":"1.0","permissions":[
     "LAUNCH","LAUNCH_WEBAPP","APP_TO_APP","CLOSE",
     "CONTROL_AUDIO","CONTROL_DISPLAY","CONTROL_INPUT_JOYSTICK","CONTROL_INPUT_MEDIA_PLAYBACK",
     "CONTROL_INPUT_TEXT","CONTROL_INPUT_TV","CONTROL_MOUSE_AND_KEYBOARD","CONTROL_POWER",
     "CONTROL_TV_SCREEN","READ_APP_STATUS","READ_CURRENT_CHANNEL","READ_INPUT_DEVICE_LIST",
     "READ_INSTALLED_APPS","READ_NETWORK_STATE","READ_POWER_STATE","READ_RUNNING_APPS",
     "READ_SETTINGS","READ_TV_CHANNEL_LIST","WRITE_NOTIFICATION_TOAST"]}
   ```

   This is bscpylgtv's webOS 26 compatibility list minus the `TEST_*` entries and two permissions
   Telemote has no feature for (`READ_COUNTRY_INFO`, `READ_STORAGE_DEVICE_LIST`), which keeps it a
   subset of a list proven on webOS 26. Permission names are API identifiers needed for
   interoperability, not LG code. On real hardware, drop any entry whose removal breaks nothing.
2. **Never send, and never fall back to, a signed manifest** (unlike aiowebostv and lgtv2, which try
   signed first and retry unsigned). Firmware that blacklists it would refuse it anyway.
3. Every feature in spec §6.2 works with the prompt-granted permissions. Read the firmware version
   from hello `deviceOSReleaseVersion` and the model from `getSystemInfo`; do not use
   `getCurrentSWInformation`; build no feature on `setSystemSettings` (picture/sound settings).
4. Capability flags come from `api/getServiceList` and from actual errors: a 401 on a feature means
   "hide it" (spec §1, capability-driven UI), never a retry with more privileges.
5. Users upgrading from another app that paired signed are unaffected: our key is separate.

## 7. SSAP URI catalogue

Payloads below are exact; `→` is client to TV, `←` TV to client (`payload` only unless noted).
Every row has fixtures in the file named in its heading.

### 7.1 Volume and audio ([`ssap-audio.json`](../../shared/protocol-fixtures/lg/ssap-audio.json))

| URI | → payload | ← payload | Notes |
| --- | --- | --- | --- |
| `ssap://audio/volumeUp` / `volumeDown` | `{}` | `{"returnValue":true}` | Works for ARC/eARC soundbars that report `volume:-1`. With sound output `external_arc`, space repeated steps (aiowebostv delays consecutive steps). |
| `ssap://audio/setVolume` | `{"volume":12}` | `{"returnValue":true}` | 0…`maxVolume`. Hide the absolute slider when `volume` is -1 / not adjustable. |
| `ssap://audio/setMute` | `{"mute":true}` | `{"returnValue":true}` | |
| `ssap://audio/getVolume` (subscribe) | `{}` | webOS 5+ (LG CX): `{"volumeStatus":{"activeStatus":true,"adjustVolume":true,"maxVolume":100,"muteStatus":false,"volume":9,"mode":"normal","soundOutput":"tv_speaker"},"returnValue":true,"callerId":"secondscreen.client"}`; webOS 3.5 (49UJ6565): `{"returnValue":true,"volumeMax":100,"muted":false,"scenario":"mastervolume_tv_speaker","subscribed":true,"volume":9,"action":"requested","active":false}` | Parse both shapes ([verified]: [aiopylgtv#26](https://github.com/bendavid/aiopylgtv/issues/26) shows both from two TVs; aiowebostv handles both). Updates put `cause` inside `volumeStatus` (`"volumeUp"`, `"volumeDown"`, `"setVolume"`) and set `callerId` to `"com.webos.platformstarfish"` when the TV's own remote changed it, `"secondscreen.client"` for an SSAP client ([openhab-addons#9000](https://github.com/openhab/openhab-addons/issues/9000), [HA core#156874](https://github.com/home-assistant/core/issues/156874)). `soundOutput` can be `lgSoundSync`. |
| `ssap://audio/getStatus` (subscribe) | `{}` | newer firmware: a `volumeStatus` payload; one log shows volume frames that also carry top-level `"mute":false,"volume":25`, most likely the getStatus subscription (the log does not show which id is which, [HA core#156874](https://github.com/home-assistant/core/issues/156874)) **[unverified]**; old firmware: `{"scenario":"mastervolume_ext_speaker_arc","active":false,"action":"requested","volume":0,"returnValue":true,"subscribed":true,"mute":false,"changed":["…"]}` ([homebridge-lgwebos-tv#101](https://github.com/grzegorz914/homebridge-lgwebos-tv/issues/101)) or `{"returnValue":true,"scenario":"mastervolume_tv_speaker","volume":98,"mute":false}` ([node-red-contrib-lgtv#51](https://github.com/hobbyquaker/node-red-contrib-lgtv/issues/51)) | Note `mute` here versus `muted` in old getVolume. Prefer getVolume. |
| `ssap://com.webos.service.apiadapter/audio/getSoundOutput` (subscribe) | `{}` | `{"returnValue":true,"soundOutput":"tv_speaker","subscribed":true}` | Values: `tv_speaker`, `external_arc`, `external_optical`, `bt_soundbar`, `headphone`, `lineout`, … (lgtv2 README). |
| `ssap://com.webos.service.apiadapter/audio/changeSoundOutput` | `{"output":"external_arc"}` | `{"returnValue":true}` | Not in spec §6.2; optional. |

### 7.2 Apps ([`ssap-apps.json`](../../shared/protocol-fixtures/lg/ssap-apps.json))

| URI | → payload | ← payload | Notes |
| --- | --- | --- | --- |
| `ssap://system.launcher/launch` | `{"id":"netflix"}`, optional `"contentId"`, `"params":{}` | `{"returnValue":true,"id":"netflix","sessionId":"<base64>"}` | Response `id` is the app id; keep `sessionId` for close (Connect SDK). YouTube deep link: `{"id":"youtube.leanback.v4","params":{"contentTarget":"https://www.youtube.com/watch?v=…"}}` (lgtv2 README). |
| `ssap://system.launcher/close` | `{"id":"netflix"}` or `{"sessionId":"…"}` | `{"returnValue":true}` | |
| `ssap://system.launcher/open` | `{"target":"https://example.org"}` | `{"returnValue":true,"id":"com.webos.app.browser","sessionId":"…"}` | Opens the browser. Connect SDK reads `id` and `sessionId`; the `id` value shown is **[unverified]**. |
| `ssap://com.webos.applicationManager/listLaunchPoints` (subscribe) | `{}` | `{"subscribed":true,"launchPoints":[{"systemApp":true,"removable":false,"relaunch":false,"largeIcon":"http://<ip>:3000/resources/<hash>/icon_antenna.png","bgImages":[],"userData":"","id":"com.webos.app.livetv","title":"Live TV","bgColor":"","iconColor":"#a3c125","appDescription":"","lptype":"default","params":{},"bgImage":"…","unmovable":false,"icon":"http://<ip>:3000/resources/<hash>/…png","launchPointId":"com.webos.app.livetv_default","favicon":"","imageForRecents":"","tileSize":"normal"}],"caseDetail":{"change":["NEWLIST_FROM_SDP"]}}` | App grid source. Later updates have no `launchPoints` array: the payload is one launch point plus `change` and `id`; aiowebostv deletes on `"change":"removed"` and upserts otherwise (other `change` values **[unverified]**). Icons are plain-HTTP URLs on port 3000 (**[unverified]** whether they still load when ws:3000 is closed: fetch with a timeout and fall back to a generic tile). |
| `ssap://com.webos.applicationManager/listApps` | `{}` | `{"returnValue":true,"apps":[{"id":"…","title":"…","icon":"…",…}]}` | Includes hidden/system apps; prefer launch points for the UI. |
| `ssap://com.webos.applicationManager/getForegroundAppInfo` (subscribe) | `{}` | `{"subscribed":true,"appId":"com.webos.app.livetv","returnValue":true,"windowId":"","processId":""}` | [verified] capture: [openhab-addons#7243](https://github.com/openhab/openhab-addons/issues/7243). `appId` is `""` on the home screen on some firmware **[unverified]**; HDMI inputs show as `com.webos.app.hdmi1` … |
| `ssap://com.webos.media/getForegroundAppInfo` (subscribe) | `{}` | `{"returnValue":true,"foregroundAppInfo":[{"appId":"…","playState":"playing",…}]}` | Play state; 404 on webOS 6.0 (lgtv2 README). Optional: the transport controls must not depend on it. The item fields beyond `appId`/`playState` are **[unverified]**. |

### 7.3 Channels and inputs ([`ssap-tv.json`](../../shared/protocol-fixtures/lg/ssap-tv.json))

| URI | → payload | ← payload | Notes |
| --- | --- | --- | --- |
| `ssap://tv/channelUp` / `channelDown` | `{}` | `{"returnValue":true}` | Only meaningful in Live TV (`com.webos.app.livetv`); the pointer buttons `CHANNELUP`/`CHANNELDOWN` work in apps too. |
| `ssap://tv/openChannel` | `{"channelId":"1_25_15_15_2_515_8442"}` or `{"channelNumber":"15"}` | `{"returnValue":true}` | `channelId` is an opaque **string** (an integer-looking id breaks it: [LGWebOSRemote#71](https://github.com/klattimer/LGWebOSRemote/issues/71)). |
| `ssap://tv/getChannelList` | `{}` | `{"returnValue":true,"channelList":[{"channelId":"…","channelNumber":"15","channelName":"…","channelModeId":0,"channelModeName":"Terrestrial","channelTypeId":1,"channelTypeName":"Terrestrial Digital TV","physicalNumber":25,"majorNumber":15,"minorNumber":0,"isSkipped":false,"isLocked":false,"isScrambled":false,"isInvisible":false,"favoriteGroup":null,…}],"channelListCount":1}` | Item fields from Connect SDK's parser and the getCurrentChannel captures; the list-level fields other than `channelList` (`channelListCount`, …) are **[unverified]**. Can be megabytes (aiowebostv's 8 MiB limit). On TVs without tuned channels (HDMI-only setups, webOS 6.0) the TV **closes the WebSocket** (lgtv2 README): only request it while the foreground app is Live TV, and treat a close as "no channel list". |
| `ssap://tv/getCurrentChannel` (subscribe) | `{}` | `{"subscribed":true,"channelId":"1_25_15_15_2_515_8442","physicalNumber":25,"isScrambled":false,"channelTypeName":"Terrestrial Digital TV","isLocked":false,"dualChannel":{"dualChannelId":null,"dualChannelTypeName":null,"dualChannelTypeId":null,"dualChannelNumber":null},"isChannelChanged":false,"channelModeName":"Terrestrial","channelNumber":"15","isFineTuned":false,"channelTypeId":1,"isDescrambled":false,"isReplaceChannel":false,"isSkipped":false,"isHEVCChannel":false,"hybridtvType":null,"isInvisible":false,"favoriteGroup":null,"channelName":"BFM TV","channelModeId":0,"signalChannelId":"2_515_8442"}` | [verified] capture ([openhab-addons#7243](https://github.com/openhab/openhab-addons/issues/7243)), same fields in [homebridge-lgwebos-tv#101](https://github.com/grzegorz914/homebridge-lgwebos-tv/issues/101) and [PyWebOSTV#29](https://github.com/supersaiyanmode/PyWebOSTV/issues/29). `500 Application error` outside Live TV (lgtv2). See section 8 for the stalled-subscription quirk. |
| `ssap://tv/getChannelProgramInfo` | `{}` | `{"returnValue":true,"channel":{…},"programList":[…]}` | EPG; 500 without tuned channels. Shape **[unverified]**; not needed for Phase 1. |
| `ssap://tv/getExternalInputList` (subscribe) | `{}` | `{"returnValue":true,"devices":[{"id":"HDMI_1","label":"HDMI 1","port":1,"connected":true,"appId":"com.webos.app.hdmi1","icon":"http://<ip>:3000/resources/<hash>/pc.png","modified":true,"lastUniqueId":255,"hdmiPlugIn":true,"dongleConnected":false,"subList":[],"subCount":0,"favorite":false}, …]}` | Source of the input picker. `label` is the name the user sees, changed on the TV when they renamed the input (HDMI_1 `"PC"`, `modified:true`); an entry without a label is named by its id. `connected` says whether a device is plugged in. Current input: an input on screen is the foreground app, so the input whose `appId` is the foreground app id is the current one, as Home Assistant picks its current source ([media_player.py](https://github.com/home-assistant/core/blob/55fac39dc04c9cff0ac4271ff7263376b6f63024/homeassistant/components/webostv/media_player.py#L223-L234)) **[single source]**. The adapter reports it as `ControllerState.currentInputID` (fixture `subscriptions.json` `foreground-app.after-switchInput`). |
| `ssap://tv/switchInput` | `{"inputId":"HDMI_1"}` | `{"returnValue":true}` | Home Assistant switches inputs with it ([media_player.py](https://github.com/home-assistant/core/blob/55fac39dc04c9cff0ac4271ff7263376b6f63024/homeassistant/components/webostv/media_player.py#L342-L343)). Alternative: launch the input's `appId` with `system.launcher/launch` (couch-tv opens `com.webos.app.hdmi<N>` this way, [couch-tv#89](https://github.com/Seagey/couch-tv/issues/89)). No capture of a refused switch exists; the mock answers an unknown `inputId` with `500 Application error` (`switchInput.unknown-input`). |

### 7.4 Power and screen ([`ssap-power.json`](../../shared/protocol-fixtures/lg/ssap-power.json))

| URI | → payload | ← payload | Notes |
| --- | --- | --- | --- |
| `ssap://system/turnOff` | `{}` | `{"returnValue":true}` (often never arrives) | The TV may drop the socket before answering: fire and forget, then expect power-state updates or a close (aiowebostv). lgtv2 measured on webOS 6.0: WebSocket closes ~4 s after turnOff, port 3001 ~10 s later. |
| `ssap://system/turnOn` | `{}` | error `404 no such service or method` | Does not exist ([aiowebostv#805](https://github.com/home-assistant-libs/aiowebostv/pull/805)): power on = WOL. |
| `ssap://com.webos.service.tvpower/power/getPowerState` (subscribe) | `{}` | `{"returnValue":true,"state":"Active","subscribed":true}` | States: `Active`, `Active Standby`, `Suspend`, `Screen Off`, `Screen Saver`, `Power Off`. While shutting down `state` stays `Active` and `processing` announces it: `Request Power Off`, `Request Power Off Logo`, `Request Active Standby`, `Prepare Active Standby`, `Request Suspend`, `Prepare Suspend`; `Request Screen Saver` and `Screen On` do not mean off. Off = state in {Power Off, Suspend, Active Standby} or processing containing "power off" / "active standby" / "suspend" (aiowebostv's rule and tests). webOS 3.5 stays `Active` until it disappears. A wake shows `processing:"Prepare Power On"` with `reason:"wakeOnLan"` **[single source]**. |
| `ssap://com.webos.service.tvpower/power/turnOffScreen` | `{}` (WebOSClient sends `{"standbyMode":"active"}`) | `{"returnValue":true}`, then power state `Screen Off` | webOS ≥ 5. Audio keeps playing. |
| `ssap://com.webos.service.tvpower/power/turnOnScreen` | `{}` | `{"returnValue":true}`; when the screen is (or the service believes it is) on: error frame `500 Application error` with payload `{"returnValue":false,"state":"Active","errorCode":"-102","errorText":"The current state must be 'Screen Off'"}` | webOS 4.x has this one but not turnOffScreen, and it keeps answering -102 after a tv.power screen-off ([HA core#183602](https://github.com/home-assistant/core/issues/183602)). |
| `ssap://com.webos.service.tv.power/turnOffScreen` / `turnOnScreen` | `{"standbyMode":"active"}` | `{"returnValue":true}`; the first turnOnScreen after a turnOffScreen answers `500 Application error` with payload `{"returnValue":false,"errorText":"UnKnown Error","errorCode":"POWER_ERROR_0005"}` yet turns the screen on | webOS 4.x fallback when tvpower/turnOffScreen is 404 (OLED55C8PLA, webOS 4.4.3). Without `standbyMode`: `500 Application error`, payload `{"returnValue":false,"errorText":"Invalid standbyMode !!","errorCode":"POWER_ERROR_0003"}`. `"passive"` can leave the screen unable to turn back on (aiowebostv). No power-state push. ([HA core#183602](https://github.com/home-assistant/core/issues/183602), [aiowebostv#784](https://github.com/home-assistant-libs/aiowebostv/pull/784)) |

Algorithm: if `deviceOSReleaseVersion` major ≥ 5 use tvpower; else try tvpower and on 404 use
tv.power with `{"standbyMode":"active"}`; treat `POWER_ERROR_0005` on turnOnScreen as success.

### 7.5 Text input (IME) ([`ssap-ime.json`](../../shared/protocol-fixtures/lg/ssap-ime.json))

| URI | → payload | ← payload |
| --- | --- | --- |
| `ssap://com.webos.service.ime/registerRemoteKeyboard` (subscribe) | `{}` | first `{"returnValue":true,"subscribed":true}` **[unverified]**, then updates `{"currentWidget":{"focus":true,"contentType":"text","predictionEnabled":false,"correctionEnabled":false,"autoCapitalization":false,"hiddenText":false},"focusChanged":true}` (fields from Connect SDK's parser) |
| `ssap://com.webos.service.ime/insertText` | `{"text":"abc","replace":0}` | `{"returnValue":true}` |
| `ssap://com.webos.service.ime/deleteCharacters` | `{"count":3}` | `{"returnValue":true}` |
| `ssap://com.webos.service.ime/sendEnterKey` | `{}` | `{"returnValue":true}` |

- `replace`: Connect SDK and PyWebOSTV send `0`, bscpylgtv a boolean; `1`/`true` replaces the
  field's content **[single source]**. Telemote sends `0` for typing.
- Connect SDK keeps one IME request in flight, coalesces consecutive characters into one
  `insertText` and consecutive deletes into one `deleteCharacters`: copy that design for live sync
  (spec §7.2 item 2).
- `currentWidget.focus` tells whether a text field is focused: show the keyboard sheet only then;
  `hiddenText:true` means a password field (do not echo or log the text).
- The exact `contentType` values (`text`, `number`, `email`, …) are **[unverified]**.

### 7.6 System and misc ([`ssap-system.json`](../../shared/protocol-fixtures/lg/ssap-system.json))

| URI | → payload | ← payload | Notes |
| --- | --- | --- | --- |
| `ssap://system/getSystemInfo` | `{}` | section 5.2 | |
| `ssap://api/getServiceList` | `{}` | `{"returnValue":true,"services":[{"name":"api","version":1},{"name":"audio","version":1},…]}` | Capability hints. aiowebostv reads `services`; the item shape is **[unverified]**. |
| `ssap://com.webos.service.connectionmanager/getinfo` | `{}` | `{"p2pInfo":{"macAddress":"…"},"returnValue":true,"subscribed":false,"wifiInfo":{"macAddress":"…"},"wiredInfo":{"macAddress":"…"}}` | Uppercase MACs. Works unsigned ([HA core#193097](https://github.com/home-assistant/core/issues/193097)). 404 on webOS 2.0 ([HA core#178294](https://github.com/home-assistant/core/issues/178294)). MACs are personal data: Keychain/local only. |
| `ssap://media.controls/play` / `pause` / `stop` / `rewind` / `fastForward` | `{}` | `{"returnValue":true}` | Works for the TV's own players; many apps ignore it: prefer the pointer buttons `PLAY`, `PAUSE`, … for the remote. |
| `ssap://system.notifications/createToast` | `{"message":"…"}` | `{"returnValue":true,"toastId":"…"}` | `toastId` per WebOSClient's response model **[single source]**. Optional `iconData` (base64) + `iconExtension`. Not needed by spec §6.2. |
| `ssap://settings/getSystemSettings` | `{"category":"picture","keys":["pictureMode"]}` | `{"returnValue":true,"settings":{"pictureMode":"…"},…}` | Read only; shape **[unverified]**. Not used in Phase 1. |
| `ssap://com.webos.service.update/getCurrentSWInformation` | `{}` | unsigned: `401 insufficient permissions`; signed (not for us): `{"returnValue":true,"product_name":"webOSTV 2.0","model_name":"HE_DTV_W15H_AFADABAA","sw_type":"FIRMWARE","major_ver":"04","minor_ver":"06.00","country":"AU","device_id":"<mac>",…}` | Do not use (section 6). |

## 8. Subscriptions

- Send `{"type":"subscribe","id":"7","uri":"…","payload":{}}`. The first reply is the current value
  (a `response` with the same id, usually `subscribed:true`); every later change arrives as another
  `response` with the same id. Stop with `{"type":"unsubscribe","id":"7"}` (the TV matches on the id;
  sending the `uri` too is harmless). **[verified]**
- Telemote subscribes after registering, in this order: `getPowerState`, `getForegroundAppInfo`,
  `getVolume`, `getExternalInputList`, `getSoundOutput`, `listLaunchPoints`; and
  `registerRemoteKeyboard` while the keyboard feature is visible. Subscribe to `getCurrentChannel`
  only while the foreground app is `com.webos.app.livetv` (it fails with 500 elsewhere, lgtv2,
  aiowebostv). This is aiowebostv's set.
- Quirk: after switching to an HDMI input without a signal and back to Live TV, `getCurrentChannel`
  answers `{"returnValue":true}` without `subscribed` and sends no further updates
  ([openhab-addons#7243](https://github.com/openhab/openhab-addons/issues/7243)) **[single source]**:
  if a subscribe reply lacks both `subscribed` and the expected data, unsubscribe and subscribe again
  after the next foreground-app change.
- Subscriptions die with the socket: re-subscribe after every reconnect.

## 9. Pointer input socket

### 9.1 Getting the socket [verified]

```json
→ {"type":"request","id":"9","uri":"ssap://com.webos.service.networkinput/getPointerInputSocket","payload":{}}
← {"type":"response","id":"9","payload":{"returnValue":true,
   "socketPath":"wss://192.168.1.50:3001/resources/0123456789abcdef0123456789abcdef01234567/netinput.pointer.sock"}}
```

- Over ws the path is `ws://<ip>:3000/resources/<40 hex>/netinput.pointer.sock`
  ([HA core#131981](https://github.com/home-assistant/core/issues/131981), webOS 6); over wss
  `wss://<ip>:3001/…` ([HA core#147557](https://github.com/home-assistant/core/issues/147557), webOS 25).
- Without `CONTROL_MOUSE_AND_KEYBOARD` (and `CONTROL_INPUT_TEXT`) in the manifest:
  `401 insufficient permissions` (section 6.2 item 4).
- Validate before connecting: scheme `ws`/`wss`, host equal to the TV address in use (or rewrite it
  to that address), path matching `^/resources/[0-9A-Za-z]+/netinput\.pointer\.sock$`. If the main
  socket is wss but the path says `ws://…:3000` (reported by one project for some firmware,
  **[unverified]**), rewrite to `wss://<ip>:3001` with the same path and fall back to the literal
  value if that fails. Never follow a socketPath to a non-private address.
- Open it with the same TLS policy and pin as the main socket. The path is per session: request a
  new one after every main-socket reconnect. Connect SDK disables keepalive on it
  (`setConnectionLostTimeout(0)`); aiowebostv pings it like the main socket. The TV sends nothing on
  it (aiowebostv's 8 KiB receive limit "not expecting any messages").

### 9.2 Message grammar [verified]

Each WebSocket text frame is one message: `key:value` lines separated by `\n`, terminated by an
empty line (`\n\n` at the end). From Connect SDK's
[WebOSTVMouseSocketConnection.java](https://github.com/ConnectSDK/Connect-SDK-Android-Core/blob/HEAD/src/com/connectsdk/service/webos/WebOSTVMouseSocketConnection.java),
matched by aiowebostv, lgtv2 and PyWebOSTV:

```
message  = line+ "\n"
line     = key ":" value "\n"
button   : "type:button\nname:<NAME>\n\n"
move     : "type:move\ndx:<number>\ndy:<number>\ndown:<0|1>\n\n"
click    : "type:click\n\n"
scroll   : "type:scroll\ndx:<number>\ndy:<number>\n\n"
```

- `move` is relative (pixels on the TV's pointer plane); `down:1` drags. Connect SDK formats doubles
  (`dx:1.5`), aiowebostv integers: send integers and carry the fractional remainder locally
  (fractions accepted by older firmware per Connect SDK; **[unverified]** on webOS 26).
- `click` clicks at the current pointer position; the pointer appears after the first move.
- `scroll`: sign convention and units are **[unverified]**; calibrate on hardware (open question 6).
- Rate: no source gives a limit. Coalesce moves to at most one message per display frame (60 Hz)
  and drop queued moves when the socket buffer exceeds a few KiB **[unverified]** guidance.

### 9.3 Button names

Verified across aiowebostv, lgtv2, bscpylgtv, Connect SDK (`HOME, BACK, UP, DOWN, LEFT, RIGHT`):

`LEFT RIGHT UP DOWN ENTER BACK EXIT HOME MENU QMENU INFO DASH ASTERISK CC GUIDE LIST MUTE
VOLUMEUP VOLUMEDOWN CHANNELUP CHANNELDOWN PLAY PAUSE STOP REWIND FASTFORWARD RECORD
RED GREEN YELLOW BLUE 0 1 2 3 4 5 6 7 8 9 NETFLIX AMAZON MYAPPS RECENT INPUT_HUB
SCREEN_REMOTE PROGRAM TELETEXT TEXTOPTION SAP AD ASPECT_RATIO 3D_MODE LIVE_ZOOM MAGNIFIER_ZOOM POWER`
(aiowebostv's list); bscpylgtv adds `ADVANCE_SETTING ALEXA EMANUAL EZPIC EZ_ADJUST EYE_Q HCEC
IN_START IVI RECLIST SEARCH SOCCER TIMER TV TWIN UPDOWN USP YANDEX`.

Telemote mapping: D-pad = `UP/DOWN/LEFT/RIGHT`, OK = `ENTER`, back = `BACK`, home = `HOME`,
exit = `EXIT`, settings = `MENU` (quick settings on newer remotes is `QMENU` **[unverified]** which
one opens what on each firmware), info = `INFO`, guide = `GUIDE`, numbers `0`–`9`, colour keys,
transport `PLAY/PAUSE/STOP/REWIND/FASTFORWARD`, channel `CHANNELUP/CHANNELDOWN`. Volume via SSAP
`audio/*` (gives a response and feeds the volume subscription); `VOLUMEUP/VOLUMEDOWN/MUTE` buttons
remain a fallback. What `POWER` does over the pointer socket is **[unverified]**: use
`system/turnOff`.

Input key (`INPUT_HUB`, issue #27): the button opens the TV's own input picker. bscpylgtv added it
in 2021 as "Home Dashboard" ([buttons.py](https://github.com/chros73/bscpylgtv/blob/HEAD/bscpylgtv/buttons.py));
aiowebostv and LGTVCompanion carry the same list.

- **[verified]** on two 2025 TVs (QNED88T6A, NANO83A6A, release 10.3.2): it "opened LG's input
  list" ([couch-tv#89](https://github.com/Seagey/couch-tv/issues/89)).
- **[single source]** on an OLED C5 with release 11.2.0: couch-tv's input button, which sends
  `INPUT_HUB` over the pointer socket ([bridge/lg.py](https://github.com/Seagey/couch-tv/blob/HEAD/bridge/lg.py)),
  worked ([couch-tv#136](https://github.com/Seagey/couch-tv/issues/136)).
- No source shows it on an older release (release 9 and below, webOS 24 and before). The
  pointer socket answers nothing, so an unknown button cannot be detected.

Telemote offers `.input` only from release major 10 (`LGKeyMap.inputHubReleaseMajor`), and not
when `hello` has no `deviceOSReleaseVersion`. Every other TV still gets the Source button's input
list (`.inputList` and `.inputSwitch`: `getExternalInputList` and `switchInput`, section 7.3),
which works on every version. Lower the bound once a TV on an older release is seen opening its
picker with `INPUT_HUB` (section 16).

## 10. Keyboard live sync (spec §7.2 item 2)

Subscribe to `registerRemoteKeyboard`; when `currentWidget.focus` becomes true show the keyboard
sheet; send each edit as `insertText` / `deleteCharacters` (coalesced, one in flight); `sendEnterKey`
on return; hide when focus is lost. The TV does not report the field's current text, so "live sync"
is one-way (phone to TV) **[verified]** by the absence of any text field in Connect SDK's parser.

## 11. Power on: Wake-on-LAN

- Supported from webOS 3.0 (2016) and only with "Mobile TV On" / "Turn on via Wi-Fi" enabled
  (aiowebostv `turn_on` docs, [aiowebostv#805](https://github.com/home-assistant-libs/aiowebostv/pull/805)).
  webOS 2.0 answers `getinfo` with 404 ([HA core#178294](https://github.com/home-assistant/core/issues/178294)), consistent with no WOL.
- MACs: from `getinfo` (`wiredInfo`, `wifiInfo`; `p2pInfo` is Wi-Fi Direct and cannot wake the TV).
  Store both, uppercase-normalized, in the device record (local only). Telemote: the controller
  keeps both with the credentials and wakes with both while the socket is open (Quick Start+
  standby); `refreshedDevice()` hands the session manager one address for `TVDevice.macAddress`
  (wired first; one chosen before stays), which is all it uses once the socket has closed.
- Packet: UDP, 6 × `FF` followed by 16 × MAC (102 bytes), to `255.255.255.255:9` and the subnet's
  directed broadcast. lgtv2 and aiowebostv send 3 rounds 100 ms apart, to every known MAC (the TV
  only listens on the interface it uses). On iOS without the multicast entitlement, broadcast is not
  allowed: send unicast to the last known IP as the fallback (spec §5) **[unverified]** whether the
  TV's NIC accepts unicast magic packets in standby (ARP entries may have expired).
- The TV is reachable again ~2–4 s after the packet (lgtv2: ~2 s on webOS 6.0). Connect with
  backoff for up to ~10 s, then report "TV did not wake".
- The mock TV accepts magic packets on a configurable UDP port (section 14).

### 11.1 Restarting the TV (troubleshooting step, issue #28)

We found no LG page that names a restart in the TV's menus. For a TV that does not turn off, LG says to
unplug it and to wait at least one minute before connecting the power again
([LG UK](https://www.lg.com/uk/support/product-support/troubleshoot/help-library/cs-CT00008333-20155146344462/))
**[single source]**. The app's step says the same: turn the TV off, unplug it, wait one minute, plug it in
and turn it on. It is also the step for every brand without one of its own.

## 12. Firmware / year quirks

| Firmware | Quirk | Source |
| --- | --- | --- |
| webOS 1.x–3.5 (pre-2018) | ws:3000 only | lgtv2 1.7.0 notes |
| webOS 2.0 (2015) | no `getinfo` (404), no WOL | HA core#178294 |
| webOS 3.5 (2017) | flat getVolume shape; power state stays `Active` until the TV drops | aiowebostv |
| webOS 4.x (2018–2019) | screen off via `com.webos.service.tv.power` + `standbyMode` (OLED55C8PLA, 4.4.3); `400 prevent registering…` while booting | HA core#183602, aiowebostv#784, #798 |
| webOS 5+ (2020+) | `volumeStatus` getVolume shape; tvpower screen service | aiowebostv |
| webOS 6.0 (2021) | `getChannelList` closes the socket without tuned channels; `com.webos.media/getForegroundAppInfo` 404; `system.launcher/getAppState` 403; some subscriptions omit `subscribed` | lgtv2 README |
| webOS 22+ (2022+) | ws:3000 refused: wss:3001 required | aiowebostv#112 |
| webOS 23 | prompt auto-cancels after 120 s with `403 cancelled` | aiowebostv#818 |
| webOS 25 (fw 33.20.60) | ignores `hello` without `payload` | HA core#147557, aiowebostv#500 |
| webOS 25+ (release 10.3.2, 11.2.0) | `INPUT_HUB` opens the input picker over the pointer socket; not seen on older releases | couch-tv#89, #136 (section 9.3) |
| webOS 26 (fw 43.x; 11.2.0 on upgraded 2022–2025 models) | signed manifest blacklisted (403); `LGSWITCH-PIN` advertised; ws:3000 accepts TCP then closes (C6 43.21.60); on-TV web apps get 1008 "invalid origin" | section 6.2, aiowebostv#783, omarchytv#173 |

The mapping from `deviceOSReleaseVersion` majors to marketing years (7 → webOS 22, 8 → 23, 9 → 24,
10 → 25, 11 → 26) is **[unverified]** beyond the 11.2.0 reports; gate behaviour on observed errors,
not on version numbers, wherever possible.

## 13. Timeouts, errors and retries

| Step | Timeout | On failure |
| --- | --- | --- |
| TCP connect | 2 s | try the other scheme, then "TV not reachable" |
| Upgrade + hello | 10 s | try the other scheme |
| getSystemInfo (pre-register) | 10 s | continue without it |
| register first reply | 10 s | fail the connection |
| PROMPT answer | 130 s | "pairing timed out" (the TV sends `403 cancelled` at 120 s) |
| Request | 20 s (aiowebostv `REQUEST_TIMEOUT`); Telemote UI: toast after 2 s, keep waiting until 20 s | error haptic + toast |
| Keepalive | ping 10 s, pong grace 5 s | reconnect |
| Reconnect after foreground | target < 2 s (spec §1): reuse the remembered scheme and key, skip discovery | |

| Error | Meaning | Telemote reaction |
| --- | --- | --- |
| `403 cancelled` | prompt declined or timed out | pairing screen: "Accept the request on your TV", retry button |
| `403 Pairing rejected: blacklisted certificate detected` | signed manifest (should never happen for us) | log a diagnostic (no key, no ids), treat as pairing failure |
| `400 prevent registering your device with TV` | TV booting | retry after 2 s, up to 5 times |
| `401 insufficient permissions` | permission missing | hide the feature; without the pointer socket, keys that have an SSAP request use it |
| `401 insufficient permissions (not registered)` | to `register`: key rejected; to a request after registering: the session lost its registration | `register`: "pair again", the key stays stored until a new pairing replaces it; a request: reconnect like a drop, the next `register` decides (issue #21) |
| `404 no such service or method` | URI not on this firmware | capability off (screen-off fallback, section 7.4) |
| `500 Application error` | service not running / not applicable (for example channel APIs outside Live TV); the payload carries the service's `errorCode` / `errorText` | feature unavailable right now; no retry loop. Exceptions that mean success: screen-on answers with `errorCode` `-102` (screen already on) or `POWER_ERROR_0005` (section 7.4) |
| socket closed by TV | turnOff, standby, getChannelList without channels, network | reconnect with backoff; WOL if the user asks for power |

## 14. Fixtures and mock TV

- Fixtures: [`shared/protocol-fixtures/lg/`](../../shared/protocol-fixtures/lg/README.md), one JSON
  file per area, platform neutral, with exact frames in both directions, the source of each case and
  its evidence level. Fuzz corpora: `fuzz-messages.json` (JSON-level) and `fuzz-frames.json`
  (WebSocket frame-level). Generated by `tools/mock-tvs/lg/gen-fixtures.mjs` (edit the data there).
- Mock TV: [`tools/mock-tvs/lg/`](../../tools/mock-tvs/lg/README.md): Node ≥ 22, zero dependencies,
  wss 3001 + ws 3000, hello / getSystemInfo / register with accept, deny, timeout, PIN, booting and
  blacklist simulation, client-key validation, the permission map of section 6.3, every URI above,
  subscriptions with pushes, the pointer socket, WOL listener, firmware profiles (`webos26`,
  `webos6`, `legacy`) and malformed-frame injection, plus `ssap://mock/*` test-control URIs.
  `node tools/mock-tvs/lg/selftest.mjs` validates every fixture file, replays every replayable case
  (also with server-side fragmentation and with user actions sent over the wire), injects every fuzz
  case and checks the behaviours above: 207 checks, loopback only. Behaviour the mock had to invent
  (no capture exists) is listed in its README and its error texts end in `(mock)`.

## 15. Spec claims found wrong or outdated

1. §6.2 "Self-signed cert → TOFU pinning": the certificate is not per-device self-signed; it chains
   to LG's private root and (2018–2023 at least) the same leaf and key ship on every TV. TOFU per TV
   is still the right policy, but it only proves continuity, not identity (section 3.2).
2. §6.2 "current firmware closed plain ws://:3000": true for webOS 22+, but the oldest models only
   speak ws, and recent firmware may accept TCP on 3000 and then close or hang. The fallback needs
   a handshake timeout and must be remembered per TV (section 3.1).
3. §6.2 "register handshake with manifest + permissions → TV shows a prompt": incomplete. A `hello`
   with `"payload":{}` and (on newer firmware) `getSystemInfo` come first; the TV answers with a
   PROMPT ack before `registered`; the prompt self-cancels at 120 s; PIN pairing exists; and the
   manifest must be our own unsigned one: the widely copied signed manifest is LG's proprietary
   credential and is blacklisted on webOS 26 (sections 5, 6).
4. §6.2 pointer socket: correct, but it needs `CONTROL_MOUSE_AND_KEYBOARD` (+ `CONTROL_INPUT_TEXT`)
   in the manifest or the TV answers 401 (section 9.1).
5. §6.2 `ssap://com.webos.service.tvpower/power/turnOffScreen`: only webOS ≥ 5; webOS 4.x needs
   `com.webos.service.tv.power/turnOffScreen` with `{"standbyMode":"active"}` (section 7.4).
6. §6.2 WOL: also requires webOS 3.0+; there is no `system/turnOn` (404) (section 11).
7. §5 LG unicast probe "ports 3001/3000": a successful TCP connect on 3000 does not mean SSAP works
   (section 2.2).
8. §6.2 lists `getChannelList` without warning: on TVs without tuned channels it makes the TV close
   the connection (section 7.3).
9. §4 Firebase / §12 analytics wording is superseded by ADR 0001 (Railway); not LG-specific.

## 16. Open questions (need a real TV)

1. Exact frame for a user who presses "Decline" (expected `403 cancelled`; aiowebostv's fake TV uses
   `403 User denied access`, which no capture shows).
2. Behaviour of an unknown/revoked `client-key` (expected: a new prompt). Whether the TV removes
   that prompt when the socket closes, and whether a `register` without `pairingType` refuses an
   unknown key without prompting. If it does, reconnects without a pairing screen could avoid the
   one prompt that remains (issue #21).
3. Certificate on 2024+ / webOS 26 models: still the shared `LGE TV SSG` leaf? Product decision:
   what to do when the pin changes after a firmware update (suggest: ask the user to re-trust).
4. Whether the prompt shows any name from the manifest (`deviceName`? bscpylgtv sends one,
   Connect SDK none) and whether that is worth setting.
5. PIN pairing details (length, wrong-PIN reply), `COMBINED` and `LGSWITCH-PIN`.
6. Pointer `scroll` sign/units, fractional `move` values on webOS 26, a safe move rate.
7. Whether `socketPath` can name ws:3000 while only wss:3001 works.
8. Whether launch-point icon URLs on port 3000 load on firmware that closed ws:3000.
9. Which permission each of `turnOffScreen` / `switchInput` really checks (section 6.3), and what
   `switchInput` answers for an unknown or unplugged input (the mock's `500` is invented,
   section 7.3).
10. Whether a unicast magic packet to the last IP wakes a TV in standby (iOS without the multicast
    entitlement).
11. `getChannelList` list-level fields and `registerRemoteKeyboard` first reply.
12. Whether `INPUT_HUB` opens the input picker on releases 9 and below (webOS 4.5 to 24). If it
    does, `LGKeyMap.inputHubReleaseMajor` can go down (section 9.3).
13. Whether an input on screen is always the foreground app with that input's `appId` (the
    current input, section 7.3). `currentInputID` relies on it.

## 17. Telemote implementation (iOS adapter)

- Code: [`ios/Packages/Protocols/Sources/LGWebOS/`](../../ios/Packages/Protocols/Sources/LGWebOS/),
  Foundation only (builds and tests on Linux). Entry point `LGWebOSAdapter` (`.lgWebOS`), which
  creates `actor LGWebOSController: TVController`.
  - `SSAPCodec.swift`: envelopes (section 4): frames up to 8 MiB, ids up to 64 characters. A
    malformed frame is dropped, or fails the request it answers with `TVError.protocolViolation`.
  - `LGPayloads.swift`, `LGLists.swift`: volume, foreground app, apps (≤ 512), inputs (≤ 64) and
    channels (≤ 10 000). Display names are cleaned and cut to 128 characters, also when an app or
    input without a title or label is named by its id (with neither, it is left out); identifiers
    are checked before they go back to the TV.
  - `LGPointer.swift`: the pointer socket (section 9). A `socketPath` is followed only to the TV's
    own address, only as ws/wss with a `/resources/<token>/netinput.pointer.sock` path, and a ws path
    is opened as wss when the main socket uses TLS. `.input` (`INPUT_HUB`) only from release
    major 10 (section 9.3).
  - `LGVocabulary.swift`: URIs, our unsigned manifest (section 6), the credential keys.
  - `LGWebOS.swift` (`LGTiming`: the section 13 values), `LGLink.swift`, `LGWebOSController*.swift`:
    connection and handshake (sections 3, 5), the services after registration, commands (7, 9, 11).
- Lifecycle, as the session manager expects:
  - The controller never reconnects on its own. A drop publishes `.disconnected`; the session
    manager calls `connect(pairing: nil)` again and owns Wake-on-LAN for a TV that is off.
  - `connect` returns only once connected. Task cancellation or `disconnect()` ends a running
    connect, the TV prompt included, with `.cancelled`.
  - Without a connection, `perform` throws `.unreachable`.
- Pair once (issue #21, CLAUDE.md decision 10): a reconnect without a pairing screen
  (`pairing: nil`) always registers with the stored key, never without it. It ends in a pairing
  error only when the TV itself refuses the key:
  - its prompt, because it no longer knows the key → `.pairingRequired`;
  - `401` to `register` → `.unauthorized`;
  - `403` → `.pairingRejected`.

  A timeout, a closed socket, silence or a booting TV stays transient. The adapter never deletes
  or clears the stored key; only a new pairing replaces it. After a refusal it marks the
  credentials (`lg.keyRefused`), and connects without a pairing screen then fail with
  `.pairingRequired` without contacting the TV. So only the user's "Pair again" registers again
  and can make the TV prompt. "Pair again" sends the stored key first; if the TV answers `401`, it
  registers without it. A successful registration removes the mark. A key is never sent to a TV
  with another `deviceUUID`, so such a TV at the paired TV's address makes the reconnect fail
  with `.unreachable`. One prompt remains possible without the user: an unknown key makes the TV
  show its prompt the moment it refuses the key (section 16, question 2).
- Decisions where this document left a choice:
  - wss:3001 first. Plain ws:3000 only when wss cannot connect and the TV never registered over TLS
    (no stored pin, no `lg.transport = wss`).
  - `getSystemInfo` is asked after registration, together with the service list, the
    subscriptions, the pointer socket and `getinfo`. The TV answers it either way (section 5.2).
  - Keep-alive: a `getPowerState` request every 10 s; 15 s without any frame ends the link. The
    transport contract has no client ping, and no source shows the TV pinging, so
    `WebSocketRequest.idleTimeout` stays nil. Our requests make the TV answer, so a quiet TV
    cannot trip the watchdog:
    - The references ping every 10 s and the TV answers WebSocket pings (section 3.3, [verified]).
    - Every SSAP request gets an answer, an error included (`404 no such service or method` on
      firmware without the service; `getPowerState` itself is [verified] with our unsigned
      manifest, section 6.2).
    - Any frame counts as activity, and a reply may take up to 10 s. aiowebostv notes "a busy TV
      can take over 3s to answer"; lgtv2 allows 5 s.
  - A request answered with `401 … (not registered)` after registering ends the link like a drop
    (`.disconnected`; the request throws `.unreachable`) and keeps the key: the reconnect's
    `register` shows whether the TV still knows it. Any other `401`/`403`/`404` means
    `.unsupported`. Any other code is `.protocolViolation`, so for now launching an app that is
    not installed (`500`) is a protocol violation.
  - Inputs (#27): `inputs()` names each input by its `label` (else its id), in the TV's order. A
    failed `switchInput` throws what any request throws: `.unsupported` for `401`/`404`,
    `.protocolViolation` for a `500` or `returnValue:false`, `.timedOut` without an answer and
    `.unreachable` when the link ends; the remote has a toast for each. `currentInputID` is the
    id of the input whose `appId` is the foreground app (section 7.3). It is nil for any other
    app, an app id no input has, the home screen, and an input without a usable `appId`. It
    follows both the foreground-app and the input-list subscriptions.
  - `holdableKeys` is empty: the pointer socket has no key down/up.
  - `refreshedDevice()` reports the model, the capabilities and one MAC for `TVDevice.macAddress`
    (wired first; one chosen before stays). All known MACs stay with the credentials
    (`lg.macAddresses`), and the controller wakes all of them.
- Tests: [`ios/Packages/Protocols/Tests/LGWebOSTests/`](../../ios/Packages/Protocols/Tests/LGWebOSTests/).
  - Fixture replay through the `TransportTesting` fakes.
  - `LGInputTests` (#27): the Input key per release, the TV's labels as input names, the current
    input (set by an input's app; cleared by any other app, an unknown app id or the home
    screen), and every way `switchInput` fails.
  - Fuzzing (`LGFuzzTests` and its extensions `+Structure`, `+Bounds`) covers every parser of TV
    data, with fixed seeds:
    - Frames (`SSAPCodec.decode`): the `fuzz-messages.json` corpus with its expectations, mutated
      fixture frames, random text, every fixture frame cut short (every length up to 1,024
      characters), and `type`, `id`, `payload` and `error` replaced by values of the wrong type. A
      frame of exactly 8 MiB is read; one byte more is refused before parsing.
    - Payloads (hello, registered, volume, power, foreground app, services, model, MAC addresses,
      apps and app changes, inputs, channels, keyboard focus, pointer socket path, icon URLs):
      every member of every fixture payload, five levels deep, replaced by each wrong value, with
      the bounds each parser promises checked (`brokenBounds(of:)`). Lists and texts past every
      cap; mutated pointer paths and icon URLs stay on the TV.
    - The controller: the corpus through a connected controller. Binary frames on the main socket
      and anything on the pointer socket, where the TV sends nothing, are ignored.
    - WebSocket frames (`LGMockFrameTests`, macOS, with the mock below): each tv-to-client case of
      `fuzz-frames.json` through Network.framework with the app's 8 MiB limit ends the link or is
      ignored, and a frame cut off by the end of the TCP connection must end it. A message over the
      limit never reaches the adapter (Transport's `HostileServerTests` pin that). The key stays,
      and the next automatic connect works without a prompt.
  - Every suite has a one-minute limit per test, so a hang fails instead of stalling CI. The fuzz
    suite runs serialized and yields now and then, and fixture files are parsed once per run, so
    the timing tests keep their threads on a small runner.
  - `LGMockTVIntegrationTests` (macOS, `TELEMOTE_INTEGRATION=1`): they start the mock themselves on
    127.0.0.1:13001/13000 when nothing answers there. A time limit cannot end a blocking wait, so
    every wait on the mock ends by itself:
    - the start-up banner is read on the pipe's readability handler, 15 s at most;
    - a control request gets 5 s;
    - stopping sends SIGTERM, then SIGKILL after 3 s;
    - `LGMockProcessTests` checks these limits with node processes that ignore SIGTERM, never get
      ready, or end first.

## 18. Telemote implementation (Android adapter)

- Code: [`android/protocols/lg/`](../../android/protocols/lg/) (#37), a JVM module without Android
  dependencies: the same adapter in Kotlin, with the same rules, fixtures and tests. Entry point
  `LgAdapter` (`TVProtocol.LgWebOs`), which creates `LgController`. One Kotlin file per Swift file
  (`SsapCodec.kt`, `LgPayloads.kt`, `LgLists.kt`, `LgPointer.kt`, `LgVocabulary.kt`, `LgTiming.kt`,
  `LgLink.kt`, `LgController*.kt`), with the same limits and the section 13 values.
- Everything in section 17 holds: the lifecycle, pair once (#21) and the decisions. The controller
  keeps its state on one serial dispatcher (`limitedParallelism(1)` of the injected dispatcher), as
  the Swift actor does, and publishes it through a `StateFlow`. Differences from iOS:
  - A caller that is cancelled gets its `CancellationException`, not `TVError.Cancelled`. A connect
    or a prompt that `disconnect()` ends still throws `TVError.Cancelled`.
  - There is no deinit: the owner calls `disconnect()`, and tests give the controller a parent job
    that the end of the test cancels.
  - The Kotlin `Command` refuses `DeleteBackward(0)`, text over 1,000 characters and an empty app id
    when it is made. The adapter keeps its own checks, but those cases are not adapter tests.
- Tests: [`android/protocols/lg/src/test/`](../../android/protocols/lg/src/test/), one file per
  Swift test file, on virtual time (`runTest`) through the `:transport-testing` fakes. The fuzz
  tests keep the corpus, seeds, rounds and bounds, and yield every 50 rounds.
  - `LgMockTvIntegrationTest` and `LgMockProcessTest` (`TELEMOTE_INTEGRATION=1`, which CI sets) are
    the macOS mock TV tests above. They run in real time against the same Node mock, ports and
    limits. The variable is an input of the module's test task, so turning it on reruns them.
  - They connect through the app's transport, `OkHttpWebSocketConnector` with an 8 MiB message
    limit, as the iOS app sets it. Each `fuzz-frames.json` case ends the link or is ignored, and
    the key stays.
