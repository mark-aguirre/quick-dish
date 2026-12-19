# QuickDish

QuickDish is a multi-tenant Philippine restaurant ordering system. Diners scan a table QR code, customize dishes, pay through the restaurant's PayMongo Hosted Checkout, and follow the paid order while staff operate it from the kitchen board.

Each restaurant is paid directly into its own PayMongo account. QuickDish never holds diner funds.

## Features

### Diner surface (`apps/customer-web`)

- **No-install entry.** A QR code carries a 32-character opaque scene token that resolves to one table, or to one specific chair at that table. The diner never types a table number and no readable identifier appears in the URL.
- **Phone-first menu.** Category rail, dish list with photos, descriptions and VAT-inclusive peso prices, search, and availability that hides sold-out dishes.
- **Cart and customization.** Quantity steppers, lightweight priced modifiers, and per-item notes, with the running total always visible in the order dock.
- **Philippine payment methods.** GCash, Maya, cards and QR Ph through PayMongo Hosted Checkout.
- **Live order status.** A timeline the diner can follow after paying. The public order id alone does not grant access; reading an order also requires its 256-bit order access token, which is held server-side and never put in a URL.
- **Anonymous by design.** No diner account, no login, no stored personal profile.

### Staff console (`apps/staff-web`)

- **Menu management.** Categories, products, prices, modifiers, photo upload to object storage, and one-tap availability toggles.
- **Tables and QR codes.** Table and chair hierarchy, downloadable SVG QR codes per chair, copyable ordering links, and token regeneration when a code leaks or a printed card is lost.
- **Live kitchen board.** Paid orders stream in over server-sent events and move through accept, prepare and ready without a page refresh.
- **Order history.** Every order with its items, totals and payment state, scoped to the signed-in restaurant.
- **Payments view.** Checkout sessions and their settlement state, with provider identifiers masked.
- **Accounts and roles.** Email and password sign-in with two roles: `ADMIN` manages the restaurant, `KITCHEN` works the order board. Self-service signup creates a restaurant and its first `ADMIN`, is idempotent per `Idempotency-Key`, and is rate-limited to five attempts per client address per hour.
- **Staff management.** An `ADMIN` invites a colleague by email and role, resends or withdraws an invitation, changes roles, and deactivates or reactivates someone. The person sets their own password from a single-use link, so no administrator ever types another's. Deactivation takes effect on the member's very next request, not when their access token expires. The last active administrator cannot be demoted or deactivated, and nobody can remove their own access.
- **Password reset.** Self-service from the sign-in page, or sent by an `ADMIN` for a member who asks. Links are single use, short-lived and stored only as digests; completing a reset ends every other session of that account. The answer is identical whether or not the account exists.

### Platform

- **Shared-schema multi-tenancy.** Every query is scoped by restaurant; tenant isolation is enforced in the API and covered by integration tests.
- **Encrypted payment credentials.** Each restaurant's PayMongo keys are stored under AES-GCM with a versioned master key, so rotation does not require re-entry.
- **Webhook-authoritative payments.** Signatures are verified, events land in an inbox, and a worker plus a reconciliation job make confirmation durable across restarts and provider retries.
- **Server-side rate limiting.** Public, authentication and staff API traffic is budgeted in the API itself, keyed on the real diner or staff member rather than the proxy, and refused with a standards-compatible `429` carrying `Retry-After` and the `RateLimit-*` headers. Operational and provider routes are deliberately exempt; see [the rate-limiting runbook](docs/runbooks/rate-limiting.md).
- **Contract-first API.** `contracts/openapi/quickdish.yaml` is the source of truth; TypeScript types are generated from it and checked in.
- **Deterministic E2E environment.** One Compose profile brings up the API, PostgreSQL, object storage, both web apps and Caddy with real TLS, plus a fake payment gateway for tests.
- **Secret hygiene in CI.** `pnpm scan:secrets` fails the build on credential-shaped strings.

## How QuickDish works

### 1. Onboarding

A restaurant arrives either through self-service signup (`/signup`, which creates the restaurant and its first `ADMIN`) or through the internal operator API, which provisions the restaurant and stores its PayMongo secret key. Credentials are encrypted at rest and selected by environment, so a restaurant can run on `sk_test_` keys before going live. The operator API is never routed through the public proxy; see [the tenant onboarding runbook](docs/runbooks/tenant-onboarding.md).

### 2. Setup

The admin builds the menu (categories → products → photos → prices and modifiers), then defines tables and their chairs. Each table and chair gets an opaque scene token, rendered as an SVG QR code pointing at `<customer base URL>/t/<scene>`. Printing that code is the only step that happens outside the console.

### 3. Ordering

```text
scan QR  →  /t/{scene}            resolve the table, load its menu
         →  browse and add        cart lives in sessionStorage, never localStorage
         →  /t/{scene}/checkout   review table, items and total
         →  customer BFF          POST /api/public/v1/tables/{scene}/checkout
                                  server to server; the scene token selects the restaurant
                                  API prices the cart from the database, then writes
                                  order   = AWAITING_PAYMENT
                                  payment = CREATING → PENDING
         →  redirect              https://checkout.paymongo.com/...
```

Prices, availability and modifier options are re-read server-side at checkout, so a stale or tampered cart cannot set its own total. The order exists before the diner leaves for the payment page, so nothing depends on the browser coming back. Every payment produces one independent order; V1 has no running table tab.

### 3b. Merchant promotions

```text
menu price  →  merchant promotion  →  stored net line  →  Senior/PWD calculation  →  VAT  →  amount due
```

A restaurant runs its own commercial promotions from `/promotions`: percentage and fixed discounts, Buy X Get Y, free items, bundles, one promo code, schedules and happy hours, and minimum-spend offers. Publishing creates an immutable revision, so editing a live campaign leaves diners on the published one until `Publish changes` succeeds. The menu shows a restaurant's live automatic deals and badges the items they cover; `POST /api/public/v1/tables/{scene}/quote` previews a cart's price and creates nothing. Checkout evaluates once, stores the applications, adjustments and line net amounts with the order, and holds any configured redemption count or budget for 30 minutes, so a campaign is never sold past its limit. Merchant promotions stay separate from the Senior Citizen and PWD rules: they reduce the catalog gross first, and the statutory calculation then runs from the stored net lines. A promotion that covers a whole order releases it with no payment at all. See [the merchant promotions runbook](docs/runbooks/merchant-promotions.md).

### 4. Payment confirmation

```text
diner pays  →  PayMongo  →  POST /api/webhooks/paymongo/{test|live}
                            verify signature
                            store event in the webhook inbox
                            worker matches it to the payment
                            payment = PAID  →  order = NEW
                            push to the restaurant's kitchen stream
```

Confirmation comes only from a signature-verified webhook. The browser's return to `/order/{orderId}/return` is a convenience, never the source of truth: a diner who closes the tab, loses signal or pays on another device still gets a confirmed order. A reconciliation job sweeps payments the provider never reported on, and the inbox lets a webhook backlog be replayed after an outage ([webhook runbook](docs/runbooks/paymongo-webhooks.md)).

### 5. Kitchen and status

```text
NEW  →  ACCEPTED  →  PREPARING  →  READY  →  COMPLETED
```

Staff advance the order on the board; each transition pushes to every connected board for that restaurant and to the diner's status timeline. Unpaid orders never appear in the kitchen.

### Order lifecycle

```text
                      ┌──────────────────┐
  checkout  ────────► │ AWAITING_PAYMENT │
                      └────────┬─────────┘
                verified       │       payment failed
                webhook        │       or expired
                      ┌────────┴─────────┐
                      ▼                  ▼
                   ┌─────┐      ┌────────────────┐
                   │ NEW │      │ PAYMENT_FAILED │
                   └──┬──┘      └────────────────┘
                      ▼
             ACCEPTED ─► PREPARING ─► READY ─► COMPLETED
```

Payments track their own states (`CREATING`, `PENDING`, `PAID`, `FAILED`, `EXPIRED`) and no payment state releases an order to the kitchen by itself.

## Repository

- `apps/customer-web`: anonymous diner PWA
- `apps/staff-web`: authenticated administration and kitchen console
- `services/api`: Spring Boot modular monolith
- `contracts/openapi`: source API contract
- `packages/api-client`: checked-in generated TypeScript types
- `packages/ui`: shared accessible UI
- `infra/caddy`: public TLS and ingress policy
- `docs/runbooks`: operating procedures, including [rate limiting](docs/runbooks/rate-limiting.md), [the Data Privacy Act program](docs/runbooks/data-privacy-program.md) and [data breach response](docs/runbooks/data-breach-response.md)

## Development

Prerequisites: Java 21, Node 24, pnpm 12.21.0, Docker, and Docker Compose.

1. Copy `.env.example` to `.env` and generate each required secret.
2. Start the complete deterministic environment: `docker compose --profile e2e up -d --build`.
3. Install browser binaries once: `pnpm e2e:install`.
4. Run acceptance tests: `pnpm e2e`.
5. Stop it and erase test data: `docker compose --profile e2e down --volumes`.

Outgoing mail is required configuration: `QUICKDISH_MAIL_SENDER` has no default, so the API refuses to start
without it rather than accepting staff invitations and delivering nothing. Locally use `log`, which writes the
whole message and its link to the API log; the e2e profile uses `capture`, which keeps it in memory for the
suite. Production accepts the two senders that really deliver: `resend`, which needs
`QUICKDISH_MAIL_RESEND_API_KEY` and `QUICKDISH_MAIL_FROM`, or `smtp`, which needs `QUICKDISH_MAIL_FROM`,
`QUICKDISH_MAIL_HOST` and the submission credentials. The verified Resend domain is `update.quickdishhub.app`, so
with `resend` the `from` has to be an address on it, for example `noreply@update.quickdishhub.app`; Resend refuses
anything else. Both senders also need `QUICKDISH_STAFF_BASE_URL` (the console origin invitation and reset links
point at). Link lifetimes are `QUICKDISH_INVITE_TTL` and `QUICKDISH_PASSWORD_RESET_TTL`. See
[the email delivery runbook](docs/runbooks/email-delivery.md).

The E2E profile serves `https://order.localtest.me:8443` and `https://app.localtest.me:8443`; its API fixture port is `18080`. `POSTGRES_PORT`, `MINIO_PORT`, `API_E2E_PORT`, and `E2E_HTTPS_PORT` can resolve host conflicts. The fake payment completion endpoint exists only with `local-e2e` and a server-only E2E secret. Startup refuses `local-e2e` together with `prod` or `production`.

For phone testing, prefer `node scripts/start-tailscale-e2e.mjs`; use `node scripts/start-mobile-e2e.mjs` only for direct same-Wi-Fi access. Follow [the mobile testing runbook](docs/runbooks/mobile-lan-testing.md).

## Release checks

```text
cd services/api && ./mvnw verify
pnpm lint
pnpm typecheck
pnpm check:api
pnpm test
pnpm build
pnpm scan:secrets
pnpm e2e
```

Do not expose the API, PostgreSQL, object storage, internal provisioning routes, actuator metrics, or test routes publicly. Production exposes Caddy only and runs one API and one staff-web replica in V1.
