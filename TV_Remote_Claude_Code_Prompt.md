# Claude Code Build Prompt: Universal Smart TV Remote (iOS + Android)

> Written: December 2026. Place this file in the root of an empty repository as `PROMPT.md`, start Claude Code there and say:
> **"Read PROMPT.md completely, then execute Phase 0 only. Stop when Phase 0 is done and report."**
> After each phase, review, then say "Continue with Phase N".

---

## 0. Your role and mission

You are a principal mobile engineer and product designer. Build **{{APP_NAME}}**, a premium, native, universal smart TV remote for **iOS (Swift/SwiftUI)** and **Android (Kotlin/Jetpack Compose)** from one monorepo.

The goal is the highest-quality app in a crowded App Store / Google Play category: instant connection, reliable control, a beautiful native UI on each platform, honest monetization, and the widest set of premium features that actually work. Every feature must work end to end on real hardware or be hidden. No fake buttons, no placeholder screens, no "coming soon".

Placeholders you must keep configurable (one config file per platform, never scattered):
- `{{APP_NAME}}`: working name, final name decided later (must not contain any TV brand name).
- `{{IOS_BUNDLE_ID}}`, `{{ANDROID_APPLICATION_ID}}`, `{{APP_GROUP_ID}}`, `{{KEYCHAIN_GROUP}}`
- `{{REVENUECAT_IOS_KEY}}`, `{{REVENUECAT_ANDROID_KEY}}` (read from untracked config, never committed)
- `{{SUPPORT_EMAIL}}`, `{{PRIVACY_URL}}`, `{{TERMS_URL}}`

---

## 1. Non-negotiable quality rules

1. **Native on both platforms.** SwiftUI + Swift 6 (strict concurrency) on iOS; Kotlin 2.x + Jetpack Compose (Material 3 / Material 3 Expressive) on Android. No cross-platform UI framework.
2. **Capability-driven UI.** Each connected TV exposes a capability set. A control is shown only if the active TV supports it. Unsupported controls are hidden, never disabled-and-broken.
3. **Latency budget.** Tap → command written to socket in < 30 ms (connection already open). Reconnect after app foregrounding in < 2 s. Cold start → last-used TV's remote visible in < 1 s.
4. **Haptics and feedback on every press.** Visual press state plus haptic; a subtle error haptic and inline toast if the command fails.
5. **Every user-facing string is localized** (see §10). Build/lint fails on hard-coded UI strings.
6. **No crashes on bad network input.** All protocol parsing is defensive and fuzz-tested. No force unwraps (`!`) in Swift, no `!!` in Kotlin in production code.
7. **Verify, don't guess.** The protocol notes in §6 are a starting point. Before implementing each protocol, verify message formats against the reference implementations listed there and record findings with links in `docs/PROTOCOLS.md`. Where sources disagree, trust current reference implementations plus real-device logs.
8. **Licenses.** Only permissive licenses (MIT, Apache-2.0, BSD, ISC, zlib). **No GPL/LGPL/AGPL code or data.** When porting logic or `.proto` files from a reference project, check its license first and record attribution in `THIRD_PARTY_NOTICES.md` and in the in-app "Open-source licenses" screen.
9. **Ask before adding a dependency** that is not in §4's allowed list.
10. **Small, reviewable commits** (Conventional Commits). Tests must pass before each phase is declared done.

---

## 2. Platforms, toolchains, store requirements (verified Dec 2026)

### iOS
- **Xcode 26+, iOS 26 SDK.** App Store Connect requires builds made with Xcode 26 / the iOS 26 SDK since April 28, 2026.
- Deployment target **iOS 18.0** (Control Center controls need iOS 18). Adopt **Liquid Glass** system materials on iOS 26 with graceful fallback on 18–25.
- watchOS companion: watchOS 11+.
- iPad: full adaptive layout (split remote + app grid). "iPad app on Mac (Apple silicon)" availability is optional; test it separately, since the multicast entitlement behaves differently there.

### Android
- **targetSdk ≥ 36.** Google Play requires new apps and updates to target Android 16 (API 36) from August 31, 2026.
- **Android 17 (API 37) local network protection:** apps targeting API 37+ are blocked from the local network by default and must declare and request the `ACCESS_LOCAL_NETWORK` runtime permission (part of the `NEARBY_DEVICES` permission group). Implement this flow now behind a `targetSdk >= 37` check, and raise targetSdk to 37 as soon as it is stable in the toolchain.
- compileSdk = latest stable; **minSdk 26**.
- Wear OS companion: Compose for Wear OS + Tiles.
- Phones, foldables, tablets: adaptive layouts (window size classes).

---

## 3. Repository layout (monorepo)

```
/ios/                     Xcode project (+ Swift packages under /ios/Packages)
  App/                    Main app target
  Packages/
    RemoteCore/           Domain models, capabilities, command engine (no UI)
    Transport/            WebSocket/TLS/HTTP/UDP clients, cert pinning (TOFU)
    Discovery/            Bonjour, SSDP, unicast probe, manual IP
    Protocols/            One module per brand adapter (Samsung, LG, Roku, AndroidTV, FireTV, Vizio, SonyREST, PhilipsJointSpace, DLNA…)
    Casting/              Local HTTP media server, DLNA/Cast/AirPlay, mirroring pipeline
    Entitlements/         RevenueCat wrapper, paywall logic, remote config
    DesignSystem/         Tokens, components, haptics
    AIAssistant/          On-device NL → command plan
  WidgetsExtension/       Home/Lock Screen widgets, Control Center controls, Live Activity
  BroadcastExtension/     ReplayKit Broadcast Upload Extension (screen mirroring)
  WatchApp/               watchOS app + complications
/android/                 Gradle multi-module project
  app/  core/  transport/  discovery/  protocols/*  casting/  entitlements/  designsystem/  ai/  widgets/  wear/  ir/
/shared/
  i18n/strings.json       Single source of truth for all strings (5 languages)
  design-tokens/          Colors, typography, spacing, radii (JSON → generated Swift/Kotlin)
  protocol-fixtures/      Recorded/hand-written protocol messages per brand (used by tests on both platforms)
  ir/                     IR database build scripts (output consumed by Android)
/tools/
  mock-tvs/               Mock TV servers for integration tests (Node or Python)
  i18n-gen/               strings.json → Localizable.xcstrings / InfoPlist.xcstrings / values-*/strings.xml
  tokens-gen/             design tokens generator
/store/fastlane/          Metadata for App Store + Google Play in 5 languages, screenshot lanes
/docs/
  PROTOCOLS.md  COMPATIBILITY.md  ARCHITECTURE.md  PRIVACY.md  REVIEW_NOTES.md  adr/
CLAUDE.md  THIRD_PARTY_NOTICES.md  README.md
.github/workflows/        CI: iOS build+test (macOS runner), Android build+test+lint, i18n/tokens check
```

---

## 4. Architecture

### Layers (same on both platforms)
1. **Domain (RemoteCore):** `TVDevice` (id, brand, model, name, ip, mac, room, protocol, capabilities, lastSeen), `Capability` enum (dpad, volume, mute, channel, power, powerOnWOL, numberPad, mediaTransport, keyboard, touchpad, pointer, voiceSearch, appList, appLaunch, channelList, inputList, inputSwitch, deepLink, casting, mirroring, screenOff, ir…), `RemoteKey` (canonical keys), `Command`, `CommandPlan` (sequences/macros).
2. **Transport:** WebSocket (plain + TLS), raw TLS sockets with client certificates, HTTP(S), UDP unicast/multicast, keep-alive and backoff. iOS: `Network.framework` (`NWConnection`, `NWBrowser`, `NWConnectionGroup`) plus `URLSessionWebSocketTask` where suitable. Android: OkHttp (WebSocket), `SSLSocket`, coroutines/Flow.
3. **Protocol adapters:** each brand implements a `TVController` interface: `connect()`, `pair(ui:)`, `send(key)`, `sendText()`, `listApps()`, `launch(app)`, `setVolume()`, `powerOn()`, `observeState()`… and reports its capabilities after connecting (model/firmware-dependent).
4. **Session manager:** one active session per foreground TV; auto-reconnect; respond to protocol pings; close sockets after 5 min in background; wake-and-retry for sleeping devices.
5. **Credential store:** tokens, client keys and client certificates in Keychain (shared access group for extensions) / Android Keystore + Tink-encrypted DataStore.
6. **Feature modules + UI**, with MVVM/unidirectional state. iOS: `@Observable`. Android: Hilt DI, ViewModel + StateFlow.
7. **Remote config / feature flags** (Firebase Remote Config): paywall placement and variants, free-tier limits, **per-brand kill switches** in case a TV firmware update breaks a protocol.

### Allowed dependencies
- iOS: RevenueCat `purchases-ios`, Firebase (Crashlytics, Analytics, Remote Config), SwiftProtobuf, Google Cast iOS SDK (Phase 6). Write your own minimal local HTTP server on `NWListener` with byte-range support.
- Android: RevenueCat `purchases-android`, Firebase BoM, Hilt, OkHttp, kotlinx.serialization, protobuf-javalite (or Wire), BouncyCastle (bcpkix, self-signed client certs), Room, DataStore, WorkManager, Media3 (session), Glance, Compose for Wear OS + Tiles, Google Cast SDK + androidx.mediarouter, Ktor server CIO or NanoHTTPD (local media server), `dadb` (pure-Kotlin ADB client; verify license) for the Fire TV fallback.
- Tests: XCTest / Swift Testing, XCUITest, JUnit5, Turbine, Compose UI tests, Roborazzi or Paparazzi (snapshots).

---

## 5. Device discovery (critical, platform-specific)

Run all strategies in parallel, deduplicate by MAC/UUID/IP, and show results as they arrive (< 3 s target).

1. **Bonjour / mDNS** (no special entitlement on iOS): `NWBrowser` / Android `NsdManager`. Candidate service types (verify with real devices and record in `docs/PROTOCOLS.md`): `_androidtvremote2._tcp` (Android/Google TV), `_googlecast._tcp`, `_airplay._tcp` (its TXT `model` field helps identify Samsung/LG/Sony/Vizio/Roku AirPlay TVs), `_amzn-wplay._tcp` (Fire TV), `_companion-link._tcp` (Apple TV, Android-only feature). On iOS every browsed type must be listed in `NSBonjourServices`.
2. **SSDP / UPnP** (`M-SEARCH` to 239.255.255.250:1900; Roku `ST: roku:ecp`, DIAL, `urn:schemas-upnp-org:device:MediaRenderer:1`, Samsung/LG device types).
   - **iOS:** sending or receiving multicast/broadcast requires the restricted entitlement `com.apple.developer.networking.multicast`, which must be requested from Apple and can be denied. **The app must work without it** (degraded discovery). Gate SSDP behind a runtime check and use the strategies below as fallback.
   - **Android:** acquire a `WifiManager.MulticastLock` only during scans (`CHANGE_WIFI_MULTICAST_STATE`).
3. **Unicast probe fallback (works without the iOS multicast entitlement):** for the device's /24 (or smaller) subnet, run TCP connect probes with tight timeouts and bounded concurrency on known ports: 8001/8002 (Samsung), 3001/3000 (LG), 8060 (Roku), 6466/6467 (Android TV), 7345/9000 (Vizio), 1926 (Philips), 80/443 (Sony REST), 5555 (ADB). Then fingerprint with each brand's info endpoint. Also send **unicast** SSDP M-SEARCH to each host:1900 (unicast UDP needs no entitlement).
4. **Manual entry:** IP address entry, plus "TV not found?" troubleshooting.
5. **Permissions UX:** a pre-permission explainer screen before the system local-network prompt (iOS `NSLocalNetworkUsageDescription`; Android 17 `ACCESS_LOCAL_NETWORK`). If denied, show a clear recovery path to Settings.
6. **Wake-on-LAN:** the magic packet is broadcast (on iOS this also needs the multicast entitlement). Without it, send the packet unicast to the last known IP, and to the subnet's directed broadcast only where allowed. Store the MAC per device (Samsung/LG/Android TV expose it via their info APIs).

---

## 6. Brand protocol adapters (verify each against references before coding)

Implement in this priority order. Each adapter ships with: fixtures in `/shared/protocol-fixtures/<brand>/`, a mock server in `/tools/mock-tvs/<brand>`, unit and integration tests, and a section in `docs/PROTOCOLS.md`.

### 6.1 Samsung Tizen (2016+)
- `wss://<ip>:8002/api/v2/channels/samsung.remote.control?name=<base64(appName)>&token=<token>` (fallback `ws://:8001` on older models). The first connection triggers an "Allow" prompt on the TV; the token arrives in the `ms.channel.connect` event. Store it per device.
- Self-signed certificate: trust on first use (TOFU), pin the cert fingerprint per device, and only for private/link-local IPs.
- Key press: `{"method":"ms.remote.control","params":{"Cmd":"Click","DataOfCmd":"KEY_VOLUP","Option":"false","TypeOfRemote":"SendRemoteKey"}}` (also `Press`/`Release` for long-press).
- Text input: `TypeOfRemote: "SendInputString"` with base64 text. App list: `ms.channel.emit` event `ed.installedApp.get`. Launch: `ed.apps.launch` (DEEP_LINK / NATIVE_LAUNCH).
- Device info: `http://<ip>:8001/api/v2/` (model, `wifiMac`, `PowerState`, token-auth support).
- Power-on via WOL (requires the TV setting "Power on with mobile" / network standby; explain in troubleshooting).
- References: `samsungtvws` (Python), `samsung-tv-control` and similar (Node). Check licenses.
- Pre-2016 encrypted models (H/J series): out of scope; list them as unsupported in COMPATIBILITY.md.

### 6.2 LG webOS (2014+)
- **Use `wss://<ip>:3001`** (current firmware closed plain `ws://:3000`; keep 3000 only as a legacy fallback). Self-signed cert → TOFU pinning.
- `register` handshake with manifest + permissions → TV shows a prompt → `client-key` returned; store it.
- SSAP URIs (verify each): `ssap://audio/volumeUp|volumeDown|setVolume|setMute`, `ssap://system.launcher/launch`, `ssap://com.webos.applicationManager/listLaunchPoints`, `ssap://tv/channelUp|channelDown|getChannelList|openChannel`, `ssap://tv/switchInput` + `getExternalInputList`, `ssap://system/turnOff`, `ssap://com.webos.service.ime/insertText|sendEnterKey|deleteCharacters`, `ssap://com.webos.service.tvpower/power/turnOffScreen` (screen off, where supported).
- `getPointerInputSocket` → a second socket for button events (HOME, BACK, arrows, ENTER…) and **pointer mouse mode** (move/click/scroll), which powers the premium LG "Magic Remote"-style touchpad.
- WOL with stored MAC ("Turn on via Wi-Fi" / "Mobile TV On" setting).
- References: `bscpylgtv`/`aiopylgtv`, `lgtv2` (Node), LG ConnectSDK. Check licenses.

### 6.3 Roku (ECP)
- HTTP on port 8060. `POST /keypress/<Key>`, `/keydown`, `/keyup`, `POST /launch/<appId>` (+ deep-link params), `GET /query/apps`, `/query/icon/<appId>`, `/query/device-info`, `/query/active-app`, `/query/media-player`. Text: `keypress/Lit_<urlencoded char>`. Roku TV: `query/tv-channels`, `InputHDMI1…4`, `InputTuner`, `PowerOff/PowerOn`.
- **Roku OS 14.1+:** keypress/keydown/keyup and `query/icon`, `query/tv-channels`, `query/tv-active-channel` only work when the user has set Settings > System > Advanced system settings > **Control by mobile apps** to **Enabled**. In "Limited" mode only text input and app launches work.
  - Detect the "ECP command not allowed in Limited mode" response and show a localized, illustrated **guided fix screen** with the exact menu path. Re-test automatically when the app returns to the foreground.
- Power-on: requires "Fast TV start" on Roku TVs; explain in troubleshooting.

### 6.4 Android TV / Google TV (Remote protocol v2)
Covers Google TV Streamer, Chromecast with Google TV, Nvidia Shield, and Sony/Philips/TCL/Hisense/Xiaomi Google-TV and Android-TV sets.
- mDNS `_androidtvremote2._tcp`. **Pairing:** TLS to port 6467 with a self-generated client certificate (RSA-2048, persisted per install). The TV shows a 6-hex-digit code; the pairing secret is computed from the client and server public keys plus the code (implement exactly as in the references). **Control:** TLS to port 6466, protobuf messages (configure, set-active, ping/pong keep-alive (must answer pings), key inject with SHORT/START_LONG/END_LONG, IME batch edit for text, app-link launch (deep links), volume level, power state).
- No ADB or developer mode needed.
- References: `tronikos/androidtvremote2` (Python), `louis49/androidtv-remote` and `kud/androidtv-remote` (Node/TS), `AndroidTVRemoteControl` (Swift, CocoaPods/SPM), AOSP `google-tv-pairing-protocol` (Java). Port the `.proto` definitions with attribution after a license check.
- Voice: implement native voice streaming only if the v2 protocol's voice messages are confirmed in the references; otherwise use on-device speech-to-text → text injection.

### 6.5 Amazon Fire TV
- **Primary:** direct local control with on-screen PIN pairing, no ADB and no developer options, as demonstrated by the open-source *Firehose Remote* (MIT, `AustrianCanvasSociety/firehose-remote`). Study it to document the protocol in `docs/PROTOCOLS.md`, then implement it on both platforms. Handle the known behaviour that an idle Fire TV stops answering its control API while still visible on the network: wake and retry instead of reporting "not found".
- **Fallback (Android only):** ADB over TCP 5555 via `dadb`, with a guided screen for enabling ADB debugging. Don't implement ADB on iOS.
- DIAL for launching apps where useful.

### 6.6 Vizio SmartCast
- HTTPS port 7345 (fallback 9000). Pairing: start → PIN shown on TV → pair → auth token. Key commands, app launch, input list/switch, volume. Reference: `pyvizio` (check license).

### 6.7 Sony Bravia (non-Google-TV models, plus extras for Google TV models)
- Bravia REST API (`/sony/system`, `/sony/IRCC`, `/sony/avContent`) with PIN or Pre-Shared Key auth: `getRemoteControllerInfo` → IRCC codes, input switching. For Google TV Bravias, Remote v2 (§6.4) is the primary path; REST adds input switching and power status.

### 6.8 Philips (Saphi/non-Android) — JointSpace API
- HTTPS port 1926 with digest-auth pairing (v6). Android/Google TV Philips sets use §6.4.

### 6.9 Stretch / research spikes (time-boxed; document findings in an ADR)
- **Panasonic Viera** (SOAP 55000, encrypted pairing on 2019+ models).
- **Hisense VIDAA:** known community methods rely on client certificates extracted from Hisense's own apps. **Do not ship anything that depends on extracted proprietary keys or certificates.** If no clean method exists, support VIDAA via DLNA casting (+ IR on Android) and mark the remote as unsupported.
- **Apple TV control from the Android app** (Companion protocol + HAP pairing; reference `pyatv`, check license). iOS users already have Apple's built-in remote, so skip this on iOS.

### 6.10 DLNA / UPnP AV (casting target for many brands)
- MediaRenderer: AVTransport (`SetAVTransportURI` with DIDL-Lite, Play/Pause/Seek/Stop, `GetPositionInfo`), RenderingControl (volume/mute).

---

## 7. Feature set

### 7.1 Free tier (always works, never blocked by a paywall)
- Discovery + pairing for **1 TV**
- D-pad, OK, Back, Home, Menu, Volume ±, Mute, Channel ±, Power, media transport, number pad
- Light/dark theme, haptics
- Demo TV mode (§8.4)
- No ads anywhere in the app (free or premium)

Free-tier limits (number of TVs, which features are free) are **remote-configurable** for A/B tests.

### 7.2 Premium features (implement all; each gated by `EntitlementService`)
1. **Unlimited TVs + rooms**, quick TV switcher, auto-select the TV in the current room/Wi-Fi.
2. **Keyboard input:** native keyboard with live sync to the TV text field, paste, clear, enter; supported on Samsung, LG, Roku, Android TV, Fire TV, Vizio.
3. **Touchpad:** swipe = d-pad with acceleration, tap = OK, long-press = menu/long-press, two-finger vertical = volume; **pointer/mouse mode on LG** (pointer socket). Configurable sensitivity and haptic ticks.
4. **Voice search:** on-device speech recognition (`SpeechAnalyzer`/`SFSpeechRecognizer` on iOS, `SpeechRecognizer` on Android) in the app's current language → text injection or brand search endpoint (e.g. Roku search, Android TV deep links).
5. **App launcher:** real app icons (Roku `query/icon`, LG launch points, Samsung installed apps, Android TV deep links), favorites row, drag-to-reorder, recent apps.
6. **Channels & inputs:** channel list + favorites (LG, Roku TV, others where supported), direct channel entry, input/HDMI switcher with rename ("PlayStation" for HDMI 2).
7. **Power on via Wake-on-LAN** where supported, with auto-wake before the first command.
8. **Macros / Scenes:** user-defined sequences with delays ("Movie night": power on → HDMI 2 → volume 15 → launch app). Runnable from widgets, Siri/App Intents, Android shortcuts.
9. **Sleep timer:** use a TV-native sleep command where available. Android: WorkManager/inexact alarm. iOS: best effort, with honest in-app explanation of iOS background limits.
10. **Casting:** photos (HEIC → JPEG when needed), videos (H.264 export when the TV can't decode HEVC), music, photo slideshows with music, PDF pages as images (presentation mode). Targets: DLNA renderers, Google Cast (Default Media Receiver), AirPlay (system picker on iOS). Local HTTP server with byte-range support. **No web-video extraction or scraping** of third-party sites (ToS risk).
11. **Screen mirroring** (see §9).
12. **Camera to TV:** live phone camera on the TV (same pipeline as mirroring).
13. **Game pad layout** for Android TV / Fire TV (D-pad + A/B/X/Y gamepad keycodes) where the protocol supports them.
14. **iOS system integrations:**
    - Interactive Home Screen widgets (S/M/L mini remotes, macro buttons) and Lock Screen widgets
    - **Control Center controls** (iOS 18 `ControlWidget`): volume, play/pause, power, macros
    - StandBy layouts
    - **Live Activity + Dynamic Island** mini remote with interactive buttons (`LiveActivityIntent`)
    - **App Intents:** Siri, Shortcuts, Spotlight, Action Button, and App Shortcuts phrases localized in all 5 languages
    - **Apple Watch app:** d-pad, volume with the Digital Crown, play/pause, macros, complications. watchOS restricts low-level networking for this kind of app, so **relay commands through the iPhone via WatchConnectivity** (`sendMessage` wakes the iPhone app).
    - Widget and Control intents must send the command without opening the app (open a short-lived connection using shared credentials from the App Group / Keychain group).
15. **Android system integrations:**
    - Glance widgets (resizable mini remote, macros)
    - **Quick Settings tile** (play/pause, mute, open remote)
    - Optional persistent mini-remote notification with action buttons
    - **Hardware volume keys control TV volume** via a Media3/MediaSession remote-playback session with a volume provider (toggle in settings)
    - Static + dynamic app shortcuts
    - **Wear OS app** + Tile + complication (relay via the Data Layer API, direct connection if available)
16. **AI assistant** (see §9.4).
17. **Customization:** themes (incl. OLED black and high contrast), button size, layout editor (show/hide/reorder pads), left-handed mode, **large-button "simple mode"** for older users, haptic strength.
18. **Backup & sync, no account:** iCloud (CloudKit/KVS) on iOS; Android Auto Backup / Block Store. Syncs TVs (minus secrets where the platform can't sync them securely), rooms, macros, layouts.
19. **IR mode (Android only)** for phones with an IR blaster (§9.3).
20. **Apple TV control on Android** (stretch, §6.9).

Deliberately excluded (document why in an ADR): private listening (proprietary), web-video casting, brand logos, any feature that requires proprietary extracted keys.

---

## 8. UX flows

### 8.1 Onboarding (≤ 3 screens before first value)
1. Value screen ("Your phone is your TV remote") with an animated preview.
2. Local-network explainer → system permission prompt.
3. Discovery list with live results, generic device-type icons (no brand logos) and brand names as text.

Then brand-specific pairing with **illustrated, localized instructions**: Samsung "Allow" prompt, LG prompt, Android TV 6-character code entry (auto-advance, paste support), Vizio PIN, Roku "Control by mobile apps" guide, Fire TV PIN.

### 8.2 Remote screen
- Primary: d-pad (or touchpad toggle), volume rocker, channel rocker, Home/Back/Menu, power, transport.
- Secondary tabs/sheets: Apps, Keyboard, Channels/Inputs, Cast, Mirror, Macros, AI.
- Connection status chip (connected / reconnecting / asleep → "Wake TV").
- Landscape and tablet layouts; one-handed reachability on large phones.

### 8.3 Troubleshooting center (localized)
Same Wi-Fi band/network, VPN on, guest network / AP/client isolation, TV network-standby settings per brand (Samsung "Power on with mobile", LG "Turn on via Wi-Fi", Roku "Fast TV start" + "Control by mobile apps", Android TV "Network standby"), how to find the TV IP, manual IP entry, re-pair. Brand-aware: show only the relevant steps.

### 8.4 Demo TV mode
A virtual TV rendered on screen (animated home screen, app grid, text field, volume HUD) that reacts to every command. Uses:
- App Review (reviewers don't have your TV; see §13)
- Automated store screenshots in 5 languages
- Letting users try premium features before buying

### 8.5 Paywall
- **Default placement:** after the first successful control session (value moment), plus contextual paywalls when a premium feature is tapped. Placement is remote-configurable so a hard-paywall variant can be A/B tested; the free core remote must still never be blocked.
- Shows: feature list with icons, price per period, trial length and when billing starts, Restore Purchases, Terms and Privacy links, a visible close button. **No dark patterns** (no fake countdowns, no hidden close button, no pre-selected expensive option without clear labels).
- Localized prices from the store (never hard-coded).

---

## 9. Hard features: implementation notes

### 9.1 Screen mirroring
- **iOS → AirPlay-capable TVs:** present the system route picker (`AVRoutePickerView`) with a guided explainer; native mirroring is the best quality.
- **iOS → DLNA renderers:** ReplayKit **Broadcast Upload Extension** (`RPSystemBroadcastPickerView`) → hardware H.264 via VideoToolbox (+ AAC) → HLS (short fMP4/TS segments) or progressive MPEG-TS from a local HTTP server → `SetAVTransportURI` + Play. Broadcast extensions have a tight memory limit: zero-copy pixel buffers, bounded segment buffers, measure with Instruments. Expect seconds of latency; provide a "low-latency mode" (smaller segments, lower bitrate) and say honestly in the UI that DRM-protected apps show black.
- **Universal fallback:** a WebRTC/MJPEG page served from the phone that the user opens in the TV's web browser (show the URL plus a large QR code). Works on most smart TVs with a browser.
- **Google Cast devices:** Cast SDK with a custom Web Receiver (hosted HTML5; needs Cast developer registration) for low-latency playback. On Android, also offer the system Cast screen shortcut.
- **Android:** `MediaProjection` (foreground service type `mediaProjection`, consent each session, supports single-app sharing on Android 14+) → `MediaCodec` H.264 → same streaming server and targets.
- **Roku / Fire TV** low-latency mirroring needs our own receiver apps (Roku channel / Fire TV app). Optional Phase 6b; until then use the browser fallback where possible and hide mirroring for unsupported targets.

### 9.2 Casting media
DLNA (AVTransport + RenderingControl), Google Cast (Default Media Receiver), AirPlay (iOS). Pickers: `PHPicker` on iOS (no full photo-library permission needed), Photo Picker on Android. Background-safe local server with byte ranges, MIME detection and format capability checks per renderer (`GetProtocolInfo`).

### 9.3 IR mode (Android only)
- `ConsumerIrManager`; show IR mode only when `hasIrEmitter()` is true (e.g. many Xiaomi/Redmi/POCO phones).
- Database: **only** `flipperdevices/irdb` (MIT). Verify the license and keep attribution. Do not ingest sources with unclear licenses. `/shared/ir` scripts convert `.ir` files into a compact SQLite asset (brand → device type → code sets, protocol → pronto/raw timings).
- Setup wizard: pick type (TV, set-top box, projector, AC, soundbar) → brand → "Did it respond? Yes / No" cycling through code sets → save.

### 9.4 AI assistant
- Natural-language commands in all 5 languages ("Open Netflix and set volume to 15", "Netflix'i aç ve sesi 15 yap", "افتح نتفليكس").
- Output is a **validated `CommandPlan` JSON schema** executed by the command engine; never free-form actions.
- **On-device first:** Apple Foundation Models framework (guided generation into the schema) on supported iOS 26 devices; ML Kit GenAI / Gemini Nano on supported Android devices.
- **Deterministic fallback:** a rule-based multilingual parser covering the common intents (open app, volume, mute, channel, input, power, search, play/pause) so the feature works on every device.
- Optional cloud fallback **off by default**, only through our own backend proxy (no API keys in the app). Ship without it in v1 unless requested.
- Confirm before disruptive actions (power off, input change during playback).

---

## 10. Localization: English (base), French, Spanish, Turkish, Arabic

- Base/development language **English (en)**. Supported: **fr, es, tr, ar**.
- **Single source of truth:** `/shared/i18n/strings.json` (key, English text, context comment for translators, per-language values, plural forms). `/tools/i18n-gen` generates:
  - iOS: `Localizable.xcstrings`, `InfoPlist.xcstrings` (all permission purpose strings), App Shortcuts phrases
  - Android: `values/`, `values-fr/`, `values-es/`, `values-tr/`, `values-ar/` `strings.xml` + `plurals`, and `res/xml/locales_config.xml`
  - CI fails if any key is missing in any language or if generated files are stale.
- **Plurals:** full CLDR categories. Arabic needs zero/one/two/few/many/other; Turkish, French and Spanish rules differ, so never concatenate numbers into strings.
- **Translation quality:** native-level, natural UI copy, not literal. Arabic: Modern Standard Arabic. Spanish: neutral, works for Spain and Latin America. Turkish: correct characters (ç, ğ, ı, İ, ö, ş, ü) and locale-aware casing (`i`/`İ`, `ı`/`I`: use locale-aware upper/lower-casing everywhere). French: correct typography (non-breaking space before `: ; ! ?`).
- **RTL (Arabic):** the whole UI mirrors (navigation, lists, sheets, paywall) **except** controls with physical or temporal direction, which must NOT mirror: D-pad arrows, touchpad gesture directions, media transport (rewind/forward), seek/progress bars, number pad, keyboard arrow keys. Use explicit LTR overrides for these. Snapshot-test all screens in Arabic.
- **Language selection:** default = device language if supported, else English. In-app "Language" setting: Android uses per-app languages (`AppCompatDelegate.setApplicationLocales` + `locales_config.xml`); iOS opens the system per-app language page (`UIApplication.openSettingsURLString`) with an explainer.
- Speech recognition locale, AI parser and voice search follow the app language.
- Locale-aware number, date and price formatting. Fonts: system fonts (full Arabic support); test long French/Spanish strings for truncation (Dynamic Type XXL).
- Store listings, screenshots, privacy policy, terms, review notes and in-app help: all 5 languages.

---

## 11. Monetization

- **RevenueCat** on both platforms behind an `EntitlementService` interface (single entitlement: `premium`), so the provider could be swapped for native StoreKit 2 / Play Billing later.
- Products (prices set in App Store Connect / Play Console, never hard-coded; starting points to A/B test):
  - Weekly subscription with a 3-day free trial
  - Annual subscription (best value, highlighted) with a free trial
  - Lifetime (non-consumable / one-time product)
- Handle intro-offer eligibility, grace period, billing retry, refunds/revocation, upgrades/downgrades, family sharing (iOS, configurable), **win-back offers** for lapsed subscribers, offer codes / promo codes.
- Paywall variants and placements: RevenueCat Experiments or Firebase Remote Config.
- Attribution: Apple AdServices token → RevenueCat; Google Play Install Referrer.
- Compliance: App Store Guideline 3.1.2 subscription disclosures; Google Play subscriptions policy (clear price, trial terms, cancellation info).

---

## 12. Privacy, security, compliance

- **No account. No tracking. No ads.** No IDFA → no ATT prompt.
- Analytics/crash reporting: Firebase Crashlytics + Analytics **with consent** (GDPR/EEA consent screen on first launch in the EEA/UK). Never send IPs, MACs, device names, Wi-Fi SSIDs or TV identifiers.
- iOS `PrivacyInfo.xcprivacy` with required-reason APIs; App Privacy "nutrition label" answers in `docs/PRIVACY.md`. Google Play **Data safety** answers in the same doc. Privacy policy + terms in 5 languages (Markdown, hosted later).
- Secrets: Keychain / Android Keystore; never log tokens; redact in crash logs.
- TLS: TOFU pinning for self-signed TV certs, **only** for RFC 1918 / link-local / ULA addresses. Never disable certificate validation globally.
- **Trademarks:** no brand logos anywhere (app, icon, screenshots). App name, subtitle and icon contain no brand names. Brand names only as plain text in compatibility lists and the store description, plus a disclaimer: "{{APP_NAME}} is not affiliated with or endorsed by Samsung, LG, Roku, Google, Amazon, Sony, Vizio, Philips, Panasonic or Hisense. All trademarks belong to their owners."
- Google Play: Deceptive Behavior policy (never imply an official app); declare foreground service types (`mediaProjection`, `connectedDevice` where used) with justification.
- App Store: purpose strings for local network, microphone, speech recognition, camera; multicast entitlement justification text in `docs/REVIEW_NOTES.md`.

---

## 13. App Store / Google Play review readiness

- **Guideline 4.3 (spam) risk:** the category is saturated. Differentiate clearly: Demo TV mode, Watch/Wear apps, Control Center/Live Activity, AI assistant, macros, IR, and quality. Write the differentiation statement in `docs/REVIEW_NOTES.md`.
- **Guideline 2.1:** reviewers can't pair a real TV → review notes explain Demo TV mode, how to reach every premium screen, and include a short screen-recording script.
- `store/fastlane/metadata` for **en-US, fr-FR, es-ES, es-MX, tr, ar-SA** (App Store) and **en-US, fr-FR, es-ES, es-419, tr-TR, ar** (Play): title (≤ 30 chars), subtitle (≤ 30), keywords (≤ 100, iOS), short description (≤ 80, Play), full description (≤ 4000), promotional text, release notes. ASO keywords per language without brand names in title or subtitle.
- Automated screenshots via UI tests in Demo TV mode for all languages (iPhone 6.9", iPad 13", Android phone, 7"/10" tablet), light and dark.

---

## 14. Testing strategy

- **Unit tests** for every protocol encoder/decoder using `/shared/protocol-fixtures` (shared by both platforms so behaviour stays identical).
- **Mock TV servers** (`/tools/mock-tvs`): Samsung WS (token flow, Allow prompt simulation), LG SSAP (register + pointer socket), Roku ECP (including the Limited-mode error), Android TV v2 (TLS pairing + control), Vizio pairing, Fire TV PIN flow, DLNA renderer. CI runs integration tests against them.
- **Fuzz tests** for parsers (malformed JSON, truncated protobuf, oversized frames).
- **UI tests:** onboarding, pairing flows (mock), paywall, purchase/restore (StoreKit Testing config on iOS; Play Billing test tracks / RevenueCat sandbox), RTL.
- **Snapshot tests:** key screens × 5 languages × light/dark × Dynamic Type sizes.
- **Accessibility:** VoiceOver/TalkBack labels on every control (e.g. "Volume up"), 44pt/48dp minimum targets, contrast AA, Reduce Motion.
- **Real-device matrix:** `docs/COMPATIBILITY.md` with brand × model year × firmware × feature checkboxes, filled during manual testing.

---

## 15. Phased delivery plan

Each phase: implement → tests green on CI for both platforms → update docs → **stop and report** (what was built, how to run it, known gaps, what the human must do). Never start the next phase without confirmation.

**Phase 0 — Scaffolding**
- Monorepo layout, Xcode project + packages, Gradle modules, CI, lint (SwiftLint/swift-format, ktlint/detekt), `CLAUDE.md` (condensed rules from this prompt), `docs/PLAN.md` (task checklist for all phases), i18n and tokens generators with a few sample keys in all 5 languages, empty app shells that build and launch on both platforms.
- *Done when:* both apps build in CI, a localized "Hello" shows correctly in all 5 languages including RTL Arabic.

**Phase 1 — Core engine + free remote**
- Domain, transport, credential store, session manager, discovery (all strategies in §5 with the iOS multicast-entitlement fallback), adapters for **Samsung, LG, Roku, Android TV v2**, free remote UI, onboarding, pairing flows, troubleshooting center, Demo TV mode.
- *Done when:* each adapter passes mock integration tests, latency budget is met against the mocks, the demo mode is fully usable.

**Phase 2 — Monetization, design polish, full localization**
- RevenueCat, `EntitlementService`, paywall (with variants), remote config, analytics + consent, design system finalized (Liquid Glass / Material 3 Expressive), all strings translated into fr/es/tr/ar, RTL QA.

**Phase 3 — Premium input features**
- Keyboard, touchpad + LG pointer, voice search, app launcher with icons, channels/inputs, WOL, multi-TV + rooms, macros, sleep timer, customization, simple mode, backup/sync.

**Phase 4 — More brands**
- Fire TV (PIN; ADB fallback on Android), Vizio, Sony REST, Philips JointSpace; time-boxed spikes for Panasonic and Hisense VIDAA (ADRs).

**Phase 5 — System integrations**
- iOS widgets, Control Center controls, Live Activity/Dynamic Island, App Intents/Siri/Action Button, Apple Watch app. Android Glance widgets, QS tile, notification remote, hardware volume keys, shortcuts, Wear OS app + Tile.

**Phase 6 — Casting & mirroring**
- Local media server, DLNA, Google Cast, AirPlay picker, slideshows, PDF presentation, iOS Broadcast Extension pipeline, Android MediaProjection pipeline, browser fallback, camera-to-TV. (6b, optional: Roku/Fire TV receiver apps.)

**Phase 7 — IR mode (Android) + Apple TV control on Android (stretch)**

**Phase 8 — AI assistant** (on-device + rule-based fallback, 5 languages).

**Phase 9 — Hardening**
- Performance profiling (Instruments / Android Studio profilers, Baseline Profiles), battery, memory (especially the broadcast extension), accessibility audit, security review (credential handling, TLS pinning scope), crash-free target ≥ 99.8% in beta.

**Phase 10 — Store readiness**
- fastlane metadata in all languages, automated screenshots, review notes, privacy docs, open-source licenses screen, final compliance checklists for App Store and Google Play.

---

## 16. Human action items (Claude Code: list these in your reports, don't try to do them)

1. **Day 1:** request the iOS **Multicast Networking entitlement** from Apple (justification: SSDP/UPnP discovery of DLNA renderers and Roku ECP devices, plus Wake-on-LAN broadcast). It can take time or be denied; the app must already work without it.
2. Create App IDs for the app and every extension (widgets, broadcast, watch), App Group, Keychain group; enable capabilities (App Groups, Keychain Sharing, multicast once granted, Push not needed).
3. Create products in App Store Connect and Play Console; set up RevenueCat projects, entitlements and offerings.
4. Create Firebase projects (iOS + Android), Cast developer registration (for the custom receiver, Phase 6).
5. Trademark search for the final `{{APP_NAME}}`.
6. Host the privacy policy and terms (5 languages).
7. Real-device testing on as many TV brands and model years as possible; fill in `docs/COMPATIBILITY.md`.

---

## 17. Start now

Read this whole file. Then:
1. Write `CLAUDE.md` (≤ 150 lines) with the rules from §1, §4, §10 and §12 condensed for day-to-day work.
2. Write `docs/PLAN.md` with a checkbox list for every phase and task above.
3. Execute **Phase 0 only**, then stop and report.
