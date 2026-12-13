// Entitlements: subscription access (ADR 0002). One auto-renewable annual subscription (entitlement
// `premium`), free for 24 hours after the account's first login, then a hard paywall. Phase 2
// (issue #15).
//
// - `AccessPolicy`: the pure decision (free window, server clock, `premium` status -> `AccessState`).
// - `ServerClock`: server time estimated from the last backend response, robust to device clock changes.
// - `AccessService`: the app's observable access state, cached for offline launches.
// - `PaywallModel`: the paywall's state machine (offer, purchase, restore).
// - `PurchaseProviding`: what the app implements with RevenueCat (ios/App/Features/Paywall).
//
// Foundation + Observation only, so it builds and is unit tested on Linux.
