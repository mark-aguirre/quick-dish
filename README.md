# QuickDish

QuickDish is a multi-tenant Philippine restaurant ordering system. Diners scan a table QR code, customize dishes, pay through the restaurant's PayMongo Hosted Checkout, and follow the paid order while staff operate it from the kitchen board.

## Repository

- `apps/customer-web`: anonymous diner PWA
- `apps/staff-web`: authenticated administration and kitchen console
- `services/api`: Spring Boot modular monolith
- `contracts/openapi`: source API contract
- `packages/api-client`: checked-in generated TypeScript types
- `packages/ui`: shared accessible UI
- `infra/caddy`: public TLS and ingress policy
- `docs/runbooks`: operating procedures

## Development

Prerequisites: Java 21, Node 24, pnpm 12.21.0, Docker, and Docker Compose.

1. Copy `.env.example` to `.env` and generate each required secret.
2. Start the complete deterministic environment: `docker compose --profile e2e up -d --build`.
3. Install browser binaries once: `pnpm e2e:install`.
4. Run acceptance tests: `pnpm e2e`.
5. Stop it and erase test data: `docker compose --profile e2e down --volumes`.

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
