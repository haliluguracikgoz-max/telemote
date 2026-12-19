# Telemote iOS architecture

How the iOS app is put together, for every session that writes Swift. The rules in `CLAUDE.md`
apply; this file explains the shape of the code. Owner: CEO session.

## Module graph

```
Telemote app (ios/App, SwiftUI)
 ├─ AppRoot           composition root: builds the real dependencies, routes signed-out -> onboarding
 │                    -> remote, wires feature models to views (app session)
 ├─ Features/<F>      SwiftUI views per feature (Auth, Settings, Onboarding, Discovery, Pairing,
 │                    Troubleshooting, Remote, DemoTV), thin: they render a model from the package below
 ├─ Features package  one target per feature (AuthFeature, SettingsFeature, OnboardingFeature,
 │                    PairingFeature, RemoteFeature): @MainActor @Observable models and state
 │                    machines, Foundation + Observation only, unit tested on Linux
 ├─ DesignSystem      tokens (generated), SwiftUI bridges, components, haptics
 ├─ BackendClient     Railway API (docs/API.md): email-code sign-in, session, config, account deletion
 ├─ Discovery         Bonjour, SSDP and the TVs' own announcements (both multicast entitlement gated),
 │                    unicast probe, manual IP
 ├─ Protocols         ProtocolSupport + one target per brand (SamsungTizen, LGWebOS, RokuECP,
 │                    AndroidTVRemote) + DemoTV (the virtual TV)
 ├─ Transport         contracts (WebSocket, HTTP, byte stream, datagram, TOFU) + Apple implementations
 │   └─ TransportTesting   fakes + fixture loader, for tests only
 └─ RemoteCore        domain: TVDevice, Capability, RemoteKey, Command, CommandPlan, TVController,
                      CredentialStore, session manager, command engine
```

Dependencies point down only. Brand adapters never import each other, the app, or SwiftUI.

## Contracts (CEO-owned; propose changes, do not edit)

- `RemoteCore/TVController.swift`: `TVController` (an `Actor`), `ControllerState`,
  `ConnectionState`, `TVError`, `PairingPrompt`, `CodeFormat`, `PairingInteraction`,
  `TVControllerFactory`, `KillSwitchProvider`.
- `RemoteCore/{Identity,TVDevice,RemoteKey,Command,Credentials}.swift`: the domain values.
- `RemoteCore/Timing.swift`: `ExponentialBackoff` (reconnects).
- `Transport/{Connections,HostAddress,Timing}.swift`: `WebSocketConnecting`, `HTTPClient`,
  `StreamConnecting`, `DatagramSending`, `ServerTrust` (TOFU), `WakeOnLAN`.
- `ProtocolSupport/AdapterDependencies.swift`: `AdapterDependencies` (what the factory injects) and
  `TVAdapter` (each brand target exposes one `public enum <Brand>Adapter: TVAdapter`).

A change to a contract goes through the CEO, so that every adapter and the UI move together.

## How a key press travels (latency budget: tap -> socket write < 30 ms)

1. A remote button calls the remote view model with a `Command` (haptic and press state happen
   in the view first, before any `await`).
2. The view model forwards it to the session manager (`RemoteCore`), which owns the active
   `TVController` and serializes commands per TV. A held repeatable key on a TV without native hold
   becomes repeated taps (command engine).
3. The adapter encodes the command (pure function, unit-tested against
   `shared/protocol-fixtures/<brand>`) and writes it to its open connection. No new connection,
   DNS lookup or JSON re-parsing on the hot path.
4. Failures come back as `TVError`; the view shows an error haptic and an inline toast.

## Adapters

- One `actor` per connected TV, created through `<Brand>Adapter.makeController(for:dependencies:)`
  by the app's `TVControllerFactory`, with `AdapterDependencies` injected (transports, credential
  store, client name, clock).
- Pure encoders and decoders (frames, URLs, protobuf) are separate from the actor, so they are
  tested without timing. Decoders are defensive: they reject oversized, truncated or malformed
  input with `TVError.protocolViolation`, never crash, and are fuzz-tested.
- Capabilities are reported after connecting, from what the TV says (model, firmware, API
  responses), never assumed.
- Secrets (tokens, client keys, TOFU pins) are loaded and saved through `CredentialStore`.
- Pairing UI is reached only through `PairingInteraction`; adapters never import UI.

## Concurrency

Swift 6 language mode, strict concurrency. Domain values are `Sendable` structs and enums.
Adapters and stores are actors. View models are `@MainActor @Observable`. Use `Mutex`
(Synchronization) for small shared state in non-actor types. No `@unchecked Sendable` without a
comment that explains why it is safe.

## Platform split

Everything in RemoteCore, Transport contracts, encoders/decoders, Discovery parsing and
BackendClient logic is Foundation-only and builds on Linux (CI `packages` job). Network.framework,
Security, CryptoKit, os.Logger, SwiftUI and UIKit code sits behind `#if canImport(...)`. It is
compiled and tested by `macos-packages.yml` (Transport, Protocols, Discovery) and compiled in the app
by `ios.yml`.

## Tests

- Swift Testing (`import Testing`) for unit tests; XCUITest for UI flows.
- Adapter tests use `TransportTesting` fakes (`FakeWebSocketConnection`, `FakeHTTPClient`,
  `FakeStreamConnection`, `FakeDatagramSender`) and read fixtures with
  `Fixtures.data("shared/protocol-fixtures/<brand>/<file>")`.
- Mock TVs (`tools/mock-tvs/<brand>`, Node, zero dependencies) back integration tests that run in
  `macos-packages.yml` (`TELEMOTE_INTEGRATION=1`) against the real Network.framework transports.
  Transport's tests start their mocks themselves; that workflow starts the Roku (port 8060) and
  Android TV (6466/6467, `--nonce a1b2`) mocks before the Protocols tests.

## Hosting, domain and mail

Everything server-side runs in the Railway project `telemote` (environment `production`); DNS for
`telemote.help` is at GoDaddy.

| Name | What answers | Notes |
| --- | --- | --- |
| `api.telemote.help` | Railway service `api` (`backend/`, Fastify + Postgres) | CNAME to Railway; the app's `API_BASE_URL` |
| `www.telemote.help` | Railway service `web` (`website/`, static "Website" service, no container) | CNAME to Railway; root `/website`, build `npm run build`, output `dist`, deploys only on `website/**` changes; `_headers` and `_redirects` in `dist/` |
| `telemote.help` | GoDaddy forwarding, 301 to `https://www.telemote.help` (HTTPS) | Only `/` forwards: GoDaddy drops paths (a path answers 404), so every link we publish uses `www` |
| mail | Resend | Sends from `telemote.help` (DKIM `resend._domainkey`, SPF and bounces on `send`); receives `support@` (MX `receive-euw1.forge.rmta.net`), and the `email.received` webhook makes `api` forward it to the owner's inbox (`SUPPORT_FORWARD_TO`, a Railway variable) |

The App Store Connect links (privacy policy, support, marketing) and the app's `PRIVACY_URL` and
`TERMS_URL` (`ios/Config/Telemote.xcconfig`) point at the `www` pages; `/fr/`, `/es/`, `/tr/` and
`/ar/` hold the same pages in the other languages. Search Console (domain property) and Bing
Webmaster Tools (`https://www.telemote.help/`) are verified and have the sitemap.

## Sessions and git

Sessions share one checkout and one local `main`. When a brief allows committing:

```
git add <your own paths>
git commit -m "<type>(<scope>): <summary>" -- <your own paths>   # commits only those paths
git push origin main                                               # retry after 10 s on a lock
```

Never `git add -A`, `git commit -a`, `pull`, `stash`, `reset`, `checkout`, `rebase` or a force
push. Never put `[ios]` or `[ios-build]` in a message (they start the iOS job; only the CEO and the
app session use them).

Actions minutes are free while the repository is public, but at most 5 macOS jobs run at a time
across the account, so push coherent, self-reviewed pieces rather than every small fix.
`ci.yml` is one job; pushes to main coalesce (one running run plus one pending run, which always
carries the newest push), and each run checks everything changed since the last green run. After a
push, `python tools/ci/ci_wait.py` finds the run that checks your HEAD, waits for it (polling the
API once a minute costs no Actions minutes) and prints the error lines; `--no-wait` just reports.
A red run can come from another session's change: fix only what is yours, and tell its owner.
If only swift-format fails, `gh run download <id> -n swift-format-patch` and apply just your hunks:
`git apply --include='<your path glob>' swift-format.patch`.
