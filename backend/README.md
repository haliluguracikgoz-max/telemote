# Telemote backend

The server side of Telemote, hosted on Railway: passwordless email-code sign-in (Resend), sessions,
the free window after an account's first sign-in (ADR 0002), once per email address (ADR 0003),
account deletion (in the app and on the website, the RevenueCat customer included), remote config with per-brand kill switches, the
RevenueCat webhook that mirrors the `premium` entitlement, consented analytics events and MetricKit
diagnostics (linked to no account), and the forwarding of mail sent to support@telemote.help
(Resend receiving). The HTTP contract is [`docs/API.md`](../docs/API.md).

Stack: Node 22, TypeScript (ESM), Fastify 5, @fastify/rate-limit, Drizzle ORM + node-postgres,
zod, jose (JWT), Resend; tests with vitest on PGlite (in-memory Postgres); bundled with tsup.

## Layout

```
src/
  server.ts            process entry: config, Postgres pool, mailer, maintenance and RevenueCat
                       deletion timers, shutdown
  migrate.ts           applies drizzle/*.sql (Railway pre-deploy command)
  app.ts               Fastify instance: error handler, JSON parser, rate limits, /health, routes
  config.ts            zod-validated environment
  routes/              HTTP layer (auth, me, account deletion on the web, config, analytics and
                       diagnostics, webhooks, bearer guard)
  services/            login codes, users, account deletion, sessions, remote config, RevenueCat
                       (webhook, customer deletion), telemetry (analytics events, diagnostics),
                       support mail, maintenance
  email/               Resend mailer, localized code emails (en, fr, es, tr, ar), support forwards
  db/                  Drizzle schema and pool
  lib/                 crypto, logging/redaction, validation, time helpers
drizzle/               generated SQL migrations (committed)
test/                  vitest suites, one per area
```

## Run locally

Requires Node >= 22.12 and pnpm 10 (`corepack enable` picks the version from `package.json`).

```sh
cd backend
pnpm install
pnpm test          # whole suite on in-memory PGlite, no database needed
pnpm typecheck
```

To run the server you need a Postgres database:

```sh
cp .env.example .env          # set DATABASE_URL; leave the secrets empty for random dev values
pnpm migrate:dev              # apply migrations
pnpm dev                      # http://localhost:3000, restarts on change
curl localhost:3000/health
```

Without `RESEND_API_KEY` email sign-in answers `503 email_unavailable`; set `REVIEW_DEMO_EMAIL` and
`REVIEW_DEMO_CODE` in `.env` to sign in locally without email.

| Command | What it does |
| --- | --- |
| `pnpm dev` | Run `src/server.ts` with tsx in watch mode (loads `.env` if present) |
| `pnpm build` | Bundle `src/server.ts` and `src/migrate.ts` into `dist/` |
| `pnpm start` | Run the bundle (`node dist/server.js`) |
| `pnpm migrate` / `pnpm migrate:dev` | Apply migrations from the bundle / from source |
| `pnpm db:generate` | Generate a new SQL migration after editing `src/db/schema.ts` |
| `pnpm typecheck` | `tsc` over `src/` and `test/` |
| `pnpm test` | vitest |

### Tests against a real Postgres

The suite uses PGlite by default. To run it against Postgres (as CI does), point
`TEST_DATABASE_URL` at a disposable database whose name contains `test`; the suite drops and
recreates its schema on every run:

```sh
TEST_DATABASE_URL=postgres://postgres:postgres@localhost:5432/telemote_test pnpm test
```

## Environment variables

Every variable, with an empty value, is listed in [`.env.example`](.env.example). Empty strings
count as unset. The process refuses to start when a value is invalid.

| Variable | Default | Notes |
| --- | --- | --- |
| `NODE_ENV` | `development` | The Docker image sets `production`, which makes both secrets below mandatory |
| `HOST` / `PORT` | `0.0.0.0` / `3000` | Railway injects `PORT` |
| `LOG_LEVEL` | `info` | `fatal` ... `trace`, or `silent` |
| `TRUST_PROXY_HOPS` | `1` | Proxies in front of the API (Railway edge = 1); decides the client IP for rate limits |
| `DATABASE_URL` | none | Without it only `/health` is served (503) |
| `DB_POOL_MAX` | `10` | Connections per replica |
| `JWT_SECRET` | random per process | HS256 key, 32+ chars; rotating it signs everyone out of their access tokens (refresh still works) |
| `CODE_HMAC_SECRET` | random per process | Keys code, email and IP hashes and the deleted-account markers, 32+ chars; rotating it invalidates pending codes, resets the per-email limits and makes existing markers unmatchable |
| `RESEND_API_KEY` | none | Set by the owner; a full access key (support mail forwarding reads received emails). Without it email start answers `503 email_unavailable` (review demo still works) |
| `RESEND_FROM` | `Telemote <login@telemote.help>` | Must be an address on a domain verified in the Resend account of the key (`telemote.help` for ours) |
| `APP_NAME` | `Telemote` | Product name inside the email |
| `SUPPORT_FORWARD_TO` | none | One address, not on `telemote.help`, that receives mail sent to support@, postmaster@ and abuse@telemote.help; never logged. Without it (or without `RESEND_API_KEY`) the Resend webhook answers 503 |
| `SUPPORT_FORWARD_FROM` | `Telemote Support <support@telemote.help>` | Sender of the forwards; must be on the verified domain |
| `RESEND_WEBHOOK_SECRET` | none | Signing secret of the Resend webhook (`whsec_...`). Without it signatures are not checked: every email is still read from Resend by id, and unsigned events may cause at most 30 lookups a minute |
| `REVENUECAT_WEBHOOK_AUTH` | none | 16+ chars; without it the webhook answers 503 |
| `REVENUECAT_SECRET_API_KEY` | none | Set by the owner: a RevenueCat REST API v2 secret key (`sk_...`) with only `customer_information:customers:read_write`, used to delete the RevenueCat customer of a deleted account. Without it (or without `REVENUECAT_PROJECT_ID`) accounts are still deleted and their RevenueCat deletions wait in `revenuecat_deletions` |
| `REVENUECAT_PROJECT_ID` | none | Set by the owner: the RevenueCat Project ID (`proj...`, not secret), part of the v2 URL |
| `REVIEW_DEMO_EMAIL` / `REVIEW_DEMO_CODE` | none | Both or neither; the code is 6 digits |
| `FREE_WINDOW_HOURS` | `24` | Free window after an account's first sign-in, whole hours 0 to 720 (ADR 0002). Fixed per account when it is created, so a change applies to new accounts only; a deleted account's marker can make it shorter (ADR 0003); served as `freeWindowHours` by `/v1/config` |
| `REMOTE_CONFIG_JSON` | none | Partial JSON merged over the built-in config defaults |
| `REMOTE_CONFIG_CACHE_SECONDS` | `30` | How long one replica reuses a computed config document |
| `REFRESH_REUSE_GRACE_SECONDS` | `60` | Retry window after a lost refresh response; `0` = strict |

`RAILWAY_GIT_COMMIT_SHA` / `RAILWAY_DEPLOYMENT_ID` (set by Railway) become the `version` in `/health`.

## Deploy (Railway)

Production base URL: `https://api.telemote.help` (custom domain, certificate managed by Railway).
The Railway domain `https://api-production-7463280a.up.railway.app` stays as an alias that keeps
answering; webhooks (RevenueCat, Resend) are registered on `api.telemote.help`. Region us-west2.
Nothing in the API depends on its own host name (no cookies or absolute URLs). The only CORS rule
lets the website (`https://www.telemote.help`) call the two web account deletion endpoints.

Project `telemote`, environment `production`, two services:

- **Postgres**: Railway's Postgres template.
- **api**: this folder, built with the `Dockerfile`.

Settings of the `api` service (set in the dashboard or through the Railway API; Railway's config
as code files are deprecated, so the repository carries no `railway.json`):

| Setting | Value |
| --- | --- |
| Source | `railway up` from `backend/` for now; later the GitHub repo with root directory `/backend` |
| Builder | Dockerfile, path `Dockerfile` |
| Pre-deploy command | `node dist/migrate.js` (a failure stops the deploy; the old version keeps serving) |
| Healthcheck path | `/health`, timeout 120 s |
| Restart policy | On failure, 10 retries |
| Draining | 10 s between SIGTERM and SIGKILL (the server finishes in-flight requests) |
| Networking | Custom domain `api.telemote.help` (DNS at GoDaddy) and the Railway-generated domain |

Variables of the `api` service (names only; values live in Railway). The repository is public:
never put one of their values in it, in an issue or in a CI log.

| Variable | Value |
| --- | --- |
| `DATABASE_URL` | Reference `${{Postgres.DATABASE_URL}}` (private network) |
| `JWT_SECRET`, `CODE_HMAC_SECRET` | Random, generated server-side |
| `REVENUECAT_WEBHOOK_AUTH` | Random, generated server-side; managed by the owner, who copies it into RevenueCat (see RevenueCat below) |
| `REVIEW_DEMO_EMAIL` | The App Review sign-in address on `telemote.help`, kept only in Railway and App Store Connect |
| `REVIEW_DEMO_CODE` | Random 6 digits, generated server-side; give it to App Review in App Store Connect |
| `RESEND_FROM` | `Telemote <login@telemote.help>` (set by the CEO session; do not change it) |
| `APP_NAME` | `Telemote` |
| `RESEND_API_KEY` | Set by the owner (full access: support mail forwarding reads received emails) |
| `SUPPORT_FORWARD_TO` | The inbox for support mail, set by the CEO session; kept only in Railway |
| `RESEND_WEBHOOK_SECRET` | Set by the owner: the signing secret of the Resend webhook |
| `REVENUECAT_SECRET_API_KEY` | Set by the owner: RevenueCat v2 secret key for customer deletion (see RevenueCat below) |
| `REVENUECAT_PROJECT_ID` | Set by the owner: the RevenueCat Project ID (see RevenueCat below) |

Deploy a new version from this folder (`--path-as-root` makes `backend/` the build context even when
the CLI is linked from the repository root):

```sh
cd backend
railway link --project telemote --environment production --service api   # once per machine
railway up . --path-as-root --service api --detach
```

Railway builds the image, runs the pre-deploy migrations against the new image, starts it and
switches traffic once `/health` answers 200.

## Database migrations

1. Edit `src/db/schema.ts`.
2. `pnpm db:generate` writes `drizzle/NNNN_<name>.sql` and updates `drizzle/meta/`; review the SQL.
3. Commit both. The next deploy applies it in the pre-deploy step (`node dist/migrate.js`), before
   the new version receives traffic, so keep migrations backward compatible with the running
   version (add columns as nullable or with defaults; drop in a later release).

## Operations

### Remote config and kill switches

`GET /v1/config` is built from the defaults in `src/services/remote-config.ts`, then
`REMOTE_CONFIG_JSON`, then rows of the `config_overrides` table (platform `*` first, then the
requested platform). A row sets one dotted key; a row that would make the document invalid is
skipped and logged (`config override skipped`), so a typo never takes the endpoint down.
Changes are visible within `REMOTE_CONFIG_CACHE_SECONDS` (30 s) on every replica. Run SQL from
the Postgres service's Data tab or `railway connect Postgres`:

```sql
-- Kill the LG adapter on every platform (firmware broke the protocol)
INSERT INTO config_overrides (platform, key, value, note)
VALUES ('*', 'killSwitches.lg', 'true', 'webOS 25 pairing broken')
ON CONFLICT (platform, key) DO UPDATE SET value = EXCLUDED.value, note = EXCLUDED.note, updated_at = now();

-- Raise the minimum iOS version
INSERT INTO config_overrides (platform, key, value) VALUES ('ios', 'minimumAppVersion', '"1.2.0"')
ON CONFLICT (platform, key) DO UPDATE SET value = EXCLUDED.value, updated_at = now();

-- Undo an override
DELETE FROM config_overrides WHERE platform = '*' AND key = 'killSwitches.lg';
```

`value` is JSON: booleans and numbers bare, strings in double quotes. New keys are allowed inside
`killSwitches` and `features` (booleans); the top level is fixed. `freeWindowHours` cannot be
overridden: it always equals `FREE_WINDOW_HOURS`, the window the server grants.

### Analytics and diagnostics

`POST /v1/events` stores consented usage events in `analytics_events` and `POST /v1/diagnostics`
stores MetricKit payloads in `diagnostic_reports` (docs/API.md, Analytics and diagnostics). Both
need a signed-in app, but no user id, session, IP address or device identifier is stored or logged
with them: rows hold the event or payload, the times and the app build (`platform`, `app_version`,
`build`, `os_version`, `environment`, and the app language for events). As a safety net behind the
app, events whose property keys name an identifier or whose values look like an IP or MAC address,
UUID or serial number are refused, and diagnostics have email, IP and MAC addresses and tokens
masked (`src/services/telemetry.ts`). Events are deleted a year after they arrive, diagnostics after
90 days. The app sends nothing without the user's consent, and only after the privacy policy
describes it. Read them with SQL (Data tab or `railway connect Postgres`); leave out test builds with
`environment`:

```sql
-- Events per day and name over the last 30 days (store builds)
SELECT date_trunc('day', occurred_at) AS day, name, count(*)
FROM analytics_events
WHERE occurred_at > now() - interval '30 days' AND environment = 'production'
GROUP BY 1, 2 ORDER BY 1, 2;

-- An event's results by brand
SELECT properties->>'brand' AS brand, count(*) FROM analytics_events
WHERE name = 'pairing_succeeded' GROUP BY 1 ORDER BY 2 DESC;

-- Crash reports per app version
SELECT app_version, build, count(*) FROM diagnostic_reports
WHERE kind = 'metrickit_diagnostic' AND payload ? 'crashDiagnostics'
GROUP BY 1, 2 ORDER BY 1, 2;
```

Call stacks carry binary UUIDs and offsets; symbolicate them with the build's dSYMs (`atos`).

### Email (Resend)

1. The owner creates a Resend API key with full access (forwarding support mail reads received
   emails, which a sending-only key may not) and sets `RESEND_API_KEY` on the `api` service. Until
   then email sign-in answers `503 email_unavailable`.
2. Our domain is `telemote.help` (DNS at GoDaddy). Resend verified it (region eu-west-1; click and
   open tracking off), and its DKIM signature on `d=telemote.help` aligns with the domain's DMARC
   record (`p=quarantine`, relaxed alignment). Code emails come from `RESEND_FROM`,
   `Telemote <login@telemote.help>`. `telemote.app` belongs to someone else: never send from it or
   link to it.

Each code email is sent with a Resend idempotency key (`login-code/<code id>` or
`account-deletion-code/<code id>`), so client retries never send duplicates. A failed sign-in code
send answers `503 email_unavailable` and does not count towards the per-email cooldown. An account
deletion code is sent in the background, so the answer never waits for it and does not show whether
the account exists: a failed send is only logged (`account deletion code email failed`), and the
person asks again after the cooldown.

### Support mail (Resend receiving)

Mail to `support@`, `postmaster@` and `abuse@telemote.help` reaches the owner's inbox
(`SUPPORT_FORWARD_TO`) through the API (issue #18):

1. Resend receives all mail for `telemote.help` (MX record on the root domain, at GoDaddy).
2. A Resend webhook for the event `email.received` posts to
   `https://api.telemote.help/v1/webhooks/resend`; its signing secret is `RESEND_WEBHOOK_SECRET`.
3. The API reads the email from Resend by id (the webhook carries metadata only and is never
   trusted) and keeps it only when its `to`, `cc` or `received_for` names one of the three
   mailboxes. It sends a new email from `SUPPORT_FORWARD_FROM` to `SUPPORT_FORWARD_TO`: the original
   subject; a short preface naming the sender, date and recipients; the original HTML and text; and
   the attachments, up to 25 MiB in total (larger ones are named in the preface). `Reply-To` is the
   original Reply-To or sender, so a reply from the inbox goes straight to the customer.

Mail to any other address on the domain is acknowledged and dropped. To prevent mail loops, these
are not forwarded either: senders on `telemote.help` or a subdomain; automatic replies
(`Auto-Submitted` other than `no`, `X-Autoreply`, `X-Autorespond`, `Precedence: auto_reply`); and
earlier forwards (every forward carries `X-Telemote-Forwarded: 1` and
`Auto-Submitted: auto-forwarded`). Test from an address outside `telemote.help`.

Exactly once: forwarded email ids are kept in `forwarded_emails`, and each send carries the Resend
idempotency key `support-forward/<email id>`. Any failure to forward answers 503. Resend retries
(at once, then after 5 s, 5 min, 30 min, 2 h, 5 h, 10 h and 10 h), then lists the delivery as failed
on its Webhooks page, where it can be replayed. It disables an endpoint that keeps failing and
emails the account owner. The log line `support forward failed` names the step, the kind of failure
(`transient`, `config`, `permanent`) and Resend's error name. `restricted_api_key` means the API key
cannot read received mail: the owner creates a full access key.

Logs carry the Resend email id, the outcome (`forwarded`, `duplicate`, `ignored` with a reason, or
`failed`) and a count per process, never addresses, subjects, bodies or attachment names.

### RevenueCat

In RevenueCat: Project settings -> Integrations -> Webhooks -> URL
`https://api.telemote.help/v1/webhooks/revenuecat`, Authorization header value
`Bearer <REVENUECAT_WEBHOOK_AUTH>` (copy the value from the Railway variable yourself), all events,
both environments. The app configures the RevenueCat SDK with the backend user id as app user id.
The mirror lives in the `entitlements` table; processed event ids in `revenuecat_events`.

#### Customer deletion (REST API v2)

When an account is deleted (in the app or on the website), the API deletes the RevenueCat customer
whose app user id is the user id: `DELETE https://api.revenuecat.com/v2/projects/<project id>/customers/<user id>`.
API v2 is used because its secret keys can be limited to the one permission this needs. A v2 key
belongs to one project and the project id is part of the URL, hence two variables. Owner steps,
once:

1. RevenueCat dashboard -> the Telemote project -> Project settings -> API keys -> **+ New** (a
   secret API key).
2. Name it `telemote-api-account-deletion`, choose API version **V2**.
3. Permissions: under Customer information, give **Customers** read and write access
   (`customer_information:customers:read_write`); leave every other permission at no access.
4. Generate, then copy the key (`sk_...`). Paste it only into Railway: project `telemote` ->
   service `api` -> Variables -> `REVENUECAT_SECRET_API_KEY`.
5. RevenueCat -> Project settings -> General -> **Project ID** (looks like `proj1ab2c3d4`) ->
   Railway variable `REVENUECAT_PROJECT_ID` on the same service.
6. Deploy the staged variable changes (Railway redeploys `api`). The startup warning
   `RevenueCat customer deletion is not configured` disappears, and deletions queued before (if any)
   go through within a minute: log line `revenuecat customer deleted`.

How it works: the account deletion transaction queues a row in `revenuecat_deletions` (user id,
attempts, next attempt, last error: no email), so the account is gone whatever RevenueCat does. One
call follows right after the commit; failed calls are retried by every replica's worker (each
minute, `FOR UPDATE SKIP LOCKED`, so a row is never called twice at once) after 1 min, 5 min,
30 min, 2 h, then every 6 h until it succeeds; a `429` waits at least its `Retry-After`. A `2xx`
(RevenueCat queues the deletion) or a `404` naming no other error (no such customer, e.g. never
opened the paywall) removes the row. Without both variables nothing is called and rows wait.

Log lines (no ids, no emails, never the key): `revenuecat customer deleted` (`outcome` `deleted` or
`not_found`, `attempts`); `revenuecat customer deletion failed` with `failure` (`transient`: warn
level, heals itself; `auth` or `rejected`: error level, needs a look), `status`, RevenueCat's
`errorType`, `attempts` and `retryInSeconds`. `failure: auth` (401, 403, `authorization_error`)
means a wrong or revoked key, a missing permission, or a project id the key does not belong to: fix
the variable; queued rows then go through on their next attempt (at most 6 h later). Pending rows:
`SELECT attempts, next_attempt_at, last_error FROM revenuecat_deletions;`.

Deleting the customer does not cancel an App Store subscription (the deletion code email and the
app say so). The app calls the SDK's `logOut()` after the deletion, so the SDK does not create the
customer again under the deleted id.

### App Review demo

App Store Connect -> App Review Information -> sign-in: email = the `REVIEW_DEMO_EMAIL` variable,
code = the `REVIEW_DEMO_CODE` variable. Neither value belongs in this repository; change them in
Railway and App Store Connect together. The address is on `telemote.help` with a local part that
cannot be guessed, and it needs no mailbox: no email is sent for it. The per-email hourly limit is
skipped for it, and several devices can sign in at the same time: within the 60 s cooldown they share
the pending code, which works until it expires or its 5 attempts are used up (the per-IP limits still
apply). Every demo sign-in renews the account's free window to at least 24 hours from then, so
reviewers always get in, and is logged as `review demo login` with the user id.

### Logs and privacy

Logs are JSON (pino). Request logs carry the method, the route pattern and the status, never the
URL query, headers or bodies. Email addresses, codes, tokens and IPs are never logged; error
messages and database errors are redacted before logging (`src/lib/log.ts`). Emails and IPs are
stored only as keyed hashes in `login_codes`; `users.email` is the only plain email. Support mail
is not stored: `forwarded_emails` keeps Resend ids and times only. RevenueCat customer deletion
logs carry outcomes, statuses and error types only; `revenuecat_deletions` keeps the user id until
RevenueCat accepts the deletion. `deleted_account_markers` keeps a keyed hash of a deleted
account's address (purpose prefix `deleted-account:`, so it never equals the `login_codes` hash)
and its `trialEndsAt`, for 12 months; logs only say whether a marker was kept or used
(`freeWindowMarker`), never the address or the hash. `analytics_events` and `diagnostic_reports`
hold no user id, session or IP; their logs carry counts and reasons (`analytics events rejected`)
or the kind and mask counts (`diagnostics stored`), never content.

### Account deletion

Two ways, same effect: `DELETE /v1/me` in the app, or the website's delete-account page, which calls
`POST /v1/account/deletion/start` (emails a code when the account exists; same answer either way)
and `POST /v1/account/deletion/confirm` (docs/API.md, Account deletion on the web). Either deletes
the user row; sessions, refresh tokens and entitlements cascade, the address's codes are deleted,
RevenueCat event records lose their link to the user (they keep only event id, type, environment
and times, for idempotency), and the RevenueCat customer is deleted through the REST API (see
RevenueCat, Customer deletion). The web endpoints allow CORS only from `https://www.telemote.help`.
Deletion codes are separate from sign-in codes (neither works for the other) and have their own
limits with the same numbers.

The free window is once per email address (ADR 0003). In the same transaction, either way writes a
row to `deleted_account_markers`: the keyed hash of the address and the account's `trial_ends_at`,
expiring 12 months after the deletion (a marker still in force keeps the earlier end). When an
account is created for an address with an unexpired marker, its `trial_ends_at` becomes the earlier
of the new window's end and the marker's, and the marker is deleted in the same transaction; so a
new account may start with its free window already over. Expired markers are ignored and purged
hourly. The App Review demo address never gets a marker (ADR 0002 gives it a fresh window at every
sign-in). The log lines `account deleted` and `user created` carry `freeWindowMarker: true` when a
marker was written or used.

### Background maintenance

Every replica runs a cleanup one minute after start and then hourly: codes (sign-in and deletion)
older than a day, expired refresh tokens, session families revoked over 30 days ago or without
tokens, RevenueCat event records older than 180 days, forwarded support email ids older than 90
days, deleted-account markers 12 months after the deletion, analytics events a year after they
arrived and diagnostics after 90 days. The counts are logged as `maintenance done`.

### Rate limits

Per IP, in memory per replica: 300 requests/min overall; email start 10 per 10 min; verify 20 per
10 min; deletion start 10 per 10 min; deletion confirm 20 per 10 min; refresh 60/min; RevenueCat
webhook 1200/min; Resend webhook 120/min; analytics events 30 per 10 min; diagnostics 20 per hour. In the database, for sign-in codes and deletion codes
separately: one code per email per 60 s and 5 per hour, 30 codes per IP per hour. Limited requests answer `429 rate_limited` with `details.retryAfterSeconds` and a
`Retry-After` header. With several replicas, the in-memory limits apply per replica.

### Secrets

Change a secret by setting a new random value on the service (Railway redeploys):

- `JWT_SECRET`: access tokens stop verifying; apps refresh transparently.
- `CODE_HMAC_SECRET`: pending codes stop working, the per-email limits reset, and the
  deleted-account markers no longer match their addresses (those addresses get a new free window;
  accepted in ADR 0003). Rotate it only when it may have leaked.
- `REVENUECAT_WEBHOOK_AUTH`: update the RevenueCat webhook header at the same time; RevenueCat
  retries failed deliveries.
- `REVIEW_DEMO_CODE`: update App Store Connect too.
- `RESEND_WEBHOOK_SECRET`: rotate it on the Resend webhook, then set the new value here;
  deliveries rejected in between (401) are retried by Resend.
- `REVENUECAT_SECRET_API_KEY`: create a new v2 key with the same single permission, set it here,
  and delete the old key in RevenueCat once the new deployment is live; deletions that fail in
  between are retried.
