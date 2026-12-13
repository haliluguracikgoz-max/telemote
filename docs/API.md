# Telemote backend API (v1)

Owner: backend session. The iOS client (`ios/Packages/BackendClient`) implements exactly this
contract; any change is agreed through the CEO session first. Server: [`backend/`](../backend/README.md).

- Base URL: `https://<railway-domain>`; iOS reads it from `API_BASE_URL` in `ios/Config/Telemote.xcconfig`.
  Production: `https://api-production-7463280a.up.railway.app` (a custom domain may replace it later).
- JSON (UTF-8) only. Requests with a body send `Content-Type: application/json` (at most 64 KiB).
  Unknown request fields are ignored; clients ignore unknown response fields.
- Times are ISO 8601 UTC strings without fractional seconds, e.g. `2026-12-13T10:00:00Z`
  (Foundation's `.iso8601` date decoding strategy reads them).
- Errors: `{ "error": { "code": "<snake_case>", "message": "<English, for logs>", "details": { ... } } }`.
  Clients show localized text chosen by `code`; they never display `message`. `details` is optional.
- Authenticated calls send `Authorization: Bearer <accessToken>`.

Errors any endpoint can return:

| Status | `code` | When |
| --- | --- | --- |
| 400 | `invalid_request` | Malformed JSON or a missing or invalid field (`details.issues` may list them); a body over 64 KiB answers `413` and a non-JSON body `415`, with the same code |
| 401 | `unauthorized` | Authenticated call without a live access token (missing, expired, logged out, session revoked, account deleted): refresh, then retry once |
| 404 | `not_found` | Unknown route |
| 429 | `rate_limited` | Too many requests: `details.retryAfterSeconds` (integer >= 1) and a `Retry-After` header |
| 500 | `internal_error` | Server bug; retry later |
| 503 | `service_unavailable` | Database unreachable or the feature is not configured; retry later |

## Auth (passwordless email code)

### POST /v1/auth/email/start

Request: `{ "email": "a@b.com", "locale": "tr" }`. `locale` picks the email language (`en|fr|es|tr|ar`);
a regional tag uses its language (`tr-TR` -> `tr`); anything else or none -> `en`. The address is
trimmed and lowercased.

`202`: `{ "resendAfterSeconds": 60, "expiresInSeconds": 600, "codeLength": 6 }`

Errors: `400 invalid_email`, `429 rate_limited` (`details.retryAfterSeconds`),
`503 email_unavailable` (email delivery is not configured or the send failed: try again later; the
App Review demo address keeps working).
The response is the same whether or not an account exists. The first successful verify creates it.
A new code replaces the previous one for that address once its email has been sent.

### POST /v1/auth/email/verify

Request:
`{ "email": "a@b.com", "code": "123456", "client": { "platform": "ios", "appVersion": "0.1.0", "build": "1" } }`

`client` and each of its fields are optional (kept with the session for support). Spaces and
hyphens in `code` are ignored.

`200` session:
```json
{
  "accessToken": "<jwt>",
  "accessTokenExpiresIn": 900,
  "refreshToken": "<opaque>",
  "refreshTokenExpiresIn": 7776000,
  "user": { "id": "<uuid>", "email": "a@b.com", "createdAt": "2026-12-13T10:00:00Z" },
  "isNewUser": true
}
```

`isNewUser` is `true` only on the verify that created the account. `user.email` is the normalized
(lowercase) address.

Errors: `400 invalid_email`, `400 invalid_request` (no `code`), `400 invalid_code`
(`details.attemptsRemaining`, 1 to 4), `410 code_expired` (expired, already used, replaced by a
newer code, or never requested), `429 too_many_attempts` (the 5th wrong code and every check after
it: the code is burned; request a new one), `429 rate_limited`.

### POST /v1/auth/refresh

Request: `{ "refreshToken": "<opaque>" }` -> `200` session (same shape, `isNewUser` is `false`; the
refresh token is rotated: store the new one before using the new access token).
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

`200`: `{ "user": { "id": "<uuid>", "email": "a@b.com", "createdAt": "..." } }`

### DELETE /v1/me (authenticated)

`204`. Deletes the account and all its server data immediately (App Store guideline 5.1.1(v)): the
user, every session, the entitlement mirror and pending login codes; access tokens stop working at
once. Subscriptions are billed by Apple; the app explains how to cancel them.

## Remote config

### GET /v1/config?platform=ios&appVersion=0.1.0

Unauthenticated. `platform`: `ios|android` (another value or none -> the platform-neutral document);
`appVersion` is accepted and currently unused.

`200`, cacheable with `ETag` / `If-None-Match`:
```json
{
  "minimumAppVersion": "0.1.0",
  "freeTier": { "maxTVs": 1 },
  "paywall": { "placement": "after_first_session", "variant": "default" },
  "killSwitches": {
    "samsung": false, "lg": false, "roku": false, "androidtv": false, "firetv": false,
    "vizio": false, "sony": false, "philips": false, "dlna": false
  },
  "features": { "aiAssistant": true, "casting": true, "mirroring": true }
}
```

- Every response carries a strong `ETag` and `Cache-Control: no-cache`. Send the last `ETag` in
  `If-None-Match`: `304 Not Modified` (empty body) means the cached document is current.
- The server always sends every key shown above. New keys may appear inside `freeTier` (integers),
  `paywall` (strings), `killSwitches` and `features` (booleans); clients ignore keys they do not know.
- `minimumAppVersion` is `major[.minor[.patch]]` with numeric parts.
- Values come from server defaults, overridden per platform by the operator (`backend/README.md`);
  a change reaches clients within 30 s.

A kill switch set to `true` hides that brand's adapter in the app (firmware broke the protocol).

## Webhooks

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
  is accepted (the 60 s cooldown and the per-IP limits still apply).
- No account enumeration: start answers the same for known and unknown addresses.
- Code emails are localized (en, fr, es, tr, ar; Arabic is RTL), with plain-text and HTML parts.
- Logs never contain email addresses, codes, tokens or IP addresses; they carry the user id only.
