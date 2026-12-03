# Fix: PayMongo Checkout "We Can't Start Payment" (Missing or Rejected Credentials)

## Overview
How to diagnose and fix a tenant whose customer checkout fails at the payment step — the diner sees **"We can't start payment right now"** — because the restaurant has no PayMongo credentials stored, or the stored secret key is rejected by PayMongo.

| Field | Value |
|---|---|
| Date | 2026-12-03 |
| Environment | Production — self-hosted (`quickdishhub.app`, host `koiserver` / `192.168.100.50`) |
| Component | Payments — PayMongo Hosted Checkout |
| Repository | `quick-dish` |
| Example tenant | `demo` (restaurant id `ebf0384c-94d8-406e-85b0-cf8fe5c9de83`) |
| Payment environment | `TEST` (`QUICKDISH_PAYMENT_ENVIRONMENT`) |
| Status | Credentials stored and PayMongo key validated (HTTP 200); API healthy. End-to-end diner checkout and webhook settlement **not yet confirmed** by the operator. |
| Open dependency | PayMongo TEST webhook reachability — see `paymongo-webhooks.md`. |

> Never put passwords, secret keys (`sk_…`), webhook secrets (`whsk_…`), or the operator key in this doc or in shell history. Reference them by name only.

---

## Purpose
- **Problem it solves:** a restaurant reaches checkout but payment cannot start; the diner gets a generic retry message and the real cause appears only in the API log.
- **Who should use this:** an operator with SSH access to the self-hosted server performing an on-server maintenance action.
- **Expected result:** the tenant has a valid PayMongo credential row for the active environment, and hosted checkout starts (redirects to PayMongo).
- The steps below are the **immediate operational fix**. The underlying product gap (no self-serve way to set payment credentials) is covered under **Permanent Fix**.

---

## Prerequisites
- [ ] SSH access to the server as `koi` (password auth; no shared key installed).
- [ ] The tenant's **restaurant UUID** (`select id, slug from restaurants;`).
- [ ] Valid PayMongo keys for the **active** environment, copied from PayMongo Dashboard → Developers → API Keys with the correct **Test/Live** toggle: secret key, webhook endpoint id, webhook signing secret, and the enabled payment methods.
- [ ] `QUICKDISH_CREDENTIAL_MASTER_KEY` already set and **stable** on the server (changing it makes existing stored secrets undecryptable).
- [ ] `docker compose` access on the server; repo at `/home/koi/quick-dish`.

> From a Windows workstation these server-side commands can be driven over `plink` (PuTTY); otherwise run them in an SSH session on the box.

---

## Configuration
| Setting | Value | Description |
|---|---|---|
| `QUICKDISH_PAYMENT_ENVIRONMENT` | `TEST` or `LIVE` | Selects which stored credential set and webhook path checkouts use. Must equal the stored row's `environment`. |
| `QUICKDISH_OPERATOR_KEY` | empty in prod | Enables the operator-only internal API when non-empty (≥32 chars). Left empty normally, so the internal API is disabled. |
| Internal endpoint | `PUT /api/internal/v1/restaurants/{id}/paymongo-credentials` | Operator-only; header `X-Operator-Key`. The only writer of credential rows. |
| Repo directory | `/home/koi/quick-dish` | Where `.env` and `compose.yaml` live. |
| Postgres container | `quickdish-postgres-1` | DB `quickdish`, user `quickdish`. |
| On-network HTTP client | `quickdish-customer-web-1` | Runs Node with built-in `fetch`, resolves `api:8080` on `quickdish_default`. Used to call the internal API and to validate the PayMongo key without publishing a port or pulling an image. |

---

## Steps — Diagnose

### 1. Read the cause from the API log
Find the failed order's `requestId` (from the browser's `x-request-id` response header, or the customer-web log), then grep the API log.

```bash
docker logs quickdish-api-1 --since 25m 2>&1 | grep -F "<request-id>"
```

Interpret the `PayMongoGateway` line:

| Log code | Meaning | Go to |
|---|---|---|
| `kind=REJECTED code=NO_CREDENTIALS` | No credential row for the tenant in the active environment. | Steps — Fix |
| `kind=REJECTED code=HTTP_401` | Credentials exist but PayMongo rejects the **secret key** (wrong, truncated, or revoked). | Steps — Fix (step 3 validates before storing) |
| Webhook path returns `404` (not `401`) | The `api` hostname / tunnel route never reaches the webhook endpoint — a settlement problem, not a checkout-start problem. | `paymongo-webhooks.md` |

### 2. Confirm the stored credential state
```bash
docker exec -i quickdish-postgres-1 psql -U quickdish -d quickdish \
  -c "select id, slug from restaurants;" \
  -c "select restaurant_id, environment, enabled_methods, secret_key_master_key_version, updated_at from restaurant_payment_credentials;"
```
- Zero rows for the tenant → `NO_CREDENTIALS`.
- A row whose `environment` differs from `QUICKDISH_PAYMENT_ENVIRONMENT` → mismatch; either align the env var or store the matching set.

---

## Steps — Fix (store or replace credentials)

### 3. Validate the PayMongo secret key first (read-only, cheapest check)
Confirm the key authenticates **before** storing it, so a bad key is caught without any server change.

```bash
docker exec -i -e SK="<sk_...>" quickdish-customer-web-1 node -e \
 'const k=process.env.SK;const a="Basic "+Buffer.from(k+":").toString("base64");fetch("https://api.paymongo.com/v1/webhooks",{headers:{Authorization:a}}).then(r=>console.log("paymongo_status",r.status)).catch(e=>console.log("ERR",e.message))'
```
- `200` → key is valid; continue.
- `401` → key is rejected; get the correct one from the dashboard (reveal/copy the full value) and repeat. Do not store a `401` key.

### 4. Store the credentials via the operator API
Run as one block so the operator key is **always** blanked and the body file removed on exit (the `trap`). The `api` container recreates twice (enable, then teardown) — expect ~1–2 min of API blips for the whole box.

```bash
cd /home/koi/quick-dish
RID="<restaurant-uuid>"
OPKEY=$(head -c 24 /dev/urandom | od -An -tx1 | tr -d ' \n')   # throwaway, >=32 chars
BODY=/home/koi/.pm_body.json

restore() {
  sed -i 's#^QUICKDISH_OPERATOR_KEY=.*#QUICKDISH_OPERATOR_KEY=#' .env
  rm -f "$BODY"
  docker compose --profile production up -d --no-deps --force-recreate api >/dev/null 2>&1
}
trap restore EXIT

umask 077
cat > "$BODY" <<JSON
{"environment":"TEST","secretKey":"<sk_...>","webhookEndpointId":"<hook_...>","webhookSecret":"<whsk_...>","enabledMethods":["gcash","paymaya","qrph"]}
JSON

# enable the internal API
sed -i 's#^QUICKDISH_OPERATOR_KEY=.*#QUICKDISH_OPERATOR_KEY='"$OPKEY"'#' .env
docker compose --profile production up -d --no-deps --force-recreate api
for i in $(seq 1 60); do [ "$(docker inspect -f '{{.State.Health.Status}}' quickdish-api-1)" = healthy ] && break; sleep 3; done

# write the credentials (body via stdin, never on the command line)
docker exec -i -e OPKEY="$OPKEY" quickdish-customer-web-1 node -e \
 'const fs=require("fs");const b=fs.readFileSync(0,"utf8");const rid=process.env.RID;fetch("http://api:8080/api/internal/v1/restaurants/"+rid+"/paymongo-credentials",{method:"PUT",headers:{"X-Operator-Key":process.env.OPKEY,"Content-Type":"application/json"},body:b}).then(async r=>{console.log("HTTP",r.status,await r.text())}).catch(e=>console.log("ERR",e.message))' \
 RID="$RID" < "$BODY"
# trap restores the locked-down state on exit
```
A `200` response is a non-secret summary (`secretKeyConfigured`, `webhookSecretConfigured`, `keyVersion`).

`enabledMethods` must be a non-empty subset of `card,gcash,paymaya,qrph` (DB check constraint) and each method must be live on the PayMongo account.

### 5. Verify the locked-down state returned
- [ ] `awk -F= '/^QUICKDISH_OPERATOR_KEY=/{print length($2)}' .env` → `0`
- [ ] body file gone: `test -f /home/koi/.pm_body.json` → absent
- [ ] `docker inspect -f '{{.State.Health.Status}}' quickdish-api-1` → `healthy`

---

## Expected Flow
```text
diner submits order
  -> API creates pending order (AWAITING_PAYMENT)
  -> PayMongoGateway reads stored secret key for active environment
  -> POST PayMongo /checkout_sessions (Basic auth)         [401 here = bad key]
  -> hosted checkout URL -> diner pays on PayMongo
  -> PayMongo webhook -> api.<domain>/api/webhooks/paymongo/test|live   [404 here = route not reaching API]
  -> signature verified with stored whsk_ -> order settles to kitchen
```

---

## Validation
Cheapest first; the last two are authoritative for real behavior.

| Tier | Check | Command / Action | Expected | Authoritative? |
|---|---|---|---|---|
| Read-only | PayMongo key authenticates | Step 3 node call | `paymongo_status 200` | Indicative (key valid) |
| Post-store (DB) | Credential row exists for env | `psql ... restaurant_payment_credentials` | one row, matching `environment`, fresh `updated_at` | Indicative (row present) |
| Post-store (runtime) | Checkout starts | Place a **new** order on the customer site and pay | Redirects to PayMongo hosted checkout; no `NO_CREDENTIALS` / `HTTP_401` in log | **Yes** (checkout start) |
| Post-store (runtime) | Webhook reachable | Unsigned `POST` to `api.<domain>/api/webhooks/paymongo/test` | `401` (not `404`) | **Yes** (settlement path) |

A fresh order is required to re-test — existing checkout sessions keep their original payment config.

---

## Troubleshooting

### Issue: diner sees "We can't start payment right now"
**Symptoms** — checkout fails immediately; `POST /api/checkout/{token}` returns a problem response.
**Possible cause** — `NO_CREDENTIALS` (no row) or `HTTP_401` (bad key) in the `PayMongoGateway` log line.
**Solution** — follow Diagnose, then Fix. The message text lives in `apps/customer-web/src/features/checkout/checkout-messages.ts`; it is generic by design.

### Issue: `HTTP_401` persists after storing a key
**Symptoms** — gateway still logs `code=HTTP_401`.
**Possible cause** — the stored secret key is wrong/revoked, or copied from the wrong Test/Live mode.
**Solution** — re-copy the full `sk_…` from the dashboard in the correct mode, re-run step 3 (expect `200`), then step 4.

### Issue: payment-mode mismatch
**Symptoms** — a row exists but checkout still reports `NO_CREDENTIALS`.
**Possible cause** — `QUICKDISH_PAYMENT_ENVIRONMENT` does not equal the stored row's `environment`.
**Solution** — align the env var (then `docker compose --profile production up -d --no-deps --force-recreate api`) or store the matching environment's credentials.

### Issue: API crash-loops after touching the master key
**Symptoms** — `quickdish-api-1` restarts repeatedly; log shows `QUICKDISH_CREDENTIAL_MASTER_KEY entries must look like 'version:base64Key'`.
**Possible cause** — malformed master key (missing `version:` prefix, wrong 32-byte length), or a `whsk_…` value pasted into it.
**Solution** — a healthy value is `1:` + 44 base64 chars (46 total); fix `.env` and recreate the `api` service. The `whsk_…` value belongs only in the credentials body as `webhookSecret`.

---

## Known Issues / Limitations
- **No staff/operator UI** to manage PayMongo credentials; only the operator-only internal API writes credential rows. A restaurant onboarded through public signup or a seeder has none and can reach checkout with no way to accept payment.
- The diner sees only the generic message and **staff get no warning** that payment is unconfigured; the real cause is log-only (`NO_CREDENTIALS` / `HTTP_401`).
- `scripts/provision-restaurant.ps1` can store credentials only **at creation** (it always POSTs a new restaurant and has no `-RestaurantId`), so existing tenants have no tooling — hence this manual procedure.
- Storing credentials unblocks checkout **start** only. Paid orders do not settle to the kitchen until the TEST/LIVE webhook is registered and reachable at `api.<domain>/api/webhooks/paymongo/{test|live}` with a signing secret equal to the stored `webhookSecret`.

---

## Permanent Fix
The manual steps resolve a single tenant; they do not remove the root cause.

- **Add a credentials management screen** (staff console and/or operator tool) so payment keys for an **existing** tenant can be set without an on-server maintenance window. At minimum, add `-RestaurantId` support (or a dedicated script) to store credentials for an existing restaurant.
- **Surface the real state to humans:** a clearer diner message when payment is unconfigured, and a staff-dashboard warning that the restaurant cannot accept payment until credentials and a reachable webhook are set.
- **Guard onboarding:** block or flag a tenant from reaching a live checkout until a valid credential row and a verified webhook exist for the active environment.

---

## References
- `docs/runbooks/tenant-onboarding.md` — operator internal API and the maintenance-window procedure (enable/disable `QUICKDISH_OPERATOR_KEY`).
- `docs/runbooks/paymongo-webhooks.md` — webhook registration and reachability (the `401`-not-`404` check).
- `docs/runbooks/self-hosted-ubuntu-deployment.md` — server, Caddy, and Cloudflare Tunnel layout.
- `apps/customer-web/src/features/checkout/checkout-messages.ts` — source of the diner-facing message.
- PayMongo Dashboard → Developers → API Keys (secret key, Test/Live modes) and → Webhooks.

---

## Change History
| Date | Version | Author | Changes |
|---|---|---|---|
| 2026-12-03 | 1.0 | Mark Aguirre | Initial writeup after fixing the `demo` tenant (stored `NO_CREDENTIALS`, replaced an `HTTP_401`-rejected TEST key with a validated one). |
