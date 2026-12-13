# Samsung Tizen mock TV

A fake Samsung Tizen TV (Multiscreen API) for adapter development and CI: the device info endpoint
and the app REST endpoints on 8001 (HTTP) and 8002 (HTTPS), the `samsung.remote.control` WebSocket
channel on both (`ws://` and `wss://`), the Allow prompt with every outcome, tokens, keys, text
input, pointer, app list, launch and icons, power with network standby, Wake-on-LAN, and injection of
malformed frames. Node >= 22, no dependencies; the WebSocket server and client are our own
(`lib/ws.mjs`, RFC 6455).

- Protocol notes: [`docs/protocols/samsung.md`](../../../docs/protocols/samsung.md)
- Fixtures: [`shared/protocol-fixtures/samsung/`](../../../shared/protocol-fixtures/samsung/README.md)

**Test only.** The mock binds to `127.0.0.1` by default, never contacts other hosts, and serves TLS
with a throw-away self-signed certificate whose private key is public ([`certs/`](certs/README.md)).
Its log never contains tokens or typed text.

## Quick start

```powershell
node tools/mock-tvs/samsung/server.mjs
```

```powershell
curl.exe -s http://127.0.0.1:8001/api/v2/
```

```powershell
curl.exe -s http://127.0.0.1:8001/__mock/state
```

```text
2026-12-13T09:00:00.000Z [samsung-mock] profile 2020: http://127.0.0.1:8001 https://127.0.0.1:8002 wol udp/40009 power=on prompt=accept
Mock Samsung TV "2020 Q-series: token flow, PowerState, ignores ed.installedApp.get"
  info + REST + ws://  http://127.0.0.1:8001/api/v2/
  TLS (wss://)         https://127.0.0.1:8002/api/v2/  (self-signed TEST certificate)
  Wake-on-LAN          udp://127.0.0.1:40009  (MAC 02:00:00:12:34:56)
  control API          http://127.0.0.1:8001/__mock/state
Press Ctrl+C to stop.
2026-12-13T09:00:05.000Z [samsung-mock] wss upgrade, name=Telemote
2026-12-13T09:00:06.500Z [samsung-mock] client connected over wss (token issued)
2026-12-13T09:00:08.120Z [samsung-mock] key Click KEY_VOLUP
```

A client connects to `wss://127.0.0.1:8002/api/v2/channels/samsung.remote.control?name=<base64 name>`
(add `&token=<token>` once it has one) and pins the certificate on first use. The Allow prompt is
accepted after `--prompt-delay` ms by default.

Self-test (fixtures match the generator and the doc, every fixture replayed against the mock,
decoder and frame fuzz cases, TLS pinning, Wake-on-LAN, power, robustness, the command line; about
12 seconds):

```powershell
node tools/mock-tvs/samsung/selftest.mjs
```

`--filter <text>` runs only tests whose name contains the text; `--verbose` prints the mock's log.

## Ports

| Port | Protocol | Serves |
| --- | --- | --- |
| 8001 (`--http-port`) | HTTP | `GET /api/v2/`, `/api/v2/applications/<id>`, the `ws://` remote channel, the control API |
| 8002 (`--https-port`) | HTTPS | The same over TLS: device info, REST, the `wss://` remote channel (the control API answers here too) |
| 40009 (`--wol-port`) | UDP | Wake-on-LAN magic packets (real TVs listen on 9; that port needs privileges on some systems) |

Use `0` for any free port; the banner shows the ports chosen.

## Options

| Option | Default | Meaning |
| --- | --- | --- |
| `--profile <name>` | `2020` | TV model behaviour, see Profiles |
| `--host <ip>` | `127.0.0.1` | Bind address. Anything else prints a warning: the TLS key is public. |
| `--http-port <n>` / `--https-port <n>` | `8001` / `8002` | TCP ports |
| `--wol-port <n>` / `--no-wol` | `40009` | Wake-on-LAN UDP port, or no listener |
| `--advertise-host <ip>` | bind address | Address written into the info body (`device.ip`, `uri`) |
| `--tv-name <text>` | profile | `device.name` (the profile names look like `[TV] Samsung Q80 Series (55)`) |
| `--mac <mac>` | `02:00:00:12:34:56` | `device.wifiMac` and the MAC that Wake-on-LAN must carry |
| `--power on\|standby\|off` | `on` | Power at start. `standby` = network standby (info says `PowerState` "standby", the channel still accepts clients); `off` = no TCP answers at all. |
| `--standby-window <ms>` | `20000` | After a power-off the TV stays in network standby this long, then goes dark |
| `--boot-delay <ms>` | `3000` | Wake-on-LAN packet to "on" |
| `--frame-hold <ms>` | `3000` | The Frame: a `KEY_POWER` hold at least this long switches off |
| `--prompt <mode>` | `accept` | Allow prompt outcome, see Prompt modes |
| `--prompt-delay <ms>` | `1500` | Time until the simulated user answers (accept/deny) |
| `--prompt-timeout <ms>` | `30000` | Time until `ms.channel.timeOut` (`timeout` and `manual` modes); `0` = at once, without a prompt |
| `--connect-delay <ms>` | `0` | Time until a client the TV already allowed (valid token or remembered name) gets `ms.channel.connect`: a set that is slow to check a token [M] |
| `--pair <name:token>` | none | A client the TV already allowed (repeatable; `name` is the decoded client name) |
| `--deny <name>` | none | A client the TV already denied (repeatable) |
| `--rotate-token` | off | A connect with a valid token gets a new token in `data.token` |
| `--token-type string\|number` | `string` | Send `data.token` as a JSON number (seen on some sets) |
| `--max-token-issues <n>` | unlimited | Stop sending tokens to a name after `n` issues (reported after about 50 requests) |
| `--app-list on\|off` | profile | Answer `ed.installedApp.get` |
| `--launch-ack on\|off` | profile | Acknowledge `ed.apps.launch` |
| `--pre-events <list>` | profile | Comma-separated events sent before the pairing result, or `none` |
| `--ping-interval <ms>` | `5000` | TV-initiated WebSocket pings (`0` = off: a TV that stays silent; the library default) |
| `--answer-client-pings` | off | Answer client pings (real TVs do not, docs §4.3) |
| `--require-pong` | off | Drop a client that misses two pings [M] |
| `--max-message <bytes>` | `1048576` | Largest accepted client message (larger: close 1009) |
| `--deterministic` | off | Fixed `connectTime`, client ids and tokens, the values used in the fixtures |
| `--quiet` | off | No log lines |

## Profiles

| Profile | TLS 8002 | Port 8001 | Tokens | `PowerState` | App list | Launch ack | Special |
| --- | --- | --- | --- | --- | --- | --- | --- |
| `2015` | no | open, no prompt | no | no | no | no | Every `ms.remote.control` gets `ms.error` (encrypted pairing needed: unsupported) |
| `2016` | yes | Allow prompt, by name | no | no | yes | yes | Remembered by name |
| `2017` | yes | Allow prompt, by name | on 8002 | no | yes | yes | |
| `2020` | yes | Allow prompt, by name | on 8002 | yes | no | yes | |
| `frame-2022` | yes | `ms.channel.unauthorized` | on 8002 | yes | no | no | `touchEnable`, `touchEnable`, `touchDisable` before the pairing result; Art Mode on `KEY_POWER` |

Device info bodies follow the profile (model codes, `TokenAuthSupport`, `isSupport`, `PowerState`);
`shared/protocol-fixtures/samsung/rest-device-info-*.json` holds them in full.

## Prompt modes

| Mode | What the client sees |
| --- | --- |
| `accept` | After `--prompt-delay`: `ms.channel.connect` (with a new token where tokens apply) |
| `deny` | After `--prompt-delay`: `ms.channel.unauthorized`; the name is then remembered as denied |
| `timeout` | After `--prompt-timeout`: `ms.channel.timeOut` (with `0`: at once, no prompt counted) |
| `silent` | Nothing at all (the prompt stays up) |
| `close` | The TV ends TCP right after the upgrade, without a close frame |
| `manual` | The prompt waits for `POST /__mock/prompt`; `ms.channel.timeOut` after `--prompt-timeout` |

Known clients skip the prompt: a matching token on 8002 connects at once, or after `--connect-delay`
(no `data.token`, the token is echoed in the client's `attributes`); a known name without a token
gets the stored token again; a denied name gets `ms.channel.unauthorized` at once.

## What the channel does

- `ms.remote.control` / `SendRemoteKey` (`Click`, `Press`, `Release`): recorded; no reply.
  `KEY_POWER` switches off (network standby, sockets dropped after 200 ms without a close frame,
  dark after `--standby-window`), or on again during network standby. On `frame-2022` a click or a
  short hold toggles Art Mode and a hold of `--frame-hold` ms switches off.
  Every other key, `KEY_SOURCE` included (#27, `ws-key-source.json`), is only recorded: the mock
  shows no source list and has no inputs to switch.
- `SendInputString` (base64 UTF-8, full text) and `SendInputEnd`: applied to the focused field
  (`POST /__mock/ime`); recorded as ignored when no field is focused. `SendInputEnd` sends
  `ms.remote.imeEnd` [M].
- `ProcessMouseDevice` (`Move`, `LeftClick`, `RightClick`): recorded, marked ignored while touch is off.
- `ms.channel.emit` to `host`: `ed.installedApp.get` (app list, if the profile answers it),
  `ed.apps.launch` (launch, ack `200` or `404` [M] if the profile acknowledges), `ed.apps.icon`
  (1x1 PNG; no reply for an unknown icon [M]). Other emits are forwarded to the other remotes [M];
  `custom.remote.textReceived` is counted.
- Unknown methods: `ms.error` "unrecognized method value : <method>". Messages before the pairing
  result, invalid JSON and binary frames are ignored and counted.
- Other remotes see `ms.channel.clientConnect` / `ms.channel.clientDisconnect` (payload shape [U]).
- All TV messages are JSON with keys in ASCII order, as captured from real TVs.

REST: `GET /api/v2/` (device info), `GET /api/v2/applications/<id>` (status or 404),
`POST` (launch, `true`), `DELETE` (close, `true`), `PUT` (install request, `true`); unknown paths
answer 404 with the TV's error body. Reply bodies of POST, DELETE and PUT are not documented anywhere
[U]: adapters must only look at the status code.

## Control API

JSON over HTTP on the HTTP port; a test drives the TV's side of the world with it.

| Route | Body | Effect |
| --- | --- | --- |
| `GET /__mock/state` | | Everything recorded: power, prompts, paired and denied names, clients, keys, texts, mouse, launches, emits, icons, errors sent, ignored messages, pongs, client pings, protocol errors, Wake-on-LAN packets, REST calls, apps |
| `POST /__mock/reset` | `{ "pairing": true? }` | Clears the records (and the pairing state with `pairing`) |
| `POST /__mock/config` | `{ "prompt": "deny", ... }` | Changes runtime options: `prompt`, `promptDelayMs`, `promptTimeoutMs`, `connectDelayMs`, `appList`, `launchAck`, `preEvents`, `rotateToken`, `maxTokenIssues`, `pingIntervalMs`, `answerClientPings`, `requirePong`, `frameHoldMs`, `standbyWindowMs`, `bootDelayMs`, `powerOffDelayMs`, `tokenType` |
| `POST /__mock/prompt` | `{ "decision": "accept" \| "deny" \| "timeout" }` | Answers the oldest pending prompt (`manual` mode); returns `{ "resolved": bool }` |
| `POST /__mock/ime` | `{ "action": "start" \| "update" \| "end", "text": "..." }` | Focuses a text field (`imeStart`, plus `imeUpdate` when it has text), changes its text, or ends it |
| `POST /__mock/touch` | `{ "enabled": bool }` | Sends `ms.remote.touchEnable` / `touchDisable` |
| `POST /__mock/inject` | one of `json`, `text`, `hex`, `frameGenerate`, `payloadGenerate`, `fuzzFrame` (case id), `fuzzPayload` (case id); optional `target: "authorized"`, `clientId` | Sends a message or raw bytes to the channel clients; returns `{ "sentTo": n }` |
| `POST /__mock/power` | `{ "state": "on" \| "standby" \| "off" }` | Changes power |
| `POST /__mock/disconnect` | `{ "mode": "close" \| "eof" \| "reset", "code"?, "reason"? }` | Ends every channel connection |

Example: let a client type into a focused field.

```powershell
Invoke-RestMethod -Method Post -Uri http://127.0.0.1:8001/__mock/ime -ContentType 'application/json' -Body '{"action":"start","text":""}'
```

## Use from a Node test

```js
import { createMockSamsungTV } from './tools/mock-tvs/samsung/lib/mock-tv.mjs';

const tv = await createMockSamsungTV({ httpPort: 0, httpsPort: 0, wolPort: null, profile: 'frame-2022', prompt: 'deny' });
// tv.ports.http, tv.ports.https; tv.snapshot(); tv.setPower('standby'); tv.inject({ fuzzFrame: 'rsv1' });
await tv.stop();
```

The options are those of `DEFAULT_OPTIONS` in `lib/mock-tv.mjs` (the `mock` object of every
`ws-session` fixture uses them).

## Evidence levels

The mock follows `docs/protocols/samsung.md`. Where real behaviour is unknown it picks one plausible
behaviour and the doc marks it [M]: the failure reply to a launch of a missing app (`404`), the
`imeEnd` after `SendInputEnd`, forwarding of emits between remotes, the TV ping interval and payload,
how the socket ends on power-off, and the reply bodies of REST POST, DELETE and PUT.

## Files

| File | Purpose |
| --- | --- |
| `server.mjs` | Command line |
| `selftest.mjs` | Self-test |
| `gen-fixtures.mjs` | Writes `shared/protocol-fixtures/samsung/*.json` (`--check` compares instead) |
| `lib/mock-tv.mjs` | The mock TV (HTTP, HTTPS, channel, power, Wake-on-LAN, control API) |
| `lib/ws.mjs` | RFC 6455 server and client (with certificate pinning) |
| `lib/profiles.mjs` | TV profiles and device info bodies |
| `lib/generate.mjs` | Builders for generated fuzz cases, base64, MAC and magic-packet helpers |
| `certs/` | TEST-ONLY certificate and key |
