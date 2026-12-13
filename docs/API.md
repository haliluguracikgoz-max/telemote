# Telemote backend API (v1)

Owner: backend session. The iOS client (`ios/Packages/BackendClient`) implements exactly this
contract; any change is agreed through the CEO session first.

- Base URL: `https://<railway-domain>`; iOS reads it from `API_BASE_URL` in `ios/Config/Telemote.xcconfig`.
- JSON (UTF-8) only. Times are ISO 8601 UTC strings.
- Errors: `{ "error": { "code": "<snake_case>", "message": "<English, for logs>", "details": { ... } } }`.
  Clients show localized text chosen by `code`; they never display `message`.
- Authenticated calls send `Authorization: Bearer <accessToken>`.

## Auth (passwordless email code)

### POST /v1/auth/email/start

Request: `{ "email": "a@b.com", "locale": "tr" }` (`locale`: `en|fr|es|tr|ar`, default `en`).

`202`: `{ "resendAfterSeconds": 60, "expiresInSeconds": 600, "codeLength": 6 }`

Errors: `400 invalid_email`, `429 rate_limited` (`details.retryAfterSeconds`).
The response is the same whether or not an account exists. The first successful verify creates it.

### POST /v1/auth/email/verify

Request:
`{ "email": "a@b.com", "code": "123456", "client": { "platform": "ios", "appVersion": "0.1.0", "build": "1" } }`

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

Errors: `400 invalid_code` (`details.attemptsRemaining`), `410 code_expired`,
`429 too_many_attempts` (the code is burned; request a new one).

### POST /v1/auth/refresh

Request: `{ "refreshToken": "<opaque>" }` -> `200` session (same shape; the refresh token is rotated).
Errors: `401 invalid_refresh_token`. Reusing an already rotated token revokes the whole session family.

### POST /v1/auth/logout (authenticated)

Request: `{ "refreshToken": "<opaque>" }` -> `204`.

### GET /v1/me (authenticated)

`200`: `{ "user": { "id": "<uuid>", "email": "a@b.com", "createdAt": "..." } }`

### DELETE /v1/me (authenticated)

`204`. Deletes the account and all its server data immediately (App Store guideline 5.1.1(v)).
Subscriptions are billed by Apple; the app explains how to cancel them.

## Remote config

### GET /v1/config?platform=ios&appVersion=0.1.0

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

A kill switch set to `true` hides that brand's adapter in the app (firmware broke the protocol).

## Webhooks

### POST /v1/webhooks/revenuecat

Header `Authorization: Bearer <REVENUECAT_WEBHOOK_AUTH>`. Mirrors the `premium` entitlement per user.
Idempotent by event id; `200` after successful auth.

## Health

### GET /health

`200`: `{ "status": "ok" }` (checks Postgres).

## Security rules

- Code: 6 digits, 10-minute TTL, at most 5 verify attempts, 60 s resend cooldown, per-IP and
  per-email rate limits. Stored only as HMAC-SHA256 with a server secret; never logged.
- Access token: JWT (HS256), 15 minutes, `sub` = user id. Refresh token: 256-bit random, stored
  hashed, 90 days, rotated on every use, reuse detection per session family.
- App Review demo: when `email` equals `REVIEW_DEMO_EMAIL`, no email is sent and `REVIEW_DEMO_CODE`
  is accepted.
- Code emails are localized (en, fr, es, tr, ar; Arabic is RTL), with plain-text and HTML parts.
- Logs never contain email addresses, codes or tokens; they carry the user id only.
