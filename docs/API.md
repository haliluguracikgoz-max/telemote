# Telemote backend API (v1)

Owner: backend session. The iOS client (`ios/Packages/BackendClient`) implements exactly this
contract; any change is agreed through the CEO session first. Server: [`backend/`](../backend/README.md).

- Base URL: iOS reads it from `API_BASE_URL` in `ios/Config/Telemote.xcconfig`. Production:
  `https://api.telemote.help`. The Railway domain `https://api-production-7463280a.up.railway.app`
  stays as an alias that keeps answering.
- JSON (UTF-8) only. Requests with a body send `Content-Type: application/json` (at most 64 KiB;
  256 KiB for `POST /v1/events`, 1 MiB for `POST /v1/diagnostics`).
  Unknown request fields are ignored; clients ignore unknown response fields.
- Times are ISO 8601 UTC strings without fractional seconds, e.g. `2026-12-13T10:00:00Z`
  (Foundation's `.iso8601` date decoding strategy reads them).
- Errors: `{ "error": { "code": "<snake_case>", "message": "<English, for logs>", "details": { ... } } }`.
  Clients show localized text chosen by `code`; they never display `message`. `details` is optional.
- Authenticated calls send `Authorization: Bearer <accessToken>`.

Errors any endpoint can return:

| Status | `code` | When |
| --- | --- | --- |
| 400 | `invalid_request` | Malformed JSON or a missing or invalid field (`details.issues` may list them); a body over the limit answers `413` and a non-JSON body `415`, with the same code |
| 401 | `unauthorized` | Authenticated call without a live access token (missing, expired, logged out, session revoked, account deleted): refresh, then retry once |
| 404 | `not_found` | Unknown route |
| 429 | `rate_limited` | Too many requests: `details.retryAfterSeconds` (integer >= 1) and a `Retry-After` header |
| 500 | `internal_error` | Server bug; retry later |
| 503 | `service_unavailable` | Database unreachable or the feature is not configured; retry later |

## Auth (passwordless email code)

### POST /v1/auth/email/start

Request: `{ "email": "user@example.com", "locale": "tr" }`. `locale` picks the email language (`en|fr|es|tr|ar`);
a regional tag uses its language (`tr-TR` -> `tr`); anything else or none -> `en`. The address is
trimmed and lowercased.

`202`: `{ "resendAfterSeconds": 60, "expiresInSeconds": 600, "codeLength": 6 }`

Errors: `400 invalid_email`, `429 rate_limited` (`details.retryAfterSeconds`),
`503 email_unavailable` (email delivery is not configured or the send failed: try again later; the
App Review demo address keeps working).
The response is the same whether or not an account exists. The first successful verify creates it.
A new code replaces the previous one for that address once its email has been sent. Code emails come
from `Telemote <login@telemote.help>` (worth naming in the app's "no email?" help).

### POST /v1/auth/email/verify

Request:
`{ "email": "user@example.com", "code": "123456", "client": { "platform": "ios", "appVersion": "0.1.0", "build": "1" } }`

`client` and each of its fields are optional (kept with the session for support). Spaces and
hyphens in `code` are ignored.

`200` session:
```json
{
  "accessToken": "<jwt>",
  "accessTokenExpiresIn": 900,
  "refreshToken": "<opaque>",
  "refreshTokenExpiresIn": 7776000,
  "user": {
    "id": "<uuid>",
    "email": "user@example.com",
    "createdAt": "2026-12-13T10:00:00Z",
    "firstLoginAt": "2026-12-13T10:00:00Z",
    "trialEndsAt": "2026-12-14T10:00:00Z"
  },
  "isNewUser": true,
  "serverTime": "2026-12-13T10:00:00Z"
}
```

`isNewUser` is `true` only on the verify that created the account. `user.email` is the normalized
(lowercase) address. `user.firstLoginAt`, `user.trialEndsAt` and `serverTime` are described under
[Free window](#free-window). A new account's free window may already be over (`trialEndsAt` at or
before `serverTime`, with `isNewUser: true`) when the address had an account before.

Errors: `400 invalid_email`, `400 invalid_request` (no `code`), `400 invalid_code`
(`details.attemptsRemaining`, 1 to 4), `410 code_expired` (expired, already used, replaced by a
newer code, or never requested), `429 too_many_attempts` (the 5th wrong code and every check after
it: the code is burned; request a new one), `429 rate_limited`.

### POST /v1/auth/refresh

Request: `{ "refreshToken": "<opaque>" }` -> `200` session (same shape, with a fresh `serverTime`;
`isNewUser` is `false`; the refresh token is rotated: store the new one before using the new access
token).
Errors: `400 invalid_request` (no `refreshToken`), `401 invalid_refresh_token` (unknown, expired,
revoked or reused: sign in again). Reusing an already rotated token revokes the whole session
family. Exception for a lost response: the same token sent again within 60 s of its rotation, while
the token it was rotated to is still unused, gets a new session (and that unused token stops working).

### POST /v1/auth/logout (authenticated)

Request: `{ "refreshToken": "<opaque>" }` (optional; the body may be empty) -> `204`.
Revokes the caller's session (the session family of the access token) and, when given, the session
of `refreshToken` if it belongs to the same user. The access token stops working at once, so a
second call answers `401 unauthorized`; clients treat that as signed out.

### GET /v1/me (authenticated)

`200`: `{ "user": { "id": "<uuid>", "email": "user@example.com", "createdAt": "...", "firstLoginAt": "...", "trialEndsAt": "..." }, "serverTime": "..." }`

### DELETE /v1/me (authenticated)

`204`. Deletes the account and all its server data immediately (App Store guideline 5.1.1(v)): the
user, every session, the entitlement mirror and pending codes; access tokens stop working at once.
The RevenueCat customer (app user id = user id) is deleted too, through RevenueCat's REST API: it
is queued in the same transaction and retried until RevenueCat accepts it, so the answer never
waits for or depends on RevenueCat. This also deletes a customer in which our user id is only an
alias: one created anonymously before sign-in and merged by `logIn` (TestFlight builds up to 7 did
that). RevenueCat treats merged App User IDs as one customer in the SDK and the API
([Identify customers](https://www.revenuecat.com/docs/customers/identifying-customers)). v2's
[Delete a customer](https://www.revenuecat.com/docs/api-v2/customer#tag/Customer/operation/delete-customer)
does not say so itself, but a read-only v2 Get a customer for such an alias answered `200` with the
merged customer (checked 2026-12-13). After `204` the app calls the RevenueCat SDK's `logOut()`, as
on sign-out, so the SDK does not create the customer again under the deleted id. Deleting the
account does not cancel a subscription: subscriptions are billed by Apple, and the app explains how
to cancel them. The free window is once per email address: the deletion keeps a keyed hash of the
address and the account's `trialEndsAt` for 12 months, so an account created again for the address
does not get a new free window ([Free window](#free-window)). The website offers the same deletion
without the app: [Account deletion on the web](#account-deletion-on-the-web).

### Free window

ADR 0002: Telemote is one annual subscription; the first 24 hours after an account's first sign-in
are free. ADR 0003: once per email address.

- `user.firstLoginAt`: the account's first successful code verification. Set once, for every
  account including the review demo.
- `user.trialEndsAt`: the end of its free window, `firstLoginAt` + `FREE_WINDOW_HOURS` (server
  setting, default 24, served as `freeWindowHours` by `/v1/config`), or earlier when the address
  had an account before (below). Fixed when the account is created: a later change of the setting
  applies to new accounts only. `trialEndsAt` at or before `firstLoginAt` means no free window.
  `trialEndsAt` is authoritative: clients never derive it from `firstLoginAt` and
  `freeWindowHours`, which differ from it for the review demo account, for an address that had an
  account before, and after a change of the setting.
- `serverTime`: the server clock when the response was made, in verify, refresh and `GET /v1/me`
  responses. The app keeps `serverTime - deviceTime` as its clock offset and compares
  `trialEndsAt` with device time plus that offset.
- The free window is over when that time is at or after `trialEndsAt`; then access needs the
  RevenueCat entitlement `premium`. The server does not gate any endpoint on it.
- Once per email address (ADR 0003): deleting an account, in the app or on the website, keeps a
  marker for 12 months: a keyed hash of the normalized address and the account's `trialEndsAt`,
  nothing else. An account created again for the address within those 12 months gets the earlier
  of `firstLoginAt` + `FREE_WINDOW_HOURS` and the marker's `trialEndsAt`, and the marker is
  removed. So a new account (`isNewUser: true`) may start with `trialEndsAt` at or before
  `serverTime`: its free window is already over, and the app shows the paywall at once (an active
  subscription comes back with Restore Purchases). An account deleted during its free window passes
  only the remaining time to the next account. A different address gets its own free window.
- The App Review demo account (`REVIEW_DEMO_EMAIL`) gets a fresh window of at least 24 hours at
  every sign-in (verify), not on refresh; its `firstLoginAt` stays its first sign-in. Deleting it
  keeps no marker.

## Account deletion on the web

The delete-account page of the website (`https://www.telemote.help`) lets anyone delete their
account without the app: a code sent by email confirms the deletion, which removes exactly what
`DELETE /v1/me` removes, the RevenueCat customer included. Browsers may call these two endpoints
from `https://www.telemote.help` only ([CORS](#cors)).

### POST /v1/account/deletion/start

Request: `{ "email": "user@example.com", "locale": "tr" }`. The address and `locale` are read as in
`POST /v1/auth/email/start` (trimmed and lowercased; `en|fr|es|tr|ar`, `tr-TR` -> `tr`, else `en`).

`202`: `{ "resendAfterSeconds": 60, "expiresInSeconds": 600, "codeLength": 6 }`, the same answer
for every address. When an account exists, a 6-digit code that confirms the deletion is emailed in
`locale` from `Telemote <login@telemote.help>`; the email also says that deleting the account does
not cancel a subscription. For an unknown address nothing is sent and no account is created. A new
code replaces the previous deletion code for that address.

Errors: `400 invalid_email`, `429 rate_limited` (`details.retryAfterSeconds` and `Retry-After`),
`503 email_unavailable` (email delivery is not configured; this never depends on the address). A
failed send does not change the answer: no email arrives, and the person asks again after 60 s.

### POST /v1/account/deletion/confirm

Request: `{ "email": "user@example.com", "code": "123456" }`. Spaces and hyphens in `code` are
ignored.

`204`: the account and all its server data are deleted, as with `DELETE /v1/me`: every session
ends at once (a signed-in app is signed out at its next call), the RevenueCat customer is deleted
in the background, and the same free-window marker is kept ([Free window](#free-window)). Deleting
the account does not cancel a subscription.

Errors, as for `POST /v1/auth/email/verify`: `400 invalid_email`, `400 invalid_request` (no
`code`), `400 invalid_code` (`details.attemptsRemaining`, 1 to 4), `410 code_expired` (expired,
already used, replaced by a newer code, or never requested), `429 too_many_attempts` (the 5th wrong
code and every check after it: request a new code), `429 rate_limited`.

### Rules

- No account enumeration: the answers, their timing and every limit are the same for known and
  unknown addresses. Each start stores a code and counts towards the limits; for an unknown address
  that code is random and never sent. The email is sent in the background: the answer never waits
  for it.
- The limits of sign-in codes, counted separately from them: per address one code per 60 s and 5
  per hour; per IP 30 codes per hour; requests per IP: start 10 per 10 min, confirm 20 per 10 min.
- A deletion code never signs in and a sign-in code never confirms a deletion; neither replaces a
  pending code of the other kind.
- The App Review demo address (`REVIEW_DEMO_EMAIL`) behaves as in the app: no email is sent,
  `REVIEW_DEMO_CODE` confirms, and the demo account is deleted without a free-window marker (the
  next demo sign-in creates it again, with a fresh window).

### CORS

Only for these two endpoints, and only for the origin `https://www.telemote.help` (exact match;
not the apex `https://telemote.help`, not `http`):

- Every answer, errors and `429` included, carries `Access-Control-Allow-Origin:
  https://www.telemote.help` and `Access-Control-Expose-Headers: Retry-After`, plus `Vary: Origin`.
- The preflight (`OPTIONS`) answers `204` with `Access-Control-Allow-Methods: POST`,
  `Access-Control-Allow-Headers: Content-Type` and `Access-Control-Max-Age: 600`.
- No credentials: no cookies, no `Access-Control-Allow-Credentials`. Other origins and every other
  endpoint get no CORS headers, so the page must be served from `https://www.telemote.help`.

## Remote config

### GET /v1/config?platform=ios&appVersion=0.1.0

Unauthenticated. `platform`: `ios|android` (another value or none -> the platform-neutral document);
`appVersion` is accepted and currently unused.

`200`, cacheable with `ETag` / `If-None-Match`:
```json
{
  "minimumAppVersion": "0.1.0",
  "freeWindowHours": 24,
  "killSwitches": {
    "samsung": false, "lg": false, "roku": false, "androidtv": false, "firetv": false,
    "vizio": false, "sony": false, "philips": false, "dlna": false
  },
  "features": { "aiAssistant": true, "casting": true, "mirroring": true }
}
```

- Every response carries a strong `ETag` and `Cache-Control: no-cache`. Send the last `ETag` in
  `If-None-Match`: `304 Not Modified` (empty body) means the cached document is current.
- The server always sends every key shown above. New keys may appear inside `killSwitches` and
  `features` (booleans); clients ignore keys they do not know.
- `minimumAppVersion` is `major[.minor[.patch]]` with numeric parts.
- `freeWindowHours` is the free window new accounts get (whole hours, 0 to 720); it always equals
  the server's `FREE_WINDOW_HOURS` (see [Free window](#free-window)). For display, such as "24 hours
  free"; each account's own end is `user.trialEndsAt`.
- Other values come from server defaults, overridden per platform by the operator
  (`backend/README.md`); a change reaches clients within 30 s.

A kill switch set to `true` hides that brand's adapter in the app (firmware broke the protocol).

## Analytics and diagnostics

Consented usage events and MetricKit diagnostics. The app sends them only after the user agrees:
it asks once during onboarding in every storefront, sends nothing before the answer, and a Settings
switch withdraws consent at any time ([ADR 0004](adr/0004-analytics-consent.md), which also lists
the v1 events). It never puts IP or MAC addresses, device or network names, Wi-Fi names or TV
identifiers in them. Both endpoints take a signed-in app (`Authorization: Bearer <accessToken>`)
only to keep strangers out: the server stores no user id, session, IP address or device identifier
with what it receives, so nothing here is linked to the account (and account deletion has nothing
to remove here). The token is checked before the body is read.

Both take the same `client`, the app build that sends; optional fields may be absent or `null`:

| Field | | Value |
| --- | --- | --- |
| `platform` | required | `ios` or `android` |
| `appVersion` | required | `major[.minor[.patch]]` with numeric parts |
| `build` | optional | 1 to 16 letters, digits or dots |
| `osVersion` | optional | 1 to 4 numeric parts, e.g. `26.1` |
| `environment` | optional | `production` (store build), `beta` (TestFlight) or `development` |
| `locale` | optional, events | the app language; kept only as `en`, `fr`, `es`, `tr` or `ar` (`tr-TR` -> `tr`) |

### POST /v1/events (authenticated)

Request, at most 100 events:
```json
{
  "client": { "platform": "ios", "appVersion": "0.1.0", "build": "3", "osVersion": "26.1", "locale": "tr", "environment": "production" },
  "events": [
    { "name": "pairing_succeeded", "at": "2026-12-13T10:00:00Z", "properties": { "brand": "samsung", "duration_ms": 2350 } }
  ]
}
```

`202`: `{ "accepted": 1, "rejected": 0 }`. Accepted events are stored; refused events are dropped,
never stored. Either way the batch is done: the app deletes it from its queue.

Each event:
- `name`: snake_case, `^[a-z][a-z0-9_]{0,63}$`.
- `at`: when it happened, ISO 8601 with `Z` or an offset (fractional seconds allowed), by the
  device clock corrected with the server clock offset ([Free window](#free-window), `serverTime`).
  Refused when more than 30 days before or more than a day after the server clock.
- `properties` (optional): an object of at most 20 entries. Keys are snake_case,
  `^[a-z][a-z0-9_]{0,39}$`. Values are `true` or `false`, finite numbers, or strings of 1 to 64
  characters from `A-Z`, `a-z`, `0-9`, `.`, `_` and `-` (no spaces).
- As a safety net for the privacy rules, an event is also refused when a property key names an
  identifier, or a string value looks like one:
  - a key with a `_`-separated part `ip`, `ipv4`, `ipv6`, `mac`, `ssid`, `bssid`, `email`,
    `phone`, `address`, `serial`, `udid`, `uuid`, `idfa`, `idfv`, `imei`, `token`, `password`,
    `hostname`, `lat`, `lng`, `lon`, `latitude` or `longitude`, or with `user`, `account`,
    `device`, `tv`, `network`, `wifi`, `host` or `person` followed by `name` or `id` (`device_name`,
    `tv_id`, `user_id`);
  - a value of four dot-separated numbers (an IPv4 address), or of 12 or more hex digits once `-`,
    `.` and `_` are removed (a MAC address, UUID, serial number or hash).

Errors: `400 invalid_request` (not an object; `client` missing or malformed; `events` missing, not a
list, empty or longer than 100), `401 unauthorized`, `413` (body over 256 KiB), `429 rate_limited`
(30 requests per 10 minutes per IP). The app keeps unsent events on the device: after `202` or
`400` it deletes the batch; after `401` it refreshes and retries once; after `429`, a `5xx` or a
network failure it keeps the batch and retries later (`Retry-After` on `429`).

### POST /v1/diagnostics (authenticated)

One MetricKit payload per request, at most 1 MiB:
```json
{
  "client": { "platform": "ios", "appVersion": "0.1.0", "build": "3", "osVersion": "26.1", "environment": "production" },
  "kind": "metrickit_diagnostic",
  "payload": { "timeStampBegin": "2026-12-12 10:00:00 +0000", "crashDiagnostics": [] }
}
```

- `kind`: `metrickit_diagnostic` (an `MXDiagnosticPayload`: crashes, hangs, CPU and disk-write
  exceptions, launch diagnostics) or `metrickit_metric` (an `MXMetricPayload`: daily metrics). New
  kinds may be added for Android.
- `payload`: the payload's `jsonRepresentation()`, a JSON object that is not empty. MetricKit fills
  it with build, device-model, time and call-stack data; only exception messages
  (`objectiveCexceptionReason`) are free text, and the app removes anything personal from them
  before sending.
- The server stores the payload with three changes: email addresses, IPv4, IPv6 and MAC addresses
  and JWT-like tokens in keys and string values become `[email]`, `[ip]`, `[mac]` and `[token]`
  (binary UUIDs, times and memory ranges stay); NUL characters are removed and unpaired surrogates
  become U+FFFD; containers nested more than 1024 levels deep (about 500 stack frames) become
  `"[truncated]"`.

`204` once stored. Errors: `400 invalid_request` (`client` missing or malformed; `kind` missing or
unknown; `payload` missing, not an object or empty), `401 unauthorized`, `413` (body over 1 MiB:
drop the payload, it will never fit), `429 rate_limited` (20 requests per hour per IP). Retry `401`,
`429` and `5xx` as for events.

### Retention

Events are deleted a year (365 days) after they arrive, diagnostics 90 days after they arrive: the
server's hourly maintenance job deletes them. The database's backups (daily, weekly and monthly,
each kept at most 89 days) still hold a deleted row for up to 89 days. As events and diagnostics
are linked to no account, they cannot be looked up, exported or deleted for one person.

## Webhooks

Webhooks are registered on the production host: `https://api.telemote.help/v1/webhooks/<provider>`.

### POST /v1/webhooks/revenuecat

Header `Authorization: Bearer <REVENUECAT_WEBHOOK_AUTH>` (the bare secret is accepted too).
Mirrors the `premium` entitlement per user. Idempotent by event id; `200` after successful auth:
`{ "outcome": "applied" | "ignored" | "duplicate" }`. Errors: `401 unauthorized` (missing or wrong
secret), `503 service_unavailable` (secret not configured); a processing failure answers `5xx` and
RevenueCat retries.

The RevenueCat app user id is the backend user id; events for unknown ids are acknowledged and
ignored. Only events whose `entitlement_ids` contain `premium` change the mirror:

| Event type | Mirror |
| --- | --- |
| `INITIAL_PURCHASE`, `RENEWAL`, `UNCANCELLATION`, `PRODUCT_CHANGE`, `SUBSCRIPTION_EXTENDED`, `REFUND_REVERSED`, `PURCHASE_REDEEMED` | Active until `expiration_at_ms`, renews |
| `NON_RENEWING_PURCHASE`, `TEMPORARY_ENTITLEMENT_GRANT` | Active until `expiration_at_ms` (none = lifetime), does not renew |
| `CANCELLATION` | Active until expiry, does not renew; a refund (`cancel_reason` `CUSTOMER_SUPPORT`) ends it now |
| `EXPIRATION` | Inactive |
| `TRANSFER` | Moves the mirror from `transferred_from` to `transferred_to` |
| Anything else (`BILLING_ISSUE`, `SUBSCRIPTION_PAUSED`, `TEST`, ...) | No change (`ignored`) |

An event older than the last applied one (`event_timestamp_ms`) does not overwrite newer state.

### POST /v1/webhooks/resend

Resend's `email.received` webhook: mail to support@, postmaster@ and abuse@telemote.help is
forwarded to the inbox in `SUPPORT_FORWARD_TO` (operations: `backend/README.md`, Support mail). The
body is read as raw text, at most 256 KiB.

When `RESEND_WEBHOOK_SECRET` (`whsec_...`) is set, a Svix signature is required: headers `svix-id`,
`svix-timestamp` (Unix seconds, within 5 minutes) and `svix-signature`, one or more space-separated
`v1,<base64>` values, each an HMAC-SHA256 of `<svix-id>.<svix-timestamp>.<body>` keyed with the
base64-decoded part of the secret. Without the secret signatures are not checked, and unsigned
events cause at most 30 Resend lookups a minute (over that: `503`).

The payload is never trusted: the email is read from Resend by `data.email_id` (letters, digits,
`-` and `_` only). It is forwarded when its `to`, `cc` or `received_for` holds one of the three
addresses (any letter case) and it cannot start a mail loop. Exactly once per email id.

`200` (acknowledged, Resend does not retry): `{ "outcome": "forwarded" | "duplicate" }` or
`{ "outcome": "ignored", "reason": "..." }`:

| `reason` | When |
| --- | --- |
| `event_type` | Not `email.received` |
| `invalid_payload` | No usable `data.email_id` or recipient lists |
| `not_support_address` | None of the three addresses in `to`, `cc` or `received_for` (in the event, or in the email as Resend has it) |
| `not_found` | Resend has no email with that id |
| `own_domain_sender` | Sender on telemote.help or a subdomain |
| `auto_submitted` | Automatic reply (`Auto-Submitted` other than `no`, `X-Autoreply`, `X-Autorespond`, `Precedence: auto_reply`) |
| `forward_marker` | Carries `X-Telemote-Forwarded`, the header of our own forwards |

Errors: `400 invalid_request` (body not JSON), `401 unauthorized` (signature missing, wrong or
outside the tolerance), `413` (body over 256 KiB), `503 service_unavailable` (forwarding is not
configured, or it failed: Resend retries for about 27 hours).

## Health

### GET /health

`200`: `{ "status": "ok", "version": "<commit or deployment id>" }` (checks Postgres, 3 s timeout).
`503`: `{ "status": "unavailable", "version": "..." }`. Both with `Cache-Control: no-store`.

## Security rules

- Code: 6 digits, 10-minute TTL, at most 5 verify attempts, 60 s resend cooldown, per-IP and
  per-email rate limits. Stored only as HMAC-SHA256 with a server secret; never logged.
  Limits: per address one code per 60 s and 5 per hour; per IP 30 codes per hour. Request limits
  per IP: start 10 per 10 min, verify 20 per 10 min, refresh 60 per min, all routes 300 per min.
- Access token: JWT (HS256), 15 minutes, `sub` = user id, `sid` = session family id,
  `iss` = `telemote-api`, `aud` = `telemote-app`; clients treat it as opaque. Every authenticated
  call also checks that the session is live, so logout, reuse detection and account deletion take
  effect at once. Refresh token: 256-bit random (43 base64url characters), stored hashed, 90 days,
  rotated on every use, reuse detection per session family.
- App Review demo: when `email` equals `REVIEW_DEMO_EMAIL`, no email is sent and `REVIEW_DEMO_CODE`
  is accepted. App Review signs in on several devices at the same time, so the sign-in code is
  shared: a start within the 60 s cooldown answers `202` for the code that is already pending (no new
  code, no new attempts), and the code stays usable after a sign-in until it expires or its 5 attempts
  are used up. The per-IP limits apply as usual; every sign-in renews its free window.
- No account enumeration: sign-in start and both web deletion endpoints answer the same for known
  and unknown addresses.
- Account deletion codes (web) follow the same code rules and limits as sign-in codes, counted
  separately; request limits per IP: deletion start 10 per 10 min, confirm 20 per 10 min.
- Code emails (sign-in and account deletion) are localized (en, fr, es, tr, ar; Arabic is RTL),
  with plain-text and HTML parts.
- Logs never contain email addresses, codes, tokens or IP addresses; they carry the user id only.
  Analytics and diagnostics logs carry counts, refusal reasons and the payload kind, never the
  user id or any content.
  Support mail logs carry Resend email ids and outcomes, never addresses, subjects, bodies or
  attachment names. RevenueCat customer deletion logs carry outcomes, HTTP statuses and RevenueCat
  error types, never ids or addresses.
