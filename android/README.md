# Telemote for Android

The Android app (Track B). Decisions: `docs/adr/0005-android-app.md`. Rules that apply to both
platforms (privacy, strings, capability-driven UI, latency, licences): `CLAUDE.md`. Module owners:
the ownership map in `CLAUDE.md`.

## Building on the owner's Windows machine

Use the PowerShell tool, not Bash: the Bash sandbox blocks the loopback socket Gradle needs.

```powershell
& "<repo>\android\gw.ps1" -Tag <session> :protocols:samsung:test
& "<repo>\android\gw.ps1" -Tag <session> :features:remote:testDebugUnitTest :features:remote:lintDebug
```

- `-Tag <session>` (your session name, e.g. `samsung`) gives your builds their own `build-<tag>/`
  folders, Gradle project cache and Kotlin cache. Sessions share one checkout, and without a tag
  their builds would block or overwrite each other.
- Build and test **only your own modules** (`:<module>:test`, `:<module>:testDebugUnitTest`,
  `:<module>:lintDebug`). `assembleDebug` of the whole project is the app session's and CI's job.
- The script uses Android Studio's JDK 21 when `JAVA_HOME` is stale. The SDK lives under
  `%LOCALAPPDATA%\Android\Sdk` and includes platform 37.2.
- Memory: 31 GB are shared by every session. Never raise the heap. Never start a build in the
  background and then start another one.
- An emulator is available (`Medium_Phone_API_36.1`). Only the app session starts it, for manual
  checks and screenshots.

CI: `.github/workflows/android.yml` runs on Linux for every push that touches `android/**`,
`shared/**` or `tools/mock-tvs/**`. It runs `assembleDebug test lintDebug`, then the mock TV
integration tests with `TELEMOTE_INTEGRATION=1`. To wait for the run of your commit:
`python tools/ci/ci_wait.py --workflow android.yml`.

### Checking a release build before a Play upload

R8 problems show only in minified, non-debuggable builds, and often on one path only: the crash fixed in
`fac9d05` came on the first TV list after onboarding on a fresh install, never on a relaunch. Unit tests and CI
build debug only. So, at the commit to ship:

- The app session, in a private clone, gives the `debug` build type the release settings (minify and resource
  shrinking on, `isDebuggable = false`, the release ProGuard files) and replays the fresh flow on the emulator
  several times: uninstall, install, Get Started, Don't Share, TV list. The debug build's local account
  (`DebugTelemoteApplication`) skips sign-in: install a debuggable build first, create the marker with `run-as`,
  then `adb install -r` the minified build (same debug signature, so the data stays).
- The CEO builds the signed bundle with `tools/play/build-release.ps1 -VersionCode <n> -UniversalApk` and
  installs the universal APK on a clean emulator. It must open to sign-in with `adb logcat -b crash` empty; a
  release build cannot get past sign-in without a real address.
- Map crash frames with the build's `mapping.txt` (skip its `#` lines).

## Modules

| Module | Kind | What |
| --- | --- | --- |
| `:core` | JVM | Domain contracts (CEO), command engine, session manager, saved-TV model |
| `:core-android` | Android | Keystore + Tink credential store, DataStore persistence, lifecycle |
| `:transport` | JVM | Transport contracts (CEO) and implementations: OkHttp WebSocket and HTTP, TCP/TLS sockets with TOFU, UDP |
| `:transport-android` | Android | Keystore client identities, multicast lock, Wi-Fi network binding |
| `:transport-testing` | JVM | Fakes that replay `shared/protocol-fixtures` |
| `:discovery` | Android | NSD (mDNS), SSDP, unicast probe, manual IP |
| `:protocols:support` | JVM | `AdapterDependencies` + `TVAdapter` (CEO), shared adapter helpers |
| `:protocols:samsung`, `:lg`, `:roku`, `:androidtv` | JVM | Brand adapters |
| `:protocols:demotv` | JVM | Demo TV |
| `:backend` | Android | Railway API client (`docs/API.md`), token store |
| `:entitlements` | Android | Access policy (24 h window, server clock), RevenueCat |
| `:designsystem` | Android | Compose theme from `generated/Tokens.kt`, components, haptics |
| `:l10n` | Android | Generated string resources only (`app.telemote.l10n.R`) |
| `:features:auth` | Android | Sign-in, settings, account deletion, language, consent |
| `:features:onboarding` | Android | First run, local-network permission, discovery list, manual IP |
| `:features:pairing` | Android | Pairing flows, troubleshooting center |
| `:features:remote` | Android | Remote screen, keyboard, app/input lists, Demo TV entry |
| `:features:paywall` | Android | Paywall, plan status |
| `:app` | Application | Composition root (manual DI), navigation, platform glue, screenshots |

Dependencies point down the table and never up. JVM modules never depend on Android modules.
Feature modules never depend on each other: `:app` wires them together.

Module `build.gradle.kts` files belong to the module's owner. `gradle/libs.versions.toml`,
`settings.gradle.kts`, the root build, `gradle.properties`, the wrapper and `gw.ps1` belong to the
CEO. A library that is not in the catalog needs the owner's approval (ADR 0005 §8): ask the CEO.

## Porting from iOS

The iOS code is the specification. Port behaviour, edge cases and tests, not syntax:

- The Swift contract types have Kotlin twins with the same serial names. JSON written by one
  platform decodes on the other.
- Swift `actor` becomes a class that guards its state with a `Mutex` or a single-threaded
  dispatcher, and publishes it through `StateFlow`. `AsyncStream` becomes `Flow`.
- Time comes from the injected `CoroutineDispatcher` (tests: `StandardTestDispatcher`, virtual
  time) and `TimeSource`. Never call `System.currentTimeMillis()` in logic.
- Every iOS test file has an Android counterpart covering the same cases, including the fuzz tests
  on parsers. Keep fuzz loops linear and suspend (`yield()`) in long loops.
- Lessons already paid for on iOS also apply here:
  - Pair once, reconnect silently (decision 10, #21).
  - Samsung token answers can be slow.
  - Discovery keeps searching for 5 minutes (#28).
  - Configure RevenueCat only after sign-in and never call `logOut()`.
  - Hide what the TV does not support.

## Kotlin rules

- No `!!`, no `lateinit` for state, no `GlobalScope`, no `runBlocking` outside tests.
- No `Thread.sleep` anywhere.
- Parse defensively: every decoder accepts garbage without throwing anything but the documented
  error.
- `Dispatchers.Main` is used only in ViewModels and UI. Network and disk work runs on the
  injected dispatcher.
- Never log tokens, codes, email addresses, IP or MAC addresses, TV names or TV ids. Use
  `android.util.Log` only behind `BuildConfig.DEBUG`, and only with static text.
- Production code only uses libraries in the catalog. Test-only libraries also come from the
  catalog.

## UI rules (Compose, Material 3)

- **Strings.** Every visible or spoken string comes from `app.telemote.l10n.R`.
  - Use `stringResource(R.string.remote_key_power)`, and `pluralStringResource(...)` for plurals.
  - Arguments go in the order the comment in `values/strings_<feature>.xml` lists.
  - To add or change a string, edit `shared/i18n/features/<feature>.json` (all 5 languages, native
    quality, the rules in `CLAUDE.md`), then run `python tools/i18n-gen/i18n_gen.py`. Commit the
    JSON with every file it regenerates, the iOS ones included.
  - Texts that only fit Android (Settings paths, permission names, Google Play) get their own keys
    named `<feature>.android_<name>`. iOS wording such as "iPhone", "App Store" or iOS Settings
    paths must never appear on Android.
- **Design.** Colors, spacing, radii, sizes, type roles, motion and haptics come from
  `app.telemote.designsystem.generated.Tokens` through `:designsystem`. There are no hard-coded
  colors or dp values in feature code, except where a value is genuinely local to one layout.
- **RTL.** The UI mirrors. Controls with a physical or temporal direction stay left-to-right: the
  D-pad, the touchpad, media transport, seek bars, the number pad and keyboard arrows. Use
  `:designsystem`'s `PhysicalDirection { }` wrapper.
- **Press feedback.** Every button gives haptic and visual press feedback. A failed command gives
  error haptics plus an inline message.
- **Touch targets** are at least 48 dp.
- **Accessibility.** Every control has a TalkBack label from the strings, and decorative images
  have `contentDescription = null`.
- **Capabilities.** Show a control only if the active TV supports it. No disabled-and-broken
  controls, no "coming soon".
- **Tests.**
  - ViewModels: state machine tests with JUnit 4 and Turbine.
  - Screens: Robolectric with `androidx.compose.ui.test.junit4.v2.createComposeRule`. The v1
    `createComposeRule` is deprecated.
  - Locales: test with `@Config(qualifiers = "ar")` (RTL) and `"tr"`.

## Licenses, permissions and privacy

- **Notices.** The Android app's open-source notices are `android/legal/THIRD_PARTY_NOTICES.md` (CEO).
  - `:app` serves the `android/legal` folder as an asset folder.
  - The licenses screen in Settings shows the file. It uses the same Markdown format as the iOS one: `##`
    sections, list items and fenced license texts.
  - Before each Play upload, the CEO checks the file against
    `& android/gw.ps1 -Tag release :app:dependencies --configuration releaseRuntimeClasspath`.
  - A new runtime library needs the owner's approval and a notice here.
- **No advertising ID.** Telemote never reads the advertising ID.
  - `android/app/src/main/AndroidManifest.xml` removes `com.google.android.gms.permission.AD_ID` with
    `tools:node="remove"`, in case a library adds it.
  - The code never calls RevenueCat's `collectDeviceIdentifiers()`.
- **Permissions.** The release manifest asks only for what the app uses:
  - `INTERNET`
  - `ACCESS_NETWORK_STATE`
  - `ACCESS_WIFI_STATE` and `CHANGE_WIFI_MULTICAST_STATE`, for discovery (a multicast lock only while
    scanning)
  - `ACCESS_LOCAL_NETWORK`: Android 17's local network protection, asked for at runtime after the app's
    own explainer (ADR 0005), as on iOS
  - `com.android.vending.BILLING`, which RevenueCat adds

  The app does not ask for `NEARBY_WIFI_DEVICES` or any location permission: its discovery (NSD, SSDP,
  unicast probe) needs neither.

  Every permission matches `store/play/README.md` (Data safety).

## Committing

Follow `CLAUDE.md`:

- Stage explicit paths in one command:
  `git add <paths> && git commit -F - -- <paths>`.
- Use Conventional Commits with `Refs #N` (your work-stream issue).
- Never commit `build-*/`, `.gradle-*/`, `.kotlin*/`, keystores or anything secret.
- Push when your brief says so, then wait for `android.yml`.
