# Deployment and rollback

## Constraints
V1 runs exactly one API replica because SSE fan-out is process-local, and one staff-web replica because refresh singleflight is process-local. Caddy is the only published service. PostgreSQL, object storage, API, actuator, `/api/internal/**`, and `/api/test/**` remain private. Caddy does not buffer the staff stream and preserves `Host`. Production uses Caddy automatic HTTPS with publicly trusted ACME certificates and publishes container port 443 on host port `${PRODUCTION_HTTPS_PORT:-443}`. The `tls.local-e2e.conf` internal-CA policy is only for local and CI smoke profiles and must never be mounted in a public deployment.

Before deployment, point public A/AAAA records for `order.<domain>`, `app.<domain>`, and `api.<domain>` at the Caddy host. Allow inbound TCP 443 through every firewall, security group, and NAT layer, and map public 443 to host 443. Caddy uses that path for the TLS-ALPN ACME challenge and for the port-free QR and webhook URLs. Use a nonstandard `PRODUCTION_HTTPS_PORT` only behind an external listener that still accepts public TCP 443 and forwards it unchanged.

Staff invitations and password resets need four more values, and `scripts/deploy.sh` refuses production without
them: `QUICKDISH_MAIL_SENDER` (must be `smtp`; `log` and `capture` deliver nothing and the API refuses them under a
production profile), `QUICKDISH_MAIL_FROM`, `QUICKDISH_MAIL_HOST` and `QUICKDISH_STAFF_BASE_URL` (https, the
console's own origin, which is where the links point). The SMTP password belongs in the secret store. See the
[email delivery runbook](email-delivery.md).

Also set `QUICKDISH_TRUSTED_PROXY_CIDRS` to the proxy network and nothing more: a hop you do not control can claim any address, and an empty value collapses every diner into one rate-limit bucket. Leave `QUICKDISH_RATE_LIMIT_ENABLED` at `true` and review the five budgets against the venue sizes you are deploying for ([rate-limiting runbook](rate-limiting.md)).

## Deploy
1. Run the complete release gate from a clean commit.
2. Build immutable images and record commit, image digest, migration list, and active payment environment.
3. Back up PostgreSQL and object storage, then verify the backup manifests.
4. Start private dependencies and run Flyway once with the new API image. The V26 migration drops
   `staff_users.enabled` after carrying its meaning into the new `status` column, so the API container must be
   **replaced**, not run alongside an older one: old code would select a column that no longer exists. The single
   API replica this stack runs makes that automatic — the container stops, the migration runs, the new code starts.
5. Start one API, one customer-web, and one staff-web instance; then start Caddy on public TCP 443.
6. Verify readiness includes database and object storage. Confirm Caddy obtained publicly trusted certificates, then verify public hosts without a URL port, exact webhook routes, Secure cookies, SSE reconnect, request IDs, JSON logs, and private Prometheus scraping. Confirm a deliberately exceeded public route answers `429` with `Retry-After` and the `RateLimit-*` headers, and that the same burst leaves `/actuator` and the webhook routes answering normally.
7. Watch payment-start failures, pending/failed webhook backlog, SSE clients, refused transitions, refresh-token cleanup, image deletion retries, CPU, memory, and session-row growth.

## Rollback
Stop traffic, restore the previous images, and restart one API/staff replica. Do not reverse an applied schema migration unless its tested down procedure and backup restore are approved. If the new schema is incompatible, restore the pre-deploy PostgreSQL and object backups together. Re-run health, checkout, webhook, kitchen, and status smoke checks.

V1 intentionally has no staff session cap. Alert if active refresh-token rows exceed 50 per staff user or grow by more than 25% week over week; investigate device/replay patterns before creating a product rule.
