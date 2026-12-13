# Staff management, password reset and the email sender — summary

Roadmap item 2 of the feature-gap review (gaps #8 and #24), branch `feat/staff-management`. The full reasoning,
including every rejected alternative, is in `docs/staff-management-design.md`; this page is the short version plus
the operational detail a deployment needs.

## What shipped

A restaurant's `ADMIN` staff get a Staff screen that lists the team and can invite a member by email, resend an
invite, change roles, deactivate, reactivate and send a password-reset mail. A person who forgot their password can
recover it themselves from the sign-in page. The service gained the email sender it never had.

Nine new operations under `/api/staff/v1/staff/**` (`ADMIN` only) and three unauthenticated credential routes under
`/api/staff/v1/auth/**`, one new console feature folder plus three anonymous pages (`/invite`, `/forgot-password`,
`/reset-password`), and one Flyway migration, `V26__staff_management.sql`.

## Design decisions

**Roles stay `ADMIN` and `KITCHEN`.** No `MANAGER` or `CASHIER`: with no cash drawer, counter payment or
staff-entered order, either would hold exactly `KITCHEN`'s permissions under a different name. Adding one later
touches `StaffRole`, the `staff_users_roles_valid` check, the contract's `StaffRoleName` enum, `STAFF_ROLE_LABELS`
and one `SecurityConfiguration` matcher.

**`staff_users.enabled` became `status`** with `INVITED`, `ACTIVE`, `DEACTIVATED`. An invited person is not a
disabled person, and a boolean cannot carry three states. `password_hash` is now nullable, guarded by the check
`status <> 'ACTIVE' or password_hash is not null`, so an active account always has a password while an invited one
has none.

**One token table, `staff_credential_tokens`, discriminated by `purpose`.** Invite and reset tokens are the same
object: 32 random bytes as unpadded Base64url, stored only as a SHA-256 digest, tenant-scoped, single use,
expiring, revocable, never logged and never returned by any API — exactly the existing refresh-token design. A
partial unique index allows at most one live token per member per purpose, so issuing a new one revokes the
previous one in the same transaction and a resend genuinely kills the old link.

**No account enumeration.** `POST /api/staff/v1/auth/password-reset` always answers `202`, whatever the slug and
email are, and the mail is sent after the response is decided, so nothing leaks through timing either. Every
invalid, expired, consumed or revoked token answers `401` with one message per purpose.

**Deactivation, role change and a completed reset take effect on the member's next request,** not when their
15-minute access token expires. Four mechanisms: every refresh family of the user is revoked, every live credential
token is revoked, a new per-request check rejects an access token whose account is no longer active or whose roles
no longer match, and an `AFTER_COMMIT` event closes that member's kitchen streams. The check is one indexed read
per authenticated staff request, with no cache, and it runs after the rate limiter.

**Two lockout guards, both `409`.** Nobody may demote or deactivate themselves, and the last active `ADMIN` may not
be demoted or deactivated. The last-admin count is serialized with a transaction-scoped advisory lock on
`(restaurant, "staff")`, following `CheckoutService`, rather than a lock on the `restaurants` row — that would make
staff administration briefly block checkout.

**Accepting an invite or completing a reset does not sign the person in.** Both answer `204` and send the person to
`/login` with the restaurant code prefilled, so the API never mints session cookies on a route anyone can post a
token to.

**Links are built from one configured console origin,** `QUICKDISH_STAFF_BASE_URL`, validated at startup like
`CUSTOMER_BASE_URL`, never derived from a request header — a caller-chosen `Host` would be a phishing link in a mail
the restaurant's own staff trust. The token travels in the query string and the page drops it from the address bar
with `history.replaceState`; the two pages send `Referrer-Policy: no-referrer` and `X-Robots-Tag: noindex`.

**Mail is sent after commit, asynchronously, on a bounded in-process queue, and a delivery failure never fails the
API call.** The invite row exists either way, so the right outcome of an SMTP outage is "listed as Invited, resend
the mail", not a failed `POST` that leaves the caller guessing. Failures surface as `ERROR` logs and the
`quickdish.email.failures` counter. Mail is deliberately not part of the `readiness` group: an SMTP outage must not
stop a restaurant from taking money.

**`EmailSender` has three implementations chosen by `QUICKDISH_MAIL_SENDER`,** which is required and has no default,
following the `quickdish.payment.environment` precedent. `log` and `capture` refuse to load under the prod or
production profile. Our own `quickdish.mail.*` properties build a `JavaMailSenderImpl` directly rather than using
Spring Boot's `spring.mail.*` auto-configuration, so a missing host is a startup failure naming the property
instead of a missing-bean error. Bodies are plain text plus a minimal HTML alternative from classpath templates,
rendered by a small substitution helper — no templating engine in the payment path's process.

**Staff changes are recorded in an append-only `staff_change_events` table,** written in the same transaction as the
change. No UI in this release; a general audit log was out of scope.

**Sign-up is unchanged.** It stays the only way a restaurant comes into existence, and invites can never provision a
tenant.

## Migration safety

`V26__staff_management.sql` runs inside one transaction. Adding `status` nullable, backfilling it from `enabled`
(`true → ACTIVE`, `false → DEACTIVATED`), then setting it `not null` means no row is ever without a value; the new
checks are trivially true after the backfill; dropping `not null` from `password_hash` cannot reject existing data;
and `create table`/`create index` build empty objects. Dropping `enabled` is the only statement that removes
anything, and its information was carried into `status` two statements earlier.

Production runs one API replica, so old code never sees the new schema: the container is replaced, Flyway runs at
start-up, the new code starts. `MigrationOnPopulatedDataIT` was extended (not copied) with a case that seeds one
enabled and one disabled staff user at V25, migrates to V26, and asserts the row counts across thirteen seeded
tables are unchanged, the status mapping holds in both directions, `enabled` is gone from
`information_schema.columns`, an `ACTIVE` row with a null `password_hash` is rejected, a second live token for one
user and purpose is rejected by the partial unique index, and cross-tenant credential tokens and change events are
rejected by the composite foreign keys.

## New environment variables

All are read by `services/api` and documented in `.env.example`.

| Variable | Default | Notes |
|---|---|---|
| `QUICKDISH_STAFF_BASE_URL` | none | **Required.** Console origin invite and reset links point at. https, or http only for a local host; no credentials, query or fragment. Startup fails when missing or unsafe. |
| `QUICKDISH_MAIL_SENDER` | none | **Required, no default.** `smtp`, `log` or `capture`. `log` and `capture` cannot load under the prod or production profile. |
| `QUICKDISH_MAIL_FROM` | empty | Required when `sender=smtp`. Most providers reject a `from` on an unverified domain. |
| `QUICKDISH_MAIL_FROM_NAME` | `QuickDish` | Display name on outgoing mail. |
| `QUICKDISH_MAIL_REPLY_TO` | empty | Optional. Empty means replies go to `QUICKDISH_MAIL_FROM`. |
| `QUICKDISH_MAIL_HOST` | empty | Required when `sender=smtp`. |
| `QUICKDISH_MAIL_PORT` | `587` | |
| `QUICKDISH_MAIL_USERNAME` | empty | |
| `QUICKDISH_MAIL_PASSWORD` | empty | **Secret.** Deployment secret store only, never an image or a commit. |
| `QUICKDISH_MAIL_STARTTLS` | `true` | STARTTLS on port 587. One of STARTTLS or SSL is always on. |
| `QUICKDISH_MAIL_SSL` | `false` | Implicit TLS for port 465. |
| `QUICKDISH_INVITE_TTL` | `P7D` | Invite link lifetime, 1 hour to 30 days. |
| `QUICKDISH_PASSWORD_RESET_TTL` | `PT1H` | Reset link lifetime, 5 minutes to 24 hours. |
| `E2E_STAFF_BASE_URL` | `https://app.localtest.me:8443` | Local e2e stack only; matches the staff host Caddy serves. |

Mail connect, read and write timeouts are fixed at 10s in `application.yml` and are not environment-tunable.

No existing secret changed: the internal provisioning API, the credential master key, the JWT secret and the stored
PayMongo credentials are untouched.

## Rate limits

The three anonymous routes inherit the existing `auth` category (20 requests per minute per trusted client address)
purely by their `/api/staff/v1/auth` path prefix, and the administrative routes inherit the existing `staff`
category; `RateLimitFilter` and `RateLimitProperties` were not changed. On top of the category budgets, three
targeted caps protect mailboxes: 5 reset requests per hour per (client address, restaurant, email), 3 reset mails
per hour per account whatever the address, and 5 invite mails per hour per member. A refused cap still answers `202`
and sends nothing, so it leaks nothing.

## Residual gaps

Carried forward deliberately, with the gap numbers from the feature-gap review:

- **Per-screen permissions**, and the `MANAGER` and `CASHIER` roles themselves. The extension point is named above.
- **Email verification at sign-up** (part of gap #24). The first administrator chooses their own password while
  standing in their own console; gating a restaurant's setup on a mailbox buys little.
- **A general audit log and any UI over `staff_change_events`** (gap #23 of the design's decision log). The table is
  queryable from SQL and the runbook documents how; there is no screen, filter, pager or retention policy.
- **A durable mail outbox with retries.** Delivery is best-effort with a visible failure and a one-click resend. A
  burst that outlives the bounded in-process queue is dropped, and the member stays `INVITED`.
- **Restaurant-editable mail templates and a per-restaurant sender address.** One configured sender for the
  deployment.
- **Any mail beyond the two staff credential messages** — no order receipt, no diner notification, no alerting
  (gaps #16, #17, #25).
- **Multi-factor authentication, a session list and account lockout** (gap #28).
- **Transferring ownership between administrators, deleting a staff member outright, and staff who belong to more
  than one restaurant.**

One operational note: the invite and reset tokens are safe in the query string only because nothing logs request
URLs today. If an access log is ever enabled in Caddy or Next.js, `/invite` and `/reset-password` must be excluded;
this is recorded in the runbook.
