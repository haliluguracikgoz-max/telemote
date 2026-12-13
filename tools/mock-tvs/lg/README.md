# LG webOS mock TV (TEST ONLY)

A local stand-in for an LG webOS TV (2014+ SSAP protocol) for Telemote's adapter, integration and
UI tests. Node >= 22, zero dependencies, its own small RFC 6455 WebSocket implementation. It follows
[`docs/protocols/lg.md`](../../../docs/protocols/lg.md) and takes all static TV data (hello, system
info, launch points, apps, inputs, channels, network info) from the shared fixtures in
[`shared/protocol-fixtures/lg/`](../../../shared/protocol-fixtures/lg/README.md), so the mock and the
Swift/Kotlin tests cannot drift apart.

It is not an LG product and contains no LG code, keys or certificates. Bind it to loopback (the
default) or a trusted development network only.

## Run

```sh
node tools/mock-tvs/lg/server.mjs                 # wss://127.0.0.1:3001/, ws://127.0.0.1:3000/, WOL on UDP 9
node tools/mock-tvs/lg/server.mjs --help          # every option
node tools/mock-tvs/lg/server.mjs --prompt manual --verbose
node tools/mock-tvs/lg/server.mjs --host 0.0.0.0  # reachable from a phone on the same network
```

Startup prints the URLs, the TEST-ONLY certificate fingerprint and the Wake-on-LAN MACs. While it
runs, stdin accepts: `a` / `d` accept or decline the pairing prompt, `p` show the PIN, `v+` `v-` `m`
volume / mute on the TV remote, `c+` `c-` channel, `f` / `b` focus or blur a text field,
`u <appId>` uninstall an app, `off` power off, `on` wake, `s` state, `e` recent events, `q` quit.
After `q`, Ctrl+C or SIGTERM the mock exits within a second, even with connections still open.

Notes for app testing:

- The iOS simulator reaches the mock at `127.0.0.1`. Telemote's TOFU rule (self-signed certificates
  only for private IP literals) counts loopback as private, so the app and the Swift tests pin the
  mock's TEST-ONLY certificate on `127.0.0.1` as they would a real TV's. A phone on the same
  network needs `--host 0.0.0.0` and the machine's private LAN address.
- The Swift integration tests (`LGMockTVIntegrationTests`, macOS only, `TELEMOTE_INTEGRATION=1`) use
  ports 13001 / 13000, away from the 3000 that development servers like, and start the mock
  themselves when nothing answers there. The same mock by hand:
  `node tools/mock-tvs/lg/server.mjs --wss-port 13001 --ws-port 13000 --wol-port off`.
- Discovery (SSDP / mDNS) is not simulated: connect by IP. The SSDP messages are parser fixtures
  (`ssdp.json`).
- Where UDP port 9 needs privileges (Linux), the mock starts without WOL and says so; pass
  `--wol-port 9009` and point the test's WOL sender at it.

## Self-test

```sh
node tools/mock-tvs/lg/selftest.mjs               # about 20 s, exit code 0 when everything passes
node tools/mock-tvs/lg/selftest.mjs --filter pointer --verbose
```

It uses `127.0.0.1` and ephemeral ports only and never sends anything to another device (the WOL
packets go to the mock's loopback UDP port, never to a broadcast address). It checks:

1. Every fixture file: up to date with `gen-fixtures.mjs`, schema, step vocabulary, evidence and sources, ids, `dynamic` / `match`
   paths, fuzz case shapes; every unsigned register frame embeds `manifest.json`; the manifest in
   lg.md section 6.4 equals `manifest.json`; every fixture file the doc links exists.
2. Every replayable fixture case (`replay` not null) against a fresh mock, three times: as written;
   with the `user` steps sent over the wire (`ssap://mock/user`); with the mock sending every
   message in 5-byte WebSocket fragments. Frames are compared as JSON after mapping the mock's
   address back to the fixture address; pointer messages are checked against the mock's decoded
   events and against the canonical encoder.
3. Every `fuzz-messages.json` case injected byte for byte (the 9 MiB one must make the client fail
   with 1009), every tv-to-client `fuzz-frames.json` case with the client reaction its `expect`
   names, and every client-to-tv case rejected by the mock with the expected close code.
4. Extra behaviour: TEST-ONLY certificate fingerprint, webOS 26 ws:3000 closing, Origin 1008, 404
   for unknown paths and pointer hashes, plain-HTTP icons, ping/pong, ignored reused ids, the
   permission map, PIN retry, key persistence with `--state-file`, turnOff + WOL + reconnect, Quick
   Start+ standby, the control URIs, IME text editing, pointer volume pushes, channel pushes, the
   flat volume shape, media play state and close by `sessionId`.

## Profiles (`--profile`)

| Profile | Models it stands for | Differences |
| --- | --- | --- |
| `webos26` (default) | webOS 26 generation (release 11.x) | hello without `payload` is ignored; a manifest with `signed` / `signatures` gets `403 Pairing rejected: blacklisted certificate detected`; ws:3000 accepts TCP and closes; an `Origin` header gets close 1008 `invalid origin`; pairing types PIN, PROMPT, COMBINED, LGSWITCH-PIN |
| `webos6` | webOS 6 (2021) | ws and wss open; `com.webos.media/getForegroundAppInfo` answers 404; pairing types PIN, PROMPT, COMBINED |
| `legacy` | webOS 3.5 / 4.x | ws and wss open; flat getVolume shape; `tvpower/turnOffScreen` 404 and `tvpower/turnOnScreen` always -102; screen off/on through `com.webos.service.tv.power` with `standbyMode` (POWER_ERROR_0003 without it, POWER_ERROR_0005 on the first turn-on, no power push); no processing push on turnOff; pairing types PIN, PROMPT |

## What it implements

- **Transport**: `wss` (TEST-ONLY certificate in `certs/`) and `ws` on separate ports, path `/`;
  strict RFC 6455 (masking, fragmentation, control frames, UTF-8, close codes); 1 MiB inbound limit
  on the main socket (1009), 8 KiB on the pointer socket; answers pings.
- **Handshake**: hello (no id in the reply), `system/getSystemInfo` and `api/getServiceList` before
  registration, everything else `401 insufficient permissions (not registered)` until registered.
- **Pairing**: PROMPT (`--prompt accept|deny|timeout|manual`, 120 s timeout with `403 cancelled`),
  PIN / LGSWITCH-PIN / COMBINED with `ssap://pairing/setPin`, client keys of 32 hex characters,
  unknown keys treated like no key, `--booting N`, `--registered-without-key`, `--state-file`.
- **Permissions**: the map of lg.md section 6.3 (any listed permission is enough), from the manifest
  presented at registration; `getCurrentSWInformation` and `setSystemSettings` always 401 (signed only).
- **Ids**: a request id reused on the same connection is not answered (documented TV behaviour;
  `--allow-duplicate-ids` turns it off). `unsubscribe` gets no reply.
- **Every URI of lg.md section 7** with the fixture payloads. Mock state: volume 9, not muted,
  `tv_speaker`, foreground `com.webos.app.livetv`, channel 15, power Active.
- **Subscriptions and pushes**: volume and audio status (cause and callerId as captured: TV remote
  `com.webos.platformstarfish`, SSAP `secondscreen.client`), sound output, foreground app (on launch,
  close, input switch), media play state (after `media.controls`), current channel (channel changes
  while Live TV is in front), power state (screen off/on, turnOff processing, Quick Start+),
  launch point delta (uninstall), keyboard focus.
- **Pointer socket**: `getPointerInputSocket` returns a per-session
  `/resources/<40 hex>/netinput.pointer.sock` path on the transport in use; the socket closes with
  its main socket; a strict parser records each message as a `pointer` or `pointer-malformed`
  event; `VOLUMEUP`, `VOLUMEDOWN`, `MUTE`, `CHANNELUP`, `CHANNELDOWN` and `POWER` change the TV state.
- **Power**: `system/turnOff` answers, pushes `processing: "Request Power Off"`, drops every
  connection after `--off-delay-ms` and refuses new ones until a magic packet for the wired or Wi-Fi
  MAC arrives on the WOL port (`--wake-delay-ms` later it accepts connections again).
  `--quick-start`: Active Standby, still reachable.
- **HTTP**: `GET /resources/<hash>/<name>.png` on both ports returns a 1x1 PNG (launch point icons).

Behaviour the mock had to choose because no capture exists (do not build app logic on it): error
texts ending in `(mock)` (wrong PIN, unknown app, invalid values, bad manifest); the flat-shape
update payload; the callerId of pointer-socket volume buttons; `close` returning to Live TV;
`isChannelChanged` on channel pushes; the `getChannelProgramInfo` and `getSystemSettings` shapes;
`tv.power` existing only in `legacy`; media play state items (`appId`, `playState` only).

## Test control (`ssap://mock/*`)

Request URIs only the mock understands, allowed before registration (disable with
`--no-control-uris`: they then get the TV's `401 insufficient permissions (not registered)`).
Replies are `{"returnValue":true,...}`, an error ending in `(mock)` for bad input, or
`404 no such service or method` for an unknown `ssap://mock/*` URI.

| URI | Payload | Effect |
| --- | --- | --- |
| `ssap://mock/inject` | `{"case":"<fuzz-messages name>"}`, `{"frame":"<fuzz-frames tv-to-client name>"}`, `{"text":"..."}` or `{"hex":"..."}`, optionally with `"to":"registered"` | After the reply (`sentTo`: how many connections get the frame), sends that frame on this connection, or with `"to":"registered"` on every registered connection but this one: a test reaches the client under test from a control connection of its own. Frames with `then: tcp-close` end the TCP connection. |
| `ssap://mock/user` | a fixture `user` step without `from`: `{"action":"accept-prompt"}`, `decline-prompt`, `read-pin` (reply has `pin`), `{"action":"tv-remote","button":"VOLUMEUP"}`, `focus-text-field`, `blur-text-field`, `{"action":"uninstall-app","appId":"..."}`, `power-off` | Simulates what a person does on the TV. Frames on different connections have no common order: when the action must follow frames sent on another connection, first send a WebSocket ping there and wait for its pong (the mock has then processed them). |
| `ssap://mock/events` | `{"since": <seq>}` | Event log (connections, pairing, pointer and IME events, toasts, launches, power, WOL, protocol errors; no client keys). |
| `ssap://mock/state` | | State snapshot (power, volume, foreground app, channel, IME text, ...). |
| `ssap://mock/configure` | any of `prompt`, `promptDelayMs`, `promptTimeoutMs`, `pin`, `registeredWithoutKey`, `booting`, `noChannels`, `foregroundAppId`, `power`, `quickStart`, `offDelayMs`, `wakeDelayMs`, `fragmentSize`, `noPong`, `ignoreDuplicateIds`, `clientKeys` | Changes options at run time. |
| `ssap://mock/reset` | | Restores the start options and state; keys issued since the start are forgotten unless a `--state-file` holds them. Connections stay open. |

## Programmatic use (Node tests)

```js
import { MockLgTv } from './lib/mock-tv.mjs';
const tv = await new MockLgTv({ wsPort: 0, wssPort: 0, wolPort: 0, prompt: 'manual' }).start();
// tv.wsPort, tv.wssPort, tv.wolPort, tv.certFingerprint256, tv.events, tv.state, tv.snapshot()
// tv.acceptPrompt(), tv.declinePrompt(), tv.currentPin(), tv.pressRemote('VOLUMEUP'),
// tv.focusTextField(), tv.blurTextField(), tv.uninstallApp(id), tv.powerOff(), tv.wake(),
// tv.configure({...}), tv.reset(), tv.on('event', fn)
await tv.stop();
```

Options (constructor, see `DEFAULT_OPTIONS` in `lib/mock-tv.mjs`): `profile`, `host`,
`advertisedHost`, `wsPort`, `wssPort`, `wolPort`, `wolHost`, `wolOptional`, `cert` / `key` or
`certPem` / `keyPem`, `fixtures` / `fixturesDir`, `prompt`, `promptDelayMs`, `promptTimeoutMs`,
`pin`, `clientKeys`, `registeredWithoutKey`, `booting`, `noChannels`, `foregroundAppId`, `power`,
`quickStart`, `offDelayMs`, `wakeDelayMs`, `fragmentSize`, `noPong`, `ignoreDuplicateIds`,
`controlUris`, `stateFile`, `maxMessageBytes`, `log`. Fixture `replay.options` use the same names.

## Files

| File | Content |
| --- | --- |
| `server.mjs` | Command line entry point. |
| `selftest.mjs` | Fixture validation, replay and behaviour checks. |
| `gen-fixtures.mjs` | Generates `shared/protocol-fixtures/lg/*.json` (`--check` compares instead of writing). |
| `lib/mock-tv.mjs` | The TV: pairing, permissions, URIs, subscriptions, pointer socket, power, WOL, control URIs. |
| `lib/websocket.mjs` | Minimal RFC 6455 server and client (also the self-test's reference client). |
| `lib/pointer-protocol.mjs` | Pointer socket parser and canonical encoder. |
| `lib/fixtures.mjs` | Fixture loader and static data. |
| `certs/` | TEST-ONLY certificate and key ([note](certs/README.md)). |

Issued client keys are random test values; a `--state-file` holds nothing else. Logs (`--verbose`)
redact client keys.
