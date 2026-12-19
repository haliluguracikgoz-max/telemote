# Roku ECP (External Control Protocol): protocol notes

Owner: Roku brand session. Status: adapter implemented (section 16); researched 2026-12-13 against
Roku's developer documentation and support articles, current open-source clients and public
on-device reports. **No real Roku device was contacted** for this document; everything below comes
from the sources linked inline (section 1 lists them with licenses). Fixtures live in
[`shared/protocol-fixtures/roku/`](../../shared/protocol-fixtures/roku/README.md), the mock TV in
[`tools/mock-tvs/roku/`](../../tools/mock-tvs/roku/README.md).

Evidence tags used throughout (the fixtures' `confidence` field uses the first three):

- **[documented]**: Roku's developer documentation or Roku support articles.
- **[observed]**: a capture, an issue log or a maintainer's test on real hardware (named inline).
- **[modelled]**: our assumption where no source exists. The mock and the fixtures implement it;
  a real device must confirm it.
- **[unverified]**: contradictory or unknown; listed again in section 15.

## 0. Adapter checklist (TL;DR)

1. Discover with SSDP `M-SEARCH` `ST: roku:ecp` to `239.255.255.250:1900` (needs the multicast
   entitlement on iOS), and by manual IP / subnet probe: TCP connect to 8060, then
   `GET /query/device-info` (section 2). Do not depend on unicast `M-SEARCH`.
2. Plain HTTP/1.1 to `http://<IPv4>:8060/`: `GET` for `query/*`, `POST` with an empty body for
   commands, `Host` = the IP literal and port, no authentication, no TLS (section 3).
3. Identify the device with `GET /query/device-info` (root `<device-info>`), keyed by
   `serial-number`, which is also the serial in the SSDP `USN` (section 5.2).
4. Read `ecp-setting-mode` from device-info. `limited`, the default since Roku OS 14.1, refuses
   keys: show the "Control by mobile apps" guide before the remote, and re-test whenever the app
   returns to the foreground. If the field is absent, probe (section 4.5). A 401 means Disabled.
5. Classify every answer: 2xx ok; 403 whose body contains `Limited mode` -> Limited; 401 ->
   Disabled; any other 403 -> network or `Host` problem; 404 -> unknown key, app or endpoint;
   no answer -> unreachable (section 9).
6. Capabilities come from device-info, `query/apps` and the OS version (section 8): Roku TVs get
   volume, power, inputs and channels; streaming players get power and volume keys only when the
   OS 15.0 flags say the TV can be controlled.
7. Keys: `keypress` for taps, `keydown`/`keyup` for holds, one request at a time per device, in
   order. Text: one `keypress/Lit_<char>` per Unicode scalar, UTF-8 percent-encoded (section 6).
8. Power: `PowerOff`; `PowerOn` while the TV still answers in standby; a Wake-on-LAN magic packet
   to `wifi-mac` / `ethernet-mac` when it does not, then `PowerOn` (section 7).

## 1. References

### 1.1 Roku

| Source | Last updated | Used for |
| --- | --- | --- |
| [External Control Protocol (ECP)][ecp-doc] (developer documentation; same page as [this alias][ecp-doc-alias]) | "Updated 3 days ago" when read on 2026-12-13 | commands and the Enabled requirement since Roku OS 14.1, search removal in 12.0, SSDP, key names, `Lit_`, deep links, device-info fields of OS 15.0, `query/audio-device` (16.1), the statement on ECP from third-party platforms |
| [2017 copy of Roku's ECP guide][ecp-doc-2017] (a GitHub mirror of Roku's old documentation, no license, read as documentation only) | 2017 | `query/apps`, `query/active-app`, `launch` and `install`, which the current page no longer lists in its command table |
| [How to install the Roku remote app][support-mobile-app] (Roku support) | 2026-11-10 | current menu path, the Limited / Enabled / Permissive descriptions, Roku's advice on third-party apps |
| [Can my Roku streaming device be controlled using an app?][support-external-control] (Roku support, en-CA) | 2026-03-03 | the older "External Control > Network access" menu with Default / Permissive / Disable |
| [How to keep audio playing while your Roku TV screen is turned off][support-fast-tv-start] (Roku support, en-GB) | 2026-06-30 | Fast TV Start menu path and its higher standby power |
| Roku developer forum threads [11049][forum-11049], [10853][forum-10853], [9463][forum-9463], [7873][forum-7873], [10085][forum-10085], [11541][forum-11541], [5130][forum-5130], [11325][forum-11325], [11332][forum-11332] | 2015 to 2026 | on-device captures, user reports and Roku staff answers (cited per claim) |

### 1.2 Code and hardware notes (learned from; no code copied)

| Project | Lang | License | Last activity (pushed) | Used for |
| --- | --- | --- | --- | --- |
| [ctalkington/python-rokuecp][rokuecp] | Python | MIT | 2026-12-08 (last default-branch commit 2025-07-30) | the library under Home Assistant's integration: XML handling, channel tuning parameters, power-mode semantics, key names, shapes of device-info / apps / media-player captures |
| [home-assistant/core `roku`][ha-roku] | Python | Apache-2.0 | 2026-12-13 | SSDP matcher, power on/off mapping, user logs in issues [131969][ha-131969] and [133238][ha-133238] (a 14.1.4 soundbar in Limited mode), docs issue [36240][ha-io-36240] |
| [jcarbaugh/python-roku][python-roku] | Python | BSD-3-Clause | 2026-10-30 | command names (incl. power keys), discovery `MX` |
| [bschlenk/node-roku-client][node-roku-client] | TypeScript | Apache-2.0 (LICENSE file; the GitHub API reports NOASSERTION) | 2026-06-01 | Node client cross-check |
| [rokucommunity/roku-deploy][roku-deploy] | TypeScript | MIT | 2026-12-11 | the mode values `disabled`, `enabled`, `limited`, `permissive`; a 403 on device-info treated as Disabled (releases 3.16.0 / 3.16.1, 2025-12-05) |
| [rokucommunity/roku-debug][roku-debug] | TypeScript | MIT | 2026-12-11 | the menu path wording Roku's developer tooling shows |
| [facebookincubator/muse-gadget-sdk, Roku skill notes][meta-notes] | Markdown | Apache-2.0 | 2026-12-12 | hardware notes from a Roku TV on OS 16.0.4 and a Streaming Stick 4K: Limited and Disabled behaviour, power keys, standby, key spacing ("Meta notes" below) |
| [CCecilia/Roku-Scanner][roku-scanner] | Python | MIT | 2022-12-08 (stale) | an SSDP answer captured from Roku OS 9.2.0 |
| [lvcabral/brs-engine][brs-engine] | TypeScript | MIT | 2026-12-12 | a Roku emulator's ECP and SSDP responder: root description shape |
| [wseemann/RoMote][romote], [wseemann/Roku-ECP-Wrapper-Kotlin][roku-ecp-kotlin] | Kotlin, Java | Apache-2.0 | 2026-09-09, 2026-09-01 | SSDP answers go to the search's source port |
| [lrnxzz/rokubar][rokubar] | TypeScript | MIT | 2026-10-16 | parsing of the SSDP `WAKEUP` header |

Behaviour only (never read for code): craigsjacobs/RokuSSDP (GPL-3.0, last push 2021-01-02;
Roku also answers `upnp:rootdevice`), crespyl/rust-roku and benthetechguy/rokuecp (GPL-3.0),
[mentifaber PR 268][mentifaber-268] (license not checked; its Limited probe and wake sequence are
cited as one developer's approach). A Swift remote without a license was looked at only for a
pitfall (section 6.2) and is not linked. Tools that work around Limited mode are deliberately not
linked or used (section 4.7).

Standards: [UPnP Device Architecture 1.1][upnp-uda] (SSDP), [DIAL][dial-spec] (`WAKEUP`),
[RFC 3986 section 2.3][rfc3986] (unreserved characters). Apple: [TN3179][tn3179] (local network
privacy), [Broadcasts and Multicasts, Hints and Tips][apple-772642] and
[Using the Multicast Networking Additional Capability][apple-663271] (Apple DTS).

## 2. Discovery

### 2.1 SSDP multicast [documented]

Request (send it 2 or 3 times about 1 s apart, listen for 3 s; fixture `msearch-multicast`):

```http
M-SEARCH * HTTP/1.1
HOST: 239.255.255.250:1900
MAN: "ssdp:discover"
MX: 2
ST: roku:ecp

```

- Roku's own example omits `MX` (fixture `msearch-doc-example`, [ECP doc][ecp-doc]); UPnP 1.1
  requires `MX` for multicast searches ([UDA 1.1][upnp-uda]) and python-roku sends `MX: 3`
  ([python-roku][python-roku]). `MX: 2` is valid for both.
- The answer is unicast to the search's source address and port ([RoMote][romote]). Shape of an
  answer captured from Roku OS 9.2.0 ([Roku-Scanner][roku-scanner], identifiers replaced; fixture
  `ssdp-answer-9.2.0-shape`):

```http
HTTP/1.1 200 OK
Cache-Control: max-age=3600
ST: roku:ecp
USN: uuid:roku:ecp:YN00AB123456
Ext:
Server: Roku/9.2.0 UPnP/1.0 Roku/9.2.0
LOCATION: http://192.168.1.134:8060/
device-group.roku.com: 0A1B2C3D4E5F60718293
WAKEUP: MAC=02-aa-bb-cc-dd-ee;Timeout=10

```

- Roku documents `Cache-Control`, `ST`, `Location` and `USN`; header names are case-insensitive;
  the serial number is the part of `USN` after `uuid:roku:ecp:`; devices multicast `NOTIFY` about
  every 20 minutes and a device not heard from within `max-age` may be treated as gone
  ([ECP doc][ecp-doc]; fixture `ssdp-answer-doc-example`).
- `WAKEUP` is DIAL's Wake-on-LAN header ([DIAL][dial-spec]): `MAC` (Roku writes it lowercase with
  dashes) and `Timeout` (seconds the device needs to wake) [observed: [Roku-Scanner][roku-scanner],
  parsed by [rokubar][rokubar]]. That streaming sticks omit it is [modelled].
- Client validation (fixtures `ssdp-answer-*`): status 200; `ST: roku:ecp`; `LOCATION` of the form
  `http://<IPv4>[:port]/` whose host is an RFC 1918 or link-local address **equal to the
  datagram's source address** (anything else is spoofing or reflection); the first occurrence of a
  header wins; CRLF or LF; at most 8 KiB; no NUL bytes; valid UTF-8. Answers to
  `ST: upnp:rootdevice` (Roku answers those too, RokuSSDP behaviour) are ignored.
- iOS: sending to a multicast group needs local network permission **and** the managed
  entitlement `com.apple.developer.networking.multicast` ([TN3179][tn3179],
  [Apple DTS][apple-772642], [requesting it][apple-663271]). Spec section 16 (human action items)
  already asks for it on day 1. Until it is granted, discovery is the probe in 2.3.

### 2.2 Unicast M-SEARCH [unverified]

UPnP 1.1 allows a unicast `M-SEARCH` to `<ip>:1900` without `MX` ([UDA 1.1][upnp-uda]; fixture
`msearch-unicast`). No capture or client we found shows a Roku answering one, so the adapter must
not depend on it. It is cheap to send alongside the probe below.

### 2.3 Manual IP and subnet probe [observed]

1. TCP connect to `<ip>:8060` (timeout 1.5 s; spec section 5 subnet sweep).
2. `GET /query/device-info` -> 200 with root `<device-info>`. This is the identity check, and it
   answers in Limited mode [observed: [Meta notes][meta-notes]]. A 401 is a Roku in Disabled mode
   (section 4.6): show the guide.
3. Optional: `GET /` returns the UPnP root description with `deviceType`
   `urn:roku-com:device:player:1-0` and the service `urn:roku-com:service:ecp:1`
   ([HA manifest][ha-roku-manifest], [brs-engine][brs-engine]; fixture `root-description`).

Home Assistant discovers Roku devices with an SSDP matcher (`st: roku:ecp`, manufacturer `Roku`,
that `deviceType`) and HomeKit model names ([HA manifest][ha-roku-manifest]). Roku TVs with AirPlay
also advertise `_airplay._tcp` with TXT `manufacturer=Roku` [observed: [Meta notes][meta-notes]];
Bonjour browsing needs no multicast entitlement, so this is a usable hint before the entitlement
exists (players without AirPlay would be missed) [unverified as a general rule].

## 3. Transport

| Rule | Evidence |
| --- | --- |
| Plain HTTP/1.1 on TCP 8060, IPv4 | [documented][ecp-doc] |
| No authentication and no pairing: the credential store holds nothing for Roku | [documented][ecp-doc] |
| `GET` for `query/*` and `/`; `POST` with an empty body (`Content-Length: 0`) for `keypress`, `keydown`, `keyup`, `launch` and `input` | [documented][ecp-doc]; a `GET` on a command answers 400 [observed: [forum 9463][forum-9463]] |
| `Host` must be the IP literal (with port): a DNS name in `Host` answers 403 (DNS-rebinding protection) | [observed: [forum 7873][forum-7873]] |
| Only local source addresses are served: a public source gets an empty 403, unless the mode is Permissive | [observed: [forum 10853][forum-10853] (Roku staff: by default only private source addresses), [forum 10085][forum-10085]] |
| `keypress` answered `202 Accepted` with `Content-Length: 0` on Roku/12.0.0; a Roku OS 15.2.4 stick answered `200 OK`. Any 2xx is success | [observed: [forum 10853][forum-10853], [forum 11541][forum-11541]] |
| XML answers carry `Content-Type: text/xml; charset="utf-8"`, `Cache-Control: no-cache` and `Server: Roku/<v> UPnP/1.0 Roku/<v>` | [observed: [forum 10853][forum-10853]] |
| device-info has `ecp-tls-enabled` (`true` on 16.x), yet plain HTTP on 8060 works and no TLS endpoint is documented | [observed: [Meta notes][meta-notes]]; meaning [unverified] |
| No documented rate limit; keys about 170 ms apart navigated menus reliably | [observed: [Meta notes][meta-notes]] |

Adapter rules (our choices, implemented by the mock where testable):

- One serial command queue per device: send the next key only after the previous answer (or a
  1 s timeout), so presses are never reordered. Queries may run in parallel on another connection.
- Keep one HTTP/1.1 keep-alive connection warm to meet "tap -> socket write < 30 ms"; if the
  device closes it, reconnect silently. Whether Roku keeps idle connections open is [unverified].
- Timeouts: connect 1.5 s; keys 2 s; queries 3 s; icons 5 s. Never retry a key automatically (a
  retry can double a press); retry a query once.
- Treat bodies with `Content-Type` `text/xml`, `application/xml` or none as XML; never follow
  redirects; cap XML at 1 MiB and icons at 2 MiB.
- On iOS `URLSession` derives `Host` from the URL: always build URLs from the IP literal, never
  from a Bonjour or DNS name.

## 4. Control by mobile apps (Roku OS 14.1+)

### 4.1 What Roku documents [documented]

- Since Roku OS 14.1 the setting must be "Enabled" for `keypress`, `keydown`, `keyup`,
  `query/icon`, `query/tv-channels`, `query/tv-active-channel` and `query/audio-device`
  ([ECP doc][ecp-doc]).
- A command the setting does not allow is rejected with an HTTP error, and Roku warns that the
  status and the setting values that allow each command can vary by device ([ECP doc][ecp-doc]).
- Limited is the default since 14.1 [observed: factory default on a 16.0.4 TV in the
  [Meta notes][meta-notes]; Home Assistant reports from December 2024 and January 2025 with
  Roku OS 14.1.4 in the logs ([HA 131969][ha-131969], [HA 133238][ha-133238]); a Roku statement
  quoted by [evolved-home][evolved-home]].

### 4.2 The setting and the menu path

Current wording ([Roku support][support-mobile-app], updated 2026-11-10):

**Settings > System > Advanced system settings > Control by mobile apps**

| Value | Roku's description (paraphrased) | Telemote |
| --- | --- | --- |
| Limited | text input, app launches and in-app activity only; devices on the same Wi-Fi network only | refuses keys: guide the user away from it |
| Enabled | always controllable by mobile apps, but only from devices on the same local network | **ask for this** |
| Permissive | any device inside or outside the network may send all commands | last resort only, with a security warning |
| Disabled | not in the article; no control at all | observed on a 16.0.4 TV ([Meta notes][meta-notes]) and a value in [roku-deploy][roku-deploy] |

Variants the guide must cover:

- Some firmware has one more level: "Control by mobile apps > Network access"
  [observed: [Meta notes][meta-notes]; quoted for some devices in [HA docs issue 36240][ha-io-36240]].
- Older firmware: **Settings > System > Advanced system settings > External Control > Network
  access** with Default / Permissive / Disable ([Roku support, en-CA][support-external-control];
  Default there is what Enabled is now).
- Roku's developer tooling asks for "Control by mobile apps" set to "Enabled" or "Permissive"
  under Settings > System > Advanced system settings ([roku-debug][roku-debug]).
- A third-party article reports a security warning that must be accepted when switching to
  Enabled ([evolved-home][evolved-home]) [single source]. User comments also name options
  "Always" and "Passive" ([HA 131969][ha-131969]) [unverified; seen nowhere else].
- Menu labels are localized on the TV; the guide's text comes from our localized strings, and the
  exact on-screen labels in other languages are an open question.

### 4.3 Behaviour per endpoint

| Endpoint | Limited per Roku's docs | Limited as observed | Enabled, Permissive | Disabled |
| --- | --- | --- | --- | --- |
| `GET /query/device-info` | allowed (not in the list) | 200 [Meta, 16.0.4; HA, 14.1.4] | 200 | **401** [Meta] |
| `GET /query/active-app` | not in the current docs | 200 [Meta; HA] | 200 | 401 [modelled] |
| `GET /` (root description) | not documented | 200 [modelled] | 200 | 401 [modelled] |
| `GET /query/apps` | not in the current docs | **403** [Meta: TV and stick; HA; also reported in [forum 11541][forum-11541]] | 200 | 401 [modelled] |
| `GET /query/media-player` | no requirement listed | **403** [Meta: all but device-info and active-app refused; HA] | 200 | 401 [modelled] |
| `GET /query/icon/<id>` | needs Enabled | 403 [body modelled] | 200 | 401 [modelled] |
| `GET /query/tv-channels`, `GET /query/tv-active-channel` | needs Enabled | 403 [body modelled] | 200 | 401 [modelled] |
| `GET /query/audio-device` (16.1+) | needs Enabled | 403 [body modelled] | 200 | 401 [modelled] |
| `POST /keypress/<key>`, `/keydown/<key>`, `/keyup/<key>` | needs Enabled | **403 with the body below** [verbatim, 14.1.4: [forum 11049][forum-11049]] | 202 | 401 [modelled] |
| `POST /keypress/Lit_<char>` | needs Enabled, but the support article says Limited allows text input | 403 if Meta's "everything else" includes it [unverified] | 202 | 401 [modelled] |
| `POST /launch/<id>` | not in the list, and the support article says Limited allows app launches | 403 if Meta's "everything else" includes it [unverified] | 200 | 401 [modelled] |
| `POST /install/<id>` | not in the current docs | not tested | **401** on a stick in Permissive [Meta] | not tested |

"Meta" = the [Meta notes][meta-notes] (a Roku TV on OS 16.0.4 and a Streaming Stick 4K); "HA" =
Home Assistant logs from a Roku Smart Soundbar on OS 14.1.4 ([HA 131969][ha-131969],
[HA 133238][ha-133238]); "Roku's docs" = the [ECP doc][ecp-doc] and the
[support article][support-mobile-app].

Two independent observations (a 14.1.4 soundbar and a 16.0.4 TV) agree on the strict reading for
queries; neither names `Lit_` or `launch`. The mock implements both readings of Limited
(`--limited-policy strict`: only device-info, active-app and `/` answer; `roku-doc`: launches and
`Lit_` also work), and the fixtures carry both
(`keypress-lit-limited-strict`, `keypress-lit-limited-roku-doc`, `launch-limited-strict`,
`launch-limited-roku-doc`). **The adapter assumes neither**: it classifies every answer.

### 4.4 The refusal [observed, verbatim]

Roku OS 14.1.4 ([forum 11049][forum-11049], 2025-01-09; fixture `observed-keypress-limited-14.1.4`):

```http
HTTP/1.1 403 Forbidden
Server: Roku/14.1.4 UPnP/1.0 Roku/14.1.4
Content-Length: 40
Content-Type: text/plain; charset="utf-8"

ECP command not allowed in Limited mode.
```

The body is exactly 40 bytes, ends with a period and has no newline. Home Assistant logs show the
same status, `Content-Type` and text for `GET /query/apps` and `GET /query/media-player` on a Roku
Smart Soundbar running 14.1.4, while `query/active-app` and `query/device-info` answered 200
([HA 131969][ha-131969], [HA 133238][ha-133238]): queries are refused too, not only keys.
Rule: **status 403 and a body containing `Limited mode` (case-insensitive) -> `limitedMode`**.
Never match the whole sentence: punctuation or wording may change.

### 4.5 Detecting the mode up front

1. `GET /query/device-info`:
   - 401 -> `controlDisabled`: guide, Disabled wording.
   - 403 -> `forbidden`: wrong `Host` or not on the local network; roku-deploy maps a 403 here to
     Disabled ([roku-deploy][roku-deploy]), so offer the guide as well.
   - 200 -> read `<ecp-setting-mode>`: `limited`, `enabled` and `permissive` are observed
     ([Meta notes][meta-notes]); `disabled` cannot be read (device-info itself is refused);
     `default` was never observed but is accepted and treated like `enabled`.
2. If the field is missing (a 14.1.4 device-info dump posted in [HA 131969][ha-131969] /
   [HA 133238][ha-133238] has none), probe without side effects: `GET /query/apps`; a `limitedMode` answer means Limited. If it
   answers 200, `GET /query/icon/<first app id>` (needs Enabled per the docs and changes nothing on
   the TV; [mentifaber PR 268][mentifaber-268] probes the same way).
3. Classify every later answer as well: the first `limitedMode` or `controlDisabled` switches the
   UI to the guide, whatever device-info said.
4. Re-test on every return to the foreground and when the user taps "I changed it" (spec section
   6.3): `GET /query/device-info` plus the probe of step 2.

### 4.6 Disabled and other refusals

- Disabled answers 401 to device-info [observed: [Meta notes][meta-notes], OS 16.0.4]; the body was
  not recorded (the mock sends none). Whether SSDP still answers in Disabled is [unverified].
- In March and April 2024 many devices on 12.5.5 answered 401 to every key while queries worked,
  and recovered without a firmware update; Roku staff acknowledged the problem without naming a
  cause ([forum 11049][forum-11049]). So a 401 on a key shows the guide with a "restart the TV"
  hint as well.
- `install` answered 401 on a stick even in Permissive [observed: [Meta notes][meta-notes]]: never
  use it.

### 4.7 What Telemote never does

- No workaround for Limited mode. Roku's own app uses a different session protocol (often called
  "ECP-2", a WebSocket session with an authentication challenge keyed to Roku's app); using it would
  need Roku's proprietary key, which the spec forbids ("Do not ship anything that depends on
  extracted proprietary keys or certificates"). DIAL-based tricks that get past Limited also exist;
  they defeat a security setting the user chose, so we neither use nor link them.
- We do not suggest Permissive first: it accepts commands from outside the local network
  ([Roku support][support-mobile-app]).

### 4.8 Policy note (for the CEO)

Roku's ECP page closes its note on ending in-app ECP with a sentence that ECP commands may not be
sent from third-party platforms, naming mobile applications as the example ([ECP doc][ecp-doc]).
The section is about Roku apps (channels) sending ECP, but the sentence reads broadly. Roku's
support articles at the same time explain how to allow third-party apps, while advising against
them for security reasons ([support][support-mobile-app]), and say Roku enables third-party remote
apps through an open interface it publishes ([support, en-CA][support-external-control]). This is
a product and legal risk for `docs/REVIEW_NOTES.md`, not a protocol question.

## 5. Endpoints

Examples use the device `192.168.1.134`; fixture ids refer to
[`manifest.json`](../../shared/protocol-fixtures/roku/manifest.json). XML rules for every body:
section 9.3.

### 5.1 `GET /` (UPnP root description) [observed]

`<root xmlns="urn:schemas-upnp-org:device-1-0">` with one `<device>`: `deviceType`
`urn:roku-com:device:player:1-0`, `friendlyName`, `manufacturer` (`Roku`), `modelName`,
`modelNumber`, `serialNumber`, `UDN` and a `serviceList` with `urn:roku-com:service:ecp:1` and the
DIAL service ([HA manifest][ha-roku-manifest], [brs-engine][brs-engine]). Fixture
`root-description`. Optional confirmation only; device-info is the source of truth.

### 5.2 `GET /query/device-info` [documented]

Root `<device-info>`, one element per field ([ECP doc][ecp-doc] example; field sets in
[rokuecp][rokuecp] captures and the [Meta notes][meta-notes]). Fields the adapter reads:

| Field | Use |
| --- | --- |
| `serial-number`, `udn`, `device-id` | identity (stored locally only) |
| `vendor-name`, `model-name`, `model-number`, `friendly-model-name` | display, diagnostics (`model-number` only) |
| `user-device-name`, `friendly-device-name`, `default-device-name` | display name, in this order, then `friendly-model-name`, `model-name`, else "Roku" |
| `user-device-location` | room hint (the user's own text) |
| `is-tv`, `is-stick` | Roku TV vs player (capabilities) |
| `software-version`, `software-build` | feature gates (`query/audio-device` needs 16.1) |
| `power-mode` | `PowerOn` = on; anything else = not on (section 7.1) |
| `ecp-setting-mode` | Control by mobile apps mode (section 4.5) |
| `wifi-mac`, `ethernet-mac`, `network-type`, `supports-wake-on-wlan` | Wake-on-LAN (section 7.4) |
| `supports-find-remote` | `FindRemote` key |
| `supports-tv-power-control`, `supports-audio-volume-control` | OS 15.0+ on players: TV power and volume control are enabled on the player ([ECP doc][ecp-doc]); a player acts on the TV over HDMI-CEC ([forum 11541][forum-11541]). Absent on a 16.0.4 TV ([Meta notes][meta-notes]), so `null` means "use `is-tv`" |
| `search-enabled` | informational |

Privacy: `serial-number`, `device-id`, `advertising-id`, `wifi-mac`, `ethernet-mac`,
`network-name` (the Wi-Fi SSID), `user-device-name`, `default-device-name` (contains a serial
fragment) and `user-device-location` identify the device or the home ([Meta notes][meta-notes]
lists them as sensitive). They stay on the phone, never go to analytics or diagnostics, and are
redacted in logs (section 11).

Fixtures: `device-info-tv`, `device-info-tv-limited`, `device-info-tv-standby`,
`device-info-tv-no-ecp-setting-mode`, `device-info-stick`, `device-info-disabled`,
`device-info-hostname-host-header`, `device-info-deep-standby`, plus 32 `parsing` cases.

### 5.3 `GET /query/apps` [documented in 2017, observed]

```xml
<apps>
	<app id="tvinput.hdmi1" type="tvin" version="1.0.0">Game console</app>
	<app id="12" subtype="ndka" type="appl" version="5.2.6100">Netflix</app>
</apps>
```

Installed apps have `type="appl"`; on Roku TVs the inputs appear as `type="tvin"` with ids
`tvinput.dtv`, `tvinput.hdmi1`... and the names the user gave them ([ECP guide 2017][ecp-doc-2017],
shapes from [rokuecp][rokuecp] captures, whose inputs are `Antenna TV`, `Blu-ray player` and
`Satellite TV`). The tuner's name varies too (`Antenna TV` there, `Live TV` in our fixtures), so
every input is shown with the name the TV gives. Refused in Limited [observed]. Use: the app
launcher and the input switcher; names are TV data shown as plain text. Fixtures `apps-tv`,
`apps-stick`, `apps-limited`, `apps-empty`, `apps-odd-entries`.

### 5.4 `GET /query/active-app` [documented in 2017, observed]

`<active-app><app id="12" type="appl" version="...">Netflix</app></active-app>`. On the home screen
the element only contains `Roku` (no id); a running screensaver adds
`<screensaver id="..." type="ssvr" version="...">Name</screensaver>`
([ECP guide 2017][ecp-doc-2017], [rokuecp][rokuecp]). An input shows its `tvinput.*` id and its
name from `query/apps`, Live TV included: [rokuecp][rokuecp]'s fixture `active-app-tvinput-dtv.xml`
has `<app id="tvinput.dtv" type="tvin" version="1.0.0">Antenna TV</app>`. Allowed in Limited
[observed]. Fixtures `active-app-home`, `active-app-app`, `active-app-screensaver`,
`active-app-input`, `active-app-live-tv`, `active-app-limited`.

### 5.5 `GET /query/media-player` [documented]

`<player error="false" state="play">` with `<plugin id name bandwidth/>`, `<format .../>`,
`<buffering .../>`, `<position>754000 ms</position>`, `<duration>`, `<is_live>`, `<runtime>`
([ECP doc][ecp-doc] example; [rokuecp][rokuecp] captures include `close` and `pause`). The parser
accepts the states `none close open startup buffer play pause stop finished error` and maps
anything else to `unknown`; times may come with or without ` ms`. Refused in Limited [observed].
Use: play/pause state and a read-only position for the remote (there is no seek command: `Fwd`,
`Rev` and `InstantReplay` only); poll at most once a second while the remote is visible, never in
the background. Fixtures `media-player-close`, `-play`, `-pause`, `-limited` and parsing cases.

### 5.6 `GET /query/icon/<appId>` [documented]

Binary image with its MIME type; Roku's example answers `Content-Type: image/jpeg` and
`Cache-Control: no-cache` ([ECP doc][ecp-doc]). Decode by content (JPEG or PNG), not by header;
cache per device, app id and app version. Needs Enabled. Unknown app: status undocumented, 404
[modelled]. Fixtures `icon-app` (a PNG from the mock), `icon-unknown-app`, `icon-limited`.

### 5.7 `GET /query/tv-channels` [documented]

Roku TVs only: `<tv-channels>` with `<channel>` entries holding `number` (for example `2.1`),
`name`, `type` and `user-hidden` ([ECP doc][ecp-doc]). Empty on a TV without a channel scan
[observed: [rokuecp][rokuecp]]. Players: status undocumented (404 [modelled]), so gate on `is-tv`
instead of probing. Needs Enabled. Fixtures `tv-channels`, `tv-channels-empty`,
`tv-channels-stick`, `tv-channels-limited`.

### 5.8 `GET /query/tv-active-channel` [documented]

Root `<tv-channel>` with one `<channel>` adding `active-input`, `signal-*` and `program-*` fields
([ECP doc][ecp-doc]). What it returns while another input is showing is [modelled]
(`active-input` false). Needs Enabled. Fixtures `tv-active-channel-tuner`,
`tv-active-channel-other-input`, `tv-active-channel-limited`.

### 5.9 `GET /query/audio-device` [documented, Roku OS 16.1+]

`<audio-device><global><muted>false</muted><volume>31</volume></global>...</audio-device>`: volume
0 to 100 and mute for the device and for each active destination in a `destination-list` whose
schema Roku does not show ([ECP doc][ecp-doc]); the parser reads `global` only. Needs Enabled.
Older firmware: status undocumented (404 [modelled]); gate on `software-version` >= 16.1. Use:
show the volume level; changing it is still `VolumeUp` / `VolumeDown` only. Fixtures
`audio-device`, `audio-device-older-firmware`, `audio-device-limited`.

### 5.10 Keys: `POST /keypress/<key>`, `/keydown/<key>`, `/keyup/<key>` [documented]

| Key names | Devices | Evidence |
| --- | --- | --- |
| `Home`, `Rev`, `Fwd`, `Play`, `Select`, `Left`, `Right`, `Down`, `Up`, `Back`, `InstantReplay`, `Info`, `Backspace`, `Search`, `Enter` | all | [documented][ecp-doc] |
| `FindRemote` | when `supports-find-remote` is true | [documented][ecp-doc] |
| `VolumeUp`, `VolumeDown`, `VolumeMute`, `PowerOff` | "some Roku devices, such as Roku TVs" | [documented][ecp-doc] |
| `ChannelUp`, `ChannelDown` | Roku TVs, on the tuner input | [documented][ecp-doc] |
| `InputTuner`, `InputHDMI1` ... `InputHDMI4`, `InputAV1` | Roku TVs; not used: `launch/tvinput.*` (5.11) reaches every input `query/apps` lists | [documented][ecp-doc] |
| `PowerOn`, `Power` | Roku TVs | [observed: OS 16.0.4 in the [Meta notes][meta-notes]]; also in [rokuecp][rokuecp] and [python-roku][python-roku]; Home Assistant turns TVs on with `poweron` ([HA][ha-roku]) |
| `PowerToggle` | none | observed not to work ([Meta notes][meta-notes]) |
| `Sleep` | unknown | listed by [rokuecp][rokuecp] [unverified]; not used |

- Key names are case-insensitive: Roku's examples use `keypress/home` ([ECP doc][ecp-doc]) and the
  14.1.4 capture used `home` ([forum 11049][forum-11049]). We send the documented casing.
- `Play` toggles play and pause (there is no Pause key); `Search` makes Roku Voice listen (it is a
  hold-to-talk key, not a search screen); `Enter` completes keyboard entry and is not `Select`
  ([ECP doc][ecp-doc]).
- Unknown key: 404 [observed: [forum 11049][forum-11049]].
- Players accept TV keys with a 2xx but only act when the TV supports HDMI-CEC
  ([forum 11541][forum-11541]): show them on players only when `supports-tv-power-control` /
  `supports-audio-volume-control` are true.
- Holds: `keydown` on touch down, `keyup` on release; send `keyup` for every held key when the app
  goes to the background or the connection drops, even if the `keydown` failed.
- Roku remotes have no number keys: direct channel entry uses `launch` (5.11).
- Fixtures `keypress-*`, `keydown-right`, `keyup-right`, `encode-key-*`.

### 5.11 Launch and deep links: `POST /launch/<appId>[?params]` [documented]

- Plain launch: `POST /launch/837` answers 200 (fixture `launch-app`).
- Deep link: parameters `contentId` (under 255 characters) and `mediaType` (`series`, `season`,
  `episode`, `movie`, `shortFormVideo`, `tvSpecial`) ([ECP doc][ecp-doc]). Roku's own examples mix
  `contentId` / `contentID` and `mediaType` / `MediaType`; we send the spelling of the parameter
  table and percent-encode values (fixtures `launch-deep-link`, `encode-launch-deep-link*`).
- An app that is not installed cannot be launched ([ECP guide 2017][ecp-doc-2017],
  [Meta notes][meta-notes]); the status is undocumented (404 [modelled]): refresh `query/apps` and
  tell the user to add the app from the Roku store themselves (`install` is not usable, 4.6).
- Live TV channel: `POST /launch/tvinput.dtv?ch=7.1`; [rokuecp][rokuecp] sends `ch`, `chan` and
  `lcn` together for compatibility (fixtures `launch-live-tv-channel`, `encode-launch-channel`).
- Inputs: `POST /launch/tvinput.hdmi2` switches input like the `InputHDMI2` key, using the ids from
  `query/apps` ([rokuecp][rokuecp]; fixture `launch-input-hdmi2`).
- In Limited: conflicting sources (4.3). Launch while the TV is in standby: whether it wakes the
  TV is [unverified] (the mock records the launch and stays in standby).

### 5.12 `POST /input?<name>=<value>...` [documented]

Passes name-value pairs to the foreground app (sensor and touch conventions,
[ECP doc][ecp-doc]). No use for a remote; not used. `POST /input/15985?t=v&u=<url>` ("play on
Roku" in [rokuecp][rokuecp]) belongs to casting (Phase 6) and is out of scope here.

### 5.13 `POST /search/browse` [documented as removed]

Removed as of Roku OS 12.0 ([ECP doc][ecp-doc]); Roku staff confirmed it went away when search moved
out of the device firmware ([forum 11541][forum-11541]). Devices may still answer 200 and do
nothing ([Meta notes][meta-notes]), or 503 (a 15.2.4 stick, [forum 11541][forum-11541]). Not used:
for search, the user opens the TV's search screen and types with `Lit_` (fixture
`search-browse-removed`).

### 5.14 Developer-mode commands

`query/chanperf`, `query/sgnodes`, `query/registry`, `exit-app` and the others need developer mode
plus Enabled ([ECP doc][ecp-doc]). Out of scope.

## 6. Text entry (`Lit_`)

### 6.1 Rules

- Works only while an on-screen keyboard is showing ([ECP doc][ecp-doc]); the app says so next to
  the keyboard.
- Printable ASCII may be sent as is (`Lit_r`); any other character as URL-encoded UTF-8
  (`Lit_%E2%82%AC`) ([ECP doc][ecp-doc]).
- Our encoder (fixtures `encode-text-*`): NFC-normalize; drop control characters (C0, DEL, C1);
  one request per Unicode scalar; percent-encode every UTF-8 byte except ASCII letters, digits and
  `- . _ ~` ([RFC 3986][rfc3986]); uppercase hex; a space is `%20`.
- Send one request at a time and wait for each answer, so characters keep their order.
- `Backspace` deletes, `Enter` submits. ECP cannot read the TV's text field, so "live sync" is
  one-way: keep a local mirror, send appended characters as `Lit_` and deletions as `Backspace`;
  "clear" is `Backspace` once per mirrored character; "paste" sends the characters.

| Input | Requests |
| --- | --- |
| `Merhaba dünya €` | `Lit_M` ... `Lit_a`, `Lit_%20`, `Lit_d`, `Lit_%C3%BC`, `Lit_n`, `Lit_y`, `Lit_a`, `Lit_%20`, `Lit_%E2%82%AC` |
| `a b#?&/%+~` | `Lit_a`, `Lit_%20`, `Lit_b`, `Lit_%23`, `Lit_%3F`, `Lit_%26`, `Lit_%2F`, `Lit_%25`, `Lit_%2B`, `Lit_~` |
| `Cafe` + U+0301 (decomposed) | `Lit_C`, `Lit_a`, `Lit_f`, `Lit_%C3%A9` |
| `İı` | `Lit_%C4%B0`, `Lit_%C4%B1` |
| `عربي` | `Lit_%D8%B9`, `Lit_%D8%B1`, `Lit_%D8%A8`, `Lit_%D9%8A` (in logical order) |
| `ok😀` | `Lit_o`, `Lit_k`, `Lit_%F0%9F%98%80` (whether the TV keyboard accepts emoji is [unverified]) |

### 6.2 Pitfalls seen in other clients

- python-rokuecp and python-roku encode with `quote_plus`, which sends a space as `+`
  ([rokuecp][rokuecp], [python-roku][python-roku]); whether Roku turns `+` into a space is
  [unverified], while `%20` is unambiguous.
- A Swift remote encoded with `CharacterSet.alphanumerics`, which includes non-ASCII letters, so
  `ü` went out unencoded. Use an explicit ASCII set.
- Iterate Unicode scalars, not UTF-16 units or bytes: `😀` is one request carrying 4 bytes.
  Sequences NFC cannot compose (flags, ZWJ emoji) go out as several scalars.

## 7. Power, Fast TV Start and Wake-on-LAN

### 7.1 `power-mode`

Observed values: `PowerOn` (on), `Ready` (standby while the network stays up: [rokuecp][rokuecp]
standby capture, [Meta notes][meta-notes] on 16.0.4) and `PowerOff` ([rokuecp][rokuecp] capture).
Treat any value other than `PowerOn` as "not on" (rokuecp does the same). Other values may exist,
but no capture we found shows one; the mock's `DisplayOff` / `Headless` options are hypothetical
and exist only to test that rule.

### 7.2 Keys

`PowerOff` [documented for Roku TVs]; `PowerOn` and `Power` [observed]. In standby with the
network up, a 16.0.4 TV kept answering ECP and accepted `PowerOn` ([Meta notes][meta-notes];
fixture `keypress-power-on-standby`).

### 7.3 Fast TV Start

Path: Home > Settings > System > Power > Fast TV Start, then tick "Enable 'Fast TV Start'"; it uses
more power than normal standby ([Roku support][support-fast-tv-start]). The article ties it to
starting audio from standby and says nothing about the network. Whether a TV in standby stays
reachable comes from user reports, which disagree:

- Roku staff (2015): a Roku TV that is off does not run networking or IP control by design; a user
  measured Wi-Fi dropping about 12 minutes after power-off ([forum 5130][forum-5130]).
- A user (2022): Wake-on-LAN works when fast start is enabled ([forum 5130][forum-5130]).
- A user (2025, a TCL TV on 14.5.4): with Fast TV Start on, the TV became unreachable in a
  low-power state and a Wi-Fi magic packet did not wake it; turning Fast TV Start off was the
  reported fix ([forum 11325][forum-11325], [forum 11332][forum-11332]).
- One open-source remote wakes with magic packets to ports 9 and 7 (three rounds), then sends
  `PowerOn` up to six times, and tells users Fast TV Start must be on
  ([mentifaber PR 268][mentifaber-268]).

So spec section 6.3's "power-on requires Fast TV Start" is plausible but [unverified]; the
troubleshooting text should say "turn on Fast TV Start" as the first step and offer Wake-on-LAN,
without promising either.

### 7.4 Wake-on-LAN [observed]

- MACs: device-info `wifi-mac` and `ethernet-mac`, or SSDP `WAKEUP: MAC=...;Timeout=...`
  (section 2.1). Learn and store them while the TV is reachable; they are identifiers (local only).
- Packet: 6 bytes `0xFF` then the MAC 16 times, 102 bytes (fixtures `encode-magic-packet`,
  `encode-magic-packet-dashes`), UDP to ports 9 and 7, to the subnet broadcast address (for example
  `192.168.1.255`) and `255.255.255.255`, for both MACs, three rounds about 300 ms apart.
- Then poll `GET /query/device-info` every 500 ms for the `WAKEUP` timeout (10 s seen) plus 5 s;
  when it answers and `power-mode` is not `PowerOn`, send `PowerOn`.
- iOS: a broadcast needs local network permission and the multicast entitlement; Network
  framework's UDP broadcast support is not usable in practice, so use a BSD socket with
  `SO_BROADCAST`, bound to the Wi-Fi interface with `IP_BOUND_IF` ([Apple DTS][apple-772642],
  [TN3179][tn3179]). Without the entitlement, a unicast packet to the last known IP is all that is
  left; it only works while the network still knows the TV's MAC (ARP cache) [unverified].
- Streaming players usually never power off; they switch the TV through HDMI-CEC
  (`supports-tv-power-control`).

### 7.5 Power controls (capability-driven)

| State | Power control |
| --- | --- |
| Roku TV answering, `PowerOn` | sends `PowerOff` |
| Roku TV answering, not `PowerOn` | sends `PowerOn` |
| Roku TV not answering, MAC known | Wake-on-LAN, then `PowerOn`; on timeout an inline error with the Fast TV Start hint |
| not answering, no MAC | no power-on control; the remote shows the TV as off or unreachable |
| player | power keys only if `supports-tv-power-control` is true |

### 7.6 System restart [documented]

Settings > System > Power > System restart; without a Power submenu, System restart is directly under
System. It is not the same as the power button. Without the menu: unplug the device for at least 10
seconds ([Roku support][support-restart]). The troubleshooting center shows the menu path (issue #28).

The article names the menus in French (Paramètres > Système > Alimentation > Redémarrage du système,
[fr-ca][support-restart-fr]) and in Spanish (Configuración > Sistema > Alimentación > Reinicio del
sistema, [es-mx][support-restart-es]). Another Spanish article calls the Power menu "Energía eléctrica"
([es-cr][support-fast-tv-start-es]): which of the two a device shows is [unverified].

## 8. Capabilities

| Capability | Shown when | Evidence |
| --- | --- | --- |
| D-pad, `Select`, `Back`, `Home`, `Info`, `Play`, `Rev`, `Fwd`, `InstantReplay` | control is allowed (not Limited or Disabled) | [documented][ecp-doc] |
| Keyboard (`Lit_`, `Backspace`, `Enter`) | control allowed; works only while a TV keyboard is visible | [documented][ecp-doc] |
| Find remote | `supports-find-remote` | [documented][ecp-doc] |
| Volume up / down / mute | `is-tv`; players: `supports-audio-volume-control` | [documented][ecp-doc] |
| Volume level | `software-version` >= 16.1 and `query/audio-device` answers | [documented][ecp-doc] |
| Power | section 7.5 | [documented][ecp-doc] / [observed][meta-notes] |
| Input list and switch (Source button) | `is-tv` and `tvin` entries in `query/apps` (with the TV's names); never on players. There is no generic input key (5.10): the button opens the in-app list | [observed][rokuecp] |
| Channel list, direct entry | `is-tv`, `tvinput.dtv` installed, `query/tv-channels` not empty | [documented][ecp-doc] |
| Channel up / down | `is-tv` and the active app is `tvinput.dtv` | [documented][ecp-doc] |
| App launcher with icons | `query/apps` answers | [documented][ecp-doc-2017] |
| Now playing | `query/active-app`, `query/media-player` | [documented][ecp-doc] |
| Voice search to the TV | never via ECP (search removed); type into the TV's search screen instead | [documented][ecp-doc] |

## 9. Errors, timeouts and parsing

### 9.1 Classification contract

The same rules as the fixtures' `expect.outcome` (first match wins):

| Outcome | Rule | Reaction |
| --- | --- | --- |
| `ok` | 2xx | success haptic |
| `limitedMode` | 403 and the body contains `Limited mode` (any case) | Control by mobile apps guide |
| `controlDisabled` | 401 | the guide with Disabled wording and a "restart the TV" hint |
| `forbidden` | any other 403 | same-network check (VPN, guest network), then the guide |
| `notFound` | 404 | unknown key, app or endpoint: hide that capability, refresh `query/apps` |
| `badRequest` | 400 | client bug: diagnostic event without identifiers |
| `otherError` | anything else (for example 503) | error haptic and inline toast |
| `unreachable` | no HTTP answer (refused, reset, timeout) | TV off, asleep or moved: rediscover, offer power-on (7.5) |

### 9.2 Timeouts and retries

Connect 1.5 s, keys 2 s, queries 3 s, icons 5 s (section 3). After `unreachable`, rediscover by
serial number (SSDP, then a subnet probe of 8060) before telling the user the TV moved.

### 9.3 XML parsing (defensive)

UTF-8 only (a BOM is skipped; UTF-16 is refused); refuse DOCTYPE and any other `<!` declaration
before parsing (no entity expansion, no external entities); refuse control characters, invalid
UTF-8, nesting deeper than 64 and bodies larger than 1 MiB; exactly one root element of the
expected name; unknown elements ignored; the first occurrence of a repeated element wins; text
trimmed, empty text is null; booleans `true`/`false` in any case. Roku's examples and client test
fixtures are indented with spaces, some by hand ([ECP doc][ecp-doc], [rokuecp][rokuecp]):
whitespace between elements is never significant. The
reference rules are in `tools/mock-tvs/roku/lib/reference.mjs`. The Swift parser (`ECPXML`) is a
small hand-written iterative parser: FoundationXML's `XMLParser` sits on libxml2 on Linux and on
Apple's parser elsewhere, so it treats DOCTYPE, entities and broken input differently on each. It
gives the same result as the reference for all 45 `parsing` fixtures, and they are its fuzz seeds
(section 16).

## 10. Firmware timeline and quirks

| Roku OS | Change | Source |
| --- | --- | --- |
| 6.2+ | supported by Roku's own remote app | [support][support-mobile-app] |
| 9.2.0 | SSDP answer with `Ext`, `Server`, `device-group.roku.com`, `WAKEUP` | [Roku-Scanner][roku-scanner] |
| 12.0 | `search` removed; keypress answers 202 | [ECP doc][ecp-doc], [forum 10853][forum-10853] |
| 12.5.5 | transient 401 on keys (March to April 2024) | [forum 11049][forum-11049] |
| 14.1 | "Control by mobile apps", Limited by default; keys, icons, channels need Enabled | [ECP doc][ecp-doc], [evolved-home][evolved-home] |
| 14.1.4 | verbatim Limited refusal; device-info without `ecp-setting-mode` | [forum 11049][forum-11049], [HA 131969][ha-131969], [HA 133238][ha-133238] |
| 14.5 | Permissive restored control for users | [forum 11049][forum-11049] |
| 15.0 | `supports-tv-power-control`, `supports-audio-volume-control` on players | [ECP doc][ecp-doc] |
| 15.2.4 | stick: `VolumeUp` 200 without effect; `search/browse` 503 | [forum 11541][forum-11541] |
| 16.0.4 | `ecp-setting-mode` present, default `limited`; Limited answers only device-info and active-app; `PowerOn` / `Power` work; standby `Ready` keeps ECP | [Meta notes][meta-notes] |
| 16.1 | `query/audio-device` (needs Enabled) | [ECP doc][ecp-doc] |

## 11. Privacy and security

- ECP has no authentication: anyone on the LAN can control a Roku set to Enabled, and Permissive
  opens it beyond the LAN. The guide recommends Enabled and states plainly what Permissive exposes.
- Never in analytics, diagnostics or logs: IPs, MACs, serial number, device id, advertising id,
  network name, device names, location text, app lists (CLAUDE.md privacy rules). Allowed in
  consented diagnostics: brand `roku`, `software-version`, `model-number`, `is-tv`,
  `ecp-setting-mode` and outcome counts.
- Store the serial number (device key) and MACs (Wake-on-LAN) with the device record on the phone
  only. There is no secret to put in the Keychain.
- SSDP `LOCATION` validation (section 2.1) prevents being pointed at another host. TLS and TOFU do
  not apply (plain HTTP).

## 12. Fixtures and mock TV

- Fixtures: [`shared/protocol-fixtures/roku/`](../../shared/protocol-fixtures/roku/README.md):
  `manifest.json` with 66 HTTP cases (exact requests and answers, 64 replayable on the mock and 2
  verbatim observations), 8 M-SEARCH requests, 26 SSDP answers to accept or reject, 45 parsing
  cases, 20 request-encoding cases, and 22 body files. Every case names its sources and confidence.
- Mock TV: [`tools/mock-tvs/roku/`](../../tools/mock-tvs/roku/README.md): Node >= 22, no
  dependencies; ECP over HTTP with byte-exact answers, SSDP responder, Wake-on-LAN listener, TV and
  stick profiles, the four modes with both Limited readings, power states with Fast TV Start, a
  request log and an admin API.
- `node tools/mock-tvs/roku/selftest.mjs` (about 3 s) checks every fixture against the reference
  rules, replays them on the mock byte for byte, runs the flows (navigation, text, deep links,
  channels, inputs, volume, power and Wake-on-LAN, Limited and Disabled, source and `Host` rules)
  and the CLI. Suggested for `ci.yml` (CEO-owned).

## 13. Spec claims found wrong or outdated

1. Section 7.2 item 4 (voice search through a "Roku search" endpoint): `search` was removed in
   Roku OS 12.0 ([ECP doc][ecp-doc]); type the query into the TV's search screen instead.
2. Section 6.3 "In Limited mode only text input and app launches work": that is Roku's support
   wording, but on a 16.0.4 TV and a 14.1.4 soundbar Limited answered only device-info and
   active-app and refused `query/apps` and `query/media-player` as well ([Meta notes][meta-notes],
   [HA 133238][ha-133238]); text and launches in Limited are unconfirmed (section 4.3).
3. Section 6.3 list of endpoints needing Enabled: also `query/audio-device` (16.1); and Permissive
   works as well as Enabled ([ECP doc][ecp-doc], [Meta notes][meta-notes]).
4. Section 6.3 "detect the 'ECP command not allowed in Limited mode' response": the exact answer is
   403 with a `text/plain` body that ends with a period; Disabled is a separate 401; another 403
   can mean a wrong `Host` or a non-local source. Better: read `ecp-setting-mode` up front
   (absent on 14.1.4) and classify every answer (sections 4.4, 4.5, 9.1).
5. Section 6.3 menu path: correct for current firmware, but some firmware adds "Network access",
   older firmware uses "External Control > Network access" (Default / Permissive / Disable), and a
   fourth value, Disabled, exists (section 4.2).
6. Section 6.3 `PowerOff/PowerOn`: `PowerOn` (and `Power`) are not in Roku's key list; they were
   observed to work on 16.0.4 only (section 7.2).
7. Section 6.3 "Power-on requires Fast TV start": Roku's article does not link Fast TV Start to the
   network and user reports conflict; power-on also needs Wake-on-LAN when the TV has dropped off
   the network (section 7).
8. Section 6.3 lists `query/apps`, `query/active-app` and `launch` as plain ECP commands: they still
   work [observed], but Roku's current command table no longer lists `query/apps` and
   `query/active-app` (only the 2017 guide does), so they carry no current documentation.
9. Section 7.2 item 2 keyboard "live sync to the TV text field": for Roku it is one-way (ECP cannot
   read the field); clear means repeated `Backspace` (section 6.1).
10. Section 7.2 item 6 "direct channel entry": Roku remotes have no number keys; entry goes through
    `launch/tvinput.dtv?ch=<number>` (section 5.11).

## 14. Open questions (need a real device)

1. Does any Roku answer a unicast `M-SEARCH` to `<ip>:1900`?
2. Limited on current firmware: are `Lit_` text and `launch` allowed (support article) or refused
   (Meta notes)? Exact status for `query/icon`, `query/tv-channels`, `query/audio-device` in
   Limited.
3. Disabled: the response body; whether SSDP and `GET /` still answer.
4. Status codes for: launching an app that is not installed, an unknown icon, `query/tv-channels`
   on a player, `query/audio-device` before 16.1, an empty `Lit_`.
5. Players: do TV keys ever answer anything but 2xx; does a player report
   `supports-tv-power-control` reliably?
6. `query/audio-device`: the `destination-list` schema.
7. Does Roku keep HTTP keep-alive connections open, and for how long?
8. Is `Lit_+` decoded as `+` or as a space?
9. Does the `Sleep` key exist on current firmware?
10. The exact menu labels in French, Spanish, Turkish and Arabic, and whether the "security
    warning" on switching to Enabled exists.
11. Standby reachability: with and without Fast TV Start, Wi-Fi vs Ethernet, how long the network
    stays up, and whether Wake-on-LAN over Wi-Fi wakes current TVs.
12. What `ecp-tls-enabled` controls (is there a TLS port?).
13. Whether `launch` wakes a TV in standby.
14. Policy: how Roku's "no ECP from third-party platforms" sentence applies to a store-distributed
    remote (section 4.8; CEO decision).

## 15. Unverified claims in this document (summary)

Unicast `M-SEARCH` (2.2); `_airplay._tcp` as a Roku hint (2.3); keep-alive behaviour (3);
`ecp-tls-enabled` (3); option names "Always" / "Passive" and the Enabled security warning (4.2);
`Lit_` and `launch` in Limited (4.3); SSDP in Disabled (4.6); statuses marked [modelled] in 4.3
and 5; emoji on the TV keyboard and `+` decoding (6); `Sleep` (5.10); launch in standby (5.11);
Fast TV Start and standby reachability, unicast Wake-on-LAN (7.3, 7.4).

## 16. Swift adapter (`RokuECP` target)

[`ios/Packages/Protocols/Sources/RokuECP/`](../../ios/Packages/Protocols/Sources/RokuECP/),
Foundation only, so it builds and tests on Linux.

| File | Contents |
| --- | --- |
| `RokuECP.swift` | `RokuECPAdapter: TVAdapter` (`.rokuECP`, `defaultPort` 8060). |
| `RokuECPController.swift` | `actor RokuECPController: TVController`: connecting, state, the command gate. |
| `RokuECPController+Commands.swift` | `perform` for each `Command`. |
| `RokuECPController+Queries.swift` | `apps()`, `inputs()`, `channels()`, `iconData(forApp:)`, `activeApp()`, `mediaPlayer()`, `refreshedDevice()`. |
| `RokuECPController+Requests.swift` | HTTP exchanges and the classification of section 9.1. |
| `ECPXML.swift`, `ECPParser.swift`, `ECPModels.swift` | The parser of section 9.3 and the answer models. |
| `ECPRequest.swift` | Request targets, `Lit_` and deep-link encoding, timeouts, classification, image check. |
| `ECPFeatures.swift` | Key names and capabilities (section 8). |

Behaviour:

- `connect(pairing:)` reads device-info. `limited` or `disabled`, or a refusal, throws
  `TVError.limitedMode` and leaves `.failed(.limitedMode)` with no capabilities; `controlMode`
  says which it was (`.limited`, `.disabled`, or `.unknown` after a bare 403). Otherwise it reads
  `query/apps`, `query/active-app`, `query/tv-channels` (TVs) and `query/audio-device` (16.1+) in
  parallel, and probes with `query/icon/<first app>` when device-info has no `ecp-setting-mode`
  (section 4.5). There is no pairing step and nothing is stored.
- It follows the session manager's adapter rules: it never connects on its own, and until
  `connect` succeeds, commands, lists and queries throw `TVError.unreachable`. A command that
  gets no answer drops the connection (`.disconnected`, not a failure): the session manager
  reconnects with backoff, or offers Wake TV and sends the Wake-on-LAN packet itself. A refusal
  during a session sets `.failed(.limitedMode)`, which hides every control until a later
  `connect` succeeds (the session manager re-tests on foreground).
- `connect` returns only once the state is `.connected` and honours task cancellation;
  `disconnect()` ends a `connect` still running.
- Commands go out one at a time, in call order; `disconnect()` cancels the waiting ones and sends
  `keyup` for held keys.
- Keys use the names of section 5.10; `.skipBackward` is `InstantReplay`; `.power` reads
  `power-mode`, then sends `PowerOn` or `PowerOff` (section 7); a key answered 404 is withdrawn
  from `supportedKeys`. Channel up/down are offered when `tvinput.dtv` is installed; the adapter
  does not follow the foreground app, and the TV acts on them in Live TV only.
- Inputs (the Source button): `.inputList` and `.inputSwitch` only on a Roku TV (`is-tv`) whose
  `query/apps` lists `tvin` entries, never on a player, whatever its list says. `inputs()` returns
  them in the TV's order with the TV's names (the id when a name is empty) and reads
  `query/active-app` alongside, so `state.currentInputID` is the `tvinput.*` id on screen even
  after a switch with the TV's own remote. Connect, `activeApp()`, a switch and a channel set it
  too; an app, the home screen, an app launch or `Home` set it to nil, and a failed read keeps the
  last value. Without `.inputList` it stays nil (`foregroundAppID` still names the active app).
  `switchInput(id:)` takes `tvinput.*` ids only (anything else throws `.unsupported` without a
  request) and sends `POST /launch/<id>`. A 404 throws `.unsupported` and another status
  `.protocolViolation`, both keeping the connection; Limited or Disabled throws `.limitedMode`
  (`.failed(.limitedMode)`); no answer throws `.unreachable`, `.timedOut` or `.connectionRefused`
  (`.disconnected`). ECP has no generic input key, only one per input (5.10), so `.input` is never
  in `supportedKeys`.
- `setVolume`, `screenOff` and the pointer commands throw `.unsupported` (ECP has none).
  `setMute` needs the 16.1 volume state; volume keys and mute re-read `query/audio-device`.
- `refreshedDevice()` returns the device with the TV's name, maker and model, the MAC address of
  the interface in use and the hardware id `uuid:roku:ecp:<serial>` (as in the SSDP `USN`).

Tests in [`ios/Packages/Protocols/Tests/RokuECPTests/`](../../ios/Packages/Protocols/Tests/RokuECPTests/):
- Fixture replay: every fixture case goes through the `TransportTesting` fake.
- Controller flows against a fake TV that answers with the fixtures; `RokuECPInputTests` covers
  the input rules above.
- Fixed-seed fuzzing of every parser that reads TV data (`ECPXML`, the `ECPParser` answers,
  `ECPValue`, `ECPOutcome.classify`, `ECPImage.isImage`) and of the encoders. Each parser must
  accept the input or throw `TVError.protocolViolation`, never crash, and finish in linear time.
  - `ECPFuzzTests`: mutations of every accepted answer, random bytes and XML token soup through
    every parser; text and deep-link encoding.
  - `ECPTruncationTests`: every cut of an answer is refused, or read exactly like the whole answer.
  - `ECPWrongTypeTests`: values of the wrong type in typed fields read as missing, checked against
    independent oracles.
  - `ECPLargeAnswerTests`: hostile shapes near 1 MiB are read or refused quickly. The Limited marker
    and the icon signatures are checked against byte-level oracles.
  - `RokuECPHostileAnswerTests`: the controller gets hostile answers while connecting and while
    connected.
- End-to-end tests against the mock TV, on macOS only:

```sh
node tools/mock-tvs/roku/server.mjs --port 8060 --ssdp-port off --quiet
TELEMOTE_INTEGRATION=1 swift test --package-path ios/Packages/Protocols --filter RokuECPIntegrationTests
```

`TELEMOTE_ROKU_MOCK=<host:port>` points them at a mock on another address. CI runs them on macOS
in `.github/workflows/macos-packages.yml`, which starts the mock with the command above.

## 17. Kotlin adapter (`:protocols:roku`, Android)

[`android/protocols/roku/`](../../android/protocols/roku/), a JVM module (issue #38). It is a port
of section 16: the same rules, the same fixtures, and a Kotlin test for every Swift test.

| File | Contents |
| --- | --- |
| `RokuAdapter.kt` | `object RokuAdapter : TVAdapter` (`TVProtocol.RokuEcp`, `DEFAULT_PORT` 8060). |
| `RokuEcpController.kt` | `RokuEcpController : TVController`: connecting, state, the command gate, lists and queries, HTTP exchanges. |
| `RokuEcpCommands.kt` | `perform` for each `Command`. |
| `EcpXml.kt`, `EcpParser.kt`, `EcpModels.kt` | The parser of section 9.3 and the answer models. |
| `EcpRequest.kt` | Request targets, `Lit_` and deep-link encoding, timeouts, classification, image check. |
| `EcpFeatures.kt` | Key names and capabilities (section 8). |

Where it differs from the Swift adapter:

- Concurrency: the state lives on `dispatcher.limitedParallelism(1)` (the injected
  `AdapterDependencies.dispatcher`), so calls interleave only where they suspend, like the actor.
  HTTP runs on the dispatcher itself. The command gate is a fair `Mutex`.
- Cancellation: a cancelled caller gets its own `CancellationException`, never
  `TVError.Cancelled`. A `connect` that `disconnect()` ends still throws `TVError.Cancelled`.
  `disconnect()` runs to the end even in a cancelled coroutine (a `finally` block).
- `Command` refuses empty ids, text over 1,000 code points and delete counts outside 1..1,000 when
  it is made, so the controller never sees them. The Swift tests that send them check the
  construction instead.
- Names follow Kotlin: `iconData(appId)`, `isTv`, `wifiMac`, `TVApp.iconUrl` (a string).
  Numbers read from the TV are `Long`.
- Wake-on-LAN is the same as in Swift: the adapter sends no packet itself. The session manager
  wakes the TV with the MAC address `refreshedDevice()` reports, and an integration test plays
  that path against the mock.

Tests in [`android/protocols/roku/src/test/`](../../android/protocols/roku/src/test/):

- Every Swift suite has a Kotlin twin: fixture replay, parsing, fuzzing (`EcpFuzzTest`,
  `EcpHostileInputTest`), controller, commands, session rules, inputs and hostile answers.
- `FixtureTv` answers with the fixtures and runs on the test scheduler, so latencies take no real
  time.
- `RokuEcpIntegrationTest` runs only when `TELEMOTE_INTEGRATION=1` (CI sets it in
  `.github/workflows/android.yml`). Each test starts its own mock on ephemeral ports and stops it
  at the end.
  - The tests use a client built on the JDK's `java.net.http` until `:transport` has the app's
    OkHttp client.
  - They also play Wake TV against the mock's Wake-on-LAN listener.

```powershell
$env:TELEMOTE_INTEGRATION = "1"; & android/gw.ps1 -Tag roku :protocols:roku:test
```

[ecp-doc]: https://developer.roku.com/dev/docs/external-control-api
[ecp-doc-alias]: https://developer.roku.com/docs/developer-program/dev-tools/external-control-api.md
[ecp-doc-2017]: https://github.com/tispratik/docs-1/blob/master/develop/guides/remote-api-ecp.md
[support-mobile-app]: https://support.roku.com/article/install-the-mobile-app
[support-external-control]: https://support.roku.com/en-ca/article/can-my-roku-streaming-device-be-controlled-using-an-app
[support-fast-tv-start]: https://support.roku.com/en-gb/article/listen-to-music-with-the-screen-off
[support-fast-tv-start-es]: https://support.roku.com/es-cr/article/listen-to-music-with-the-screen-off
[support-restart]: https://support.roku.com/article/system-restart-your-streaming-device
[support-restart-fr]: https://support.roku.com/fr-ca/article/system-restart-your-streaming-device
[support-restart-es]: https://support.roku.com/es-mx/article/system-restart-your-streaming-device
[forum-11049]: https://forum.developer.roku.com/t/roku-keypress-ecp-command-returning-http-status-code-401/11049
[forum-10853]: https://forum.developer.roku.com/t/ecp-returning-403-forbidden-from-aws-requests/10853
[forum-9463]: https://forum.developer.roku.com/t/having-issues-with-some-ecp-commands/9463
[forum-7873]: https://forum.developer.roku.com/t/ecp-port-8060-not-working/7873
[forum-10085]: https://forum.developer.roku.com/t/ecp-going-away-cors-rfc1918/10085
[forum-11541]: https://forum.developer.roku.com/t/does-keypress-volumeup-actually-work-on-a-roku-tv-i-get-200-ok-on-a-stick-but-nothing-happens/11541
[forum-5130]: https://forum.developer.roku.com/t/roku-tv-ecp-commands-power-state/5130
[forum-11325]: https://forum.developer.roku.com/t/any-ways-to-wake-up-a-roku-tv-in-lower-power-state/11325
[forum-11332]: https://forum.developer.roku.com/t/waking-a-roku-tv-using-wake-on-lan-over-wi-fi/11332
[ha-roku]: https://github.com/home-assistant/core/tree/dev/homeassistant/components/roku
[ha-roku-manifest]: https://github.com/home-assistant/core/blob/dev/homeassistant/components/roku/manifest.json
[ha-131969]: https://github.com/home-assistant/core/issues/131969
[ha-133238]: https://github.com/home-assistant/core/issues/133238
[ha-io-36240]: https://github.com/home-assistant/home-assistant.io/issues/36240
[meta-notes]: https://github.com/facebookincubator/muse-gadget-sdk/blob/main/skills/gadget-roku-tvs-and-players/SKILL.md
[rokuecp]: https://github.com/ctalkington/python-rokuecp
[python-roku]: https://github.com/jcarbaugh/python-roku
[node-roku-client]: https://github.com/bschlenk/node-roku-client
[roku-deploy]: https://github.com/rokucommunity/roku-deploy
[roku-debug]: https://github.com/rokucommunity/roku-debug
[roku-scanner]: https://github.com/CCecilia/Roku-Scanner
[brs-engine]: https://github.com/lvcabral/brs-engine
[romote]: https://github.com/wseemann/RoMote
[roku-ecp-kotlin]: https://github.com/wseemann/Roku-ECP-Wrapper-Kotlin
[rokubar]: https://github.com/lrnxzz/rokubar
[mentifaber-268]: https://github.com/mentifaber/mentifaber.github.io/pull/268
[evolved-home]: https://www.evolved-home.com/roku-14-1-update-and-loss-of-device-control/
[upnp-uda]: https://upnp.org/specs/arch/UPnP-arch-DeviceArchitecture-v1.1.pdf
[dial-spec]: http://www.dial-multiscreen.org/dial-protocol-specification
[rfc3986]: https://www.rfc-editor.org/rfc/rfc3986#section-2.3
[tn3179]: https://developer.apple.com/documentation/technotes/tn3179-understanding-local-network-privacy
[apple-772642]: https://developer.apple.com/forums/thread/772642
[apple-663271]: https://developer.apple.com/forums/thread/663271
