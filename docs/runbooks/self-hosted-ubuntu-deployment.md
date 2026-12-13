# Deploy QuickDish to a self-hosted Ubuntu server

| Field | Value |
|---|---|
| Component | QuickDish production stack (Caddy, customer-web, staff-web, API, PostgreSQL, object storage) |
| Repository | https://github.com/mark-aguirre/quick-dish |
| Entry point | `scripts/deploy.sh` (profile `production`) |
| Target | One Ubuntu server you control, reachable from the public internet |
| Status | Steps derived from `scripts/deploy.sh`, `compose.yaml` and `docs/runbooks/deployment.md`. Not yet run end to end on a server. |

> Never put passwords, keys or tokens in this document, in chat, or in git. Secrets live only in the server's `.env` file.

## Overview

`scripts/deploy.sh` does not deploy remotely. It runs Docker Compose on the machine where you start it. To deploy to a server, you run it on that server. It builds the images there and starts the stack in order: PostgreSQL and storage, then the API, then the web apps, then Caddy.

## Purpose

Take a fresh Ubuntu server to a running QuickDish production stack with trusted HTTPS, then update it later. This runbook covers the first deploy and routine updates. Rollback and backup are in the documents under References.

## Prerequisites

- [ ] An Ubuntu server with a public IP address and shell access (SSH).
- [ ] A domain you control, with permission to create DNS records.
- [ ] Docker Engine with the Compose v2 plugin installed (`docker compose version` works).
- [ ] `git` and `openssl` installed.
- [ ] Inbound TCP 443 open end to end: host firewall, cloud security group, and router port-forward if the server is behind NAT.
- [ ] A PayMongo account for each restaurant. Start in `TEST` mode.
- [ ] A verified backup of PostgreSQL and object storage, for any deploy that is not the first.

## Configuration

Create these values in `.env` on the server. The script stops if any required value is empty.

| Key | Value | Notes |
|---|---|---|
| `DOMAIN` | Your real domain, e.g. `quickdish.mycompany.com` | `example.com`, `localhost` and `localtest.me` are rejected. |
| `POSTGRES_PASSWORD` | A strong generated password | |
| `QUICKDISH_JWT_SECRET` | `openssl rand -base64 32` | At least 32 characters. |
| `QUICKDISH_STAFF_SESSION_SECRET` | `openssl rand -base64 48` | At least 32 characters. Must differ from the JWT secret. |
| `QUICKDISH_CREDENTIAL_MASTER_KEY` | `1:` followed by `openssl rand -base64 32` | The version prefix is required. Keep old versions when rotating. |
| `QUICKDISH_STORAGE_ACCESS_KEY` | A generated value | Also the object storage root user in production. |
| `QUICKDISH_STORAGE_SECRET_KEY` | A generated value | Also the object storage root password in production. |
| `QUICKDISH_PAYMENT_ENVIRONMENT` | `TEST` or `LIVE` | Selects which stored PayMongo keys checkouts use. Start with `TEST`. |
| `QUICKDISH_MAIL_SENDER` | `smtp` | Staff invitations and password resets. `log` and `capture` deliver nothing; the script and the API both refuse them here. |
| `QUICKDISH_MAIL_FROM` | A sender address on a domain you verified with your mail provider | Providers reject an unverified domain. |
| `QUICKDISH_MAIL_HOST` | Your provider's submission host | Port 587 with STARTTLS by default; 465 with `QUICKDISH_MAIL_SSL=true`. |
| `QUICKDISH_MAIL_USERNAME`, `QUICKDISH_MAIL_PASSWORD` | Your submission credentials | The password is a secret. Omit both only for a relay that needs none. |

See the [email delivery runbook](email-delivery.md) for the optional mail values and for what to do when
invitations are not arriving.

Values you should not set in production:

| Key | Why |
|---|---|
| `QUICKDISH_PROFILE=local-e2e` | The API refuses it together with production. The script blocks it. |
| `CADDY_TLS_CONFIG=tls.local-e2e.conf` | Internal-CA policy. It must never face the public internet. The script blocks it. |
| `QUICKDISH_OPERATOR_KEY` | Enables the internal provisioning API. Set it only for maintenance, then unset it. |
| `CUSTOMER_BASE_URL`, `QUICKDISH_API_BASE_URL` | Compose sets both in the production profile. |
| `QUICKDISH_STAFF_BASE_URL` | Compose sets it to the domain apex, where Caddy serves the console. `deploy-home-server.sh` writes it for you. |

## Automated Behavior: `scripts/deploy.sh`

The script is the supported way to deploy. In order, it:

1. Checks that Docker, Compose v2 and the daemon are available.
2. Validates the production config: required keys present, real domain, secret lengths, master-key format, JWT and session secrets differ, no local-e2e settings.
3. Asks you to type `deploy` to confirm (skip with `--yes`).
4. Validates the Compose file.
5. Builds the images (skip with `--no-build`).
6. Starts each stage and waits until it is healthy: `postgres storage`, then `api`, then `customer-web staff-web`, then `caddy`. The API applies its database migrations on boot.
7. Checks the API readiness probe (database and object storage).
8. Prints the deployed images, container status and public URLs.

The script never deletes volumes and never restores a backup. Use the manual steps below only to prepare the server, to update, or to debug what the script does.

## Steps

### A. Prepare the server (once)

1. Point DNS A (and AAAA if you use IPv6) records for `order.<domain>`, `<domain>` (the staff console, served on the apex), `app.<domain>` (kept so the old staff URL redirects to the apex) and `api.<domain>` at the server's public IP.
2. Open the firewall:
   ```bash
   sudo ufw allow 443/tcp
   ```
3. Confirm Docker works:
   ```bash
   docker compose version
   ```

### B. Get the code

1. Clone the repository:
   ```bash
   git clone https://github.com/mark-aguirre/quick-dish.git
   cd quick-dish
   ```

### C. Create `.env`

1. Copy the template and restrict access:
   ```bash
   cp .env.example .env
   chmod 600 .env
   ```
2. Generate each secret and paste it into `.env`:
   ```bash
   openssl rand -base64 32    # QUICKDISH_JWT_SECRET, storage access key and secret key
   openssl rand -base64 48    # QUICKDISH_STAFF_SESSION_SECRET
   echo "1:$(openssl rand -base64 32)"   # QUICKDISH_CREDENTIAL_MASTER_KEY
   ```
3. Edit `.env` and fill every key from the Configuration table:
   ```bash
   nano .env
   ```
4. Store a copy of the secrets in your password manager. Losing `QUICKDISH_CREDENTIAL_MASTER_KEY` makes stored PayMongo keys unreadable.

### D. Deploy

1. Run the script:
   ```bash
   bash scripts/deploy.sh
   ```
   Use `bash` so the file's executable bit does not matter.
2. Type `deploy` when asked.
3. Wait for `Deployment complete`.

### E. Connect PayMongo

1. Store each restaurant's PayMongo keys through the operator API. Follow `docs/runbooks/tenant-onboarding.md`. This enables the operator key temporarily.
2. Register the webhooks in the PayMongo dashboard, one per environment, subscribed to `checkout_session.payment.paid` only:
   - `https://api.<domain>/api/webhooks/paymongo/test`
   - `https://api.<domain>/api/webhooks/paymongo/live`

Without the webhooks, paid orders never reach the kitchen.

### F. Update later

1. Back up PostgreSQL and object storage and verify the backup (`docs/runbooks/backup-restore.md`).
2. Pull the new code and redeploy:
   ```bash
   cd quick-dish
   git pull
   bash scripts/deploy.sh
   ```
3. To deploy from your own machine in one command:
   ```bash
   ssh user@server 'cd quick-dish && git pull && bash scripts/deploy.sh -y'
   ```

### Other script commands

| Command | Effect |
|---|---|
| `bash scripts/deploy.sh --status` | Show the stack's container status. |
| `bash scripts/deploy.sh --logs api` | Follow one service's logs. |
| `bash scripts/deploy.sh --no-build` | Redeploy the images already built. |
| `bash scripts/deploy.sh --pull` | Pull newer base images while building. |
| `bash scripts/deploy.sh --wait-timeout 900` | Allow slower stages more time. |
| `bash scripts/deploy.sh --down` | Stop and remove containers. Data volumes are kept. |

## Validation

| Check | Command or action | Expected result |
|---|---|---|
| Containers healthy | `bash scripts/deploy.sh --status` | `postgres`, `storage`, `api`, `customer-web`, `staff-web`, `caddy` running and healthy. |
| API ready | Printed by the script | `"status":"UP"` for readiness. |
| Customer site | Open `https://order.<domain>` | Loads with a publicly trusted certificate and no port in the URL. |
| Staff console | Open `https://<domain>/login` | Login page loads over HTTPS. |
| Staff redirect | Open `https://app.<domain>/login` | Permanently redirects (301) to `https://<domain>/login`. |
| Private services | From outside the server, connect to ports 5432, 8080 and 9000 | Connection refused. Only 443 is published. |
| Webhook route | Send a request to `https://api.<domain>/api/webhooks/paymongo/test` without a valid signature | Rejected, not a 404. |
| End to end | Sign up, build a menu, create a table, scan its QR code, pay with a PayMongo test method | Order appears on the kitchen board. |

## Troubleshooting

| Symptom | Likely cause | Action |
|---|---|---|
| `these production values are empty or unset` | A required key is missing in `.env`. | Fill the keys the message lists. |
| `DOMAIN is still the placeholder` | `DOMAIN` is `example.com` or similar. | Set the real domain. |
| `a production deploy needs confirmation` | Non-interactive shell. | Re-run with `--yes`. |
| `stage '...' did not become ready` | A service is unhealthy or slow. | `bash scripts/deploy.sh --logs <service>`. Raise `--wait-timeout` for slow disks. |
| Certificate warning or Caddy cannot get a certificate | DNS not pointing here, or 443 blocked. | Check the three A records and every firewall and NAT layer. |
| `docker: permission denied` | User is not in the docker group. | `sudo usermod -aG docker $USER`, then log in again. |
| Paid orders never reach the kitchen | PayMongo webhook not registered or wrong environment. | Re-check Step E and `docs/runbooks/paymongo-webhooks.md`. |
| Script fails with `\r: command not found` | Windows line endings in `deploy.sh`. | `git config core.autocrlf false`, re-clone, or run `sed -i 's/\r$//' scripts/deploy.sh`. |

## Known Issues / Limitations

- V1 runs exactly one API replica and one staff-web replica. Do not scale them.
- Rollback is manual. The script never restores a backup.
- A server without a public domain, or behind carrier-grade NAT, cannot get public certificates. Use a tunnel such as Cloudflare Tunnel or Tailscale instead, and expect to adapt the Caddy configuration.
- Running `deploy.sh` on a dirty git checkout deploys uncommitted changes. The script warns about it.

## References

- `scripts/deploy.sh`
- `docs/runbooks/deployment.md` (constraints, deploy gate, rollback)
- `docs/runbooks/backup-restore.md`
- `docs/runbooks/tenant-onboarding.md`
- `docs/runbooks/paymongo-webhooks.md`
- `.env.example`

## Change History

| Date | Version | Author | Changes |
|---|---|---|---|
| 2026-11-28 | 1.0 | Mark Aguirre | First version. |
