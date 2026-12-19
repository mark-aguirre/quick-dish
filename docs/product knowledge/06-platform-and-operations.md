# 06 Platform and operations

## Architecture at a glance

| Part | Technology | Role |
|---|---|---|
| `apps/customer-web` | Next.js, React, TypeScript | Anonymous diner PWA |
| `apps/staff-web` | Next.js, React, TypeScript | Administration and kitchen console |
| `services/api` | Java 21, Spring Boot (modular monolith) | All business logic |
| Database | PostgreSQL 17 | Single shared schema |
| Object storage | S3-compatible (MinIO locally) | Dish photos and logos |
| Payments | PayMongo Hosted Checkout | Collection and refunds |
| Ingress | Caddy | Public TLS; the only published service |
| Contract | `contracts/openapi/quickdish.yaml` | Source of truth; TypeScript types generated and checked in |

API modules: `catalog`, `diningtable`, `discount`, `identity`, `kitchen`, `ordering`, `payment`, `promotion`, `tenant`, `common`.

## Multi-tenancy

- One shared schema. Every query is scoped by restaurant.
- Another restaurant's resource looks missing (same `404` as an unknown id).
- Isolation is enforced in the API and covered by integration tests.
- Payment credentials are isolated and encrypted per tenant.

## Authentication

- Diners: anonymous. The QR scene token selects the restaurant and table or chair.
- Staff: email and password with a restaurant code. Short-lived access tokens (15 minutes) and refresh tokens.
- Operator: an internal API behind an operator key, never routed through the public proxy.

## Security measures

- Opaque 192-bit QR tokens, hash-indexed, sealed with AES-GCM. Regeneration invalidates the old code.
- 256-bit order access token for order status, held server-side.
- Webhook signatures verified. Events stored in an inbox before processing.
- Credentials, claim evidence, and tokens encrypted or stored as digests. Secrets never in logs or documents.
- Image uploads checked for real bytes, matching declared type, size and pixel caps, and a per-tenant quota.
- Invitation and reset links are built from one configured console origin, never from a request header.
- `pnpm scan:secrets` fails the build on credential-shaped strings.

## Rate limiting

Enforced in the API, keyed on the real client or staff member rather than the proxy. Refusals answer `429` with `Retry-After` and `RateLimit-*` headers. Operational and provider routes are exempt.

| Category | Default | Key |
|---|---|---|
| Public read | 600 per minute | Client address |
| Public write (quote, checkout, payment start) | 300 per minute | Client address |
| Staff auth | 20 per minute | Client address |
| Authenticated staff | 300 per minute | Restaurant and staff member |
| Other | 60 per minute | Client address |

Signup is separately limited to five attempts per client address per hour. Budgets are sized so one venue behind one shared address can serve a full room of diners.

## Email

Staff invitations and resets need mail. `QUICKDISH_MAIL_SENDER` has no default and the API refuses to start without it. Production accepts only `smtp`. Mail is sent after commit, asynchronously. A mail failure never fails the API call; the invitation is listed as Invited and can be resent. Mail health is deliberately not part of readiness, so an SMTP outage cannot stop a restaurant taking money.

## Deployment shape

- Exactly one API replica (server-sent-event fan-out is process-local) and one staff-web replica.
- Caddy is the only published service, with automatic public HTTPS on port 443.
- Three public hostnames: `order.<domain>` (diners), `app.<domain>` (staff), `api.<domain>` (API and webhooks).
- PostgreSQL, object storage, the API, actuator, `/api/internal/**` and `/api/test/**` stay private.
- Migrations run with Flyway and are forward-only. Rollback means restoring images, and the database too if the schema is incompatible.
- The release gate is: API verify, lint, typecheck, API contract check, unit tests, build, secret scan, and the Playwright end-to-end suite.
- Deploy the API before the customer web app when a response gains a required field.

## Environments

| Environment | Purpose |
|---|---|
| Local e2e profile | Full stack with a fake payment gateway and local TLS, used by the browser suite |
| Mobile test | Phone testing over Tailscale or same Wi-Fi |
| Self-hosted production | One Linux host running the Compose production profile behind Caddy |

Payment environment is explicit (test or live) and webhooks arrive on separate `test` and `live` routes.

## Observability

JSON logs with request ids, Prometheus metrics (private), readiness covering database and object storage. Watch payment-start failures, webhook backlog, SSE clients, refused transitions and image-deletion retries.

## Runbooks

`docs/runbooks/`: deployment, self-hosted Ubuntu deployment, backup and restore, tenant onboarding, PayMongo webhooks, PayMongo credentials, email delivery, rate limiting, merchant promotions, statutory discounts, the Data Privacy Act program, data breach response, seeding demo data, local development, mobile testing.

## Data privacy

The restaurant is the personal information controller of everything QuickDish collects about a person; whoever hosts QuickDish is its processor. The only personal data a diner gives is the name and government identification number on a Senior Citizen or PWD card, which RA 10173 treats as sensitive personal information: it is encrypted with a claim-bound key, collected only behind a privacy notice the diner acknowledges, destroyed in place once its retention period expires, and answerable through the data-subject request register at **Privacy** in the console. The transaction itself is never deleted. See [the Data Privacy Act program runbook](../runbooks/data-privacy-program.md) and, for an incident, [the data breach response runbook](../runbooks/data-breach-response.md).

## Onboarding a restaurant

Two routes:

1. **Self-service signup** at `/signup`: creates the restaurant and its first `ADMIN`.
2. **Operator provisioning**: the internal API provisions the restaurant and stores its PayMongo secret key encrypted.

The restaurant then builds its menu, defines tables and chairs, prints the QR codes, and sets up settings.
