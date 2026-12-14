# ADR 0001: Scope amendments from the product owner

- Status: accepted
- Date: 2026-12-13 (decision 8: 2026-12-14)
- Supersedes: the parts of `TV_Remote_Claude_Code_Prompt.md` named below

## Context

The spec planned iOS and Android in parallel, no user account, Firebase for analytics, crash
reporting and remote config, and an app name to be decided later. On 2026-12-13 the product owner
changed this.

## Decisions

1. **iOS first.** Track A builds, tests and finishes the iOS app (spec phases 0-10, iOS parts only).
   Track B (Android) starts after that. Shared assets (strings, design tokens, protocol fixtures,
   mock TVs, backend) stay platform-neutral so Track B reuses them. Spec phase 7 (IR mode, Apple TV
   control) is Android-only and moves to Track B.
2. **Required login at first launch.** The user enters an email address, Resend delivers a 6-digit
   code, and the backend issues a session (short-lived access token + rotating refresh token in
   the Keychain). The first successful verification creates the account. Once signed in, TV control
   keeps working without internet; tokens refresh when the network is back.
3. **Railway replaces Firebase.** One backend (`backend/`, Fastify + Postgres on Railway) provides
   auth, remote config (free-tier limits, paywall placement and variants, per-brand kill switches,
   minimum app version), consented analytics events and MetricKit diagnostics. Firebase is removed
   from the allowed dependencies.
4. **RevenueCat** stays the purchase layer. Because login is required, the RevenueCat app user id is
   always the backend user id. A RevenueCat webhook mirrors the `premium` entitlement on the server.
5. **Name: Telemote.** App Store name "Telemote: Universal TV Remote" (29 characters); the icon is a
   TV remote. Trademark search is a human action item. Working bundle id `app.telemote`.
6. **Phase flow.** After each phase Claude reports briefly and continues; it stops only when the
   human must act (keys, accounts, device tests, store settings).
7. **Build and test from Windows** through GitHub Actions (Linux for Swift packages and tools,
   the `xcode-27` macOS image for the app), and TestFlight uploads through Apple's cloud-managed
   signing with an App Store Connect API key, as in the owner's other project.
8. **The TV search runs for 5 minutes** (2026-12-14, #28). The discovery list keeps searching for up
   to 5 minutes and shows "No TVs Found" only if no TV turned up in that time. A TV that answers
   earlier shows at once, and manual IP entry and help stay reachable from the first seconds.
   "Search Again" starts a new 5 minutes. This replaces the spec's short empty-state timing; the
   spec §5 target of results in < 3 s for a TV that is on stays.

## Consequences

- App Store guideline 5.1.1(v) says apps without significant account-based features should work
  without login. A required login on a TV remote raises rejection risk. Mitigations: a value screen
  before the login, email-only data, an App Review demo account (fixed code, no email sent), Demo TV
  mode for reviewers, and in-app account deletion. The owner accepted this risk.
- First launch needs internet; a backend outage blocks new sign-ins only, not signed-in users.
- App Privacy labels must declare Email Address (linked to the user, App Functionality).
- Spec §12 "No account" and §7.2 item 18 "Backup & sync, no account" are replaced: sync can go
  through the backend, and TV credentials (tokens, client keys, certificates) never leave the device.
- Emails are personal data: retention, deletion and the Resend data processing terms go into
  `docs/PRIVACY.md` and the privacy policy.
