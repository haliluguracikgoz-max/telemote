# Roku ECP fixtures

Exact HTTP and SSDP exchanges for the Roku External Control Protocol (ECP), plus parsing and
request-encoding cases. They are platform neutral: the iOS adapter tests (and later the Android
ones) load them, and `node tools/mock-tvs/roku/selftest.mjs` checks every case against the Roku
mock TV and against the reference client rules in `tools/mock-tvs/roku/lib/reference.mjs`.

Protocol notes and sources: [`docs/protocols/roku.md`](../../../docs/protocols/roku.md).

## Layout

| Path | Content |
| --- | --- |
| `manifest.json` | Every case, the sources they rest on, and the expected client behaviour. |
| `bodies/*.xml` | XML response bodies (UTF-8, LF line ends, final newline), referenced by `bodyFile`. |
| `bodies/icon-12.png` | The app icon returned by `GET /query/icon/12` (a 32x24 PNG made by the mock). |

Short bodies (empty bodies, the Limited-mode refusal, fuzz inputs) are inline in the manifest.

## Conventions

- The device is at `192.168.1.134` (the address used in Roku's own SSDP example), ECP port 8060.
- All identifiers are synthetic: serial numbers, device ids and UDNs are made up, MAC addresses
  are locally administered (`02:…`), the network name is `Telemote-Lab`. Never paste a capture from
  a real device without replacing its serial, MACs, advertising id, network name and device name.
- App names (`Netflix`, `YouTube`, ...) are sample data in the shape a TV returns them. They are
  test data only: do not reuse them in the app's demo mode, screenshots or store material
  (trademark rule in `CLAUDE.md`).
- Every case says how sure we are (`confidence`) and why (`basis`, keys into `sources`):
  - `documented`: Roku's own developer documentation or support articles.
  - `observed`: captures, issue logs or maintainers' tests on real devices.
  - `modelled`: the mock's assumption where no source exists (for example the status code for an
    icon that does not exist). These need a check on real hardware.

## manifest.json (formatVersion 1)

Top level: `format` (`"telemote-protocol-fixtures"`), `formatVersion`, `brand`, `protocol`,
`documentation`, `device`, `sources` (key -> URL), `http`, `ssdp.requests`, `ssdp.responses`,
`parsing`, `encoding`. Ids are unique across the whole file.

### `http[]`: one request and the device's answer

| Field | Meaning |
| --- | --- |
| `id`, `summary`, `endpoint`, `confidence`, `basis`, `notes` | Description and provenance. |
| `request` | `method`, `target` (path and query, already encoded), `headers` (ordered `[name, value]` pairs), `body` (always `""`). |
| `response` | `status`, `reason`, `headers` (ordered pairs, exactly as sent), and one of `body` (UTF-8 text), `bodyFile` (path relative to this folder) or `bodyBase64`. `null` means no HTTP answer at all. |
| `parser` | Which parser the body goes through (see below); absent when the body is not parsed. |
| `expect.outcome` | How the client classifies the answer (see "Outcomes"). |
| `expect.<parser>` | The parser's complete output for this body. |
| `mock` | How to reproduce the case on the mock: `profile` (`tv` or `stick`) and `set` (ordered admin settings, applied with `POST /__mock/set?...` after `POST /__mock/reset?profile=...`). `null` for verbatim observations that the mock does not replay. |

`request.headers` lists the headers that matter. A client may add others (`User-Agent`, `Accept`,
`Accept-Encoding`, `Connection`), but `Host` must be the IP literal with the port, and POST
requests carry no body. Clients must not depend on response header order or case.

### `ssdp.requests[]`: M-SEARCH datagrams the client sends

`destination` (`host:port`), `datagram` (text, CRLF line ends written as `\r\n`), and `mock`
(`profile`, `set`, `answer`). `answer` is the id of the `ssdp.responses[]` entry the mock sends
back (its LOCATION `127.0.0.1:<port>` replaced by `192.168.1.134:8060`), or `null` when the mock
stays silent.

### `ssdp.responses[]`: datagrams the client may receive

`from` (the datagram's source address), one of `datagram` (text), `datagramBase64` or `generate`,
and `expect`: `{ "result": "reject" }` or `{ "result": "accept", "ssdp": { ... } }`.

### `parsing[]`: parser robustness and semantics

`parser`, one of `body`, `bodyBase64` or `generate`, and `expect`: `{ "result": "reject" }` or
`{ "result": "accept", "<parser>": <output> }`. A rejected body must not crash, hang or allocate
without bound; the client treats the answer as unusable (and, for device-info, the device as not
a usable Roku).

`generate` builds large inputs without storing them: a list of `{ "text": "...", "count": n }`,
each text repeated `count` times, concatenated, encoded as UTF-8.

### `encoding[]`: requests the client must produce

| `kind` | Input | `expect` |
| --- | --- | --- |
| `key` | `action` (`keypress`, `keydown`, `keyup`), `key` | `targets`: one path |
| `text` | `text` | `targets`: one `keypress/Lit_…` path per character, in order |
| `launch` | `appId`, `params` (ordered `[name, value]` pairs) | `targets`: one path |
| `icon` | `appId` | `targets`: one path |
| `magicPacket` | `mac` | `packetBase64`: the 102-byte Wake-on-LAN payload |

## Outcomes

| `expect.outcome` | Rule (first match wins) | Client reaction |
| --- | --- | --- |
| `ok` | status 200...299 (Roku answers 200 or 202) | success |
| `limitedMode` | 403 and the body contains `Limited mode` (any case) | show the "Control by mobile apps" guide |
| `controlDisabled` | 401 | same guide, Disabled wording |
| `forbidden` | any other 403 | check same network / Host header; also show the guide (some firmware may use 403 for Disabled) |
| `notFound` | 404 | unknown key, app or endpoint: hide that capability, refresh the app list |
| `badRequest` | 400 | client bug: diagnostics without identifiers |
| `otherError` | anything else | generic error toast |
| `unreachable` | no HTTP answer (refused, reset, timeout) | TV off, asleep or moved: rediscover, offer power-on help |

## Parser outputs

General rules for every XML parser: UTF-8 only (a BOM is skipped); refuse DOCTYPE and other
`<!` declarations, invalid UTF-8, control characters, nesting deeper than 64 and bodies larger
than 1 MiB; text is trimmed and an empty value is `null`; the first occurrence of a repeated
element wins; unknown elements are ignored; booleans are `true`/`false` in any case, anything else
is `null` (or the stated default).

`deviceInfo` (`GET /query/device-info`, root `<device-info>`):

| Field | Type | Source element / rule |
| --- | --- | --- |
| `serialNumber`, `deviceId`, `udn` | string? | `serial-number`, `device-id`, `udn` |
| `vendorName`, `modelName`, `modelNumber` | string? | `vendor-name`, `model-name`, `model-number` |
| `displayName` | string | first non-empty of `user-device-name`, `friendly-device-name`, `default-device-name`, `friendly-model-name`, `model-name`, else `"Roku"` |
| `userDeviceLocation` | string? | `user-device-location` |
| `isTV` | bool | `is-tv`, default false |
| `softwareVersion`, `softwareBuild`, `networkType` | string? | `software-version`, `software-build`, `network-type` |
| `wifiMAC`, `ethernetMAC` | string? | `wifi-mac`, `ethernet-mac`, normalised to lowercase `aa:bb:cc:dd:ee:ff`; invalid -> null |
| `powerMode` | string? | `power-mode` as sent (observed: `PowerOn`, `Ready`, `PowerOff`; treat any other value as not on) |
| `isPoweredOn` | bool | `powerMode == "PowerOn"` |
| `ecpSettingMode` | string? | `ecp-setting-mode` lowercased (`limited`, `enabled`, `permissive`, `disabled`); null when absent (older firmware) |
| `supportsWakeOnWLAN`, `supportsFindRemote` | bool | `supports-wake-on-wlan`, `supports-find-remote`, default false |
| `supportsTVPowerControl`, `supportsAudioVolumeControl` | bool? | Roku OS 15.0+ player fields; null when absent |

`apps` (`GET /query/apps`, root `<apps>`): list of `{ id, name, type }` from `<app id type>name</app>`;
entries without an id are dropped; a repeated id keeps its first entry. `type` is `appl` for apps
and `tvin` for Roku TV inputs (`tvinput.dtv`, `tvinput.hdmi1`, ...).

`activeApp` (`GET /query/active-app`, root `<active-app>`): `{ appId?, name?, type?, isHome,
screensaverActive }`. The home screen is `<app>Roku</app>` without an id (`isHome: true`).

`mediaPlayer` (`GET /query/media-player`, root `<player>`): `{ state, error, appId?, positionMs?,
durationMs?, isLive }`; `state` is one of `none close open startup buffer play pause stop finished
error`, anything else `unknown`; times accept `"6916 ms"` or `"6916"`.

`tvChannels` (`GET /query/tv-channels`): list of `{ number, name?, userHidden }`; channels without
a number are dropped. `tvActiveChannel` (`GET /query/tv-active-channel`): `{ number, name?,
activeInput, programTitle? }` or `null`. `audioDevice` (`GET /query/audio-device`): `{ volume?
(0...100, otherwise null), muted? }`. `rootDescription` (`GET /`): `{ isRokuECP, friendlyName?,
manufacturer?, modelName?, serialNumber?, udn? }`.

`ssdp` (an answer to `M-SEARCH ST: roku:ecp`): `{ serialNumber?, host, port, wakeupMAC?,
wakeupTimeoutSeconds?, maxAgeSeconds? }`. Accepted only with status 200, `ST: roku:ecp`, and a
`LOCATION` of the form `http://<IPv4>[:port]/...` whose host is an RFC 1918 or link-local address
equal to the datagram's source. Header names are case-insensitive, LF or CRLF line ends, the first
occurrence wins; datagrams over 8 KiB, with NUL bytes or invalid UTF-8 are refused.

## Encoding rules

- Path segments and query components: percent-encode every byte of the UTF-8 form except ASCII
  letters, digits and `- . _ ~`, with uppercase hex (a space is `%20`, never `+`).
- Text entry: NFC-normalise, drop control characters, send one `keypress/Lit_<char>` per Unicode
  scalar, one request at a time, in order.
- Wake-on-LAN: 6 bytes `0xFF`, then the 6-byte MAC 16 times.

## Changing the fixtures

Edit `manifest.json` and `bodies/` by hand, then run:

```powershell
node tools/mock-tvs/roku/selftest.mjs
```

The self-test fails when a body file is missing or unreferenced, a `Content-Length` does not match
its body, an `expect` block disagrees with the reference rules, or the mock's answer differs from a
fixture by a single byte. Change the mock and the fixture together, and record the source of any
new behaviour in `docs/protocols/roku.md`.
