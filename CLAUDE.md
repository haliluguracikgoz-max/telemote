# Telemote: universal smart TV remote (iOS, then Android)

Telemote (working name; trademark search pending) is a premium native smart-TV remote.
- Master spec: `TV_Remote_Claude_Code_Prompt.md` ("the spec"). The product owner's amendments in
  `docs/adr/0001-scope-amendments.md` override it wherever they differ.
- Task checklist: `docs/PLAN.md`. Tick a box only when the work is done and verified.
- Talk to the user in Turkish. Code, comments, docs and commit messages are in English.
- Effort (owner, 2026-12-21): every session works at extra-high effort (`xhigh`), and so does every
  agent it starts: pass `effort: "xhigh"` to the Agent tool, to `start_session` and to workflow agents.

## Product owner decisions (2026-12-13), overriding the spec (ADR 0001, ADR 0002, ADR 0003)
1. **iOS first** (Track A, phases 0-10), then Android (Track B, started 2026-12-16: decision 11).
2. **Login is required at first launch:** email -> 6-digit code sent with **Resend** -> signed in.
   App Review uses a demo email + fixed code (server config). In-app account deletion is mandatory.
3. **Railway hosts everything server-side** (`backend/`, Fastify + Postgres): auth, remote config,
   per-brand kill switches, paywall placement, consented analytics, diagnostics. **No Firebase.**
4. **RevenueCat** for purchases (entitlement `premium`); RevenueCat app user id = backend user id.
5. Name **Telemote**; App Store name "Telemote - Universal TV Remote" (the colon variant was already
   taken in App Store Connect); the icon is a TV remote.
6. After each phase: a short report to the user, then continue. Stop only for what needs the human.
7. **Pricing (ADR 0002):** one auto-renewable annual subscription, 3.99 USD, renews every year. The
   first 24 hours after the first login are free (server-enforced), once per email address: deleting
   the account does not give a new free day (ADR 0003: a keyed email hash and the old end are kept 12
   months). After that, purchase is required (hard paywall; sign out, account deletion and legal links
   stay reachable). No free tier.
8. **All work is recorded on GitHub** (`haliluguracikgoz-max/telemote`): one issue per work stream,
   commits reference it (`Refs #N`, final `Closes #N`), milestones per phase.
9. **The repository is public until the whole project (iOS and Android) is complete**, so GitHub
   Actions is free; then it becomes private again. Everything pushed (code, issues, CI logs,
   artifacts) is world-readable: never commit secrets, personal data or real user data. Secret
   scanning and push protection are on; commits use the GitHub noreply email.
10. **Pair once (all brands):** a TV is paired once and stays paired until the user removes it in the
    app. The app never asks for the TV's approval or a pairing code again on its own, never deletes a
    TV's secrets itself, and reconnects silently (on foreground within 2 s, after drops with backoff).
    Only an explicit refusal by the TV (after a TV reset, or removal in the TV's own settings) means
    pairing is lost (#21).
11. **Android (ADR 0005, 2026-12-16):** the Android app is built now, at parity with iOS 0.1.0, in
    `android/` (Kotlin, Compose, Gradle). Google Play: package `app.telemote`, internal testing first
    (tester list `telemote`, owner only), one annual subscription at 3.99 USD through RevenueCat.

## Ownership map
Each session edits only its own paths; anything else is requested through the CEO (main) session.

| Owner | Paths |
| --- | --- |
| CEO (main session) | root files, `CLAUDE.md`, `docs/{PLAN,ARCHITECTURE,PROTOCOLS,REVIEW_NOTES}.md`, `docs/adr/**`, `.github/workflows/{ci,ios,ios-release,macos-packages,app-icon,app-store,store-screenshots,android}.yml`, Android build files (`android/{settings.gradle.kts,build.gradle.kts,gradle.properties,gradle/**,gradlew*,gw.ps1,README.md,legal/**}`, the versioning and signing block of `android/app/build.gradle.kts`), the Android contracts (below), the Play Console app, `tools/{ci,appstore,play}/**`, `tools/{i18n-gen,tokens-gen}/**`, `store/**`, `shared/i18n/strings.json`, `ios/Telemote.xcodeproj/**`, `ios/Config/**`, `ios/scripts/**`, `ios/.swiftlint.yml`, `ios/.swift-format`, every `ios/Packages/*/Package.swift`, the contracts (below), `THIRD_PARTY_NOTICES.md` |
| backend | `backend/**`, `docs/API.md`, `.github/workflows/backend.yml`, the Railway project `telemote` (except the service `web`) |
| brand `<b>` (samsung, lg, roku, androidtv, ...) | `docs/protocols/<b>.md`, `shared/protocol-fixtures/<b>/**`, `tools/mock-tvs/<b>/**`, `ios/Packages/Protocols/{Sources,Tests}/<Target>{,Tests}/**`; Android: `android/protocols/<b>/**` |
| core | `ios/Packages/RemoteCore/**` and `ios/Packages/Protocols/{Sources,Tests}/ProtocolSupport{,Tests}/**`, except contracts and manifests; Android: `android/core/**` (not the contracts), `android/core-android/**`, `android/protocols/support/**` (not `AdapterDependencies.kt`). |
| transport | `ios/Packages/Transport/**` (including `TransportTesting`), except contracts and the manifest; Android: `android/transport/**` (not the contracts), `android/transport-android/**`, `android/transport-testing/**`. |
| discovery | `ios/Packages/Discovery/**` except the manifest; Android: `android/discovery/**`. |
| paywall | `ios/Packages/Entitlements/**` (not the manifest), `ios/App/Features/Paywall/**`, `shared/i18n/features/paywall.json`; Android: `android/entitlements/**`, `android/features/paywall/**`. |
| auth | `ios/Packages/BackendClient/**`, Features targets `AuthFeature` + `SettingsFeature`, `ios/App/Features/{Auth,Settings}/**`, `shared/i18n/features/{auth,settings}.json`; Android: `android/backend/**`, `android/features/auth/**` (sign-in, settings, consent). |
| onboarding | Features target `OnboardingFeature`, `ios/App/Features/{Onboarding,Discovery}/**`, `shared/i18n/features/{onboarding,discovery}.json`; Android: `android/features/onboarding/**` (onboarding, local-network permission, discovery list). |
| pairing | Features target `PairingFeature`, `ios/App/Features/{Pairing,Troubleshooting}/**`, `shared/i18n/features/{pairing,troubleshooting}.json`; Android: `android/features/pairing/**` (pairing, troubleshooting). |
| remote | Features target `RemoteFeature`, Protocols target `DemoTV`, `ios/Packages/DesignSystem/**` (not `Generated/`), `shared/design-tokens/**`, `ios/App/Features/{Remote,DemoTV}/**`, `shared/i18n/features/{remote,demo}.json`; Android: `android/features/remote/**`, `android/designsystem/**` (not `generated/`), `android/protocols/demotv/**`. |
| app (integration) | `ios/App/TelemoteApp.swift`, `ios/App/{AppRoot,Platform}/**`, `ios/App/Features/Hello/**`, `ios/AppTests/**`, `ios/AppUITests/**`, `shared/i18n/features/app.json`; Android: `android/app/**` (not the CEO block of its build file), `android/app/src/test/**` screenshots. |
| design | `design/**`, `ios/App/Resources/Assets.xcassets/AppIcon.appiconset/**`, `ios/App/Resources/AppIcon.icon/**` |
| website | `website/**`, `.github/workflows/website.yml`, the Railway service `web` (the site at https://www.telemote.help) |

"Features target `X`" means `ios/Packages/Features/{Sources,Tests}/X{,Tests}/**`. Contracts (CEO-owned, change
them through the CEO): RemoteCore `Identity`, `TVDevice`, `RemoteKey`, `Command`, `Credentials`, `TVController`,
`Timing`; Transport `Connections`, `HostAddress`, `Timing`; ProtocolSupport `AdapterDependencies`. Their Kotlin
twins are contracts too: `android/core/src/main/kotlin/app/telemote/core/{Bytes,Identity,TVDevice,RemoteKey,Command,Credentials,TVController,Timing}.kt`,
`android/transport/src/main/kotlin/app/telemote/transport/{Connections,HostAddress,Timing}.kt`,
`android/protocols/support/src/main/kotlin/app/telemote/protocols/support/AdapterDependencies.kt`. In Track B the
feature JSON files belong to the session that owns the feature on both platforms (same rows as above).

Generated files (`ios/App/Generated/**`, `ios/App/Resources/*.xcstrings`,
`ios/Packages/DesignSystem/Sources/DesignSystem/Generated/**`, `android/l10n/src/main/res/**`,
`android/designsystem/src/main/kotlin/app/telemote/designsystem/generated/**`) are never edited by hand: change the
JSON source and rerun the generator (output is deterministic). Each feature JSON produces its own
`<Feature>.xcstrings` and `L10n+<Feature>.swift`; commit only the generated files of your own sources.
Git: stage explicit paths only (`git add <paths>`), never `git add -A` / `git add .`. Commit or push
only if your brief says so. Never rewrite history on `main`.

## Non-negotiable rules (spec §1)
- Native: Swift 6 language mode (strict concurrency) + SwiftUI. No cross-platform UI framework.
- Capability-driven UI: show a control only if the active TV supports it; never disabled-and-broken.
- Latency: tap -> socket write < 30 ms; reconnect after foreground < 2 s; cold start -> remote < 1 s.
- Haptic + visual press state on every press; error haptic + inline toast when a command fails.
- No fake buttons, placeholder screens or "coming soon": a feature works end to end or is hidden.
- Every user-facing string comes from the generator (see Localization). No hard-coded UI strings.
- Defensive, fuzz-tested parsing. No force unwraps (`!`, `try!`, `as!`) in production Swift.
- Verify protocols against current reference implementations; record findings + links in `docs/protocols/`.
- Licenses: MIT, Apache-2.0, BSD, ISC, zlib only. No GPL/LGPL/AGPL code or data. Attribution goes in
  `THIRD_PARTY_NOTICES.md` (iOS) or `android/legal/THIRD_PARTY_NOTICES.md` (Android), via the CEO, and the
  in-app licenses screen. Exception: the Google Play Billing Library and Google Play services that RevenueCat
  needs on Android (Google's SDK license, ADR 0005).
- Ask (CEO -> user) before adding a dependency that is not listed below.
- Conventional Commits, small and reviewable. Tests green before a phase is called done.

## Android architecture (ADR 0005)
- `android/`: Gradle 9.9, AGP 9.5 (built-in Kotlin 2.5), Jetpack Compose + Material 3, compileSdk 37.2,
  targetSdk 37, minSdk 26, Java 17 bytecode. Modules mirror the iOS packages (`android/README.md`): JVM modules
  (`:core`, `:transport`, `:protocols:*`) have no Android dependency and test with JUnit Jupiter; Android modules
  test with Robolectric + Compose UI test. Manual DI (composition root in `:app`), no Hilt.
- Allowed Android dependencies: RevenueCat `purchases-android`, OkHttp, kotlinx.serialization, kotlinx-coroutines,
  protobuf-javalite (+ Gradle plugin), DataStore, Tink, AndroidX (core, appcompat, activity, lifecycle,
  navigation, profileinstaller) and Compose; BouncyCastle `bcpkix` only if needed. Tests: JUnit Jupiter, JUnit 4,
  Robolectric, Compose UI test, Roborazzi, Turbine, OkHttp mockwebserver3/okhttp-tls. Versions only in
  `android/gradle/libs.versions.toml` (CEO). Play In-App Review waits for the owner's approval.
- Secrets: Android Keystore (+ Tink AEAD in DataStore); `allowBackup="false"`. No Firebase, no ads id.

## iOS architecture (spec §4)
- `ios/Telemote.xcodeproj`: app target `Telemote` (folder `ios/App/` is a synchronized group: add files
  on disk, no project edits needed), `TelemoteTests` (Swift Testing, `ios/AppTests/`),
  `TelemoteUITests` (XCUITest, `ios/AppUITests/`). Shared scheme `Telemote`.
- Local packages in `ios/Packages/`: `RemoteCore` (domain, capabilities, command engine, no UI),
  `Transport` (WebSocket/TLS/HTTP/UDP, TOFU pinning), `Discovery` (Bonjour, SSDP, unicast probe,
  manual IP), `Protocols` (one target per brand + `DemoTV`), `Casting`, `Entitlements` (RevenueCat
  wrapper, paywall logic), `BackendClient` (Railway API: auth, config, analytics), `DesignSystem`
  (tokens, components, haptics), `AIAssistant`, `Features` (one target per feature: view models and
  state machines, Foundation + Observation only, tested on Linux; SwiftUI views stay in the app).
  Details: `docs/ARCHITECTURE.md`.
- Layers: Domain -> Transport -> protocol adapters (`TVController`) -> session manager -> credential
  store (Keychain, shared access group) -> features (MVVM / unidirectional state, `@Observable`).
- Keep pure logic platform-independent (Foundation only) so packages build and test on Linux CI.
  Apple-only code (`Network`, `Security`, `CryptoKit`, `SwiftUI`, `UIKit`) sits behind `#if canImport(...)`.
- Toolchain: Xcode 27 (CI image `xcode-27`, Xcode 27.2), iOS SDK >= 26, deployment iOS 18.0,
  watchOS 11. Liquid Glass on iOS 26+, graceful fallback on 18-25. `swift-tools-version: 6.2`.
- Allowed iOS dependencies: RevenueCat `purchases-ios`, SwiftProtobuf, Google Cast iOS SDK (Phase 6).
  Write our own local HTTP server on `NWListener`. Tests: Swift Testing / XCTest / XCUITest.
- Allowed backend dependencies (backend session): fastify, @fastify/rate-limit, drizzle-orm,
  drizzle-kit, pg, zod, resend, jose, tsup, tsx, vitest, typescript, @types/*, and pglite or pg-mem
  for tests. Mock TVs and tools: Node >= 22 or Python 3 standard library, no runtime dependencies.

## Localization (spec §10)
- Languages: en (base), fr, es, tr, ar. Sources: `shared/i18n/strings.json` (common) and
  `shared/i18n/features/<feature>.json` (one file per feature). Run `python tools/i18n-gen/i18n_gen.py`
  to regenerate `Localizable.xcstrings`, `InfoPlist.xcstrings` and the typed accessors in
  `ios/App/Generated/L10n.swift`. UI code uses `L10n.<Group>.<name>` only;
  `Text(verbatim:)` only for non-language data (IP addresses, codes, numbers from a TV).
- Every key: English text, a translator comment, all 5 languages, native-level (never literal).
  Arabic: Modern Standard Arabic. Spanish: neutral. Turkish: correct letters and locale-aware casing.
  French: U+202F before `! ? ;` and U+00A0 before `:`. Never concatenate numbers into strings: use
  placeholders `{name}` and full CLDR plural categories (ar: zero/one/two/few/many/other).
- RTL: the UI mirrors, EXCEPT controls with physical or temporal direction (D-pad, touchpad gestures,
  media transport, seek bars, number pad, keyboard arrows): wrap them in `.physicalDirection()` (LTR).
- Never put the app name inside a string; pass it as an argument when needed.

## Privacy and security (spec §12, amended)
- The account is an email address only. No tracking, no ads, no IDFA/ATT. Analytics and diagnostics
  go to our backend only with consent (asked in every storefront, off until the user agrees;
  ADR 0004) and never contain IPs, MACs, device names, SSIDs or TV ids.
- Never log tokens, codes or email addresses; redact them in diagnostics and crash data.
- Secrets: Keychain on iOS; Railway variables on the server. Never commit secrets, and never type an
  API key or token anywhere yourself: the user sets them.
- TLS: TOFU pinning for self-signed TV certificates ONLY for RFC 1918 / link-local / ULA addresses.
- Trademarks: no brand logos anywhere; brand names only as plain text in compatibility lists and
  store text, with the non-affiliation disclaimer from spec §12.

## Commands
- Strings: `python tools/i18n-gen/i18n_gen.py` (CI runs `--check`). Tokens: `python tools/tokens-gen/tokens_gen.py`.
- Tool tests: `python -m unittest discover -s tools -p "test_*.py"`.
- Swift packages (CI only): `swift test --package-path ios/Packages/<Name>`; `ci.yml` also runs
  SwiftLint (`ios/.swiftlint.yml`) and swift-format (`ios/.swift-format`; on a diff it uploads the
  `swift-format-patch` artifact: `git apply swift-format.patch`).
- App (CI only): `.github/workflows/ios.yml` runs `xcodebuild test -scheme Telemote` on a simulator
  only for a manual run or when the newest pushed commit message contains `[ios]` (`[ios-build]`:
  compile only; `[snapshots]`: the tests plus the snapshot comparison, #26). Only the CEO and the
  app session put these tags in commit messages.
- Apple package tests (CI only): `.github/workflows/macos-packages.yml` builds and tests Transport,
  Protocols and Discovery on macOS with `TELEMOTE_INTEGRATION=1` (Network.framework code, mock TV
  integration tests) on every push that touches them, RemoteCore, `tools/mock-tvs` or
  `shared/protocol-fixtures`.
- CI helpers: `tools/ci/changes.py` picks the checks and packages (changes since the last green run);
  after a push, `python tools/ci/ci_wait.py` waits for the run that checks HEAD and prints its errors
  (`--workflow macos-packages.yml` for the Apple package tests).
- Google Play (#46): listing texts in `store/play/listings`, checked by `python tools/play/play_store.py check`;
  settings and Data safety answers in `store/play/README.md`; signed bundle: `tools/play/build-release.ps1`.
- App Store listing (#30): store text in `store/fastlane/metadata` (fastlane deliver layout), checked by
  `python tools/appstore/asc.py check`; `.github/workflows/app-store.yml` audits App Store Connect, syncs the
  text and settings and uploads the screenshots that `store-screenshots.yml` composes (manual runs only).
- Backend: `cd backend && pnpm install && pnpm test` (details in `backend/README.md`).
- Website (`website/`, https://www.telemote.help): Node >= 22 standard library, no dependencies; build and
  test commands in `website/README.md`; CI `.github/workflows/website.yml`.
- Mock TVs: `node tools/mock-tvs/<brand>/server.mjs` (details in each README).
- Android: `& android/gw.ps1 -Tag <session> :<module>:test` from the PowerShell tool (own build folders per
  session; `android/README.md`). CI: `.github/workflows/android.yml` (Linux: build, unit + Robolectric tests, mock
  TV integration tests, lint); `python tools/ci/ci_wait.py --workflow android.yml`.

## Working from Windows
This machine has no Xcode and no Swift toolchain: Swift is compiled only in GitHub Actions. Android builds
locally (JDK 21 from Android Studio, SDK in `%LOCALAPPDATA%\Android\Sdk`) and in `android.yml`.
Actions minutes are free while the repo is public (decision 9), but runners are shared: at most 5
macOS jobs run at a time across the whole account. Push coherent, self-reviewed pieces, not every
small fix; pushes to main coalesce into one `ci.yml` run. Get Linux CI green first, then batch app
changes into one `[ios]` push (no daily limit). Write Swift carefully and keep Linux-buildable code
free of Apple-only imports. Repo: `haliluguracikgoz-max/telemote` (public until the project is done).
