# ADR 0004: Usage analytics and diagnostics are opt-in in every storefront

- Status: accepted, 2026-12-13 (CEO)
- Issue: #25
- Amends: spec §12 ("Firebase Crashlytics + Analytics with consent (GDPR/EEA consent screen on
  first launch in the EEA/UK)"), as already amended by ADR 0001 (our backend instead of Firebase)

## Context

ADR 0001 moved analytics and crash data to our own backend: `POST /v1/events` and
`POST /v1/diagnostics` (docs/API.md). The spec asks for a consent screen in the EEA and the UK.

- App Review Guideline 5.1.1(ii) asks apps to get the user's consent before collecting user or usage
  data, even when the data is anonymous, and to offer an easy way to withdraw it.
- CLAUDE.md already says analytics and diagnostics go to the backend "only with consent".
- Apple Ads measurement (#23) uses Apple's AdServices framework and sends nothing to our backend. It
  has its own rule: asked first in the EEA, the UK, Switzerland and unknown storefronts; on
  elsewhere, with a Settings switch.

## Decision

1. **One choice, everywhere.** "Share usage and diagnostics" is asked once during onboarding in
   every storefront.
   - Nothing is recorded or sent before the user answers.
   - Both answers carry equal weight, and neither is pre-selected.
2. **Off until the user agrees.** A Settings switch changes the answer at any time. Turning it off:
   - stops collection;
   - deletes the events still queued on the device;
   - stops forwarding MetricKit payloads.
3. **What it covers:**
   - anonymous usage events, from the list below;
   - MetricKit diagnostic and metric payloads, with exception message text removed on the device.

   Nothing is linked to the account: the server stores no user id, IP address or device identifier
   with either (docs/API.md).
4. **Events, version 1:**
   - `onboarding_completed`
   - `pairing_succeeded {brand, duration_ms}`
   - `pairing_failed {brand, reason}`
   - `reconnected {brand, duration_ms}`
   - `command_failed {brand, reason}`
   - `paywall_shown {reason}`
   - `purchase_completed`
   - `demo_started`
   - `update_required_shown`

   `brand` and `reason` take values only from closed enums in code (adapter ids, error cases). They
   are never free text, error messages, TV names or models, or addresses. A new event or property
   needs the CEO's OK.
5. **Apple Ads measurement** keeps the #23 rule and stays a separate choice.
6. **App Privacy (App Store Connect):** "not linked to the user, not used for tracking" for:
   - Usage Data > Product Interaction;
   - Diagnostics > Crash Data, Performance Data and Other Diagnostic Data.

   The privacy policy names both kinds of data.

## Consequences

- Every user sees one more choice during onboarding, and fewer events arrive than with an opt-out
  default.
- Analytics has no storefront logic: one consent model everywhere.
- PLAN.md (Phase 2) and the CLAUDE.md privacy rule now point here.
- **Owners:**
  - onboarding: the choice and its strings;
  - auth: the BackendClient endpoints and the Settings switch;
  - app: the consent store, the queue, the MetricKit subscriber, the wiring and the tests;
  - website: the privacy policy section;
  - backend: the docs/API.md wording;
  - CEO: the App Privacy answers.
