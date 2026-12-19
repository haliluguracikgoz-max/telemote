# Samsung Tizen (2016+) remote protocol

Owner: Samsung brand session. Verified against reference implementations on 2026-12-13.
**No real TV has been captured yet**: every statement below comes from the cited sources, except
the owner observations tagged **[O]** (what the product owner saw in the app on a real TV), and the
real-device matrix (`docs/COMPATIBILITY.md`, human action item) must confirm it.

- Fixtures: [`shared/protocol-fixtures/samsung/`](../../shared/protocol-fixtures/samsung/README.md)
- Mock TV: [`tools/mock-tvs/samsung/`](../../tools/mock-tvs/samsung/README.md)
- Adapter: `ios/Packages/Protocols/Sources/SamsungTizen` (how it applies this document: [§14](#14-the-telemote-adapter))
- Spec section: §6.1 (with §5, §12, §14). Spec claims that turned out wrong or incomplete are listed
  in [§13](#13-spec-corrections).

Evidence tags used below:

| Tag | Meaning |
| --- | --- |
| **[V2]** | Seen in two or more independent sources (code, captures or vendor docs) |
| **[V1]** | Seen in exactly one source |
| **[U]** | Unverified: inferred, contradictory, or only plausible; do not build UI on it without a device test |
| **[M]** | Behaviour of our mock only (a modelling choice where no source exists) |
| **[O]** | Owner-observed: what the product owner saw in the app on a real TV, with date and model. Not a protocol capture: it shows symptoms, never frames |

Several sources are copyleft (LGPL, GPL, EPL). They are cited for observed behaviour only; no code,
text or data table was copied from them. See [§11](#11-references-and-licenses).

## 1. Scope and model years

- Covered: Tizen TVs from 2016 (K series) on, which expose the "Multiscreen" API on ports 8001/8002.
- Not covered (spec §6.1): 2014-2015 H/J series (encrypted PIN pairing on port 8000) and older
  (port 55000). Home Assistant detects them by the fifth character of `modelName` being `H` or `J`
  [V1, [ha-bridge-enc]]. It also notes that **some 2016 K-series sets advertise the websocket method
  but only pair through the encrypted PIN flow** [V1, [ha-bridge-enc]]: such sets are unsupported too
  and belong on the unsupported list in `docs/COMPATIBILITY.md`.
- Some Samsung monitors and projectors run Tizen and expose the same API (for example the Odyssey
  OLED G8 monitor in [stws-184]) [V1].
- Model year: use the two digits before the first `_` in `device.model` (`16_JAZZL_UHD_BASIC` = 2016,
  `17_KANTM_UHD` = 2017, `25_PTM_FTV` = 2025) [V2, [ha-fx-2016], [ha-fx-2017], [stws-185]]. The year
  letter inside `modelName` moves with the product line (`UE48JU6400` vs `QE55S99HATXXH`), so treat it
  as a weak hint only [U]. One 2026 OLED is reported as `QE55S99HATXXH` [V1, [samstream-38]].

## 2. Discovery

Run all of these in parallel (spec §5), then confirm every candidate with the info endpoint (§3).

| Method | What to look for | Evidence |
| --- | --- | --- |
| Bonjour | `_samsungmsf._tcp` (Multiscreen). Instance name is a `uuid:...` string; the TXT record `se` holds the info URL, for example `se=http://192.168.1.51:8001/api/v2/` | [V2] [kodi-tizen], [iobroker-samsung] |
| Bonjour | `_samsungmsf2._tcp`, `_samsungtv._tcp`, `_samsung._tcp` are also probed by ioBroker | [U] (one list, no capture) |
| Bonjour | `_airplay._tcp` with TXT `manufacturer` starting with `samsung` (AirPlay-capable sets only) | [V1] [ha-manifest] |
| SSDP | `ST: urn:samsung.com:device:RemoteControlReceiver:1` | [V2] [ha-manifest], [tox-autosearch] (filters on `urn:samsung.com:device`) |
| SSDP | `urn:samsung.com:service:MainTVAgent2:1`; `urn:schemas-upnp-org:service:RenderingControl:1` with manufacturer `Samsung Electronics` | [V1] [ha-manifest] |
| SSDP | The RemoteControlReceiver description contains service `urn:samsung.com:service:MultiScreenService:1` and a `<Capability name="samsung:multiscreen:1" port="8001" location="...">` element | [V1] [ha-fx-ssdp] (2014 set, location `/ms/1.0/`; on Tizen `/api/v2/` is expected [U]) |
| UDP multicast | What the TV announces to `224.0.0.7:8001` every 2 s ([below](#the-tvs-own-announcement)) | [V2] [msf-ios], [msf-capture]; [O] CU7100 |
| Unicast TCP probe | ports 8001 and 8002, then `GET /api/v2/` and check `type == "Samsung SmartTV"` | [V2] [tox-autosearch], [hb-ctrl] |

- iOS: add `_samsungmsf._tcp` to `NSBonjourServices`. Bonjour needs no multicast entitlement, so this
  is a fast Samsung path when SSDP is unavailable, but not a sure one (below). The spec's candidate
  list (§5) does not mention it ([§13](#13-spec-corrections)).
- Samsung SSDP replies were captured with `CACHE-CONTROL: max-age:1800` (a colon instead of `=`)
  and `SERVER: SHP, UPnP/1.0, Samsung UPnP SDK/1.0` [V1, [ha-fx-ssdp]]. The SSDP parser must accept
  both `max-age=N` and `max-age:N`.
- SSDP needs the iOS multicast entitlement; the unicast M-SEARCH to `<ip>:1900` fallback (spec §5)
  applies. Homebridge sends every M-SEARCH twice because TVs skip searches now and then [V1, [hb-ssdp]].

**2020+ sets and the owner's CU7100 (issue #28).** The CU7100 facts below were measured on that TV from
a PC on the same Wi-Fi [O, 2026-12-19, §14.1]. The TV received nothing at that time that was sent to
everyone, so its silence says nothing about a healthy set:

- **It answered no search:** no M-SEARCH (`ssdp:all`, `upnp:rootdevice`, `RemoteControlReceiver:1`,
  `dial:1`, `MediaRenderer:1`), and no multicast mDNS question for `_airplay._tcp` or `_samsungmsf._tcp`
  (QM, QU, and one-shot from another port). So neither SSDP nor Bonjour showed it. Which searches it
  answers after a restart was not recorded [U].
- **It answered requests to its own address:** `GET /api/v2/` on 8001 in 15 to 30 ms, on 8002 (TLS) in
  about 0.2 s, and a unicast mDNS query, with `_airplay._tcp` only. An M-SEARCH sent straight to its port
  1900 got no answer.
- **It still told everyone about itself:** the announcement below, and SSDP `NOTIFY` for DIAL and
  `MediaRenderer:1`.
- So no single method finds every set. The app searches, listens for the announcement, and always tries
  every address of the subnet as well. A slower set needs more patience than this one: references wait
  1.5 to 5 s (§3).
- `_samsungmsf._tcp`: [V1] on a 2020 Frame ([inframy-probe], 2026); the CU7100 does not offer it. One
  client notes that Samsung TVs do not always answer mDNS queries, and falls back to probing port
  8001 on the subnet [V1, [frame-it]]. Home Assistant does not use this service type.
- `_airplay._tcp`: Home Assistant's only zeroconf matcher (TXT `manufacturer` starting with
  `samsung`); its config flow reads TXT `deviceid` as the MAC [V1, [ha-flow-udn]]. A retailer lists
  the 2023 CU7100 with AirPlay 2 [V1, [coolblue-cu7100]], Samsung's UK spec list does not mention
  AirPlay ([samsung-cu7100-uk]), and AirPlay can be switched off on the TV: a clue when present,
  never required.
- SSDP: Home Assistant matches `RemoteControlReceiver:1`, `MainTVAgent2:1` and
  `RenderingControl:1` with manufacturer `Samsung` or `Samsung Electronics` [V1, [ha-manifest]].
- Identity: `device.id`, `duid`, `udn` and the top-level `id` carry the same `uuid:` on every sample
  (§3). Home Assistant keys a TV on that REST UDN and notes that the UDN of an SSDP reply does not
  always match it [V1, [ha-flow-udn]]. The REST UUID is the TV's identity; a UUID from SSDP or
  Bonjour is a hint only.

### The TV's own announcement

While it is on, the CU7100 tells its network every 2 s that it is there [O, 2026-12-19]. Samsung's own phone
library finds TVs with this message ("MSFD" in its code) [V2] [msf-ios], [msf-android]. Which model years send
it is not known [U].

UDP from the TV's port 8001 to the multicast group `224.0.0.7`, port 8001, about 200 bytes. The IP TTL is 1, so
it stays on the network [V1] [msf-capture] (two sets). The payload is one JSON object [O] CU7100 (address and id
invented, line break added):

```json
{"data":{"v1":{"uri":"http://192.168.1.51:8001/ms/1.0/"},"v2":{"uri":"http://192.168.1.51:8001/api/v2/"}},
 "remote":"1.0","sid":"uuid:687c3c28-b68e-4a1d-9e6b-53f30b319fee","ttl":8000,"type":"alive"}
```

| Field | Meaning | Evidence |
| --- | --- | --- |
| `type` | `alive` or `up`: the service is there. `down`: it ends. `discover`: not a TV but the search of a client, which goes to the same group | [V2] [msf-ios], [msf-android]. The CU7100 was seen with `alive` only [O] |
| `sid` | The TV's UUID, the same as in the info endpoint (§3) | [O] CU7100 |
| `ttl` | For how long the message counts, in milliseconds | [V2] [msf-ios], [msf-android] |
| `data.v2.uri` | The info endpoint (§3) | [V2] [msf-ios], [msf-android] |
| `data.v1.uri`, `remote` | The API of 2014; unknown | [U] |

- **It may be the only sign of a TV that is on.** A TV that receives nothing any more that is sent to everyone
  cannot be found or reached by a device that does not know its hardware address yet. It goes on announcing
  itself all the same (§14.1).
- iOS delivers it only to an app with the multicast entitlement.
- Anybody on the network can send such a message. The app takes nothing from it but the UUID and the sender's
  address, and only when the sender is on the phone's own subnet and `data.v2.uri` points at the sender. What
  the TV is comes from the info endpoint. How a scan uses it: `ios/Packages/Discovery/README.md`.
- Not known yet: whether a TV in standby (§6) goes on announcing itself, and for how long after it was switched
  off [U].

### Ports

| Port | Use | Evidence |
| --- | --- | --- |
| 8001 | HTTP info + REST, plain `ws://` remote channel | [V2] [stws-conn-url], [tox-samsung] |
| 8002 | HTTPS info + REST, `wss://` remote channel with token | [V2] [stws-conn-url], [hb-ws] |
| 8000 | 2014-2015 encrypted websocket (out of scope) | [V1] [ha-const] |
| 55000 | pre-2014 legacy TCP remote (out of scope) | [V2] [ha-const], [tox-samsung] |
| 7676 | UPnP descriptions (RemoteControlReceiver, MainTVServer2) | [V1] [ha-fx-ssdp] |
| 9197 | UPnP media renderer (DMR); answers 401 to clients from another subnet | [V1] [smart-444] |
| 8080 | DIAL apps, for example `POST /ws/apps/YouTube` | [V1] [tox-samsung] (L262) |
| 1516 | "IP Remote" / "IP Control" HTTPS JSON-RPC, 2020+ sets, must be enabled in the TV menu | [V2] [oh-readme-ipc], [stws-236] |
| 7000 | AirPlay, as its mDNS answer suggests | [O] CU7100, [U] for the use |
| 15500 | unknown | [O] CU7100, [U] for the use |

The owner's CU7100 accepts connections on 7000, 8001, 8002, 8080, 9197 and 15500. Its closed ports
refuse at once, so one refused connection is enough to know that a host is there [O, 2026-12-19, §14.1].

## 3. Device info endpoint

`GET http://<ip>:8001/api/v2/` (same JSON from `https://<ip>:8002/api/v2/`). No authentication
[V2, [kodi-tizen], [stws-rest], [hb-ctrl]]. It answers while the TV is on and for a short time after
it goes to standby (§6).

Example (synthetic values; the complete fixtures are
`shared/protocol-fixtures/samsung/rest-device-info-*.json`):

```json
{
  "device": {
    "FrameTVSupport": "false", "GamePadSupport": "true", "ImeSyncedSupport": "true",
    "OS": "Tizen", "PowerState": "on", "TokenAuthSupport": "true", "VoiceSupport": "true",
    "countryCode": "GB", "description": "Samsung DTV RCR", "developerIP": "0.0.0.0",
    "developerMode": "0", "duid": "uuid:...", "firmwareVersion": "Unknown", "id": "uuid:...",
    "ip": "192.168.1.20", "model": "20_NIKEM_UHD", "modelName": "QE55Q80TATXXU",
    "name": "[TV] Samsung Q80 Series (55)", "networkType": "wireless", "resolution": "3840x2160",
    "smartHubAgreement": "true", "ssid": "02:00:00:aa:bb:01", "type": "Samsung SmartTV",
    "udn": "uuid:...", "wifiMac": "02:00:00:12:34:56"
  },
  "id": "uuid:...",
  "isSupport": "{\"TokenAuthSupport\":\"true\",\"remote_available\":\"true\",...}\n",
  "name": "[TV] Samsung Q80 Series (55)", "remote": "1.0", "type": "Samsung SmartTV",
  "uri": "http://192.168.1.20:8001/api/v2/", "version": "2.0.25"
}
```

| Field | Meaning | Presence | Evidence |
| --- | --- | --- | --- |
| `type` | `"Samsung SmartTV"` | all | [V2] [ha-fx-2017], [stws-fx-info] |
| `version` | Multiscreen API version (`2.0.25`, `2.1.0`) | all | [V2] [ha-fx-2015], [ha-fx-2016] |
| `uri` | Base URL the reply came from (http 8001 or https 8002) | all | [V2] [ha-fx-2016], [kodi-tizen] |
| `isSupport` | **A JSON object encoded as a string**, often with a trailing `\n`; keys `TokenAuthSupport`, `remote_available`, `remote_fourDirections`, `remote_touchPad`, `remote_voiceControl`, `DMP_*`, `EDEN_available`, `FrameTVSupport`, `ImeSyncedSupport` | 2017+ samples | [V1] [ha-fx-2017] |
| `device.model` | `YY_CODENAME_...`; first two digits = model year | all samples | [V2] see §1 |
| `device.modelName` | Retail model code | all | [V2] |
| `device.name` | User-visible TV name, often `[TV] ...` | all | [V2] |
| `device.id`, `duid`, `udn` | `uuid:...` identifiers (the mDNS UUID) | all | [V2] [ha-fx-2016], [kodi-tizen] |
| `device.wifiMac` | MAC used for Wake-on-LAN; also present on wired sets (whether it then holds the Ethernet MAC is **[U]**) | all samples | [V2] [ha-bridge-mac], [tox-autosearch], [hb-ctrl] |
| `device.networkType` | `wired` / `wireless` | all | [V2] |
| `device.ssid` | **The access point's BSSID (a MAC address)** or empty when wired | all samples | [V1] [ha-fx-2016] (empty when wired); BSSID content [U] |
| `device.TokenAuthSupport` | `"true"` when the 8002 token flow exists; absent on 2015/2016 samples | 2017+ | [V2] [ha-fx-2017], [hb-ctrl] (`tokenSupport`) |
| `device.PowerState` | `"on"` or `"standby"`; absent on 2016/2017 samples, present on 2020+ samples (2018-2019 [U]) | newer | [V2] [stws-fx-info], [ha-bridge-power], [hb-power] |
| `device.FrameTVSupport` | The Frame | 2017+ | [V2] [ha-fx-2017], [hb-ctrl] |
| `device.OS` | `"Tizen"` | 2017+ samples | [V2] [ha-fx-2017], [hoang-samsung] |
| `device.ImeSyncedSupport`, `VoiceSupport`, `GamePadSupport` | feature flags | 2017+ samples | [V1] [ha-fx-2017] |
| `device.firmwareVersion` | usually `"Unknown"` | all | [V2] [ha-fx-2016], [hoang-samsung] |
| `device.msfVersion` | Multiscreen version on 2015/2016 | old | [V1] [ha-fx-2016] |
| `device.developerMode`, `developerIP` | Tizen developer mode (`"1"`) and allowed host | all | [V2] [kodi-tizen], [ha-fx-2017] |

Parsing rules for the adapter:

- Every flag is the **string** `"true"`/`"false"`; compare case-insensitively; a missing key means
  "unknown", never "false".
- `isSupport` must be decoded a second time and may be malformed: ignore it on failure.
- Capability decisions: token pairing when `TokenAuthSupport == "true"`, else plain 8001 (§4.1);
  power state from `PowerState` only when the key exists (§6); touchpad from
  `isSupport.remote_touchPad` and the live `ms.remote.touchEnable` events (§4.5).
- Privacy (CLAUDE.md): `ip`, `wifiMac`, `ssid` (BSSID), `name`, `id`/`duid`/`udn` identify the TV or the
  home network. They stay on the device (Keychain or local store) and never go into analytics,
  diagnostics or logs.
- Timeouts used by references: 1.5 s (homebridge [hb-ctrl] L45), 3 s (samsung-tv-control
  `isAvailable` [tox-samsung]), 5 s (Home Assistant [ha-const] L32). Recommendation: 2 s per attempt,
  one retry.

## 4. Remote control channel

### 4.1 Connection URL and port choice

```text
wss://<ip>:8002/api/v2/channels/samsung.remote.control?name=<base64(name)>&token=<token>
ws://<ip>:8001/api/v2/channels/samsung.remote.control?name=<base64(name)>
```

- `name` is the base64 (standard alphabet, padded) of the UTF-8 client name; the TV shows the
  decoded name in its Allow prompt and in its device list [V2, [stws-conn-url], [tox-samsung], [hb-ws]].
  samsungtvws builds the query with yarl, which percent-encodes the value (`=` becomes `%3D`); other
  clients send `=` raw [V2, [stws-conn-url], [hb-ws] (`SG9tZWJyaWRnZQ==` raw)]. Recommendation:
  percent-encode the query value (RFC 3986) and keep the client name constant across app versions,
  because the TV remembers clients by name (§4.2). Without `name` the TV lists the client as
  `Smart Device` [V1, [ape-114]].
- `token` is sent **only on 8002**; port 8001 never uses tokens [V2, [stws-conn-url] L65,
  [hoang-samsung] L79].
- Port choice: `TokenAuthSupport == "true"` means 8002 with a token; without it (2016) use 8001.
  Home Assistant tries 8002, then 8001 [V1, [ha-const] L38]. On a 2022 Frame, 8001 answered
  `ms.channel.unauthorized` [V1, [smart-444]]; homebridge v6 dropped 8001 entirely and supports only
  token TVs [V1, [hb-changelog]]. Telemote uses 8002 only on a token TV, also when 8002 fails during
  a first pairing: 8001 takes no token, so a token TV paired there has nothing to show at its next
  connection. On 8002 it asks again, and on 8001 it may ask again or refuse. A paired TV must never
  ask again (§14, #21).
- IPv6 hosts go in brackets [V1, [stws-url-test]].

### 4.2 Pairing, token and the Allow prompt

After the WebSocket upgrade the TV sends events; the client waits for one of three terminal events:

| Event | Meaning | Evidence |
| --- | --- | --- |
| `ms.channel.connect` | Connected. On 8002 `data.token` carries the token | [V2] [stws-conn-open], [hb-ws], [ape-117] |
| `ms.channel.unauthorized` | The user chose Deny now **or earlier** (the TV remembers a Deny), or the port refuses this client | [V2] [stws-conn-open], [hb-changelog] L89, [smart-444] |
| `ms.channel.timeOut` | Nobody answered the prompt in time; also sent at once when the client is in **another subnet/VLAN** (no prompt is shown), when the TV is asleep, and after a 2026 monitor firmware update | [V2] [hoang-samsung] L111, [smart-444], [samstream-38], [ha-bridge-asleep], [stws-184] |

- **Ignore other events until a terminal one arrives.** samsungtvws skips `ed.edenTV.update`,
  `ms.voiceApp.hide`, `ms.remote.touchEnable` and `ms.remote.touchDisable` at startup
  [V1, [stws-events]]; a 2022 Frame sends `touchEnable`, `touchEnable`, `touchDisable` before
  `ms.channel.connect`, which broke clients that stopped at the first non-connect event
  [V2, [smart-444], [stws-193]]. Cap the skipped events (for example 32) and fail with "unexpected
  event" beyond that.
- The prompt stays up for about **30 s** [V2, [oh-readme-56], [hoang-samsung] L64]. Client-side waits:
  31 s (Home Assistant, [ha-bridge-auth]), 30 s (homebridge, [hb-ws] L9), 40 s ([hoang-samsung] L90).
  Recommendation: 35 s.
- UX heuristic: when no terminal event arrives within about 1.5 s, the TV is showing the prompt
  [V1, [hoang-samsung] L94]; show "Choose Allow on your TV" with the pairing illustration. A TV
  that already allowed us should answer without a prompt, so a late answer to a stored token says
  nothing about a prompt: never conclude "pairing needed" from the delay alone, wait for the
  terminal event (Telemote: 5 s before showing the hint, 35 s at most, §14, issue #21).
- `ms.channel.connect` payload on a first pairing [V2, [ape-114], [vrachieru-1], [smart-check-conn]]
  (shape as captured, values replaced):

  ```json
  {"data":{"clients":[{"attributes":{"name":"VGVsZW1vdGU="},"connectTime":1765584000123,
                       "deviceName":"VGVsZW1vdGU=","id":"5dab82a8-7742-46e0-9cca-421c81d8e8a",
                       "isHost":false}],
           "id":"5dab82a8-7742-46e0-9cca-421c81d8e8a","token":"48213750"},
   "event":"ms.channel.connect"}
  ```

  - Every captured TV message lists its keys in ASCII order (`data`, `event`, `from`), and
    `ms.channel.connect` has no `from` [V2, [ape-114], [smart-444], [stws-193]]. Decode by key.
  - `clients` lists every client on the channel; our own entry has `id == data.id`. `deviceName`
    and `attributes.name` echo the `name` query value as sent (base64, or raw text from a client that
    does not encode it); without `name` they are `"Smart Device"` and `null` [V1, [ape-114]].
    `attributes` was also seen as `{}` [V1, [vrachieru-1]].
  - Client ids look like UUIDs, but every capture has a shortened last group (34-35 characters)
    [V1, [ape-114]]: treat them as opaque strings.
  - One capture ends with a newline after the JSON [V1, [ape-114]]; JSON parsers accept it.
- Token rules:
  - Opaque string; captured tokens are 8 digits (`16131682`) [V2, [ape-114], [oh-readme-things]].
    Some clients normalise a numeric token with `String(token)` [V1, [tox-samsung] L95]; samsungtvws
    tests a numeric token too ([stws-fx-connect]). Accept a JSON string of 1 to 256 printable ASCII
    characters or a non-negative integer and store it as a string; anything else counts as no token.
  - **A reconnect with a valid token may carry no `data.token`.** In a 2021 capture the reply to
    `?name=YXNk&token=44770026` has no `data.token`; the token is echoed in our own client entry's
    `attributes.token` [V1, [ape-114]], and samsung-tv-api reads the token from
    `clients[0].attributes.token` [V1, [vrachieru-1]]. Rule: use `data.token` when present and not
    null, else `attributes.token` of our own entry, else keep the stored token. Decoder rules for all
    platforms: `shared/protocol-fixtures/samsung/README.md`.
  - The same token came back on repeated requests, and after about 50 requests one TV stopped
    sending any token [V1, [vrachieru-1]]. Never loop on token requests.
  - The TV can hand out a new token on a later connect: Home Assistant logs "provided a new token" and
    saves it [V1, [ha-bridge-newtoken]]. Always persist the latest token from `ms.channel.connect`.
  - Store per TV in the Keychain (shared access group); never log it. The app keys the item by its
    own TV id, so the TV's `device.id` (its `uuid:` hardware id) must lead back to that item after
    the app is deleted and installed again, or the app connects without the token (issue #28,
    §12 item 14).
  - The way back (#29): RemoteCore keeps an identity for every saved TV in the Keychain, as hashed
    keys from its hardware ids and MAC address (never the host or the name; 41928b7). Before
    pairing a found TV, the app looks up the TV's old id. The app's part of #29 is still to come.
    Under the old id, the adapter sends the stored token and pins the certificate it saw at pairing,
    so the TV is not asked again. The UUID alone leads back, so a MAC address that changes
    (§12 item 6) does not matter. Tested in `SamsungReinstallTests`.
- Recovering from Deny: Settings > General > External Device Manager > Device Connection Manager >
  Device List, then Allow or delete the entry; "Access Notification" controls when the prompt
  appears [V2, [samsung-manual-dcm], [hb-changelog] L89]. Menu names differ by year: show them as
  guidance, not as exact strings.
- **A prompt on every connection is a TV setting, not the client.** "Access Notification" (next to
  Device List) sets whether the TV asks when a device connects [V1, [samsung-manual-dcm]]. Set to
  ask every time ("Always On" on some models [U]), the TV asks on each connection, also for a device
  it knows; set to ask the first time only ("First Time Only" [U]), it asks once per new device
  [V1, [samsung-community-once]]. Whether a valid token skips the "every time" prompt is unknown
  [U] (§12 item 12). Other causes on the TV's side: a factory reset, or this phone deleted from
  Device List; the TV may then ask again or refuse the token (§12 item 9). A client cannot change
  any of these, so troubleshooting must name the setting, and a reconnect that meets such a prompt
  says "If your TV asks, choose Allow." and waits for the answer (§8, §14).
- Same subnet: two independent 2026 reports show an instant `ms.channel.timeOut` without a prompt
  when the client is in another subnet/VLAN [V2, [smart-444], [samstream-38]]. Troubleshooting must
  say so.
- `ConnectionClosed` right after the upgrade without any event: Home Assistant reads it as "access
  denied, check the Device Connection Manager" [V1, [ha-bridge-denied]].
- Wait for `ms.channel.connect` before sending anything. homebridge waits 250 ms more
  [V1, [hb-ws] L94]; samsung-tv-control waits 1 s on 8001 [V1, [tox-samsung] L365].

### 4.3 Liveness and pacing

- The TV sends WebSocket **ping** frames and expects pongs; it does **not** answer client pings
  [V1, [smart-ws-ping] (LGPL source, behaviour only)]. iOS: set
  `NWProtocolWebSocket.Options.autoReplyPing = true` and do not depend on client-initiated pings.
  The ping interval itself is **[U]**, and a TV may send nothing at all for a long time: with a 12 s
  silence watchdog, a 2023 set (CU7100) dropped every 30-40 s [O, 2026-12-13, §14.1].
- Watchdogs in references: no ping or message for 8 s (homebridge, [hb-ws] L8) or 10 s
  (ha-samsungtv-smart, [smart-ws-ping]) means a dead socket. Those clients reconnect at once with the
  token, so a false alarm costs them a silent reconnect; a client whose reconnect can end in "pair
  again" must not run one. **Telemote runs no silence watchdog** (§14): TCP keep-alive (idle 10 s,
  then 3 probes 5 s apart, about 25 s), a failed send and the standby poll find a dead channel.
- Sending too fast can break the pipe (Home Assistant retries once after reconnecting,
  [ha-bridge-pipe]). Key sequences in references are spaced 300 ms (openHAB, [oh-readme-delay]),
  400 ms (homebridge, [hb-ctrl] L222) or 1 s (samsungtvws default). Recommendation: single taps go
  out at once (latency budget); macros and digit sequences use at least 300 ms spacing; continuous
  presses use Press/Release instead of repeated Clicks.

### 4.4 App -> TV messages

Every message is one text frame `{"method": "...", "params": {...}}`.

**Keys** [V2, [stws-remote-keys], [hb-ws] L39, [tox-helpers], [oh-wsremote]]:

```json
{"method": "ms.remote.control",
 "params": {"Cmd": "Click", "DataOfCmd": "KEY_VOLUP", "Option": "false", "TypeOfRemote": "SendRemoteKey"}}
```

- `Cmd` is `Click`, `Press` or `Release`; a hold is Press, wait, Release [V2, [stws-remote-keys],
  [hb-ws]]. `Option` is the string `"false"`.
- Unknown key names are accepted silently (no error event) [U]; the adapter must only send keys from
  the key table.
- Key table: §4.6 and `shared/protocol-fixtures/samsung/keys.json`.

**Text input** [V2, [stws-remote-text], [hoang-samsung], [smart-ws-text], [oh-wsremote]]:

```json
{"method": "ms.channel.emit", "params": {"event": "custom.remote.textReceived", "to": "broadcast"}}
{"method": "ms.remote.control", "params": {"Cmd": "SGVsbG8=", "DataOfCmd": "base64", "TypeOfRemote": "SendInputString"}}
{"method": "ms.remote.control", "params": {"TypeOfRemote": "SendInputEnd"}}
```

- Text only works while a TV text field has focus; the TV announces it with `ms.remote.imeStart`
  and ends with `ms.remote.imeEnd` [V2, [stws-events], [hoang-samsung] L128, [oh-wsremote]].
- The `custom.remote.textReceived` broadcast is sent once per keyboard session before the first
  text ("some TVs require this") [V2, [stws-remote-text] L377-L390, [hoang-samsung] L175].
- `SendInputString` **replaces** the whole field content, so live typing resends the full string
  [V1, [hoang-samsung] L182].
- `SendInputEnd` finishes the input (ha-samsungtv-smart sends it right after each string,
  [smart-ws-text]); whether it submits the field or only closes the keyboard is **[U]**.
- `ms.remote.imeUpdate` carries the field's current text as base64 in `data` [V1, [oh-wsremote] L181].
- Password fields: samsungtvws added `POST /api/v2/remoteControl/imeInput/<base64>?token=<token>`
  in 2026 [V1, [stws-rest] L73]; untested elsewhere, do not ship without a device test.

**Pointer / touchpad** [V2, [stws-remote-mouse], [oh-wsremote] L287]:

```json
{"method": "ms.remote.control", "params": {"Cmd": "Move", "Position": {"x": 10, "y": -5, "Time": "0"}, "TypeOfRemote": "ProcessMouseDevice"}}
{"method": "ms.remote.control", "params": {"Cmd": "LeftClick", "TypeOfRemote": "ProcessMouseDevice"}}
```

- Only useful while the TV reports `ms.remote.touchEnable` (for example in the browser)
  [V2, [oh-wsremote], [stws-events]]. `RightClick` is listed by openHAB's channel docs [U].

**App list** [V2, [stws-remote-emit], [tox-helpers], [hb-ws], [ha-mp]]:

```json
{"method": "ms.channel.emit", "params": {"event": "ed.installedApp.get", "to": "host"}}
```

Reply: `{"event": "ed.installedApp.get", "from": "host", "data": {"data": [{"appId": "111299001912",
"app_type": 2, "icon": "/opt/share/webappservice/apps_icon/FirstScreen/111299001912/250x250.png",
"is_lock": 0, "name": "YouTube"}]}}` [V2, [stws-fx-apps], [ha-fx-apps]].

- `app_type` 2 = web app (launch with `DEEP_LINK`), 4 = native (`NATIVE_LAUNCH`)
  [V2, [tox-helpers] L72, [oh-readme-apps] L469]. homebridge keeps only type 2 [V1, [hb-parsers]].
- **Many 2020+ TVs never answer** this request [V2, [stws-23] (2020 TU7079), [oh-readme-apps]
  L431/L448, [ha-mp] L44 "some TVs simply ignore the request"]. Wait 3-6 s (Home Assistant 3 s,
  [hoang-samsung] 6 s), then fall back to probing known app ids over REST (§5). The capability
  `appList` is reported only when one of the two paths works.

**App icon** [V2, request [tox-helpers] L61, reply [hoang-samsung] L129]:

```json
{"method": "ms.channel.emit", "params": {"event": "ed.apps.icon", "to": "host", "data": {"iconPath": "/opt/share/.../250x250.png"}}}
```

Reply: `{"event": "ed.apps.icon", "data": {"iconPath": "...", "imageBase64": "<PNG as base64>"}}`.
Match replies by `iconPath`; time out after 4 s.

**Launch** [V2, [stws-remote-emit], [tox-helpers], [hoang-samsung], [oh-wsremote]]:

```json
{"method": "ms.channel.emit",
 "params": {"event": "ed.apps.launch", "to": "host",
            "data": {"appId": "111299001912", "action_type": "DEEP_LINK", "metaTag": ""}}}
```

- Success reply: `{"data": 200, "event": "ed.apps.launch", "from": "host"}`
  [V2, [stws-fx-launch], [oh-wsremote] L204]. openHAB compares the data with `"200"` and treats
  anything else as failure; the shape of a failure reply is **[U]**. openHAB notes that this event
  "does not work" on TVs newer than 2020 [V1, [oh-wsremote] L195]: never block the UI on the reply
  (3 s timeout, then report "sent").
- `metaTag` is the deep-link payload: a YouTube video id with the YouTube app id
  [V1, [hoang-samsung] L196], or a URL with `appId: "org.tizen.browser"` and `NATIVE_LAUNCH`
  [V2, [stws-remote-browser], [hoang-samsung] L197]. openHAB reports that TVs newer than 2016 open
  the browser but ignore the URL [V1, [oh-readme-url]].

**Errors**: an unknown method returns
`{"data": {"message": "unrecognized method value : <method>"}, "event": "ms.error"}`
[V2, [stws-fx-error], [ha-bridge-pin], [ape-114]]. For `ms.remote.control` itself this usually means
a pre-Tizen TV that needs encrypted pairing (unsupported) [V2, [stws-conn-msg], [ha-bridge-pin]].
But a 2021 The Frame gave the same error on `ws://<ip>:8001` (root path, no name, no token) and then
worked over `wss` on 8002 with a token [V1, [ape-114]]. Rule: when `TokenAuthSupport` is "true",
retry on 8002 with the token flow before marking a TV unsupported; mark it unsupported only when the
info endpoint says encrypted pairing (§3) or 8002 gives the same error.

### 4.5 TV -> app events

`data` can be an object, a string, a number or absent [V1, [oh-wsremote] L76]; many events carry
`"from": "host"`. Decode tolerantly; log unknown events (redacted) and ignore them.

| Event | `data` | Use | Evidence |
| --- | --- | --- | --- |
| `ms.channel.connect` | object (§4.2) | connected, token | [V2] |
| `ms.channel.unauthorized` | none | denied | [V2] |
| `ms.channel.timeOut` | none | prompt timeout / other subnet / asleep | [V2] |
| `ms.channel.ready` | `{}` | channel ready (seen in samsungtvws fixtures) | [V1] [stws-fx-ready] |
| `ms.channel.clientConnect` / `clientDisconnect` | client object [U] | another remote joined/left | [V2] [stws-events], [oh-wsremote] |
| `ms.error` | `{"message": "..."}` | error text | [V2] |
| `ms.remote.imeStart` / `imeEnd` | none | text field focused / left | [V2] |
| `ms.remote.imeUpdate` | base64 string | current field text | [V1] [oh-wsremote] |
| `ms.remote.imeDone` | [U] | keyboard input done | [V1] [oh-wsremote] |
| `ms.remote.touchEnable` / `touchDisable` | none | pointer available / not | [V2] |
| `ms.voiceApp.hide` | none | voice UI closed | [V1] [stws-events] |
| `ed.edenTV.update` | `{"update_type": "ed.edenApp.update"}` | apps changed (refresh) | [V2] [stws-fx-eden], [oh-wsremote] |
| `ed.installedApp.get` | `{"data": [...]}` | app list | [V2] |
| `ed.apps.launch` | `200` | launch ack | [V2] |
| `ed.apps.icon` | `{"iconPath", "imageBase64"}` | icon | [V1] [hoang-samsung] |

### 4.6 Keys

Message format: §4.4. Sources: the MIT-licensed lists of samsung-tv-control ([tox-keys], 245 names)
and samsungctl ([kd-keymap], same list minus `KEY_AMBIENT`, `KEY_EXIT`, `KEY_MULTI_VIEW`), plus keys
used in current Tizen code. Most of the 245 names come from pre-Tizen TVs and do nothing on Tizen
[U]. The complete list with per-key evidence is in `keys.json` (fixture); the table below is the
canonical mapping for Telemote's `RemoteKey`.

| RemoteKey | Samsung key | Evidence in Tizen-era code |
| --- | --- | --- |
| up / down / left / right | `KEY_UP` `KEY_DOWN` `KEY_LEFT` `KEY_RIGHT` | [V2] [hb-remote-defaults], [hoang-samsung], [stws-remote-keys] |
| ok | `KEY_ENTER` | [V2] same |
| back | `KEY_RETURN` | [V2] same |
| exit | `KEY_EXIT` | [V1] [oh-readme-delay] (example); list [tox-keys] |
| home | `KEY_HOME` | [V2] [hoang-samsung], [stws-remote-keys]; 2024+ Frame: 4 s hold rotates the screen [oh-readme-orientation] |
| menu / settings | `KEY_MENU` | [V2] same |
| options / tools | `KEY_TOOLS` | [V1] [stws-remote-keys] |
| info | `KEY_INFO` | [V2] [hb-remote-defaults], [hoang-samsung] |
| guide | `KEY_GUIDE` | [V2] [hoang-samsung], [stws-remote-keys] |
| source / input | `KEY_SOURCE` | [V2] [hoang-samsung], [stws-remote-keys]; what the TV shows varies by set (below) |
| volume up / down, mute | `KEY_VOLUP` `KEY_VOLDOWN` `KEY_MUTE` | [V2] [ha-mp], [hoang-samsung] |
| channel up / down | `KEY_CHUP` `KEY_CHDOWN` | [V2] [ha-mp], [hoang-samsung] |
| channel list | `KEY_CH_LIST` | [V1] [stws-remote-keys] |
| previous channel | `KEY_PRECH` | list only [U] |
| digits 0-9 | `KEY_0` ... `KEY_9` (direct channel: digits then `KEY_ENTER`) | [V2] [ha-mp], [hb-ctrl] |
| power toggle | `KEY_POWER` (§6) | [V2] [ha-bridge-frame], [hb-ctrl], [hoang-samsung] |
| play / pause | `KEY_PLAY` / `KEY_PAUSE` | [V2] [ha-mp], [hoang-samsung] |
| play-pause toggle | `KEY_PLAY_BACK` | [V1] [hb-keys]; [hoang-samsung] instead alternates PLAY/PAUSE because it found no toggle |
| rewind / fast forward | `KEY_REWIND` `KEY_FF` | [V2] [hoang-samsung], [hb-remote-defaults] |
| stop | `KEY_STOP` | [V1] [hoang-samsung] |
| record | `KEY_REC` | list only [U] |
| red / green / yellow | `KEY_RED` `KEY_GREEN` `KEY_YELLOW` | [V1] [stws-remote-keys]; list [tox-keys] |
| blue | `KEY_CYAN` (MIT lists) or `KEY_BLUE` (samsungtvws) | [U] which one Tizen accepts |
| captions | `KEY_CAPTION` | [V1] [hoang-samsung] |
| TV | `KEY_TV` | [V2] [ha-mp] L27, [hoang-samsung] |
| HDMI (cycle) | `KEY_HDMI` | [V1] [ha-mp] L27 |
| HDMI 1-4 direct | `KEY_HDMI1` ... `KEY_HDMI4` | list only [U] (direct input selection is reliable only via IP Remote, §6) |
| ambient | `KEY_AMBIENT` | list only [U] |
| multi view | `KEY_MULTI_VIEW` | [U] as a Multi View key; openHAB holds it 4 s to rotate a 2023-or-older Frame on its rotating mount [V1, [oh-readme-orientation]] |

Capability rule: show a control only when its key is [V2], or after a device test confirms it.

**Source** (`KEY_SOURCE`, issue #27). The key does what the remote's Source button does, and that
depends on the set; no report was found of a Tizen year that ignores it. Samsung's support pages
describe a Source screen to pick an input from (2018 QLED, [samsung-src-2018]), the source list (a
2020 page, [samsung-src-2020]), the Connected Devices screen of the newer home screen
([samsung-src-new]), and, in a 2026 page, pressing Source to cycle through the inputs
([samsung-src-cycle]). Home Assistant users open the list with `KEY_SOURCE` and pick with arrow keys
and `KEY_ENTER`; one user needed different arrow sequences on two TVs ([ha-community-src], 2020). On
a 2019 commercial Tizen set the list order follows use history and skips inputs that are not live
([samygo-690u], second-hand). So the adapter sends the key alone, on every supported year (2016
on), never a macro of arrows after it; the button is best called Source and promises no particular
input. On the owner's 2023 CU7100 the key works [O, 2026-12-13, §14.1]; what it shows there is §12
item 13.

**No input list.** No local API lists or selects inputs. Samsung's SmartThings API does
(`mediaInputSource`: `supportedInputSources`, `setInputSource`), but only through Samsung's cloud
(`api.smartthings.com`, [st-input-cloud]), which Telemote does not use. `KEY_HDMI1`-`KEY_HDMI4` are
list-only (table above), and IP Remote is §12 item 10. So the adapter never reports `.inputList`,
and `switchInput` throws `unsupported`.

## 5. REST application endpoints

Base `http://<ip>:8001/api/v2/` (or `https://<ip>:8002/api/v2/`), no token
[V2, [stws-rest], [hb-ctrl]]:

| Request | Result | Evidence |
| --- | --- | --- |
| `GET applications/<appId>` | `{"id", "name", "running", "version", "visible"}` | [V2] [stws-fx-appstatus], [hb-ctrl] (`getApplication`) |
| `POST applications/<appId>` | launch | [V2] [stws-rest], [hb-ctrl] |
| `DELETE applications/<appId>` | close | [V1] [stws-rest] |
| `PUT applications/<appId>` | install | [V1] [stws-rest] |

- Send the POST with `Content-Type: application/json` and body `{}`: some TVs answer a zero-length
  POST with a malformed response [V1, [hb-ctrl] L184]. homebridge allows 10 s for the launch POST.
- Not installed: HTTP 404 with a JSON body such as `{"code": 404, "message": "Not found error.",
  "status": 404}`; samsungtvws ignores the status code, so callers must check it [V1, [stws-200]
  (body shape reported, not captured)].
- App ids differ between model years and regions (for example two different Netflix ids in
  [tox-apps] and [oh-readme-apps]) [V2]. The fallback app list for TVs that ignore
  `ed.installedApp.get` must therefore come from remote config (`GET /v1/config`), with several
  candidate ids per app, each probed with `GET applications/<id>`. A starter list can be ported from
  the MIT-licensed [tox-apps] (attribution required).
- A separate JSON-RPC channel at `ws(s)://<ip>:8001/api/v2` (`ms.application.get`,
  `ms.application.start`) exists [V1, [smart-ws-appctl] (LGPL, behaviour only)]; Telemote does not
  need it.

## 6. Power

**State**

- When `PowerState` exists: `"on"` means on, `"standby"` means off [V2, [ha-bridge-power], [hb-power]].
  A 2025 Frame reports `"standby"` while showing Art Mode [V1, [stws-185]].
- Without `PowerState` (2016/2017): an answering port does not prove the TV is on, because a TV that
  was switched off keeps answering on 8001 for about 17 s; homebridge waits 20 s [V1, [hb-power] L18].
- Home Assistant avoids opening a websocket just to check power, because on some TVs that turns the
  TV on [V1, [ha-bridge-power]].

**Off**

- `KEY_POWER` Click [V2, [ha-bridge-frame], [hb-ctrl], [stws-remote-keys]].
- The Frame: a Click toggles Art Mode. Full off: hold `KEY_POWER` 3.5 s (homebridge, [hb-ctrl]
  L273) or 40 Press messages 100 ms apart, then Release (Home Assistant: "a single long press only
  toggles Art mode on recent Frame firmware", [ha-bridge-frame]) [V2]. Newer Frame firmware ignores
  the long press; openHAB and homebridge then use IP Remote or SmartThings [V2, [oh-readme-ipc],
  [hb-changelog]].
- `KEY_POWEROFF` is used only for legacy/encrypted models by Home Assistant; on Tizen it is **[U]**.

**On**

- TV still in network standby (port 8001 answers): send `KEY_POWER` over the websocket
  [V1, [hb-ctrl] L236-L240].
- Otherwise Wake-on-LAN: magic packet of 102 bytes (6 x `FF`, then the MAC 16 times) to UDP port 9
  [V2, [hb-wol], [tox-samsung] L330]. homebridge sends it to every interface's directed broadcast
  **and** unicast to the TV's IP ("bypasses router broadcast filters"), 3 times 100 ms apart
  [V1, [hb-wol] L57-L88]; samsung-tv-control sends 30 packets [V1, [tox-samsung] L330].
- Requirements and quirks:
  - TV setting "Power On with Mobile": Settings > All Settings > Connection > Network > Expert
    Settings (2022+), or Settings > General > Network > Expert Settings (2021 and older)
    [V1, [samsung-power-on]].
  - Does not work on TVs before 2016; may not work on a wired TV with a soundbar on ARC/eARC; after
    switching off, the TV may need up to a minute before it reacts to WOL [V1, [oh-readme-wol]].
  - iOS: broadcast needs the multicast entitlement (spec §5); without it send unicast to the last IP
    (works only while the TV's ARP entry is still cached, **[U]**).
- IP Remote (port 1516) can turn a 2020+ TV on from standby where WOL is ignored, select an HDMI input
  directly and report the current input; it needs the "IP Remote" setting and its own 30 s pairing
  prompt [V2, [oh-readme-ipc], [stws-236], [samsung-ip-control]]. Recommended follow-up spike (ADR).
- MAC: `device.wifiMac` [V2]; store it per TV and let the user correct it.

**Restart** (troubleshooting step, issue #28)

- With the TV on, hold the power button of the TV's own remote, and keep holding while the TV turns off
  and on again. Without the remote: unplug the TV, wait 30 seconds, plug it in and turn it on
  [V1, [samsung-restart]]. Samsung does not say how long the restart takes. The TV of section 14.1 was
  back on the network after about 30 s and accepted connections about 50 s later (2026-12-19) [O], so
  the app says to wait up to two minutes.

## 7. TLS on port 8002

- Self-signed certificate with common name `SmartViewSDK` [V2, [oh-readme-tls], [oh-pr-21625]].
- Its subject alternative names can list only a loopback address, so hostname verification against
  the LAN IP always fails even if the issuer were trusted [V1, [stws-196]].
- A 2019 Q80 offered TLS 1.2 suites including `TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256` and the
  AES-256 variant [V1, [oh-pr-21625]]; openHAB keeps a "legacy cipher suites" option for older TVs
  without knowing which model needs it [U].
- All references disable certificate validation entirely (samsungtvws `CERT_NONE` [stws-helper-tls],
  `rejectUnauthorized: false` in [tox-samsung] and [hb-ws]). Telemote must not: pin per TV on first
  use (spec §12), only for RFC 1918 / link-local / ULA addresses.
- Pin the SHA-256 of the leaf certificate (DER). Expiry dates of TV certificates are unknown **[U]**;
  if the pin matches, accept regardless of the validity period (log it, redacted).
- Whether the key pair is unique per TV or shared by a firmware family is **[U]**. If shared, the pin
  only proves "a Samsung SDK endpoint", not "this TV"; it still stops silent changes. On a pin
  mismatch, stop and ask the user to re-pair (a firmware update may have replaced the certificate).

## 8. Errors, timeouts and recommended adapter behaviour

| Situation | Signal | Adapter behaviour |
| --- | --- | --- |
| TV off / unreachable | TCP refused or timeout on 8001/8002 | offer WOL (§6); status "TV is off" |
| Info endpoint not JSON / missing `device` | parse failure | not a Samsung Tizen TV; try other brands |
| Denied | `ms.channel.unauthorized` | stop retrying; show Device Connection Manager steps. With a stored token: the TV revoked the pairing (pair again) |
| Prompt not answered | `ms.channel.timeOut` after ~30 s | offer retry |
| No answer at all | nothing, not even `ms.channel.timeOut`, until the 35 s limit | first pairing: as "prompt not answered". With a stored token: a silent TV (for example in standby with the socket accepted), since a TV ends its own prompt; treat as unreachable and retry |
| Prompt on a reconnect | no result 5 s after a valid token; the TV may show Allow | "Access Notification" asks every time, or the TV forgot us (§4.2), or it is just slow or silent: show "If your TV asks, choose Allow." (worded to fit all three), wait up to 35 s, keep the token; troubleshooting names the setting |
| Instant timeout | `ms.channel.timeOut` < 2 s, no prompt | same-subnet troubleshooting (§4.2). With a stored token: no lost pairing, treat as unreachable and retry |
| Closed after upgrade, no event | close/EOF | first pairing: "access denied?" guidance ([ha-bridge-denied]). With a stored token: retry, never "pair again" |
| No result after many events | more than 32 non-terminal events before the pairing result | close; report an unexpected response |
| Pre-Tizen TV | `ms.error` "unrecognized method value : ms.remote.control" | on 8001 with `TokenAuthSupport` "true": retry on 8002 with a token; otherwise mark unsupported (§4.4) |
| Socket drops in session | EOF, TCP keep-alive, failed send | reconnect with backoff and the stored token, then wake-and-retry (spec §4) |
| App list ignored | no reply in 4 s | REST probe of known ids |
| Launch ack missing | no reply in 3 s | assume sent |
| Oversized / malformed frame | > 1 MiB, invalid UTF-8, bad JSON | drop the message (close 1009/1007 for transport errors); never crash |
| Odd text in an event | an app name with control or bidi characters; base64 whose unused bits are set | show app names cleaned like the TV's own name (skip an app whose name is left empty); take only canonical base64, so every platform decodes alike |

Recommended timeouts: TCP connect 2 s; TLS + upgrade 3 s; pairing 35 s; no silence watchdog (§4.3);
info GET 2 s; app list 4 s; icon 4 s; launch ack 3 s; REST launch POST 10 s. Maximum accepted message size 1 MiB
(app lists and icons are far smaller [U]).

## 9. Model-year and firmware quirks

| Models | Quirk | Evidence |
| --- | --- | --- |
| 2014-2015 H/J | encrypted PIN pairing on 8000: unsupported | [V2] [ha-bridge-enc], spec §6.1 |
| 2016 K | no `TokenAuthSupport`, use 8001; some units need the encrypted PIN flow (unsupported) | [V2] [ha-fx-2016], [ha-bridge-enc] |
| 2016-2017 | no `PowerState` | [V2] [ha-fx-2016], [ha-fx-2017] |
| 2020+ | `ed.installedApp.get` often unanswered; `ed.apps.launch` reply may be missing | [V2] §4.4 |
| 2020+ | IP Remote on 1516 (setting) | [V2] §6 |
| 2022 Frame | `touchEnable`/`touchDisable` before `ms.channel.connect`; 8001 unauthorized | [V1] [smart-444] |
| 2022+ Frame | local power-off by long press unreliable | [V2] §6 |
| 2025 Frame | `PowerState: "standby"` in Art Mode | [V1] [stws-185] |
| Odyssey OLED G8 monitor, firmware T-RSPDWWC-0090-2115 (2026) | remote channel answers only `ms.channel.timeOut`, REST still works | [V1] [stws-184] |
| any | client in another subnet: instant `ms.channel.timeOut`, no prompt | [V2] [smart-444], [samstream-38] |
| any | "Access Notification" set to ask every time: the Allow prompt on every connection, also for a known device (with a valid token too: [U]) | [V1] [samsung-community-once], [samsung-manual-dcm] |
| any | ~50 repeated token requests: TV stopped issuing tokens | [V1] [vrachieru-1] |

## 10. How the fixtures and the mock map to this document

Fixtures: `shared/protocol-fixtures/samsung/` (shapes and decoder rules in its `README.md`), written
by `tools/mock-tvs/samsung/gen-fixtures.mjs`. Mock: `tools/mock-tvs/samsung/` (flags and control API in
its `README.md`). `node tools/mock-tvs/samsung/selftest.mjs` replays every fixture against the mock
and checks every decoder expectation.

| Topic | Fixtures | Mock |
| --- | --- | --- |
| Discovery (§2) | `discovery.json` | none (no mDNS or SSDP responder) |
| Info endpoint (§3) | `rest-device-info-*.json` | `--profile 2015\|2016\|2017\|2020\|frame-2022`, `--power`, `--mac`, `--tv-name` |
| Pairing (§4.1, §4.2) | `ws-connect-*.json`, `ws-unauthorized-*.json`, `ws-timeout-*.json`, `ws-closed-before-connect.json` | `--prompt accept\|deny\|timeout\|silent\|close\|manual`, `--pair`, `--deny`, `--rotate-token`, `--token-type`, `--max-token-issues`, `--pre-events`, `--connect-delay`, `POST /__mock/prompt` |
| Liveness (§4.3) | `ws-ping.json` | `--ping-interval` (`0`: a silent TV), `--answer-client-pings`, `--require-pong` |
| Keys (§4.4, §4.6) | `keys.json`, `ws-keys.json` | keys recorded in `GET /__mock/state` |
| Text, pointer (§4.4) | `ws-text-input.json`, `ws-pointer.json` | `POST /__mock/ime`, `POST /__mock/touch` |
| Apps (§4.4, §5) | `ws-app-*.json`, `rest-applications.json` | `--app-list on\|off`, `--launch-ack on\|off` |
| Errors, events (§4.4, §4.5) | `ws-error-*.json`, `ws-unsolicited-events.json` | `POST /__mock/inject` |
| Power, WOL (§6) | `ws-power-*.json`, `rest-device-info-2020-standby.json`, `wol-magic-packet.json` | `--power`, `--standby-window`, `--frame-hold`, `--boot-delay`, `--wol-port`, `POST /__mock/power` |
| TLS (§7) | self-test only | TEST-ONLY certificate in `certs/` (pins in `certs/README.md`) |
| Malformed input (§8) | `fuzz-payloads.json`, `fuzz-frames.json` | `POST /__mock/inject` (`fuzzPayload`, `fuzzFrame`), `--max-message` |

## 11. References and licenses

Last activity = last push or commit seen on 2026-12-13.

| Reference | License | Last activity | Use |
| --- | --- | --- | --- |
| [xchwarze/samsung-tv-ws-api](https://github.com/xchwarze/samsung-tv-ws-api) (samsungtvws, Python) | **LGPL-3.0** (GPL-2.0 before [2024-02-18][stws-lic]) | 2026-12-01 (v3.0.7, 2026-11-02) | behaviour only |
| [NickWaterton/samsung-tv-ws-api](https://github.com/NickWaterton/samsung-tv-ws-api) (fork, art mode) | **LGPL-3.0** | 2026-12-10 | not used |
| [Toxblh/samsung-tv-control](https://github.com/Toxblh/samsung-tv-control) (Node) | MIT, (c) 2020 Anton Palgunov | 2023-12-23 | key list and app ids may be ported (attribution) |
| [tavicu/homebridge-samsung-tizen](https://github.com/tavicu/homebridge-samsung-tizen) (Node) | MIT, (c) 2018-2026 Octavian Ruda | 2026-12-07 | behaviour |
| [home-assistant/core samsungtv](https://github.com/home-assistant/core/tree/dev/homeassistant/components/samsungtv) (Python) | Apache-2.0 | 2026-12-13 | behaviour, fixture shapes |
| [ollo69/ha-samsungtv-smart](https://github.com/ollo69/ha-samsungtv-smart) | repo Apache-2.0, but `api/samsungws.py` carries an **LGPL-2.1** header | 2026-05-26 | behaviour only |
| [openhab/openhab-addons samsungtv](https://github.com/openhab/openhab-addons/tree/main/bundles/org.openhab.binding.samsungtv) (Java) | **EPL-2.0** | 2026-12-13 | behaviour only |
| [HoangTran0410/tv-remote](https://github.com/HoangTran0410/tv-remote) (Kotlin, multi-brand) | MIT, (c) 2026 Hoang Tran | 2026-12-13 | behaviour; useful for Track B |
| [Ape/samsungctl](https://github.com/Ape/samsungctl), [kdschlosser/samsungctl](https://github.com/kdschlosser/samsungctl) | MIT, (c) 2014 Lauri Niskanen | archived / 2025-11-19 | key list |
| [ioBroker/ioBroker.discovery](https://github.com/ioBroker/ioBroker.discovery) | MIT | 2026-12-12 | mDNS service names |
| [xbmc/xbmc docs/README.Tizen.md][kodi-tizen] | **GPL-2.0** | 2026 | mDNS behaviour only |
| Samsung [Smart View SDK][samsung-sdk], support pages, [IP Control PDF][samsung-ip-control] | vendor docs | n/a | behaviour |
| Samsung Community [thread on the connect prompt][samsung-community-once] | user posts | about 2022-2023 | TV settings only |
| Samsung support pages on the Source button ([2018][samsung-src-2018], [2020][samsung-src-2020], [new home screen][samsung-src-new], [2026][samsung-src-cycle]) | vendor docs | 2020-2026 | behaviour |
| Home Assistant Community [post on source macros][ha-community-src], SamyGO [forum post][samygo-690u], SmartThings Community [thread on setInputSource][st-input-cloud] | user posts | 2019-2023 | behaviour only |
| [mjball/inframy PR 1][inframy-probe] (2020 Frame probe), [jkrauska/frame-it][frame-it] (Go) | not checked / Apache-2.0 | 2026 | discovery behaviour only |
| [Retailer][coolblue-cu7100] and [Samsung UK][samsung-cu7100-uk] CU7100 spec pages | vendor and retail docs | read 2026-12-15 | AirPlay support |
| MultiScreenSDK [sample-trailmix-ios][msf-ios] (Swift, with Samsung's multiscreen library) | MIT, (c) 2014 Samsung Electronics (file header) | read 2026-12-19 | behaviour: the announcement |
| [MediaCasterAmazonSDK][msf-android] (a modified copy of Samsung's Android library) | not checked | read 2026-12-19 | behaviour only: the announcement |
| [alsmith/multicast-relay issue 87][msf-capture] | user posts | read 2026-12-19 | captures of the announcement |

No code has been ported. `shared/protocol-fixtures/samsung/keys.json` reproduces the key-name lists
of samsung-tv-control and samsungctl (both MIT), so `THIRD_PARTY_NOTICES.md` needs both MIT notices,
and the in-app licenses screen too once the app embeds the list.

## 12. Open questions (need a real TV)

1. Is the 8002 certificate unique per TV? Validity dates? (pinning policy, §7)
2. Ping interval of the TV; does it drop clients that miss pongs? (§4.3) A 2023 CU7100 evidently sent
   no frame for 12 s at times [O, 2026-12-13, §14.1]. Without the app's silence watchdog (build 5) it
   stays connected [O, 2026-12-13, §14.1]; the interval is still unknown.
3. `KEY_PLAY_BACK`, `KEY_CYAN` vs `KEY_BLUE`, `KEY_HDMI1-4`, `KEY_PRECH`, `KEY_AMBIENT` on 2020+ models.
4. Shape of a failed `ed.apps.launch` reply; does `metaTag` deep-link work on 2022+?
5. Exact effect of `SendInputEnd`; does `SendInputString` work without the `textReceived` broadcast?
6. Does `wifiMac` hold the Ethernet MAC on wired sets? Does unicast WOL work after the ARP entry expires?
7. Which years still answer `ed.installedApp.get` (openHAB says it stopped around 2019/2020)?
8. 2023-2026 models (Tizen 7-9): any change to the token flow? The only 2026 data points are the
   monitor firmware block ([stws-184]) and the subnet rule.
9. Does a Deny or a deleted device-list entry invalidate the stored token, or only the name?
10. IP Remote (1516): pairing and JSON-RPC format, as a spike for reliable power-on and inputs.
11. Does every TV omit `data.token` when the client connects with a valid token (one 2021 capture,
    §4.2), and is the token then always echoed in `attributes.token`?
12. How long does a 2023+ set take to answer a valid token with `ms.channel.connect`, and does it
    ever show the Allow prompt for one? In particular: does "Access Notification" set to ask every
    time (§4.2) prompt for a valid token too, and does "First Time Only" never prompt for it?
    Telemote waits for the answer (§14); the owner's next test (§14.1) should tell. Build 5 on the
    owner's CU7100: no prompt for the stored token on reconnects [O, 2026-12-13, §14.1]; the answer
    time and the set's Access Notification setting are still unknown.
13. What does `KEY_SOURCE` show on 2022+ sets with the new home screen, and on the owner's 2023
    CU7100 in particular: the source list, Connected Devices, or the next input? (§4.6, #27) On the
    CU7100 the key works (build 6) [O, 2026-12-13, §14.1]; what it opened was not reported.
14. A client that lost its token connects to 8002 with the same name and no token (after a
    reinstall, before #28's fix). Does a 2023+ set then show the Allow prompt, or connect without one
    and hand out a token (the same one?) because the name is still in its Device List? "First Time
    Only" suggests no prompt [V1, §4.2]; nothing confirms it. (§4.2, #28) #29 keeps TVs paired
    after its fix out of this case. The owner's CU7100 is still in it: its token was saved by build 6
    and the list was erased. So adding the CU7100 again answers the question: did the set show the
    Allow prompt?

## 13. Spec corrections

Spec §6.1, §5 and §12 compared with the sources above:

1. §6.1 "App list: `ed.installedApp.get`" is **outdated**: many 2020+ TVs never answer it
   (§4.4). A REST probe of known app ids from remote config is required as fallback.
2. §6.1 "Launch: `ed.apps.launch`" is correct, but the reply is not reliable on 2020+ TVs and the
   browser ignores URLs on newer sets (§4.4).
3. §6.1 "Text input: `SendInputString` with base64 text" is incomplete: it also needs
   `DataOfCmd: "base64"`, a focused field (`ms.remote.imeStart`), the `custom.remote.textReceived`
   broadcast, `SendInputEnd`, and it replaces the whole field (§4.4).
4. §6.1 "fallback `ws://:8001` on older models": correct for 2016, but 8001 never carries a token and
   at least one 2020+ TV answers `ms.channel.unauthorized` on it (§4.1). Telemote uses 8001 only on
   sets without token pairing and never as a fallback (§14).
5. §6.1 "The first connection triggers an Allow prompt": also requires the phone to be in the TV's
   subnet; a remembered Deny returns `ms.channel.unauthorized` without a prompt; the token can change
   later (§4.2).
6. §6.1 "Device info ... (model, `wifiMac`, `PowerState`, token-auth support)": all values are
   strings, `PowerState` is missing on 2016/2017 sets, `isSupport` is JSON inside a string, and the
   payload includes the router's BSSID (`ssid`), which is personal data (§3).
7. §6.1 "Self-signed certificate: TOFU": correct; add that hostname verification can never pass (SAN
   is loopback) and that the certificate may be shared across TVs (§7).
8. §6.1 "Power-on via WOL": also add unicast to the last IP, the up-to-a-minute delay after power-off,
   the ARC soundbar quirk, `KEY_POWER` during network standby, and IP Remote as the 2020+ alternative
   (§6).
9. §5 Bonjour candidates omit `_samsungmsf._tcp`, the Samsung-specific service that works without
   the multicast entitlement (§2).
10. §4 "respond to protocol pings": for Samsung the TV pings the client; the client must pong and must
    not expect answers to its own pings (§4.3).
11. §6.1 "References: `samsungtvws` ... Check licenses": samsungtvws is LGPL-3.0 (earlier GPL-2.0)
    and ha-samsungtv-smart's websocket module is LGPL-2.1: neither may be ported (§11).

## 14. The Telemote adapter

`ios/Packages/Protocols/Sources/SamsungTizen` (`SamsungTizenAdapter`, `SamsungTizenController`)
implements this document as follows.

- **Connect** (§3, §4.1, §4.2): the device info first (2 s, one retry); encrypted-pairing sets (§1)
  and TVs in standby stop there. Then one channel, and no second one after a failure: on a token TV
  port 8002 with the stored token and the certificate pinned on first use, on sets without
  `TokenAuthSupport` (2016) port 8001. A token TV never uses 8001, first pairing included: paired
  there, it would have no token to show at its next connection (§4.1, #21). A token TV that a build
  before #21 paired on 8001 (no token stored) asks once more on 8002 and keeps its token from then
  on. No result 1.5 s after the upgrade means the Allow prompt is up (`PairingPrompt.acceptOnTV`); 5 s
  for a TV we paired with (stored credentials). The state is published even without a pairing
  screen, and the attempt waits for the result for up to 35 s.
- **Pair once** (#21): without stored credentials and without a pairing screen, `connect` throws
  `.pairingRequired` before any network access. After the first pairing the adapter never brings up
  the prompt itself: a reconnect sends the stored token to 8002 and nothing token-less to 8001. The
  TV may still ask when "Access Notification" is set to ask every time, after a factory reset, or
  when this phone was deleted from Device List (§4.2). That is outside our control: the adapter shows
  `.acceptOnTV` and waits as above. For a TV we paired with, only the TV's own answer ends the
  pairing: `ms.channel.unauthorized` is `.unauthorized`. `ms.channel.timeOut` after the prompt time
  is `.pairingTimedOut`, which the session does not retry, since a retry would bring the prompt back.
  An instant `ms.channel.timeOut` is `.timedOut` (asleep or another subnet), and so is silence until
  the 35 s limit: the TV ends a real prompt itself, so a TV that says nothing is asleep (for example
  in standby with the socket accepted). A close without a result is `.protocolViolation("Closed
  before the pairing result")`. These last three are worth another attempt. A first pairing keeps
  `.pairingRejected` and `.pairingTimedOut`. The adapter never deletes credentials. Token, pin and
  MAC go to the credential store (`extras`: `paired`, `mac`) before the connection counts as made; a
  failed write or read throws `.protocolViolation("Credentials unavailable")`, never the store's
  error text or a token.
- **Device report**: once the device info has answered, `refreshedDevice()` returns the device with
  the TV's name, model, MAC address and UPnP UUID (`uuid:<id>`, as discovery records it), for the
  session manager to save.
- **Liveness** (§4.3): no silence watchdog (`WebSocketRequest.idleTimeout` is nil); the transport
  answers the TV's pings and the adapter never pings. TCP keep-alive (about 25 s) or a failed send
  ends a dead channel. While connected, sets with `PowerState` are asked for the device info every
  10 s: `"standby"` ends the session as asleep (a TV switched off with its own remote may keep the
  socket open).
- **Commands**: the [V2] keys of §4.6, all holdable (Press, then Release, at the latest after 30 s);
  channel numbers as digits 300 ms apart, then `KEY_ENTER`; text only while a field is focused, always
  the whole field (`SendInputString`), after `custom.remote.textReceived` once per keyboard session;
  the pointer only between `touchEnable` and `touchDisable`; the app list from `ed.installedApp.get`
  (capability `appList` once the TV answered one); launches with the launch type from that list,
  `DEEP_LINK` otherwise, a missing acknowledgement counting as sent after 3 s. Volume and mute are
  keys only: no absolute volume. Source is `KEY_SOURCE` on every supported year, and there is no
  input list (§4.6, #27).
- **Power** (§6): off is a `KEY_POWER` click (The Frame: 40 Presses 100 ms apart, then Release); the
  drop that follows is reported as asleep, not as a lost connection. On is `KEY_POWER` over a new
  channel while the info reports `"standby"`, else Wake-on-LAN through the shared `WakeOnLANSender`
  (unicast to the last IP on ports 9 and 7, plus the directed broadcast when the app may send one),
  three rounds 100 ms apart.
- **Tests**: unit tests replay the fixtures through the `TransportTesting` fakes (Linux and macOS).
  Fixed-seed fuzz suites cover every parser that reads TV data:
  - **Events** (`SamsungEvent.decode`, which also covers the `ms.channel.connect` token, app lists and
    base64 field text): every message cut at every position; every value removed or given a wrong
    type; strange characters; random text; messages over 1 MiB or nested deeper than 32, refused in
    bounded time (exactly 1 MiB is still read).
  - **Handshake**: random, oversized and binary frames end it within 33 messages.
  - **Session**: a flood of 400 bad messages leaves it connected and working.
  - **Device info** (`SamsungDeviceInfo.parse`): cut and byte-damaged bodies; wrong types checked
    against the rules of the fixtures README; a broken `isSupport`; the 256 KiB and depth-16 limits,
    with the request asking the transport to stop at 256 KiB.
  - **Text helpers**: display text, ids, model years, MAC addresses, the token in the channel URL and
    canonical base64.

  End-to-end tests against the mock run on macOS only, with
  `TELEMOTE_INTEGRATION=1 swift test --package-path ios/Packages/Protocols --filter SamsungMockIntegrationTests`.
  They use a mock already running on the default ports (`node tools/mock-tvs/samsung/server.mjs`);
  without one, each test starts its own. Two of them cover #21: a TV that never pings stays connected
  through 70 s of silence, and a TV that answers the stored token after 3 s is reconnected without a
  pairing screen and without a prompt.
- **Android** (#36): `android/protocols/samsung` (`SamsungAdapter`, `SamsungTizenController`) is the
  same adapter in Kotlin, with the same rules, fixtures and tests. The controller keeps its state on
  one serial dispatcher (`limitedParallelism(1)` of the injected dispatcher), as the Swift actor
  does, and publishes it through a `StateFlow`. Its tests run on virtual time (`runTest`): the
  `ManualClock` steps become `advanceTimeBy`. Differences from iOS:
  - A caller that is cancelled gets its `CancellationException`, not `TVError.cancelled`. An attempt
    that `disconnect` stopped still ends in `TVError.Cancelled`.
  - A connection attempt starts atomically, so one that a disconnect stops before it ran still ends
    the pairing screen. It touches no network.
  - The Kotlin `Command` refuses an empty channel or app id when it is made, so those two cases are
    not adapter tests.

  The mock TV integration tests (`SamsungMockIntegrationTest`, `TELEMOTE_INTEGRATION=1`) run the
  adapter against `tools/mock-tvs/samsung` through the app's OkHttp WebSocket and HTTP transports,
  with their default options: TOFU, and no client pings (§4.3). Wake-on-LAN goes through the app's
  UDP sender (`DatagramSocketSender`); as on iOS, a test wrapper sends the port 9 packets to the
  mock's port and drops the port 7 copies. The reinstall test (`SamsungReinstallTest`, #29) runs on
  core's `DeviceRepository`.

### 14.1 Owner observations

- **2026-12-13, CU7100 75" (2023, Tizen 7), TestFlight build 2 (9d48232)** [O], not a protocol
  capture (issue #21). Pairing worked and the remote worked. Then every 30-40 s the connection
  dropped, the remote showed "Can't connect", "Pairing required" and Pair again, and the TV asked
  for Allow again. Likely causes in build 2: the 12 s silence watchdog closed a healthy channel
  (§4.3); the reconnect, which has no pairing screen, gave up after 1.5 s without a result with
  `.pairingRequired` (§4.2); a token-less 8001 fallback could bring up the prompt (§4.1); Pair again
  deleted the token first (app side). The adapter changes for #21 remove the first three, and a token
  TV no longer uses 8001 at all. If this set still asks on reconnects, its "Access Notification"
  setting is the next suspect (§4.2). Not settled yet: whether this set sends pings at all, and how
  long it takes to answer a valid token (§12 items 2 and 12).
- **2026-12-13, same TV, TestFlight build 5 (a2a88b8)** [O], not a protocol capture (issue #21,
  closed). The owner reports that the TV now works without problems and stays fully connected
  (translated from Turkish). Read against build 2: no more drops and no Allow prompt on reconnects,
  so this set reuses the stored token without a prompt (§12 item 12) and keeps the channel open
  without an app-side silence watchdog (§12 item 2). Not reported: how long the TV takes to answer
  the token, whether it pings, power off and on, and which keys work. The Source key (#27) is §12
  item 13.
- **2026-12-13, same TV, TestFlight build 6 (056b0f5)** [O], not a protocol capture (issue #27,
  closed). The owner reports that the Source key works: `KEY_SOURCE` does something on this set.
  Not reported: what it opened, the source list, Connected Devices or the next input (§12 item 13).
- **2026-12-14, same TV, TestFlight build 6 (056b0f5)** [O], not a protocol capture (issue #28).
  After the app was deleted and installed again, Add a TV showed "No TVs Found" while the TV was on
  and on the same Wi-Fi as the phone (confirmed 2026-12-15). Before the reinstall the saved TV
  connected and worked. Read against the adapter: this set answered `GET /api/v2/` on 8001 within
  2 s on every earlier connection, so a unicast probe can find it, and the phone reached it on that
  network. First suspects are on the phone's side: local network access, which iOS asks for again
  after a reinstall, and the scan's timing (§2). Not recorded: how the TV was first added (found by
  the scan or typed in). The reinstall also loses the link from the TV to its stored token (§4.2,
  §12 item 14).
- **2026-12-19, same TV, TestFlight build 10 (b25c88b)** [O], measured on the TV's Wi-Fi from a PC
  and from the owner's phone (iOS 27.2), not a protocol capture (issue #28). Add a TV still did not
  list the TV, which was on.
  - From the PC: what the TV answers, and its ports (§2). Its info carries `device.model`
    `23_KSUE_UB_T09`, `modelName` `UE75CU7100KXXU`, `TokenAuthSupport` `"true"` and `PowerState`
    `"on"`. The response has only a `content-type` (`application/json; charset=utf-8`) and a
    `content-length` header, and the body ends with a newline (test fixture with invented ids:
    `BrandAnswers.samsungCU7100` in the Discovery package).
  - From the phone: its browser reaches the TV's port 8001, and the app listed our mock TV on the PC
    within a second of its SSDP answer. So the app had local network access, and its HTTP probe and
    parser work.
  - Read against build 10: nothing but the subnet sweep could find this TV. That sweep did not run at
    all once another TV was found, and otherwise started after 6 s and spent 2.7 s on every 16 silent
    addresses. Since build 11 the sweep always runs, from the start of the scan.
  - Open: before the phone was restarted, typing the TV's address failed too. That does not depend on
    the sweep. The next entry may be the cause.
- **2026-12-19, same TV, TestFlight build 11** [O], measured like the entry before (issue #28). A first
  run still did not list the TV, which was on.
  - The TV's Wi-Fi no longer received anything sent to everyone, ARP requests included. So a device that
    did not know the TV's hardware address yet could not connect to it, not even at a typed address.
    Restarting the TV cured it.
  - The same measurements show how a sweep can miss a healthy TV. The router hands broadcasts on to its
    Wi-Fi devices at about 22 per second, and what is sent during the sweep of build 11 (every address of
    a /24 up to four times within 5 s) arrives more than 5 s late. A request that gets lost there makes
    the TV look like an empty address.
  - Since then the sweep asks one address every 65 ms: the likely ones within about 4 s, a whole /24
    within about 21 s, and everybody again after that (`ios/Packages/Discovery/README.md`).
- **2026-12-19, same TV, before and after the restart** [O], measured like the entries before (issue #28).
  - While no device could look it up, the TV went on announcing itself every 2 s (§2). A device that still
    knew its hardware address connected to it as usual, which explains why the app worked now and then.
  - After the restart it received multicast again 12 s after it was back on the network. Until about 50 s it
    refused connections to 8001 and 8002. About 3 s after these ports opened it announced itself again, and
    then the app connected by itself, without pairing.
  - Read against the app: a TV that announces itself but answers nothing needs a restart, and one that
    refuses connections is starting up and needs a minute. Both look like a TV that is off, unless the app
    listens for the announcement and asks again after a refusal.

<!-- Reference links (pinned to the commits read on 2026-12-13) -->

[stws-conn-url]: https://github.com/xchwarze/samsung-tv-ws-api/blob/5a2f4c5ab20b14cf9de03e2e7c394aae3aa5cc8e/samsungtvws/connection.py#L61-L72
[stws-conn-open]: https://github.com/xchwarze/samsung-tv-ws-api/blob/5a2f4c5ab20b14cf9de03e2e7c394aae3aa5cc8e/samsungtvws/connection.py#L161-L177
[stws-conn-msg]: https://github.com/xchwarze/samsung-tv-ws-api/blob/5a2f4c5ab20b14cf9de03e2e7c394aae3aa5cc8e/samsungtvws/connection.py#L111-L121
[stws-events]: https://github.com/xchwarze/samsung-tv-ws-api/blob/5a2f4c5ab20b14cf9de03e2e7c394aae3aa5cc8e/samsungtvws/event.py#L13-L34
[stws-remote-emit]: https://github.com/xchwarze/samsung-tv-ws-api/blob/5a2f4c5ab20b14cf9de03e2e7c394aae3aa5cc8e/samsungtvws/remote.py#L36-L75
[stws-remote-keys]: https://github.com/xchwarze/samsung-tv-ws-api/blob/5a2f4c5ab20b14cf9de03e2e7c394aae3aa5cc8e/samsungtvws/remote.py#L78-L233
[stws-remote-text]: https://github.com/xchwarze/samsung-tv-ws-api/blob/5a2f4c5ab20b14cf9de03e2e7c394aae3aa5cc8e/samsungtvws/remote.py#L236-L252
[stws-remote-mouse]: https://github.com/xchwarze/samsung-tv-ws-api/blob/5a2f4c5ab20b14cf9de03e2e7c394aae3aa5cc8e/samsungtvws/remote.py#L329-L340
[stws-remote-browser]: https://github.com/xchwarze/samsung-tv-ws-api/blob/5a2f4c5ab20b14cf9de03e2e7c394aae3aa5cc8e/samsungtvws/remote.py#L352-L354
[stws-rest]: https://github.com/xchwarze/samsung-tv-ws-api/blob/5a2f4c5ab20b14cf9de03e2e7c394aae3aa5cc8e/samsungtvws/rest.py#L36-L87
[stws-helper-tls]: https://github.com/xchwarze/samsung-tv-ws-api/blob/5a2f4c5ab20b14cf9de03e2e7c394aae3aa5cc8e/samsungtvws/helper.py#L113-L120
[stws-url-test]: https://github.com/xchwarze/samsung-tv-ws-api/blob/5a2f4c5ab20b14cf9de03e2e7c394aae3aa5cc8e/tests/test_url_build.py
[stws-fx-connect]: https://github.com/xchwarze/samsung-tv-ws-api/blob/5a2f4c5ab20b14cf9de03e2e7c394aae3aa5cc8e/tests/fixtures/event_ms_channel_connect.json
[stws-fx-ready]: https://github.com/xchwarze/samsung-tv-ws-api/blob/5a2f4c5ab20b14cf9de03e2e7c394aae3aa5cc8e/tests/fixtures/event_ms_channel_ready.json
[stws-fx-error]: https://github.com/xchwarze/samsung-tv-ws-api/blob/5a2f4c5ab20b14cf9de03e2e7c394aae3aa5cc8e/tests/fixtures/event_ms_error.json
[stws-fx-apps]: https://github.com/xchwarze/samsung-tv-ws-api/blob/5a2f4c5ab20b14cf9de03e2e7c394aae3aa5cc8e/tests/fixtures/event_ed_installedApp_get.json
[stws-fx-launch]: https://github.com/xchwarze/samsung-tv-ws-api/blob/5a2f4c5ab20b14cf9de03e2e7c394aae3aa5cc8e/tests/fixtures/event_ed_apps_launch.json
[stws-fx-eden]: https://github.com/xchwarze/samsung-tv-ws-api/blob/5a2f4c5ab20b14cf9de03e2e7c394aae3aa5cc8e/tests/fixtures/event_ed_edentv_update.json
[stws-fx-info]: https://github.com/xchwarze/samsung-tv-ws-api/blob/5a2f4c5ab20b14cf9de03e2e7c394aae3aa5cc8e/tests/fixtures/rest_device_info.json
[stws-fx-appstatus]: https://github.com/xchwarze/samsung-tv-ws-api/blob/5a2f4c5ab20b14cf9de03e2e7c394aae3aa5cc8e/tests/fixtures/rest_app_status.json
[stws-lic]: https://github.com/xchwarze/samsung-tv-ws-api/commit/adc979e
[stws-23]: https://github.com/xchwarze/samsung-tv-ws-api/issues/23
[stws-184]: https://github.com/xchwarze/samsung-tv-ws-api/issues/184
[stws-185]: https://github.com/xchwarze/samsung-tv-ws-api/issues/185
[stws-193]: https://github.com/xchwarze/samsung-tv-ws-api/issues/193
[stws-196]: https://github.com/xchwarze/samsung-tv-ws-api/issues/196
[stws-200]: https://github.com/xchwarze/samsung-tv-ws-api/issues/200
[stws-236]: https://github.com/xchwarze/samsung-tv-ws-api/pull/236
[tox-samsung]: https://github.com/Toxblh/samsung-tv-control/blob/d563e42a2fd716d96771e2506ee5b31ae98d4191/src/samsung.ts
[tox-helpers]: https://github.com/Toxblh/samsung-tv-control/blob/d563e42a2fd716d96771e2506ee5b31ae98d4191/src/helpers.ts
[tox-keys]: https://github.com/Toxblh/samsung-tv-control/blob/d563e42a2fd716d96771e2506ee5b31ae98d4191/src/keys.ts
[tox-apps]: https://github.com/Toxblh/samsung-tv-control/blob/d563e42a2fd716d96771e2506ee5b31ae98d4191/src/apps.ts
[tox-autosearch]: https://github.com/Toxblh/samsung-tv-control/blob/d563e42a2fd716d96771e2506ee5b31ae98d4191/src/auto-search.ts
[hb-ws]: https://github.com/tavicu/homebridge-samsung-tizen/blob/f1885c8530949b06d39b3b92e82e5f809a096c5c/src/protocols/websocket.ts
[hb-power]: https://github.com/tavicu/homebridge-samsung-tizen/blob/f1885c8530949b06d39b3b92e82e5f809a096c5c/src/device/power.ts#L17-L20
[hb-ctrl]: https://github.com/tavicu/homebridge-samsung-tizen/blob/f1885c8530949b06d39b3b92e82e5f809a096c5c/src/device/controller.ts
[hb-wol]: https://github.com/tavicu/homebridge-samsung-tizen/blob/f1885c8530949b06d39b3b92e82e5f809a096c5c/src/lib/wol.ts
[hb-parsers]: https://github.com/tavicu/homebridge-samsung-tizen/blob/f1885c8530949b06d39b3b92e82e5f809a096c5c/src/lib/parsers.ts#L79-L81
[hb-ssdp]: https://github.com/tavicu/homebridge-samsung-tizen/blob/f1885c8530949b06d39b3b92e82e5f809a096c5c/src/lib/ssdp.ts
[hb-changelog]: https://github.com/tavicu/homebridge-samsung-tizen/blob/f1885c8530949b06d39b3b92e82e5f809a096c5c/CHANGELOG.md
[hb-keys]: https://github.com/tavicu/homebridge-samsung-tizen/blob/f1885c8530949b06d39b3b92e82e5f809a096c5c/homebridge-ui/src/composables/useKeys.js#L9
[hb-remote-defaults]: https://github.com/tavicu/homebridge-samsung-tizen/blob/f1885c8530949b06d39b3b92e82e5f809a096c5c/src/lib/remote.ts#L4-L16
[ha-bridge-enc]: https://github.com/home-assistant/core/blob/9685c491aaee751ea3416e81d2041314dbfd3c60/homeassistant/components/samsungtv/bridge.py#L97-L111
[ha-bridge-mac]: https://github.com/home-assistant/core/blob/9685c491aaee751ea3416e81d2041314dbfd3c60/homeassistant/components/samsungtv/bridge.py#L90-L94
[ha-bridge-power]: https://github.com/home-assistant/core/blob/9685c491aaee751ea3416e81d2041314dbfd3c60/homeassistant/components/samsungtv/bridge.py#L544-L558
[ha-bridge-auth]: https://github.com/home-assistant/core/blob/9685c491aaee751ea3416e81d2041314dbfd3c60/homeassistant/components/samsungtv/bridge.py#L560-L582
[ha-bridge-denied]: https://github.com/home-assistant/core/blob/9685c491aaee751ea3416e81d2041314dbfd3c60/homeassistant/components/samsungtv/bridge.py#L587-L599
[ha-bridge-pipe]: https://github.com/home-assistant/core/blob/9685c491aaee751ea3416e81d2041314dbfd3c60/homeassistant/components/samsungtv/bridge.py#L448-L479
[ha-bridge-asleep]: https://github.com/home-assistant/core/blob/9685c491aaee751ea3416e81d2041314dbfd3c60/homeassistant/components/samsungtv/bridge.py#L683-L690
[ha-bridge-newtoken]: https://github.com/home-assistant/core/blob/9685c491aaee751ea3416e81d2041314dbfd3c60/homeassistant/components/samsungtv/bridge.py#L708-L716
[ha-bridge-pin]: https://github.com/home-assistant/core/blob/9685c491aaee751ea3416e81d2041314dbfd3c60/homeassistant/components/samsungtv/bridge.py#L733-L749
[ha-bridge-frame]: https://github.com/home-assistant/core/blob/9685c491aaee751ea3416e81d2041314dbfd3c60/homeassistant/components/samsungtv/bridge.py#L752-L765
[ha-const]: https://github.com/home-assistant/core/blob/9685c491aaee751ea3416e81d2041314dbfd3c60/homeassistant/components/samsungtv/const.py
[ha-manifest]: https://github.com/home-assistant/core/blob/9685c491aaee751ea3416e81d2041314dbfd3c60/homeassistant/components/samsungtv/manifest.json
[ha-mp]: https://github.com/home-assistant/core/blob/9685c491aaee751ea3416e81d2041314dbfd3c60/homeassistant/components/samsungtv/media_player.py
[ha-fx-2015]: https://github.com/home-assistant/core/blob/9685c491aaee751ea3416e81d2041314dbfd3c60/tests/components/samsungtv/fixtures/device_info_UE48JU6400.json
[ha-fx-2016]: https://github.com/home-assistant/core/blob/9685c491aaee751ea3416e81d2041314dbfd3c60/tests/components/samsungtv/fixtures/device_info_UN55KU6290.json
[ha-fx-2017]: https://github.com/home-assistant/core/blob/9685c491aaee751ea3416e81d2041314dbfd3c60/tests/components/samsungtv/fixtures/device_info_UE43LS003.json
[ha-fx-apps]: https://github.com/home-assistant/core/blob/9685c491aaee751ea3416e81d2041314dbfd3c60/tests/components/samsungtv/fixtures/ws_installed_app_event.json
[ha-fx-ssdp]: https://github.com/home-assistant/core/blob/9685c491aaee751ea3416e81d2041314dbfd3c60/tests/components/samsungtv/fixtures/ssdp_service_remote_control_receiver.json
[oh-readme-56]: https://github.com/openhab/openhab-addons/blob/e74e0faa450c50e886f7afe5cdf4e4d329a9342d/bundles/org.openhab.binding.samsungtv/README.md?plain=1#L56
[oh-readme-tls]: https://github.com/openhab/openhab-addons/blob/e74e0faa450c50e886f7afe5cdf4e4d329a9342d/bundles/org.openhab.binding.samsungtv/README.md?plain=1#L70
[oh-readme-ipc]: https://github.com/openhab/openhab-addons/blob/e74e0faa450c50e886f7afe5cdf4e4d329a9342d/bundles/org.openhab.binding.samsungtv/README.md?plain=1#L73-L83
[oh-readme-delay]: https://github.com/openhab/openhab-addons/blob/e74e0faa450c50e886f7afe5cdf4e4d329a9342d/bundles/org.openhab.binding.samsungtv/README.md?plain=1#L128-L148
[oh-readme-orientation]: https://github.com/openhab/openhab-addons/blob/e74e0faa450c50e886f7afe5cdf4e4d329a9342d/bundles/org.openhab.binding.samsungtv/README.md?plain=1#L344-L347
[oh-readme-url]: https://github.com/openhab/openhab-addons/blob/e74e0faa450c50e886f7afe5cdf4e4d329a9342d/bundles/org.openhab.binding.samsungtv/README.md?plain=1#L172
[oh-readme-things]: https://github.com/openhab/openhab-addons/blob/e74e0faa450c50e886f7afe5cdf4e4d329a9342d/bundles/org.openhab.binding.samsungtv/README.md?plain=1#L362
[oh-readme-wol]: https://github.com/openhab/openhab-addons/blob/e74e0faa450c50e886f7afe5cdf4e4d329a9342d/bundles/org.openhab.binding.samsungtv/README.md?plain=1#L389-L398
[oh-readme-apps]: https://github.com/openhab/openhab-addons/blob/e74e0faa450c50e886f7afe5cdf4e4d329a9342d/bundles/org.openhab.binding.samsungtv/README.md?plain=1#L431-L478
[oh-wsremote]: https://github.com/openhab/openhab-addons/blob/e74e0faa450c50e886f7afe5cdf4e4d329a9342d/bundles/org.openhab.binding.samsungtv/src/main/java/org/openhab/binding/samsungtv/internal/protocol/WebSocketRemote.java
[oh-pr-21625]: https://github.com/openhab/openhab-addons/pull/21625
[smart-ws-ping]: https://github.com/ollo69/ha-samsungtv-smart/blob/0fd29c456effd9619794b01a441e2fac4c6e7999/custom_components/samsungtv_smart/api/samsungws.py#L505-L508
[smart-check-conn]: https://github.com/ollo69/ha-samsungtv-smart/blob/0fd29c456effd9619794b01a441e2fac4c6e7999/custom_components/samsungtv_smart/api/samsungws.py#L463-L480
[smart-ws-text]: https://github.com/ollo69/ha-samsungtv-smart/blob/0fd29c456effd9619794b01a441e2fac4c6e7999/custom_components/samsungtv_smart/api/samsungws.py#L1086-L1114
[smart-ws-appctl]: https://github.com/ollo69/ha-samsungtv-smart/blob/0fd29c456effd9619794b01a441e2fac4c6e7999/custom_components/samsungtv_smart/api/samsungws.py#L700-L718
[smart-444]: https://github.com/ollo69/ha-samsungtv-smart/issues/444
[hoang-samsung]: https://github.com/HoangTran0410/tv-remote/blob/eedff856bfe492d9ae7505966d5ad1df690b74ed/app/shared/src/main/kotlin/dev/tvremote/core/remote/Samsung.kt
[kd-keymap]: https://github.com/kdschlosser/samsungctl/blob/febcb5176089f422599768a337029f990bd48871/samsungctl/key_mappings.py
[ape-114]: https://github.com/Ape/samsungctl/issues/114
[ape-117]: https://github.com/Ape/samsungctl/issues/117
[vrachieru-1]: https://github.com/vrachieru/samsung-tv-api/issues/1
[samstream-38]: https://github.com/Mrslimon/samstream/issues/38
[kodi-tizen]: https://github.com/xbmc/xbmc/blob/d1c9a259827f557d09125be1ae1f6d0c8ca49902/docs/README.Tizen.md?plain=1#L161-L174
[iobroker-samsung]: https://github.com/ioBroker/ioBroker.discovery/blob/63702eaadecd50766a5d3b29d9fee75b235a055d/src/lib/adapters/samsungtv.ts#L6-L8
[samsung-power-on]: https://www.samsung.com/au/support/tv-audio-video/power-on-tv-smartthings-app/
[samsung-restart]: https://www.samsung.com/us/support/troubleshoot/TSG10002361/
[samsung-manual-dcm]: https://www.manualslib.com/manual/2441222/Samsung-Q60a.html?page=130
[samsung-community-once]: https://community.samsung.com/us/conversations/LED-and-OLED-TVs/Samsung-7-Series-65-Inch-TV-How-to-Disable-Pop-Up-to-Connect/us_2385020
[samsung-sdk]: https://developer.samsung.com/smarttv/develop/extension-libraries/smart-view-sdk/getting-started.html
[samsung-ip-control]: https://image-us.samsung.com/SamsungUS/samsungbusiness/tv-ci-resources/Samsung-IP-Control.pdf
[samsung-src-2018]: https://www.samsung.com/sg/support/tv-audio-video/how-to-switch-between-external-devices-connected-to-samsung-2018-qled-tv/
[samsung-src-2020]: https://www.samsung.com/za/support/tv-audio-video/how-to-change-the-input-signal-with-external-devices
[samsung-src-new]: https://www.samsung.com/hk_en/support/tv-audio-video/how-do-you-switch-video-sources/
[samsung-src-cycle]: https://www.samsung.com/ae/support/tv-audio-video/how-to-change-samsung-tv-source/
[ha-community-src]: https://community.home-assistant.io/t/improving-samsung-tv-control/151922/92
[samygo-690u]: https://forum.samygo.tv/viewtopic.php?p=106296
[st-input-cloud]: https://community.smartthings.com/t/setinputsource-syntax-for-samsungtv/219538
[inframy-probe]: https://github.com/mjball/inframy/pull/1
[frame-it]: https://github.com/jkrauska/frame-it
[msf-ios]: https://github.com/MultiScreenSDK/sample-trailmix-ios/blob/a9dd7ba82e4805b5a148882f6cdddd63d70b81b9/TrailMix/MSF/common/MSFDiscoveryProvider.swift
[msf-android]: https://github.com/asternotus/MediaCasterAmazonSDK/blob/3bb06fbff965f73087da2ac36f795a16d52a87ef/connect-sdk-wrapper/samsungmultiscreen/src/main/java/com/samsung/multiscreenfix/MSFDSearchProvider.java
[msf-capture]: https://github.com/alsmith/multicast-relay/issues/87
[ha-flow-udn]: https://github.com/home-assistant/core/blob/dev/homeassistant/components/samsungtv/config_flow.py
[coolblue-cu7100]: https://www.coolblue.nl/en/product/924830/samsung-crystal-uhd-cu7100-2023.html
[samsung-cu7100-uk]: https://www.samsung.com/uk/business/tvs/uhd-4k-tv/cu7100-75-inch-ue75cu7100kxxu
