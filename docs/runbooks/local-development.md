# Local development

## Purpose
Run the complete HTTPS browser journey with deterministic payment completion.

## Prerequisites
Java 21, Node 24, pnpm 12.21.0, Docker, and Compose.

## Steps
1. Copy `.env.example` to `.env`; generate unrelated API, staff-session, credential-encryption, operator, storage, and E2E secrets.
2. If host ports conflict, set `POSTGRES_PORT`, `MINIO_PORT`, `API_E2E_PORT`, or `E2E_HTTPS_PORT`. The defaults are 15432, 19000, 18080, and 8443. Moving the HTTPS port takes three more variables, because the stack and the suite both default to `8443`: set `E2E_CUSTOMER_BASE_URL` so the API builds payment return links on the new port, and export `E2E_CUSTOMER_URL` and `E2E_STAFF_URL` for Playwright, whose `baseURL` and fixtures otherwise point at `https://order.localtest.me:8443` and `https://app.localtest.me:8443`. On a port `8543` machine: `E2E_HTTPS_PORT=8543`, `E2E_CUSTOMER_BASE_URL=https://order.localtest.me:8543`, `E2E_CUSTOMER_URL=https://order.localtest.me:8543`, `E2E_STAFF_URL=https://app.localtest.me:8543`.
3. Run `docker compose --profile e2e up -d --build`.
4. Verify `http://127.0.0.1:18080/actuator/health/readiness` and open `https://order.localtest.me:8443` after accepting the local Caddy CA.
5. Run `pnpm e2e:install` once, then `pnpm e2e`.
6. Run `docker compose --profile e2e down --volumes`.

Staff invitations and password resets need no mail server locally. `QUICKDISH_MAIL_SENDER=log` (the `.env.example`
value, and the `local` Spring profile's default) writes the whole message to the API log, so the invitation link is
in the container output: `docker compose --profile e2e logs api-e2e | grep -A6 'Local mail'`, then open the link.
The e2e stack uses `capture` instead and the Playwright suite reads the message from
`GET /api/test/v1/mail?to=<address>` with the `X-E2E-Secret` header. Both senders refuse to load under a
production profile, because a link in a log is a usable credential. See the
[email delivery runbook](email-delivery.md).

`QUICKDISH_PROFILE=local-e2e`, `SPRING_PROFILES_ACTIVE=local-e2e`, `QUICKDISH_PAYMENT_GATEWAY=fake`, and `QUICKDISH_E2E_SERVER_SECRET` must align. Never reuse the E2E secret elsewhere. Secure cookies require HTTPS in Chromium and WebKit; plain LAN HTTP is unsupported.

To run the HTTPS order flow from a phone on the same network, follow [Test the order flow from a phone](mobile-lan-testing.md).

## Troubleshooting
Both web apps cap Vitest at `maxWorkers: "33%"` in `apps/customer-web/vitest.config.ts` and `apps/staff-web/vitest.config.ts`. That setting arrived with the 2026-12-05 discount selection release and is unrelated to it: one jsdom environment per worker starves the workers of CPU on a many-core host, so whichever `findBy` call happens to be waiting times out, in a different suite on each run. A bisect that lands on that release for a web test timeout is landing on this setting, not on the selection rule. Raise the share before suspecting a suite.

`e2e/scan-order-pay-kitchen.spec.ts:135` ("scan, modifiers, same-tab payment, kitchen workflow, and customer status") can exhaust its 60-second budget on WebKit during a full `pnpm e2e`, pending at `:158` on the kitchen `COMPLETED` transition. It is a suite-position condition, not a defect in the flow: `playwright.config.ts` runs `workers: 1` with no local retry, so this test is reached roughly 48 tests into the run against a database the earlier tests have filled, and the whole journey - scan, pay, staff sign-in, kitchen board, two transitions - has to fit one budget. The server does the work either way; the API log records `Order moved orderNumber=... from=PREPARING to=COMPLETED` for the very order that reported the timeout, and the spec passes alone (`pnpm exec playwright test e2e/scan-order-pay-kitchen.spec.ts --project=webkit`). It survives `down --volumes` and a rebuilt stack, so a fresh database is not the cure. The condition belongs to the position rather than to this spec: on later runs of the same suite it moved to `e2e/staff-admin.spec.ts` under WebKit - a path with no order, no kitchen board and no claim, which also passed alone - and a full run then completed green with nothing changed. So treat a single late WebKit timeout as this condition whichever spec reports it. Confirm it in isolation before treating it as a regression, and check the API log for the transition before suspecting the kitchen. The budget is deliberately left at 60 seconds: raising it would hide the latency regression this spec exists to catch. CI absorbs the condition with its single retry (`retries: process.env.CI ? 1 : 0`).

The pinned RustFS image health check uses `curl http://localhost:9000/health`. If a future digest removes `curl`, pin a verified replacement digest or add a purpose-built health-check image. Do not silently change object storage.
