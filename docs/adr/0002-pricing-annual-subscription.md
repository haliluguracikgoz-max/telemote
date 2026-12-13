# ADR 0002: Pricing: annual subscription, 24 hours free after the first login

- Status: accepted
- Date: 2026-12-13
- Decided by: the product owner
- Amended by: ADR 0003 (the free day is once per email address; account deletion keeps a marker)
- Overrides: the spec's monetization section (free tier with limits, weekly and lifetime products,
  paywall variants and placement experiments) and the matching parts of ADR 0001.

## Decision

1. **One product.** Telemote is sold as one auto-renewable subscription: duration 1 year, price
   3.99 USD (App Store price point; other storefronts follow Apple's equalization). It renews every
   year until the user cancels. Product id `app.telemote.premium.annual`, in one subscription group.
   RevenueCat: entitlement `premium`, offering `default` with this annual package. There is no
   weekly plan, no lifetime purchase and no permanent free tier.
2. **24 hours free after the first login.** The free window starts at the account's first
   successful sign-in (email code verified) and lasts 24 hours. The backend stores it
   (`trialEndsAt = firstLoginAt + 24 h`) and returns it with the server time on sign-in and on
   `GET /v1/me`. App Store free trials cannot be one day long (the shortest is 3 days), so no
   introductory offer is configured; our server enforces the window.
3. **Then purchase is required.** Access is allowed while `now < trialEndsAt` or while the RevenueCat
   entitlement `premium` is active (RevenueCat app user id = backend user id). Otherwise the app
   shows a hard paywall. Only these stay reachable behind it: the paywall itself (subscribe,
   restore purchases), sign out, account deletion, terms, privacy policy and support.
4. **Clock and offline.** The app compares `trialEndsAt` with server time (device clock plus the
   offset measured at the last sync), so changing the device clock does not extend the window.
   Offline, it uses the cached `trialEndsAt` and RevenueCat's cached customer info.
5. **App Review.** The review demo account (server configuration) gets a fresh 24-hour window at
   each sign-in, so reviewers can use the app and reach the paywall from Settings and test the
   purchase in the sandbox.
6. **No billing grace period** (product owner, 2026-12-13). App Store Connect's Billing Grace Period
   stays off: when a renewal payment fails, the `premium` entitlement ends with the paid year and
   the paywall returns. Apple keeps retrying the payment (billing retry); when it succeeds, the
   entitlement and access come back without any action in the app.

## Paywall requirements (Guideline 3.1.2)

- The localized price per year comes from StoreKit (through RevenueCat), never hard-coded.
- The paywall states that the subscription renews automatically every year until cancelled, how to
  cancel (App Store subscription settings), and links the Terms of Use (EULA) and Privacy Policy.
- **Restore Purchases** is on the paywall. Settings shows the plan and its status, the time left in
  the free window, a way to subscribe early, and **Manage subscription**.
- During the free window, a non-blocking banner shows the time left. No dark patterns: no fake
  urgency, no hidden close where closing is allowed, no pre-checked extras.

## Consequences

- PLAN Phase 2 becomes "Subscription and paywall" (issue #15). Free-tier limits, paywall variants
  and placement experiments are dropped from `/v1/config`; it keeps kill switches, the minimum app
  version and the free-window length.
- Backend: `firstLoginAt` and `trialEndsAt` per user; `serverTime` in responses. A RevenueCat
  webhook mirror of `premium` is optional and can come later.
- iOS: RevenueCat `purchases-ios` is linked to the app target only (it does not build on Linux).
  The access policy is pure logic in the `Entitlements` package, unit tested on Linux.
- A new account (new email) gets a new 24-hour window. Account deletion keeps no email data, so a
  re-registered email also gets a new window. Accepted risk at this price point.
- App Review risk: a server-side free window instead of a StoreKit free trial. Before it starts,
  the app states its length, what stops working when it ends and the annual price. If review
  objects, the fallback is a StoreKit introductory free trial (shortest: 3 days) on the same
  product, with the server window removed.
