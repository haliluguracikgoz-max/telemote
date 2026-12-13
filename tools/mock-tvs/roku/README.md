# Roku ECP mock TV

A fake Roku device for adapter development and CI: the External Control Protocol (ECP) over HTTP,
an SSDP responder, a Wake-on-LAN listener, a Roku TV and a streaming-stick profile, the four
"Control by mobile apps" modes with the exact refusal responses, power states and a request log.
Node >= 22, no dependencies. Protocol notes: [`docs/protocols/roku.md`](../../../docs/protocols/roku.md);
fixtures: [`shared/protocol-fixtures/roku/`](../../../shared/protocol-fixtures/roku/README.md).

## Quick start

```powershell
node tools/mock-tvs/roku/server.mjs
```

```powershell
curl.exe -s http://127.0.0.1:8060/query/device-info
```

```powershell
curl.exe -s -i -X POST http://127.0.0.1:8060/keypress/Home
```

The mock prints one line per request (`--quiet` turns that off):

```text
[roku-mock] tv (Roku OS 16.1.0) mode=enabled power=on ECP on http://127.0.0.1:8060/
[roku-mock] SSDP: UDP 1900, Wake-on-LAN: off
[roku-mock] Ctrl+C to stop.
[roku-mock] 2026-12-13T09:00:00.000Z POST /keypress/Home -> 202 {"type":"key","action":"keypress","key":"Home"}
```

Self-test (fixtures, byte-exact replay, flows, CLI; about 3 seconds):

```powershell
node tools/mock-tvs/roku/selftest.mjs
```

## Options

| Option | Default | Meaning |
| --- | --- | --- |
| `--host <ip>` | `127.0.0.1` | HTTP bind address; `0.0.0.0` to reach the mock from a phone on the LAN. |
| `--port <n>` | `8060` | ECP port (`0` = any free port; the banner shows it). |
| `--profile tv\|stick` | `tv` | Roku TV (inputs, tuner, volume, power keys) or streaming stick. |
| `--mode <m>` | `enabled` | Control by mobile apps: `enabled`, `limited`, `disabled`, `permissive`. |
| `--limited-policy <p>` | `strict` | What Limited allows: `strict` = only `device-info`, `active-app` and `/` (as observed on Roku OS 16.0.4); `roku-doc` = also app launches and `Lit_` text entry (as Roku's support article describes). |
| `--power on\|standby\|deep` | `on` | Initial power state (`deep` = network off). |
| `--fast-tv-start on\|off` | `on` | `off`: PowerOff puts the TV in deep standby (no network) after `--deep-standby-delay-ms`. |
| `--deep-standby-delay-ms <n>` | `0` | Delay before deep standby when Fast TV Start is off. |
| `--standby-power-mode <m>` | `Ready` | `power-mode` reported in standby: `Ready` (observed), `DisplayOff` or `Headless` (hypothetical values, to test that clients treat any value other than `PowerOn` as off). |
| `--no-ecp-setting-mode` | | Omit `<ecp-setting-mode>` from device-info, like older firmware (Roku OS 14.1.4). |
| `--allow-hostnames` | | Accept a `Host` header that is a name (real devices answer 403). |
| `--latency-ms <n>` | `0` | Delay every ECP answer. |
| `--ssdp-port <n>\|off` | `1900` | UDP port answering M-SEARCH (`0` = any free port). |
| `--ssdp-host <ip>` | `--host` | UDP bind address. |
| `--ssdp-multicast` | | Also join `239.255.255.250` (use with `--ssdp-host 0.0.0.0 --ssdp-port 1900`). |
| `--advertise-host <ip>` | bind address | Address written in the SSDP `LOCATION` header. |
| `--wol-port <n>\|off` | `off` | UDP port for Wake-on-LAN magic packets. |
| `--quiet` | | No per-request log lines. |

## What it models

Request checks, in this order (reasons in `docs/protocols/roku.md`):

1. `/__mock/*`: the admin API below (never delayed, never refused).
2. `--latency-ms` delay.
3. Deep standby: the connection is closed without an answer.
4. `Host` header that is not an IP literal (or `localhost`): `403 Forbidden`, empty body.
5. Mode `disabled`: `401 Unauthorized`, empty body, for every endpoint including device-info.
6. Source address outside loopback / RFC 1918 / link-local / ULA (and mode not `permissive`):
   `403 Forbidden`, empty body.
7. Unknown path: `404`; wrong method (GET on a command, POST on a query): `400`.
8. Mode `limited` and the endpoint not allowed by the Limited policy: `403 Forbidden`,
   `Content-Type: text/plain; charset="utf-8"`, body `ECP command not allowed in Limited mode.`
   (40 bytes, no newline), byte for byte as captured on Roku OS 14.1.4.

Endpoints: `GET /`, `/query/device-info`, `/query/apps`, `/query/active-app`,
`/query/media-player`, `/query/icon/<appId>` (deterministic PNG), `/query/tv-channels`,
`/query/tv-active-channel`, `/query/audio-device` (TV profile, Roku OS 16.1); `POST
/keypress|keydown|keyup/<key>` (202, case-insensitive key names, `Lit_<char>` text entry into a
text buffer), `/launch/<appId>[?params]` (200; deep links start playback, `tvinput.dtv?ch=<n>`
tunes a channel), `/search/browse` (200, does nothing: removed in Roku OS 12.0), `/input` (200).

State that keys and launches change: foreground app, screensaver, media player (play, pause, seek
with Fwd/Rev/InstantReplay), text buffer (Backspace deletes), volume and mute, current channel
(ChannelUp/Down skip user-hidden channels), inputs, held keys (keydown/keyup), power. In standby
only `PowerOn` and `Power` act; other keys are accepted (202) and ignored. TV-only keys on the
stick are accepted without effect, as reported for real players.

SSDP: answers `M-SEARCH` with `MAN: "ssdp:discover"` and `ST: roku:ecp` (or `ssdp:all`) with the
Roku answer, `ST: upnp:rootdevice` with the root-device answer, anything else with silence; silent
in deep standby. The answer goes to the sender's address and port (unicast). Wake-on-LAN: a magic
packet for the TV's Wi-Fi or Ethernet MAC brings it from deep standby to standby.

Every status, header and body the mock sends is in the fixtures with its `confidence`; cases
marked `modelled` (for example 404 for an unknown icon or for `query/tv-channels` on a stick) are
assumptions that still need a real device.

## Admin API (test control, not ECP)

| Request | Effect |
| --- | --- |
| `GET /__mock/state` | JSON snapshot: profile, mode, power, foreground app, media, volume, channel, text buffer, held keys. |
| `POST /__mock/set?<name>=<value>&...` | Change settings, applied in order: `mode`, `limitedPolicy`, `power` (`on`, `standby`, `deep`), `fastTvStart`, `deepStandbyDelayMs`, `standbyPowerMode`, `ecpSettingModeField`, `allowHostnames`, `latencyMs`, `screensaver`, `activeApp` (an app id or `home`), `media` (`close`, `play`, `pause`, `buffer`; needs an active app), `positionMs`, `isLive`, `channels` (`default`, `empty`), `volume`, `muted`, `text`. Invalid values answer 400 with a JSON error. |
| `POST /__mock/reset[?profile=tv\|stick]` | Back to the start-up state (optionally another profile); clears the log. |
| `GET /__mock/log`, `DELETE /__mock/log` | Request log (ECP requests, SSDP searches, Wake-on-LAN packets) / clear it. |

```powershell
curl.exe -s -X POST "http://127.0.0.1:8060/__mock/set?mode=limited"
```

```powershell
curl.exe -s -i -X POST http://127.0.0.1:8060/keypress/Home
```

## Using it with a phone or the simulator

- iOS Simulator: the Mac's `127.0.0.1:8060` works directly.
- A phone on the same Wi-Fi: start with `--host 0.0.0.0 --advertise-host <LAN IP of this
  computer>` and allow the firewall prompt. Enter the computer's LAN IP as a manual device.
- SSDP port 1900: the mock binds it with address reuse, so it usually starts even where another
  SSDP stack runs (on Windows the "SSDP Discovery" service), but then a datagram sent to port 1900
  may reach the other socket instead of the mock. For local tests use `--ssdp-port 11900` (the
  self-test uses a free port). If the bind fails, the mock prints `SSDP disabled: ...` and keeps
  serving ECP. A phone always searches on port 1900, so test discovery from a phone with the mock
  on macOS or Linux (`--host 0.0.0.0 --ssdp-host 0.0.0.0 --ssdp-port 1900 --ssdp-multicast
  --advertise-host <LAN IP>`), or rely on the TCP 8060 probe.
- Wake-on-LAN: `--wol-port 9` (ports below 1024 need root on macOS and Linux; any free port works
  for tests that send to it directly).

## Files

| File | Purpose |
| --- | --- |
| `server.mjs` | Command line entry point. |
| `selftest.mjs` | Fixture checks, byte-exact replay, flows and CLI test. |
| `lib/ecp.mjs` | Routing, Control by mobile apps policy, device state, log, SSDP and WOL handling. |
| `lib/mock.mjs` | Starts the HTTP server and the UDP sockets (used by the CLI and the self-test). |
| `lib/httpServer.mjs` | Minimal HTTP/1.1 server on `node:net` (byte-exact answers, keep-alive, pipelining). |
| `lib/profiles.mjs` | Roku TV and stick profiles (device-info fields, apps, channels). |
| `lib/xml.mjs` | XML bodies in Roku's shape. |
| `lib/png.mjs` | Deterministic icon PNGs (stored deflate, no zlib). |
| `lib/netutil.mjs` | Address helpers (private ranges, Host header parsing). |
| `lib/reference.mjs` | Reference client rules (parsing, outcomes, encoding) that the fixtures' `expect` blocks are checked against; the Swift adapter must behave the same. |
| `lib/rawClient.mjs` | Byte-exact HTTP and UDP test clients. |
