# Deployment and rollback

## Constraints
V1 runs exactly one API replica because SSE fan-out is process-local, and one staff-web replica because refresh singleflight is process-local. Caddy is the only published service. PostgreSQL, object storage, API, actuator, `/api/internal/**`, and `/api/test/**` remain private. Caddy does not buffer the staff stream and preserves `Host`. Production uses Caddy automatic HTTPS with publicly trusted ACME certificates. The `tls.local-e2e.conf` internal-CA policy is only for local and CI smoke profiles and must never be mounted in a public deployment.

## Deploy
1. Run the complete release gate from a clean commit.
2. Build immutable images and record commit, image digest, migration list, and active payment environment.
3. Back up PostgreSQL and object storage, then verify the backup manifests.
4. Start private dependencies and run Flyway once with the new API image.
5. Start one API, one customer-web, and one staff-web instance; then start Caddy.
6. Verify readiness includes database and object storage. Verify public hosts, exact webhook routes, Secure cookies, SSE reconnect, request IDs, JSON logs, and private Prometheus scraping.
7. Watch payment-start failures, pending/failed webhook backlog, SSE clients, refused transitions, refresh-token cleanup, image deletion retries, CPU, memory, and session-row growth.

## Rollback
Stop traffic, restore the previous images, and restart one API/staff replica. Do not reverse an applied schema migration unless its tested down procedure and backup restore are approved. If the new schema is incompatible, restore the pre-deploy PostgreSQL and object backups together. Re-run health, checkout, webhook, kitchen, and status smoke checks.

V1 intentionally has no staff session cap. Alert if active refresh-token rows exceed 50 per staff user or grow by more than 25% week over week; investigate device/replay patterns before creating a product rule.
