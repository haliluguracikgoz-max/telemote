# Telemote delivery plan

`[ ]` todo, `[x]` done and verified. Section numbers (§) point to `TV_Remote_Claude_Code_Prompt.md`;
`docs/adr/0001-scope-amendments.md` overrides it. Track A = iOS (now), Backend = Railway service
(alongside Track A), Track B = Android (after iOS ships). Spec phase numbers are kept.

## Human action items (the product owner does these; Claude lists the open ones in every report)

- [x] Request the iOS Multicast Networking entitlement (text: `docs/REVIEW_NOTES.md`, "Multicast entitlement request";
  sent 2026-12-13 with Apple's form, request ID JMJ93244C6)
- [x] Apple grants the multicast entitlement: then enable it on the App ID and add
  `com.apple.developer.networking.multicast` to the app's entitlements (granted 2026-12-18; entitlement 9d7eec8,
  multicast SSDP and Wake-on-LAN broadcast b25c88b; App ID capability on since 2026-12-19; TestFlight build 10)
- [x] Register App ID `app.telemote` (App Groups capability) and App Group `group.app.telemote` (team `8593F529V2`; the Keychain group needs no registration)
- [ ] Register the extension App IDs (`.widgets`, `.broadcast`, `.watchkitapp`) when those targets exist
- [x] Create the App Store Connect app "Telemote - Universal TV Remote" (bundle id `app.telemote`, Apple ID 6846630111, SKU `telemote-ios`; the colon variant of the name was taken)
- [x] GitHub variable `APPLE_TEAM_ID`
- [x] App Store Connect API key -> GitHub secrets `APP_STORE_CONNECT_KEY_ID`, `APP_STORE_CONNECT_ISSUER_ID`, `APP_STORE_CONNECT_KEY_P8`
  (team key "Telemote CI", Admin access, set by the owner 2026-12-13; `ios-release.yml` mode `verify-key` passed)
- [x] App Store Connect: auto-renewable subscription `app.telemote.premium.annual` (group "Telemote Premium"), 1 year, 3.99 USD, 175 countries, no introductory offer, display name in en/fr/es/tr/ar (ADR 0002); its review screenshot is added at submission
- [x] RevenueCat project "Telemote": App Store app `app.telemote` (team in-app purchase key and App Store Connect API key attached), product imported, entitlement `premium`, offering `default` (`$rc_annual`, current)
- [x] RevenueCat public SDK key (`appl_...`) -> GitHub variable `REVENUECAT_IOS_KEY` (set by the owner
  2026-12-13; it matches the "Telemote (App Store)" key in RevenueCat, and `ios-release.yml` builds it in)
- [x] RevenueCat webhook -> `/v1/webhooks/revenuecat` with the `REVENUECAT_WEBHOOK_AUTH` value (`backend/README.md`;
  value set by the owner 2026-12-13, RevenueCat's test event answered 200)
- [ ] Optional: the Resend webhook's signing secret -> Railway variable `RESEND_WEBHOOK_SECRET` on `api`, so the
  support-mail endpoint accepts only signed calls (#18)
- [x] GitHub: Actions budget 50 USD with stop at the limit; the repo is public while the project runs (decision 9), so Actions is free
- [x] Domain `telemote.help` (GoDaddy, GoDaddy DNS) for email, support, privacy policy and terms (`telemote.com` and `telemote.app` belong to others)
- [x] Resend: `telemote.help` verified (region eu-west-1, click and open tracking off), DKIM and sending records at GoDaddy (the existing GoDaddy DMARC record stays)
- [x] Railway `api`: `RESEND_FROM` = `Telemote <login@telemote.help>` (used from the next deploy)
- [x] Railway `api`: `RESEND_API_KEY` (set by the owner). Verified 2026-12-13: `POST /v1/auth/email/start` answered 202 and Resend delivered the Turkish code email from `login@telemote.help` to its test inbox and to a real Gmail inbox (inbox, not spam)
- [ ] Make the repository private again when the whole project (iOS and Android) is complete
- [x] RevenueCat secret API key -> Railway variable `REVENUECAT_SECRET_API_KEY` on `api`, so account deletion also
  deletes the RevenueCat customer (set by the owner 2026-12-13: V2 key, Customers read & write only;
  `REVENUECAT_PROJECT_ID` = `proj714aea2e`; deploy 9da54a39 starts without the "not configured" warning;
  end-to-end check in #19)
- [x] Store badges on the website until launch: official badges with "Coming soon" (no link), or text only
  (owner 2026-12-13: the official badges with "Coming soon", linked once each store listing is live)
- [ ] Legal review of the privacy policy and terms before launch, including whether a geographic address must be
  published (EU e-Commerce Directive art. 5; the App Store's EU trader status shows the seller's address)
- [ ] Trademark search for "Telemote" (screening done 2026-12-13, see #16; an attorney's check is advised)
- [ ] Real-device tests through TestFlight on as many TV brands and model years as possible; fill `docs/COMPATIBILITY.md`

## Phase 0: Scaffolding (iOS, shared tooling, backend)

- [x] Git repo, private GitHub repo `telemote`, `.gitignore`, `.gitattributes`, `.editorconfig`
- [x] `CLAUDE.md`, `docs/PLAN.md`, ADR 0001, `docs/API.md` contract, `docs/REVIEW_NOTES.md` (multicast text)
- [x] i18n generator: `shared/i18n/strings.json` + `features/*.json` -> `Localizable.xcstrings`, `InfoPlist.xcstrings`, `L10n.swift`; validation (languages, CLDR plurals, placeholders, French spacing); `--check`; unit tests
- [x] Design-token generator: `shared/design-tokens/tokens.json` -> `DesignSystem/Generated/Tokens.swift`; `--check`; unit tests
- [x] Xcode project: app, unit-test and UI-test targets, shared scheme, `Telemote.xcconfig` (all placeholders), Info.plist
- [x] Local packages: RemoteCore, Transport, Discovery, Protocols (brand targets), Casting, Entitlements, BackendClient, DesignSystem, AIAssistant, Features (Linux CI builds and tests all of them)
- [x] App icon: TV remote (light, dark, tinted)
- [x] Localized Hello screen (5 languages, RTL Arabic, LTR physical-direction row) + UI test with screenshots
- [x] Lint: SwiftLint (hard-coded UI string rule) + swift-format
- [x] CI: `ci.yml` (Linux: generators `--check`, tool tests, lint, Swift packages; change-aware), `ios.yml` (macOS `xcode-27`: build, unit + UI tests, screenshots)
- [x] `ios-release.yml` (TestFlight, manual): first upload 2026-12-13, 0.1.0 (2) from `release/testflight-1`
  (9d48232 + the signing fix aaf33b5), run 49091509560; the App Store signature keeps the App Group and the
  Keychain group
- [x] Backend skeleton on Railway: project `telemote`, Postgres, `/health`, `backend.yml` CI
- [x] Done when: CI is green on Linux and macOS and the Hello screen is correct in en, fr, es, tr, ar (RTL) on screenshots (iOS run 49067015074)

## Phase 1: Core engine, login, free remote

### Backend
- [x] `POST /v1/auth/email/start`, `/verify`, `/refresh`, `/logout`; `GET` + `DELETE /v1/me` (`docs/API.md`)
- [x] Localized code emails via Resend (en, fr, es, tr, ar RTL); plain text + HTML
- [x] Rate limits, hashed codes, attempt limits, refresh rotation with reuse detection
- [x] App Review demo account (`REVIEW_DEMO_EMAIL`, `REVIEW_DEMO_CODE`)
- [x] `GET /v1/config` (kill switches, minimum version, free-window length)
- [x] Deployed on Railway with health checks; tests green in CI

### iOS core
- [x] RemoteCore: `TVDevice`, `Capability`, `RemoteKey`, `Command`, `CommandPlan`, errors (§4)
- [x] `TVController` protocol: connect, pair, send key, send text, list apps, launch, set volume, power on, observe state; capability report after connect
- [x] Transport: WebSocket (ws + wss), raw TLS with client certificates, HTTP(S), UDP unicast/multicast; keep-alive and backoff
  (#4: Network.framework and URLSession transports, 120 macOS tests incl. TLS and Keychain integration, 104 on Linux;
  keep-alive in the adapters, backoff in the session manager)
- [x] TOFU certificate pinning, only for RFC 1918 / link-local / ULA addresses (§12) (#4: `HostAddress` decides the ranges;
  host names never qualify; IPv6 groups of 1 to 4 hex digits only, dba12a7)
- [x] Credential store in the Keychain with a shared access group (cc3fa98, e20b707; "Keychain credential store"
  incl. aTVsSecretsLiveInTheSharedAccessGroup, iOS run 49137592499)
- [x] Session manager: one foreground session, auto-reconnect, ping replies, close after 5 min in background, wake-and-retry
- [x] Discovery: Bonjour (`NSBonjourServices`), SSDP gated on the multicast entitlement, unicast TCP probe + unicast M-SEARCH, manual IP; dedupe by MAC/UUID/IP; results in < 3 s (§5)
- [x] Local-network pre-permission explainer and denied-permission recovery to Settings (#11; iOS run 49099157421)
- [x] Discovery finds the owner's Samsung again on a fresh install, and the search runs 5 minutes before
  "No TVs Found" (owner report and decision 2026-12-14, ADR 0001 decision 8, #28). Cause, measured 2026-12-19: the TV
  was on, but its Wi-Fi no longer received anything sent to everyone, ARP requests included, so no device could connect
  to it, also not by its address. An app cannot repair that; restarting the TV does. TestFlight build 12 (59db4e3; iOS
  runs 50509136511, 50509145170, 50509153549, 50509162505, 50509170684) hears the TV's own announcement (UDP
  224.0.0.7:8001), says "restart the TV" instead of "not found" or "your TV is off", waits for a TV that is starting
  up, and sweeps the subnet at a calmer pace. It found the TV on the owner's iPhone (2026-12-19), which also heard an
  announcement from a PC that stood in for a TV. Android: #48
- [ ] Wake-on-LAN: unicast to the last IP + directed broadcast where allowed; MAC stored per TV (unicast and the stored MAC
  work: `WakeOnLANSender`, `WakeOnLANWaker`; the directed broadcast is on since b25c88b (TestFlight build 10);
  turning the owner's Samsung off and on again from the app works (build 10, 2026-12-19); left: waking it after hours
  in network standby)
- [x] Fuzz tests for every parser (malformed JSON, truncated protobuf, oversized frames) (core 2464c1f, a75143e;
  transport fe6fdb3, 1823a10, cf25829; discovery 06e53d2, 5efad00, 3d22dcc; samsung d6fddb1, 239b643; lg 302804d,
  21ce0de; roku c05076b, fe91a85, 6f0cb68; androidtv f4244f4; Linux CI 49136888560, macOS 49137259336)

### Brand adapters (each: verified `docs/protocols/<b>.md`, fixtures, mock server, unit + integration tests)
- [x] Samsung Tizen: wss 8002 + token, ws 8001 fallback, Click/Press/Release keys, text, app list, launch, device info, WOL (§6.1)
- [x] LG webOS: wss 3001, register + client-key, SSAP URIs, pointer socket, WOL (§6.2) (#7: 13 suites incl.
  the mock TV integration suite green on Linux and macOS at 7ae779f, runs 49088553920 and 49088553921)
- [x] Roku ECP: keys, launch, apps, icons, device info, active app, media player, `Lit_` text, TV inputs; Limited-mode detection + guided fix + re-test on foreground (§6.3)
- [x] Android TV Remote v2: pairing (TLS 6467, client cert, code, secret), control (TLS 6466, protobuf, ping/pong, long press, IME, app links, volume, power) (§6.4)

### iOS app
- [x] BackendClient: start/verify code, Keychain token storage, refresh, logout, account deletion, config fetch
  (2eae0de, 4fe1218; "Keychain token store" 5/5 in iOS run 49137592499; sign-in on TestFlight 0.1.0 (5); #10 closed)
- [x] Onboarding: value screen -> email -> code (one-time-code autofill) -> local-network explainer -> live discovery list
  (#11 closed by 7b21ce0; `FirstRunUITests` in 5 languages, iOS run 49099157421 at 802dffd)
- [x] Pairing flows with illustrated, localized instructions (Samsung Allow, LG prompt, Android TV code, Roku guide)
- [x] Free remote: d-pad, OK, Back, Home, Menu, volume, mute, channel, power, media transport, number pad; haptics; error toast; status chip; landscape + iPad layouts
  (#13: layouts unit-tested on Linux, views in the green iOS run 49081427798; the iPad and landscape screenshots come with the store screenshots)
- [x] Troubleshooting center, brand-aware (§8.3)
- [x] Demo TV mode reacting to every command (§8.4) (#13)
- [x] Settings: account (email, sign out, delete account), language (system per-app page), about
  (d258633, 37e9f68, a9aad4e, db34681, 4da3a24, 0057642, 8d41bce; SettingsFeature 31 tests, Linux CI 49113408472;
  SettingsUITests and PaywallUITests in iOS run 49114688921)
- [x] Done when: adapters pass mock integration tests, latency budget met against mocks, demo mode fully usable, login works against Railway
  (checked 2026-12-16:
  - the mock TV integration suites pass in macos-packages.yml, run 49504188875 at e55207c;
  - the latency budget is asserted against mocks by `CommandEngineTests.tapsReachTheControllerWithinTheLatencyBudget`
    (p95 under 30 ms over 500 taps) and by `AppleTransportIntegrationTests.sendStaysWithinTheLatencyBudget`;
  - the Demo TV is #13;
  - sign-in against Railway works on TestFlight 0.1.0 (5).
  #28 stays open above.)

## Website, legal pages and support mail (issues #17, #18; before the first TestFlight build)
- [x] Website at https://www.telemote.help in en, fr, es, tr, ar: home, support, privacy policy, terms, account deletion (#17;
  live 2026-12-13 on the Railway service `web`: every page 200, security headers, 301s, 404 page checked)
- [ ] SEO: canonical + hreflang, sitemap, robots, Open Graph, JSON-LD; Search Console verified, sitemap submitted (#17;
  sitemap submitted to Google and Bing 2026-12-13, waiting for Google's first read. On 2026-12-16 Search Console
  still said "Couldn't fetch", with no read. Yet the sitemap answers Googlebot with 200 and XML (25 URLs), and
  robots.txt allows everything. So it was submitted again that day)
- [x] DNS: `www` and `api` on Railway, `telemote.help` forwards to www, receiving MX, DMARC (#17, #18; the apex forwards
  `/` with a 301 over HTTPS, GoDaddy drops paths, so every published link uses www)
- [x] `support@telemote.help` receives mail and it reaches the owner's inbox (#18; verified 2026-12-13: Resend
  receiving, `email.received` webhook, backend forward with Reply-To, delivered to the inbox)
- [x] The app (`PRIVACY_URL`, `TERMS_URL`, `API_BASE_URL`) and App Store Connect point at the live pages and `api.telemote.help`
  (app: a9450cb; App Store Connect: privacy policy, support and marketing URLs, en-US, 2026-12-13)
- [x] Self-service account deletion without the app: the website's delete-account page sends an email code and
  deletes the account through the backend (`/v1/account/deletion/*`, CORS for www only), and every account deletion
  also deletes the RevenueCat customer (before the App Store launch) (backend #19, verified end to end in
  production 2026-12-13 including the RevenueCat deletion; form live in 5 languages with 521123d, Website CI
  49093054928, CSP `connect-src https://api.telemote.help`)
- [x] Persistent pairing (owner decision 2026-12-13, #21): a paired TV stays paired until the user removes it;
  automatic reconnect without prompts (Samsung: no fixed silence watchdog, slow token answers); Pair again
  only after an explicit refusal, keeping the secrets until a new pairing succeeds; owner re-test on Samsung
  (verified by the owner on a Samsung TV with TestFlight 0.1.0 (5), a2a88b8; #21 closed)
- Every year, before 1 December: move `securityTxtExpires` in `website/site.config.mjs` forward. It is
  2027-12-01 now; the website build warns from 60 days before. The copyright year follows the build year
  (`website/README.md`).

## Phase 2: Subscription, paywall, design polish, full localization (ADR 0002, issue #15)

- [x] Backend: `firstLoginAt` + `trialEndsAt` (24 h after the first login) and `serverTime` on sign-in and `GET /v1/me`; review demo account gets a fresh window at each sign-in
  (bf477cb, 10a3c1a, 5fd03ea, 73473d1; backend.yml 49137423512, 319 tests incl. "renews the review demo window at every
  sign-in, but not on refresh"; production 0c0b4206 serves `freeWindowHours` 24)
- [x] Free day once per email address (ADR 0003, #22): deletion marker (keyed email hash + `trialEndsAt`,
  12 months, never for the review demo account), privacy policy, terms, delete-account page and in-app
  deletion text in 5 languages; disclosure live before the backend deploys (website 3a51ad7 live 09:53 UTC,
  backend 73473d1 deployed 10:00 UTC as cf636609 with migration 0004; production check: an account recreated
  after deletion kept the same `trialEndsAt`; app texts 0057642, ab6013d)
- [x] `Entitlements` package: access policy (free window or active `premium` -> allowed; else paywall), server-time offset, offline cache; unit tests on Linux
  (db36ddd, d82ddd6, ab6013d, cad573c; 91 tests in 9 suites, Linux CI 49133481720)
- [x] RevenueCat `purchases-ios` in the app target: configure with the backend user id, offerings, purchase, restore, customer info updates
  (purchase verified: the owner bought Premium Annual in the sandbox on TestFlight build 6, 2026-12-13 21:36 UTC;
  RevenueCat shows `premium` active on the customer aliased to the backend user id. After deleting and
  reinstalling the app and signing in again, premium came back on its own, on the same customer.
  Build 6 left orphan anonymous customers: it configured RevenueCat anonymously before sign-in, and every
  sign-out called `logOut()`. Two such customers appeared during the reinstall, at 21:48 and 21:49 UTC.
  Fixed in build 9 by 60f8b5e and 03dae73:
  - RevenueCat is configured only with a backend id;
  - a user's own sign-out keeps the store on the account until the next sign-in.
  Tests: StoreAccountJourneyTests and AppModelStoreLinkTests)
- [x] One product: auto-renewable annual subscription 3.99 USD (`app.telemote.premium.annual`), entitlement `premium`, offering `default`; price only from the store
  (App Store Connect metadata complete, RevenueCat Ready to Submit; the price is the store's `localizedPriceString`, a fixed
  stub only in DEBUG and UI tests)
- [x] Grace period, billing retry, refunds/revocation and expiry handled (access follows the entitlement)
  (policy and service tests incl. billingRetryAfterTheGracePeriodLocks and recoveredRenewalUnlocksAgain, cad573c;
  Linux CI 49133481720; App Store Connect's Billing Grace Period is off by owner decision, ADR 0002 item 6)
- [x] Hard paywall after the free window: price per year, auto-renewal and cancellation text, restore, terms and privacy links; sign out and account deletion reachable; no dark patterns
  (d137c84, 4d96570, c228edc; PaywallUITests 5/5 in 5 languages, iOS run 49137592499; Entitlements 95 tests on Linux)
- [x] Free-window banner with time left; Settings: plan status, subscribe early, Manage subscription
  (FreeWindowBannerUITests 5/5 and paywall-banner-<lang> screenshots, iOS run 49137592499; Settings: SettingsUITests, iOS run 49114688921)
- [x] RevenueCat webhook -> backend entitlement mirror (optional)
  (the `entitlements` table mirrors `premium` from `/v1/webhooks/revenuecat`; see `docs/API.md` and
  `backend/README.md`. The webhook is set in RevenueCat, and its test event answered 200 on 2026-12-13)
- [x] Per-brand kill switches and minimum version enforced in the app (kill switches: iOS runs 49101703567,
  49104525689; minimum version 4fc59be, UpdateRequiredUITests and update-<lang> screenshots in iOS run 49137592499)
- [x] Consent (every storefront, opt-in, ADR 0004) + consented analytics -> `POST /v1/events`; MetricKit diagnostics
  -> `POST /v1/diagnostics` (#25)
  (in build 9:
  - app: the consent step (3125ae1, 56adfc3), BackendClient (ddd391a), the app's event queue and MetricKit
    forwarding (f8f06de), UI tests (a93a800);
  - website: the privacy policy (48506fc, 341714b, 9303e5c);
  - API docs: c28a055;
  - App Privacy has declared Product Interaction and the three Diagnostics types as not linked since 2026-12-15.
  Android asks for the same consent and sends usage events but no diagnostics, #40 and #41)
- [x] Apple Ads measurement (#23): AdServices token -> RevenueCat (`enableAdServicesAttributionTokenCollection`), no
  IDFA/ATT; EEA/UK/CH storefronts only after consent (onboarding step), elsewhere on with a Settings toggle; privacy policy
- [x] In-app rating (#23): `requestReview` at a natural pause after real use (policy unit-tested; never after an error or
  on the paywall); Settings "Rate Telemote" opens the App Store review page (`APP_STORE_ID`)
  (verified on iOS: run 49101703567 at 71a2141, MeasurementUITests in 5 languages; in TestFlight build 0.1.0 (3))
- [ ] Design system final: Liquid Glass on iOS 26+, fallback 18-25, components, haptics
- [ ] All strings native-level in fr, es, tr, ar; RTL QA (RTL QA done: RightToLeftUITests 88da1d4, Arabic
  screenshots of iOS run 49137592499 reviewed; the full wording review of every language is still open)
- [x] Snapshot tests: key screens x 5 languages x light/dark x Dynamic Type sizes (XCUITest references and our own
  image diff, no dependency; `[snapshots]` tag or the ios.yml dispatch input, #26)
  (#26 closed with 280 references: 14 screens x 5 languages x light/dark x Large/AX3. The compare runs for
  build 9 are green: 49516394987, 49516426813, 49516409666, 49516443157 and 49521087601)
- [x] Guideline 3.1.2 subscription disclosures verified on the paywall (offer name, yearly price, renewal and cancellation
  terms, Terms and Privacy links, Restore, asserted in 5 languages by PaywallUITests, iOS run 49137592499)

## Phase 3: Premium input features

- [ ] Keyboard: live sync to the TV text field, paste, clear, enter (Samsung, LG, Roku, Android TV)
- [ ] Touchpad: swipe d-pad with acceleration, tap OK, long-press, two-finger volume, sensitivity, haptic ticks
- [ ] LG pointer/mouse mode via the pointer socket
- [ ] Voice search: SpeechAnalyzer / SFSpeechRecognizer in the app language -> text or brand search endpoint
- [ ] App launcher: real icons, favorites row, drag to reorder, recent apps
- [ ] Channels: list + favorites, direct entry (LG, Roku TV, others where supported)
- [ ] Inputs: HDMI switcher with rename
- [ ] Wake-on-LAN auto-wake before the first command
- [ ] Unlimited TVs + rooms, quick TV switcher, auto-select by room / Wi-Fi
- [ ] Macros / scenes with delays (runnable from widgets and App Intents in Phase 5)
- [ ] Sleep timer: TV-native where available; honest note about iOS background limits
- [ ] Game pad layout for Android TV (and Fire TV in Phase 4)
- [ ] Customization: themes (OLED black, high contrast), button size, layout editor, left-handed mode, large-button simple mode, haptic strength
- [ ] Backup and sync through the account (rooms, macros, layouts; TV secrets stay on the device)
- [ ] Premium gating of every item above through `EntitlementService`

## Phase 4: More brands

- [ ] Fire TV: on-screen PIN pairing (study Firehose Remote, MIT), wake-and-retry for idle devices, DIAL launch (no ADB on iOS)
- [ ] Vizio SmartCast: HTTPS 7345 (9000 fallback), PIN pairing, keys, apps, inputs, volume
- [ ] Sony Bravia REST: PIN / pre-shared key, IRCC codes, input switching, power status
- [ ] Philips JointSpace v6: HTTPS 1926, digest-auth pairing
- [ ] Spike + ADR: Panasonic Viera
- [ ] Spike + ADR: Hisense VIDAA (no extracted keys; DLNA fallback)
- [ ] `docs/COMPATIBILITY.md`: matrix + unsupported list (Samsung pre-2016 H/J series)

## Phase 5: iOS system integrations

- [ ] Interactive Home Screen widgets (S/M/L mini remotes, macro buttons) and Lock Screen widgets
- [ ] Control Center controls (`ControlWidget`): volume, play/pause, power, macros
- [ ] StandBy layouts
- [ ] Live Activity + Dynamic Island mini remote (`LiveActivityIntent`)
- [ ] App Intents: Siri, Shortcuts, Spotlight, Action Button; App Shortcuts phrases in 5 languages
- [ ] Widget / control intents send commands without opening the app (App Group + Keychain group)
- [ ] Apple Watch app: d-pad, Digital Crown volume, play/pause, macros, complications; WatchConnectivity relay
- [ ] iPad adaptive layout (split remote + app grid); optional Mac (Apple silicon) check

## Phase 6: Casting and mirroring

- [ ] Local HTTP media server on `NWListener` (byte ranges, MIME detection, background-safe)
- [ ] DLNA renderer control: AVTransport (DIDL-Lite, play, pause, seek, stop, position), RenderingControl, `GetProtocolInfo` checks (§6.10)
- [ ] Google Cast (Default Media Receiver)
- [ ] AirPlay route picker
- [ ] Photos (HEIC -> JPEG), videos (H.264 export if HEVC unsupported), music, slideshows with music, PDF presentation mode
- [ ] Mirroring: AirPlay explainer; Broadcast Upload Extension -> VideoToolbox H.264 + AAC -> HLS / MPEG-TS -> DLNA; low-latency mode; DRM note; memory budget
- [ ] Universal fallback: WebRTC/MJPEG page + QR code for the TV browser
- [ ] Google Cast custom Web Receiver (needs Cast developer registration)
- [ ] Camera to TV
- [ ] 6b (optional): Roku channel / Fire TV receiver apps

## Phase 7: IR mode and Apple TV control (Android only -> Track B)

## Phase 8: AI assistant

- [ ] `CommandPlan` JSON schema + validator + executor (never free-form actions)
- [ ] Apple Foundation Models guided generation on supported devices
- [ ] Rule-based multilingual parser (en, fr, es, tr, ar) for open app, volume, mute, channel, input, power, search, play/pause
- [ ] Confirmation before disruptive actions
- [ ] Cloud fallback through the backend: off by default, not in v1

## Phase 9: Hardening

- [ ] Instruments profiling: cold start < 1 s, tap -> write < 30 ms, reconnect < 2 s
- [ ] Battery and memory (broadcast extension limits)
- [ ] Accessibility audit: VoiceOver labels, 44 pt targets, contrast AA, Reduce Motion, Dynamic Type XXL
  (code audit 2026-12-16 against Apple's Accessibility Nutrition Label criteria, iPhone and iPad alike: Voice Control,
  Dark Interface and Differentiate Without Color Alone pass. Open, mostly in the Demo TV, #31. VoiceOver: the Demo TV
  is one element that never speaks its focus, menus, typed digits or playback; the current TV in the TV menu is a
  checkmark only. Larger Text: Demo TV text has a fixed size; the OK word and VOL/CH stop at xxxLarge, the
  free-window banner at AX1. Contrast in the light look: Settings headers, footers and values use the system
  secondary label (3.3-4.1:1), placeholders 1.7:1, the disabled "Resend code" 1.9:1, white names on four Demo tiles
  3.2-3.8:1. Reduced Motion: nothing in the Demo TV reads the setting (the drifting channel, springing tiles, sliding
  bars); the remote's toast and scroll and the paywall's phase change animate too. No performAccessibilityAudit test)
- [ ] Security review: credentials, TLS pinning scope, backend auth and rate limits
- [ ] Per-request WebSocket message cap (`WebSocketRequest.maximumMessageBytes`, a Transport contract change):
  an adapter with a smaller cap (Samsung 1 MiB) stops the transport buffering up to the app's 8 MiB first
  (from the samsung fuzz audit, #7)
- [ ] Crash-free sessions >= 99.8% in TestFlight

## Phase 10: App Store readiness

- [x] Store text in `store/fastlane/metadata` for en-US, en-GB, en-AU, en-CA, fr-FR, fr-CA, es-ES, es-MX, tr, ar-SA: name (<= 30),
  subtitle (<= 30), keywords (<= 100 bytes; no brand names, nothing already in the name), description (<= 4000: the brand
  list as plain text with the non-affiliation disclaimer; period and auto-renewal terms with Terms and Privacy links for
  3.1.2), promotional text (<= 170); no release notes for a first version. Native quality: one review pass per language by
  a native-level reviewer (grammar, tone, Turkish casing, French spacing, Modern Standard Arabic); a CI script checks the
  limits and the forbidden terms
  (43b1a1c; `tools/appstore/asc.py check`, also run by the tool tests in `ci.yml`; written to App Store Connect by
  `app-store.yml` sync runs 49683438839, 49683813458, 49683993797, 49687923958; audit 49689743760)
- [x] Store screenshots from the real app in Demo TV mode (UI tests), never mock-ups: every language, iPhone and
  iPad 13", light and dark taken (the store set uses dark); a localized caption on each (Arabic mirrored), no brand
  logos, no prices, ordered by the main features (up to 10 per device); every set checked by eye before upload
  (2026-12-16: `StoreScreenshotUITests` in `store-screenshots.yml`, iPhone and iPad side by side (fbff495). Run
  49690930489 caught the pairing countdown mid-change in iPhone es and tr and iPad fr, so the store set comes from run
  49700998583 on 61c1046: Reduce Motion on and a full battery that is not charging (3130763), the Source list opened
  over the Demo TV home screen (61c1046); 70 iPhone + 60 iPad raw shots, no failed check. Composed in the dark look
  with captions from `store/screenshots/captions.json`, 10 locales: 7 iPhone shots each (1206 x 2622, `APP_IPHONE_61`,
  "iPhone with Dynamic Island (medium display)"; App Store Connect took the submission without a 6.9" set) and 5 iPad
  shots each (2064 x 2752, `APP_IPAD_PRO_3GEN_129`; no 04 number pad, and no 03 pairing because its text says "this
  phone", 892e717, #31). Sheets checked by eye in en, fr, es, tr and ar (RTL), every pairing countdown checked.
  Uploaded by `app-store.yml` run 49707283630: 120 screenshots processed)
- [x] Other store fields: subscription review screenshot and localized subscription description, age rating,
  category, copyright, review contact; every localization filled in App Store Connect (subscription part done
  2026-12-13: review screenshot paywall-en from iOS run 49137592499, review note, descriptions in en, fr, es-MX,
  es-ES, tr, ar; RevenueCat shows the product Ready to Submit. 2026-12-16: age rating 4+ (every answer none or no),
  categories Utilities and Entertainment, content rights, copyright, free price, 174 of 175 countries (not China
  mainland), automatic release, build 0.1.0 (9) attached, App Review contact; audit 49689743760)
- [x] Review notes: demo login, Demo TV, path to every premium screen, 4.3 differentiation
  (`store/fastlane/metadata/review_information/notes.txt`, written by sync run 49687923958; the owner entered the demo
  sign-in in App Store Connect on 2026-12-16 (checked: set, an address on telemote.help and a 6-digit code). No
  screen recording: the Demo TV shows every remote feature without a TV)
- [ ] `PrivacyInfo.xcprivacy`, App Privacy answers, privacy policy + terms in 5 languages (served by the website, #17)
  (App Privacy answers published 2026-12-15, `store/app-privacy.md`; Purchase History also for Analytics since
  2026-12-16, as RevenueCat's guidance asks. Privacy policy and terms live in 5 languages.
  Open: the app has no `PrivacyInfo.xcprivacy` of its own. Build 9 passed App Store Connect's checks, and RevenueCat
  ships its own manifest; the next version adds the app's manifest: UserDefaults reason CA92.1, the collected data
  types, #31)
- [x] In-app open-source licenses screen (Settings > About; `SettingsUITests.testTheLicensesOpenFromSettings`, cf4fbb7)
- [x] Final compliance checklist: guidelines 2.1, 3.1.2, 4.3, 5.1.1, trademark disclaimer
  (2026-12-16. 2.1: build 0.1.0 (9) from TestFlight, the demo sign-in in App Review Information, the Demo TV shows
  every remote feature without a TV, no placeholder screens. 3.1.2: the paywall shows the yearly price, the
  auto-renewal terms, Restore Purchases and the Terms of Use and Privacy Policy links; every store description has
  the period, the renewal terms and both links (`asc.py check`); Apple's standard license agreement. 4.3: the
  differentiation in the review notes. 5.1.1: Settings > Delete Account (also on the web), the privacy policy in the
  app and the store, usage sharing off until the user agrees (ADR 0004), App Privacy published; the review notes say
  what the account is for. Trademarks: brand names as plain text only, the non-affiliation disclaimer in every
  description and on the welcome screen, no logos in the app or the screenshots)
- [x] App Privacy details declare the Apple Ads attribution data collected through RevenueCat (#23)
  (published 2026-12-15: Advertising Data, linked to the user, for Developer's Advertising or Marketing and Analytics, no tracking)
- [x] Submitted for review: iOS 0.1.0 (12) with the subscription Premium Annual and its group Telemote Premium in one
  review submission on 2026-12-19 at 19:09 UTC, Waiting for Review (submit run 50527827918, audit 50527938320);
  automatic release after approval in 174 storefronts (not China mainland). It replaces build 9, submitted on
  2026-12-16 at 03:15 UTC (audit 49708537606) and In Review on 2026-12-18: the owner decided on 2026-12-19 to withdraw
  it (run 50527531770), because it lacks the help for a TV that is on but does not answer (#28). Apple takes one version
  at a time and starts a withdrawn one from the beginning. `app-store.yml` does all of it: modes withdraw, sync with the
  build number, submit (b14ca14). Left for the next version: #31 (the app's privacy manifest,
  device-neutral "phone" copy, the iPad layout, the cut welcome text, optional App Store Connect items)
- [ ] App Review passes (#30). An automated message stopped 0.1.0 (12) on 2026-12-20 at 01:55 UTC (version Rejected,
  submission Unresolved Issues, the subscription still Ready for Review; no guideline number): "An automated analysis
  indicates the app contains VPN functionality". The app has none: the signed build carries no VPN or Network Extensions
  entitlement (release run 50514920528) and its debug symbols show no NetworkExtension code, RevenueCat included. VPN
  occurs only in help texts, the store description and the troubleshooting check `VPNStatus`, whose answer stays on the
  screen. Apple asks for a reply and for the same clarification in the App Review notes, not for a new build. With the
  owner's OK the notes were written (sync run 50585753310), the reply was sent at 05:25 UTC and the same build, with
  the subscription and its group, went back to App Review at 05:26 UTC on 2026-12-20: Waiting for Review (audit
  50585957905). Text of the reply: `docs/REVIEW_NOTES.md`, "Reply about VPN". Two of Apple's devices opened the app at
  05:30 UTC and neither signed in: they share one demo account, and the 60-second wait between codes refused the second
  one. Fixed on the server the same day with the owner's OK (daba59c, live at 06:00 UTC), no new build. At the owner's
  request an expedited review was asked for on 2026-12-21 at 07:56 UTC, after 26.5 hours in Waiting for Review with no
  Apple device opening the app (developer.apple.com/contact/app-store/?topic=expedite asks only for the app and the
  platform); Apple confirmed it at once ("We'll expedite review"). If this review rejects it, the resubmission goes back
  to the expedited queue without a new request. Still Waiting for Review on 2026-12-22 at 07:36 UTC (audit
  51001654188), 50 hours after the resubmission, no Apple device seen. At the owner's request a support case about the
  review status was opened at 07:37 UTC (developer.apple.com/contact > App Review > App Review Status > Email); it asks
  whether the automated VPN message or the Multicast Networking entitlement holds the review up. Apple answers by email
  to the owner. Its help page names limited review history and enabled entitlements as reasons for longer reviews
- [ ] Store extras (#31): App Store Server Notifications to RevenueCat, the subscription image, the product page
  header and the Accessibility Nutrition Labels
  (2026-12-16. Server notifications done: RevenueCat asks for the account password before it reveals or applies the
  URL, so the owner applied it (Apps > Telemote (App Store) > Reveal > Apply in App Store Connect). App Store
  Connect's Production and Sandbox Server URLs both point at RevenueCat now, and RevenueCat reports "configured
  correctly" (no notification received yet). "Track new purchases from server-to-server notifications" stays off:
  the SDK reports every purchase. Art: `store/art/subscription-1024.png` and
  `store/art/header-3840x1646.png` (8339e1c, drawn by `tools/appstore/render_store_art.py` from the icon's remote,
  no text). The subscription's image field is locked while the subscription is in review: it goes up after approval
  and is reviewed on its own. The header is in Asset Library as a Product Page Header (Prepare for Submission);
  Apple takes a standalone asset submission only once the app has an approved version, and the header shows on iOS 27
  and later. Accessibility Nutrition Labels: the iPhone and iPad drafts declare Voice Control, Dark Interface and
  Differentiate Without Color Alone (the code audit in Phase 9); App Store Connect publishes support only for devices
  with a released version, so they go live after approval. VoiceOver, Larger Text, Sufficient Contrast and Reduced
  Motion wait for the fixes in #31; Captions and Audio Descriptions do not apply: the app plays no audio or video)

## Track B: Android (started 2026-12-16, ADR 0005)

Goal of this step: the Android app at parity with iOS 0.1.0 on Google Play internal testing (B0-B2,
B10). Sessions keep their iOS work stream on Android (ownership map in `CLAUDE.md`).

- [x] B0 scaffolding: Gradle project (22 modules, version catalog, per-session build folders, `gw.ps1`),
      Kotlin contracts (`:core`, `:transport`, `:protocols:support`) with tests, i18n Android output
      (`values-*`, plurals, `locales_config.xml`), tokens Kotlin output, `android.yml` CI, ADR 0005
- [x] B1 core engine + login + free remote (reuse fixtures, mock TVs, backend)
  - [x] core: command engine, session manager (silent reconnect < 2 s on foreground, backoff, pair once),
        saved TVs (DataStore), Keystore + Tink credential store, kill switches
        (#33 closed: 8 commits, 377 tests. The app excludes every domain from backup and device transfer.)
  - [x] transport: OkHttp WebSocket/HTTP, TCP/TLS sockets with TOFU (private literals only), UDP,
        Wake-on-LAN, Keystore client identities, fixture-replay fakes (#34 closed: 12 commits)
  - [x] discovery: NSD, SSDP, unicast probe, manual IP, 5-minute search, multicast lock,
        Android 17 local network permission (#35 closed: 7 commits)
  - [x] samsung, lg, roku, androidtv adapters against fixtures and the mock TVs; Demo TV
        (Samsung #36, LG #37, Roku #38 and Android TV #39 closed; Demo TV with #43)
  - [x] auth: email-code sign-in, token refresh, settings, sign out, account deletion, language,
        licenses, consent (ADR 0004) (#40 closed: 4 commits)
  - [x] onboarding + discovery list + manual IP; pairing flows + troubleshooting center
        (pairing #42 closed; onboarding #41 closed after 2e54f5d, where the Android consent step names usage data
        only, with its own keys, as Android sends no diagnostics; android.yml run 49753232205 is green)
  - The other module commits above are in c1dbd46, where android.yml run 49748796222 is green.
  - [x] remote: capability-driven remote as on iOS 0.1.0 (D-pad, number pad, rockers, media transport, Source
        list, Wake TV, panels), haptics, RTL rules. The keyboard and the app and channel lists are B3, as on iOS.
        (bce6c5a, bb34149, 53e6785, 147ae23, b8ed819; android.yml green at bedced5; #43 closed. Number pad fixes
        after the first Play build: 3286284 and 38899b9, android.yml runs 49762071010 and 49769528941 green)
- [x] B2 RevenueCat, design (Material 3 Expressive), localization
  - [x] entitlements: 24 h window with server clock, offline cache, RevenueCat after sign-in only
  - [x] paywall: hard paywall, plan status, manage subscription (Google Play) (#44 closed: 4 commits, 175 tests)
  - [x] app: composition root, navigation, minimum version, kill switches, rating (Play In-App
        Review after the owner's approval), store screenshots (Roborazzi: 5 languages, phone and tablets)
        (#45 closed: 4745c11, c1dbd46, 0c2e9af, fac9d05, android.yml run 49757153711 green. Settings' "Rate" opens
        the Play listing; the app never prompts until the owner approves Play In-App Review (ADR 0005). The number
        pad fix 3286284 (#43, android.yml run 49762071010 green) is in the store screenshots, 83a98ef.)
- [x] A TV that is on but out of reach, as on iOS since TestFlight build 12 (#28): hear its announcement, say "restart
      the TV", wait for a TV that is starting up, sweep at a calmer pace, show nothing from before a long sleep, and
      notice a TV that vanished within about 25 s (#48 closed: 1d9541b to c579395, android.yml run 50537021606 green;
      in the closed test since 2026-12-19 as version code 4. Not tried on a real phone yet: #49)
- [ ] B3 premium input features: keyboard, app list, channel list (after their iOS counterparts)
- [ ] B4 more brands, incl. Fire TV ADB fallback (`dadb`)
- [ ] B5 Glance widgets, Quick Settings tile, notification remote, hardware volume keys, shortcuts, Wear OS app + Tile
- [ ] B6 casting and mirroring (MediaProjection)
- [ ] B7 IR mode (`ConsumerIrManager`, flipperdevices/irdb) + Apple TV control (stretch)
- [ ] B8 AI assistant (Gemini Nano / ML Kit GenAI + rule-based fallback)
- [ ] B9 hardening
- [ ] B10 Google Play readiness
  - [x] Play Console app `app.telemote` ("Telemote - Universal TV Remote"), store listing in 10 locales
        with ASO (`store/play/`), graphics, category, contact, privacy policy
        (texts, checker and graphics: 4d0367c. Entered and checked after a reload on 2026-12-16: 10 listings,
        icon, feature graphic, category Tools, tags, contact. Screenshots from the app's Roborazzi test
        (0c2e9af, number pad shots 83a98ef): phone 7, 7-inch and 10-inch tablets 6 each, in en-US, ar, fr-FR,
        fr-CA, es-ES, es-419 and tr-TR; en-AU, en-CA and en-GB use the default's. AI asset declaration: none
        labelled (`store/play/README.md`). Saved and, with the app content, sent for review on 2026-12-16.)
  - [x] Website legal pages cover Android: privacy (Google Play billing, Keystore storage, no ad id), terms,
        support, account deletion (website session)
        (privacy, terms and deletion checked live on 2026-12-16; the support page's Android local network steps
        are live since 5b00722)
  - [ ] Real-TV checks through internal testing, which CI cannot cover: a TLS handshake with an Android
        Keystore client key against a real Android TV, and whether a TV that refuses the phone sends a TLS alert
        (#34, #39); Samsung, LG and Roku on real sets as on iOS (`docs/COMPATIBILITY.md`)
  - [x] Android notices `android/legal/THIRD_PARTY_NOTICES.md` (534df6d) shown by the licenses screen; checked
        against `releaseRuntimeClasspath` before each upload; manifest removes `AD_ID`
        (checked on 2026-12-16 at fac9d05: the notices now also name what the Billing Library and Tink bring;
        the merged release manifest has no `AD_ID` and no location permission)
  - [x] App content: Data safety (mirrors `store/app-privacy.md`), content rating, target audience,
        ads, app access (demo sign-in: owner)
        (2026-12-16: all 11 declarations saved, including Data safety, trader status and the content rating:
        ESRB Everyone, PEGI 3, USK 0, ClassInd 14+. The owner added the demo address and code to App access.
        Data safety follows RevenueCat's guidance since 06ba483: approximate location, and analytics for
        purchase history.)
  - [x] Subscription `app.telemote.premium.annual`, base plan `annual`, 3.99 USD with local prices;
        RevenueCat Play app + service account (owner) + product in offering `default`
        (Play side done 2026-12-16: subscription with benefits in 7 languages, base plan `annual` active, 0-day
        grace period, 178 countries at Play's converted prices. RevenueCat side done 2026-12-16: app `Telemote (Play
        Store)`, product `app.telemote.premium.annual:annual` in entitlement `premium` and package `$rc_annual`.
        Service account `revenuecat-play@telemote-play.iam.gserviceaccount.com` created 2026-12-16 in the new Google
        Cloud project `telemote-play` and active in Play Console with Telemote-only permissions. The owner
        uploaded its JSON key and set `REVENUECAT_ANDROID_KEY`. Real-time developer notifications are connected,
        and the test notification arrived. After the internal rollout on 2026-12-16 RevenueCat shows "Valid
        credentials" (the earlier "package name was not found" cleared) and the Play product as "Published".)
  - [x] Upload key (owner script `tools/play/new-upload-key.ps1`) + signed bundle (`tools/play/build-release.ps1`); internal testing track, tester list
        `telemote` (owner only), first release rolled out
        (upload key created; list `telemote` created 2026-12-16 with only the owner, the only list on the track.
        Version code 1 (841154e) only unlocked the subscription and was never rolled out. Version code 2 (0.1.0,
        `main` at 3286284, signed bundle 9.0 MiB) rolled out to internal testing on 2026-12-16 at 09:33 UTC
        with release notes in all 10 listing languages. Checked first: the minified first-launch check on
        the emulator at 3286284 (7 fresh installs to the TV list, no crash) and the signed universal APK (fresh
        install to sign-in, cold start 387 ms, no crash). Version code 3 (`main` at 38899b9, the number pad
        fade fix) replaced it at 10:17 UTC after the same checks. Testers see "app.telemote (unreviewed)"
        until Google's review of the listing ends.)
  - [ ] Closed testing toward production access (#47). The track "Closed testing - Alpha" uses the Google Group
        `testers-community@googlegroups.com`. Then at least 12 testers for at least 14 days, then the
        production application.
        (2026-12-16: 178 countries, feedback to the support page. Release "3 (0.1.0)" sent for review together
        with the store changes. 2026-12-19: that review has passed, and 12 testers have been opted in without a
        break for 2 days, so the 14 days end on about 2026-12-31. Release "4 (0.1.0)" (#48) was sent at
        21:35 UTC and has been with the testers since 21:55 UTC; the count stayed at 2 days.)
