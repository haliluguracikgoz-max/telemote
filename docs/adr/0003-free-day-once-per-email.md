# ADR 0003: The free day is once per email address

- Status: accepted
- Date: 2026-12-13
- Decided by: the product owner ("Evet, engelle", 2026-12-13, on the CEO's proposal)
- Amends: ADR 0002, whose consequences accepted that "account deletion keeps no email data, so a
  re-registered email also gets a new window".

## Context

Deleting an account removes its user row, `trialEndsAt` included. Signing in again with the same
email address creates a new account with a new 24-hour window, so the free day could be claimed again
and again by deleting the account each time.

## Decision

1. **A marker survives the deletion.** When an account is deleted (in the app or on the website), the
   backend keeps one marker for 12 months after the deletion. The marker holds two things only: a
   keyed hash of the normalized email address and the account's `trialEndsAt`. It holds no email
   address, user id, IP address, device or TV data.
   - The hash is HMAC-SHA256 with a server secret and its own purpose prefix, separate from the
     login-code hashes. It cannot be read back as an email address and cannot be matched without
     the server secret.
2. **A new account inherits the old end.** When an account is created, the backend looks up the
   marker for that email: `trialEndsAt = min(firstLoginAt + FREE_WINDOW_HOURS, marker.trialEndsAt)`.
   A used-up free day stays used up. One cut short by a deletion only runs until its old end. The
   marker is then removed, since the new user row carries the date, and the next deletion writes a
   new one.
3. **Markers expire.** A marker is deleted 12 months after the deletion that wrote it, both by a
   daily purge and by checking the expiry at lookup.
4. **App Review is exempt.** The review demo account (`REVIEW_DEMO_EMAIL`) never gets a marker. Per
   ADR 0002 it gets a fresh window at each sign-in, and reviewers often delete the account and sign in
   again.
5. **Subscriptions are not affected.** A paid subscription belongs to the Apple ID. Restore Purchases
   moves it to the new account through RevenueCat.
6. **Disclosure.** Three places say that the marker is kept, why and for how long: the privacy
   policy (5 languages), the website's delete-account page and the in-app deletion text. The legal
   basis is our legitimate interest in preventing abuse of the free day (GDPR Art. 6(1)(f)). The
   terms say the free day is available once per email address.

## Consequences

- **Backend:**
  - A table for the markers. The marker is written in the same transaction as the account
    deletion and read when an account is created. Expired markers are purged daily.
  - Tests cover both deletion paths, the demo exemption, expiry and the `min` rule.
  - `docs/API.md` says that a new account may start with a free window that has already ended.
- **iOS:** no change to the access logic. An account whose `trialEndsAt` has already passed at the
  first sign-in gets the hard paywall with the "free access has ended" header. No text may promise a
  free day at sign-in.
- **Website:** the privacy policy, terms and delete-account page change, in all 5 languages.
- **Accepted limits:**
  - A different email address still gets a new free day; that is accepted at this price point.
  - Rotating the server secret makes old markers unmatchable, so the free day can be claimed once
    more; that is acceptable.
  - The marker is ordered before the privacy text only if the text is live first: the website
    publishes the disclosure before the backend deploys the change.
