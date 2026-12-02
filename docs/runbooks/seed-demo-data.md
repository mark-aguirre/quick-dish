# Seed demo / test data

`scripts/seed-demo-data.ps1` provisions a demo restaurant and a browsable catalog through the real operator
and staff APIs, by reusing `scripts/provision-restaurant.ps1`. It is safe to re-run: every write is matched by
name or label first, so a second run updates in place and creates no duplicates. The data is namespaced by the
restaurant slug (default `demo`); the tables and promotions also carry a `Demo` prefix, so the set is
identifiable and removable later.

It creates:
- one restaurant (`QuickDish Demo`, slug `demo`) and its first administrator;
- four menu categories (Mains, Noodles, Sides, Drinks) and sixteen products with prices, descriptions and PNG
  images (one image per product, uploaded from `e2e/assets/menu`);
- six dining tables, each with four chairs, so QR ordering codes are generated;
- two automatic merchant promotions (a 10% discount and a PHP 50 fixed-amount discount), published.

Sample orders, payments and kitchen actions are intentionally out of scope (production-unsafe).

## Where to point `-ApiBaseUrl`
The operator/internal API and the staff API are **not** reachable through the public `api.<domain>` host: the
public Caddy site answers only the two PayMongo webhook paths and returns 404 for everything else. Always
target the API directly:

- local e2e stack: `http://localhost:18080`;
- self-hosted production: the private API through a **loopback proxy on the server**, `http://127.0.0.1:18080`
  (the same proxy used for provisioning in `tenant-onboarding.md`), never `https://api.<domain>`.

`-CustomerBaseUrl` and `-StaffBaseUrl` are printed in the summary only; they are the public display origins and
are never fetched.

## Parameters
| Parameter | Default | Notes |
| --- | --- | --- |
| `-ApiBaseUrl` (required) | — | Operator/staff API origin. Local `http://localhost:18080`; prod `http://127.0.0.1:18080`. |
| `-CustomerBaseUrl` | `https://order.localtest.me:8443` | Customer app origin, display only. Prod `https://order.<domain>`. |
| `-StaffBaseUrl` | `https://app.localtest.me:8443` | Staff console origin, display only. Prod `https://<domain>`. |
| `-Slug` | `demo` | Demo restaurant login slug. |
| `-Name` | `QuickDish Demo` | Demo restaurant display name. |
| `-AdminEmail` | `demo-admin@quickdish.test` | Demo administrator email. |
| `-AdminDisplayName` | `QuickDish Demo Admin` | Demo administrator display name. |
| `-AdminPassword` | prompt | SecureString; falls back to `$env:QUICKDISH_DEMO_ADMIN_PASSWORD`. Re-runs must use the same value. |
| `-OperatorKey` | prompt | SecureString; falls back to `$env:QUICKDISH_OPERATOR_KEY`. |
| `-IdempotencyKey` | `quickdish-seed-<slug>-v1` | Provisioning idempotency key; the default replays the same restaurant. |
| `-AssetsPath` | `e2e/assets/menu` | Directory holding the product image PNGs. |
| `-AllowLoopbackHttp` | off | Permit `http://` for loopback only; required when `-ApiBaseUrl` is `http://`. |

Secrets are held as SecureString and converted to plaintext only at the HTTP boundary. Nothing secret (operator
key, admin password, staff token) is printed or logged, and cross-origin redirects are refused.

## Local invocation (verified)
The e2e api service reads `QUICKDISH_OPERATOR_KEY` from the environment. Determine the key in effect
(`docker exec quickdish-api-e2e-1 printenv QUICKDISH_OPERATOR_KEY`); if it is empty, set it in the e2e
environment and recreate the service so the internal API accepts it:

```powershell
docker compose --profile e2e up -d --no-deps --force-recreate api-e2e
```

Then run (this is the exact command used during testing against the running e2e stack):

```powershell
$env:QUICKDISH_OPERATOR_KEY = 'e2e-operator-key-at-least-32-characters'
$env:QUICKDISH_DEMO_ADMIN_PASSWORD = 'Demo-Password-123!'
./scripts/seed-demo-data.ps1 -ApiBaseUrl http://localhost:18080 -AllowLoopbackHttp
```

Verify from the summary, from the staff API (`/api/staff/v1/categories|products|tables|promotions`) or from the
staff console `https://app.localtest.me:8443`, and open the printed QR ordering link
(`https://order.localtest.me:8443/t/<scene>`) in the customer app. Re-running the same command creates no
duplicates.

## Production invocation (self-hosted)
Run the tool **on the deployment host**, against the internal API through the loopback proxy. Open the
controlled maintenance path from `tenant-onboarding.md` first: set `QUICKDISH_OPERATOR_KEY` in the server
environment, recreate the private API, and start the loopback proxy to `http://127.0.0.1:18080`.

```powershell
$env:QUICKDISH_OPERATOR_KEY = '<operator key from the server .env / secret store>'
$env:QUICKDISH_DEMO_ADMIN_PASSWORD = '<demo admin password>'
./scripts/seed-demo-data.ps1 `
  -ApiBaseUrl http://127.0.0.1:18080 -AllowLoopbackHttp `
  -CustomerBaseUrl https://order.quickdishhub.app -StaffBaseUrl https://quickdishhub.app
```

Never point `-ApiBaseUrl` at `https://api.<domain>`: public Caddy 404s everything but the PayMongo webhooks.
When finished, close the maintenance path (stop the proxy, remove `QUICKDISH_OPERATOR_KEY`, recreate the API)
as described in `tenant-onboarding.md`.

## Playwright alternative — drive the public console (no server access)
`scripts/seed-demo-data-playwright.mjs` seeds the same demo restaurant and catalog by driving the **public
staff console** with Playwright: it signs up (or signs in) through the console, then creates the catalog by
calling the same `/api/catalog`, `/api/tables` and `/api/promotions` endpoints the browser UI uses (as in-page
`fetch` calls, so session cookies, same-origin and CSRF are satisfied exactly like the real app). Because it
goes through the public console it needs **no operator key and no loopback proxy** — point it straight at the
live site.

Use this when you cannot or would rather not open the server maintenance path; use the PowerShell script above
when you are already on the server. It is re-runnable (matches by name/label), namespaces data under the demo
slug, and reuses the eight bundled images in `e2e/assets/menu`. It runs on plain Node — no pnpm — but
`@playwright/test` and the chromium browser must be installed (`node_modules/.bin/playwright install chromium`
if the browser is missing).

Options (flag or environment variable): `--staff-url`/`E2E_STAFF_URL`, `--customer-url`/`E2E_CUSTOMER_URL`,
`--slug`, `--name`, `--email`, `--display-name`, `--password`/`QUICKDISH_DEMO_ADMIN_PASSWORD`, `--headed`. For
any non-local target the admin password must be supplied; no default password is shipped for live sites.

Local (verified):
```
node scripts/seed-demo-data-playwright.mjs
```

Production (drives the public console directly; the runner must be able to resolve the public domain):
```powershell
$env:QUICKDISH_DEMO_ADMIN_PASSWORD = '<demo admin password, 12+ chars>'
node scripts/seed-demo-data-playwright.mjs `
  --staff-url=https://quickdishhub.app --customer-url=https://order.quickdishhub.app `
  --slug=demo --email=demo-admin@quickdish.test
```
