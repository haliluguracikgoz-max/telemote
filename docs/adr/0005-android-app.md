# ADR 0005: The Android app (Track B)

- Status: accepted
- Date: 2026-12-16
- Amends: `TV_Remote_Claude_Code_Prompt.md` §3-§4 (Android parts), ADR 0001 decision 1 (Track B starts)

## Context

iOS 0.1.0 (build 9) is in App Review. On 2026-12-16 the product owner asked for the Android version
of the app as it shipped on iOS, complete. The owner also asked for an internal test track that only
they are on, and for every Google Play setting: store listing, ASO, prices and currencies.

## Decisions

1. **Scope: parity with iOS 0.1.0.** This covers:
   - Email-code sign-in at first launch.
   - The server-enforced 24 h free window, then a hard paywall: one annual subscription, 3.99 USD,
     entitlement `premium` (ADR 0002, ADR 0003).
   - Discovery: NSD/mDNS, SSDP, unicast probe and manual IP.
   - The Samsung, LG, Roku and Android TV v2 adapters, with persistent pairing (decision 10).
   - Pairing flows and the troubleshooting center.
   - The capability-driven remote and the Demo TV.
   - Settings: account, sign out, account deletion, language, about, licenses, plan status, managing
     the subscription and rating the app.
   - Kill switches and the minimum version.
   - Consent and analytics as built on iOS (ADR 0004).
   - Five languages with RTL.
   - Store screenshots.

   Out of scope here: plan items B3-B8 (keyboard, widgets, casting, IR, AI and more). They follow
   their iOS counterparts.
2. **Toolchain.**
   - Build tools: Kotlin 2.5, AGP 9.5 (built-in Kotlin), Gradle 9.9. The build runs on JDK 21 and
     produces Java 17 bytecode.
   - SDK levels: compileSdk 37.2 (Android 17 QPR2; the current Compose needs 37.1 or later),
     targetSdk 37, minSdk 26 (Android 8.0).
   - UI: Jetpack Compose (BOM 2026.12) with Material 3, using the Expressive components where they
     fit our design tokens.
   - State: coroutines and `StateFlow`, with one `ViewModel` per screen.
   - Versions live in `android/gradle/libs.versions.toml`.
3. **Android 17 local network access.** With targetSdk 37, the app declares
   `ACCESS_LOCAL_NETWORK` and asks for it at runtime after our own explainer screen, as the iOS
   explainer does. If the user denies it, the app shows a path back to the system settings. It
   holds a `WifiManager.MulticastLock` only while scanning.
4. **Modules** (`android/`). Owners are listed in the CLAUDE.md ownership map.

   | Module | Type | Contents |
   | --- | --- | --- |
   | `:core` | JVM | Domain model, command engine, session manager. Contracts as on iOS. |
   | `:core-android` | Android | Keystore + Tink credential store, saved TVs (DataStore), lifecycle hooks |
   | `:transport` | JVM | Transport contracts. OkHttp WebSocket, TLS sockets, HTTP and UDP. |
   | `:transport-android` | Android | Keystore client identities, multicast lock, Wi-Fi network binding |
   | `:transport-testing` | JVM | Fakes that replay `shared/protocol-fixtures` |
   | `:discovery` | Android | NSD, SSDP, unicast probe, manual IP, de-duplication |
   | `:protocols:support` | JVM | `AdapterDependencies`, shared adapter helpers |
   | `:protocols:{samsung,lg,roku,androidtv}` | JVM | One brand adapter each |
   | `:protocols:demotv` | JVM | The Demo TV |
   | `:backend` | Android | Backend client and the encrypted token store |
   | `:entitlements` | Android | Access policy, server clock, offline cache, RevenueCat |
   | `:designsystem` | Android | Theme from the generated tokens, components, haptics |
   | `:l10n` | Android | Generated string resources only |
   | `:features:{auth,onboarding,pairing,remote,paywall}` | Android | ViewModels and Compose screens |
   | `:app` | Application | Composition root, navigation, platform glue |

   - JVM modules have no Android dependency, so the adapters run against the mock TVs in plain JVM
     tests, as the Swift packages do on Linux.
   - The contracts are ported 1:1 from Swift and owned by the CEO:
     - `:core`: `Bytes`, `Identity`, `TVDevice`, `RemoteKey`, `Command`, `Credentials`,
       `TVController` and `Timing`.
     - `:transport`: `Connections`, `HostAddress` and `Timing`.
     - `:protocols:support`: `AdapterDependencies`.
   - Names follow Kotlin conventions. `HTTPClient` becomes `HttpClient`, `MACAddress` becomes
     `MacAddress`, `DeviceID` becomes `DeviceId`, and `TOFU` becomes `Tofu`.
   - Enum entries are PascalCase, and their serial names are the iOS raw values.
   - Field names in stored JSON follow the Kotlin names (`lastSeenEpochMillis`, `hardwareIds`,
     `pinnedCertificateSha256`), so the files differ from iOS. Saved TVs and credentials never leave
     the device (no backup, no sync, and the backend never sees TV ids), so nothing reads both formats.
     Decoding ignores unknown keys, and the stored list carries a format version.
   - Swift actors become thread-safe classes, and `AsyncStream` state becomes `StateFlow`.
   - The Swift `Clock` becomes a `CoroutineDispatcher` plus a `TimeSource`, so tests run on virtual
     time.
5. **Dependency injection: no Hilt.** A manual composition root in `:app` mirrors the iOS
   `AppRoot`, and ViewModels are created with `viewModelFactory`. Reasons:
   - The 22 modules are built by parallel sessions on one machine.
   - Annotation processing (KSP) would slow every build and adds a failure mode.
   - The spec lists Hilt as allowed, not required.
6. **Secrets stay in the Android Keystore.**
   - TV credentials and backend tokens are encrypted with Tink AEAD, under a key wrapped by an
     Android Keystore master key, and stored in DataStore.
   - Android TV client certificates use RSA-2048 Keystore keys with self-signed certificates. The
     private key is never exported.
   - Backup excludes every secret: `allowBackup="false"`, the same as iOS's this-device-only
     Keychain items.
   - No Firebase (ADR 0001).
7. **Purchases go through RevenueCat `purchases-android`**, which uses Play Billing.
   - Same RevenueCat project as iOS, entitlement `premium`, offering `default`.
   - The app user id is the backend user id.
   - The app configures RevenueCat only after sign-in and never calls `logOut()`. On iOS, an
     anonymous configure before sign-in and `logOut()` both left orphan customers (PLAN, Phase 2).
   - Play product: subscription `app.telemote.premium.annual` with the auto-renewing base plan
     `annual` (1 year). RevenueCat puts it in the `$rc_annual` package next to the App Store product.
   - Base price 3.99 USD. Play converts it to every local currency and rounds it to local price
     conventions.
   - No free trial: the 24 h window is the server's.
   - No grace period, following ADR 0002 decision 6. Account hold is allowed, because it gives no
     access.
8. **Allowed Android dependencies.** The owner must be asked before anything else is added.
   - **From the spec:**
     - `purchases-android`
     - OkHttp
     - kotlinx.serialization
     - protobuf-javalite with the protobuf Gradle plugin
     - BouncyCastle `bcpkix`, only if the Keystore cannot produce a certificate
     - DataStore
     - Tink (spec §4.5)
     - AndroidX and Compose
   - **Plus:**
     - kotlinx-coroutines
     - AndroidX core, appcompat (per-app languages before Android 13), activity, lifecycle,
       navigation and profileinstaller
   - **Tests only:**
     - JUnit Jupiter 6 in JVM modules.
     - JUnit 4, Robolectric, Compose UI test and Roborazzi in Android modules. JUnit is EPL and is
       not shipped.
     - Turbine, OkHttp `mockwebserver3` and `okhttp-tls`.
   - **Comes with RevenueCat:**
     - The Google Play Billing Library.
     - Google Play services: ads identifier, Block Store, and their base libraries.

     These are under Google's Android SDK license, not an open-source license. Google Play's payments
     policy requires Play Billing for subscriptions, so these are the platform's equivalent of StoreKit
     on iOS. The app does not read the advertising ID: the manifest removes the `AD_ID` permission.
     Notices for the Android app are in `android/legal/THIRD_PARTY_NOTICES.md`, which the licenses
     screen shows. The root `THIRD_PARTY_NOTICES.md` stays the iOS list.
   - **Pending the owner's approval:** Play In-App Review (`com.google.android.play:review-ktx`,
     under the Play Core SDK terms) for the rating prompt. Until it is approved, Settings' "Rate"
     opens the Play listing and the app never prompts.
   - **Not used in this step:**
     - Hilt (decision 5).
     - Room, WorkManager, Media3, Glance, Wear OS and Cast (later steps).
     - Firebase (ADR 0001).
9. **Building and CI.**
   - **Locally:** `android/gw.ps1 -Tag <session> <tasks>` through the PowerShell tool. Each session
     gets its own `build-<tag>/` folders, and the script falls back to Android Studio's JDK when
     `JAVA_HOME` is stale. The Bash tool's sandbox blocks Gradle's loopback socket.
   - **CI:** `.github/workflows/android.yml` runs the debug build, the JVM and Robolectric tests and
     Android Lint on Linux.
   - **Release:** `tools/play/build-release.ps1` builds the signed AAB on the owner's machine. The
     upload key never leaves that machine: the owner creates it once with
     `tools/play/new-upload-key.ps1`, and its password is stored encrypted with Windows DPAPI for the
     owner's Windows account. The bundle is uploaded in Play Console. Google Play App Signing holds
     the app signing key, so a lost upload key can be reset. The repository is public, so no CI job
     builds or publishes release binaries.
10. **Google Play.**
    - App "Telemote - Universal TV Remote" (30 characters), package `app.telemote`, in the owner's
      developer account. Free download with the in-app subscription.
    - Internal testing only for now. The tester list is named `telemote` and contains only the
      owner's address.
    - Store listing, from `store/play/`, in en-US, ar, es-ES, es-419, fr-FR, fr-CA, tr-TR, en-GB,
      en-AU and en-CA, matching the App Store locales.
    - Data safety mirrors `store/app-privacy.md`. Apple Ads attribution has no Android counterpart
      and is not built.
    - Content rating through IARC. Target audience 18 and over.
    - Brand names appear only in the compatibility text, with the non-affiliation disclaimer (spec
      §12).
11. **Generated resources.**
    - `tools/i18n-gen` also writes `android/l10n/src/main/res/values{,-fr,-es,-tr,-ar}/strings_<source>.xml`
      and `xml/locales_config.xml`:
      - Resource names are the key with dots replaced by underscores.
      - Placeholders become positional (`%1$s`, `%1$d`).
      - Plurals use the CLDR categories.
    - `tools/tokens-gen` writes the Kotlin tokens to
      `android/designsystem/src/main/kotlin/app/telemote/designsystem/generated/`.
    - Neither output is edited by hand.

## Consequences

- Android sessions own the shared feature string files in Track B, because the iOS sessions are
  finished. A new string reaches both platforms. Platform-only texts get their own keys (for
  example `*.android_*`), and the other platform does not use them.
- Every iOS lesson in PLAN.md applies to Android too: persistent pairing, the RevenueCat customer
  rule, discovery that keeps searching for 5 minutes, and Samsung's slow token answers.
- Every upload goes through the Play Console UI: the first one has to, and the later ones need no
  Play service account until uploads are automated.
