# Seed demo / test data

`scripts/seed-demo-data.ps1` provisions a demo restaurant and a browsable catalog through the real operator
and staff APIs, by reusing `scripts/provision-restaurant.ps1`. It is safe to re-run: every write is matched by
name or label first, so a second run updates in place and creates no duplicates. The data is namespaced by the
restaurant slug (default `demo`); the tables and promotions also carry a `Demo` prefix, so the set is
identifiable and removable later.

It creates:
- one restaurant (`QuickDish Demo`, slug `demo`) and its first administrator;
- four menu categories (Mains, Noodles, Sides, Drinks) and sixteen products with prices, descriptions and PNG
  images — one real food photograph per product, uploaded from `scripts/demo-assets/menu`
  ([`SOURCES.md`](../../scripts/demo-assets/menu/SOURCES.md) lists each photo's page, photographer and licence);
- six dining tables, each with four chairs, so QR ordering codes are generated;
- two automatic merchant promotions (a 10% discount and a PHP 50 fixed-amount discount), published.

Two further stages are opt-in, both added for the public demo feature:

- **the demo accounts** — the up to three public read-only accounts the staff console's demo chooser signs
  anonymous visitors in as: the visitor (*Admin dashboard*), the cashier (*Cashier terminal*) and the kitchen
  account (*Kitchen display*). Each one runs only when its own password is supplied, and all three need the
  operator key.
- **`-WithActivity`** — sample orders, cash tenders, kitchen transitions, one cancellation, one full refund and
  an X-read, so Orders, Kitchen, Transactions, Reports, Shifts and the audit log all read real rows.

### Four different demo accounts, four different secrets

Keep these apart. Mixing them up is the one mistake that breaks the feature in a confusing way.

| | Demo **administrator** | Demo **visitor** | Demo **cashier** | Demo **kitchen** |
| --- | --- | --- | --- | --- |
| What it is | the restaurant's owner account the seed signs in as to write the data | the read-only account behind the *Admin dashboard* choice | the read-only account behind the *Cashier terminal* choice | the read-only account behind the *Kitchen display* choice |
| Roles | `ADMIN` | `DEMO` — reads every area, writes nothing | `DEMO` + `CASHIER` — reads the cashier screens, writes nothing | `DEMO` + `KITCHEN` — reads the kitchen board, writes nothing |
| Email | `-AdminEmail`, default `demo-admin@quickdish.test` | `-VisitorEmail`, default `demo-visitor@quickdish.test` | `-CashierEmail`, default `demo-cashier@quickdish.test` | `-KitchenEmail`, default `demo-kitchen@quickdish.test` |
| Password variable | `QUICKDISH_DEMO_ADMIN_PASSWORD` | `QUICKDISH_DEMO_VISITOR_PASSWORD` | `QUICKDISH_DEMO_CASHIER_PASSWORD` | `QUICKDISH_DEMO_KITCHEN_PASSWORD` |
| Who else needs it | nobody; it stays with the operator | staff-web, under the same name, from Infisical | staff-web, under the same name, from Infisical | staff-web, under the same name, from Infisical |

The three read-only accounts are independent: supply one password and only that account is created, which is
why a deployment that offers the admin demo alone is unaffected by the other two.

`QUICKDISH_DEMO_EMAIL` and `QUICKDISH_DEMO_SLUG`, which `seed-demo-data-playwright.mjs` already reads, are the
**administrator's** email and the restaurant slug. They are not a read-only account's; each of those has its
own pair.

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
| `-VisitorEmail` | `demo-visitor@quickdish.test` | The public read-only visitor's email. **Not** the administrator. |
| `-VisitorDisplayName` | `QuickDish Demo Visitor` | The visitor's display name. |
| `-VisitorPassword` | none (step skipped) | SecureString; falls back to `$env:QUICKDISH_DEMO_VISITOR_PASSWORD`. Never prompted: without it the visitor step is skipped and says so, so unattended runs still work. |
| `-CashierEmail` | `demo-cashier@quickdish.test` | The read-only demo cashier's email. **Not** the administrator. |
| `-CashierDisplayName` | `QuickDish Demo Cashier` | The demo cashier's display name. |
| `-CashierPassword` | none (step skipped) | SecureString; falls back to `$env:QUICKDISH_DEMO_CASHIER_PASSWORD`. Never prompted, same rule as the visitor's. |
| `-KitchenEmail` | `demo-kitchen@quickdish.test` | The read-only demo kitchen account's email. |
| `-KitchenDisplayName` | `QuickDish Demo Kitchen` | The demo kitchen account's display name. |
| `-KitchenPassword` | none (step skipped) | SecureString; falls back to `$env:QUICKDISH_DEMO_KITCHEN_PASSWORD`. Never prompted, same rule as the visitor's. |
| `-WithActivity` | off | Also seed orders, cash, kitchen transitions, one cancellation, one refund and an X-read. |
| `-CloseBusinessDay` | off | With `-WithActivity`, also close the shift and take a Z-read. See the warning below. |
| `-IdempotencyKey` | `quickdish-seed-<slug>-v1` | Provisioning idempotency key; the default replays the same restaurant. |
| `-AssetsPath` | `scripts/demo-assets/menu` | Directory holding the product image PNGs, one per product, named as `$script:DemoProducts` expects. |
| `-ReplaceImages` | off | Also replace the image of a product that already has one. See below. |
| `-AllowLoopbackHttp` | off | Permit `http://` for loopback only; required when `-ApiBaseUrl` is `http://`. |

Secrets are held as SecureString and converted to plaintext only at the HTTP boundary. Nothing secret (operator
key, admin password, any demo account password, staff token) is printed or logged, and cross-origin redirects are refused.

## The two guards that keep this off a live tenant

Every demo-account step, `-ReplaceImages` and `-WithActivity` all refuse to run unless the restaurant the script is
signed in to really is the one that was named: it reads `GET /api/staff/v1/settings` and compares the **slug and
the name** against `-Slug` and `-Name`. A mistyped `-ApiBaseUrl` that happens to accept the same credentials is therefore stopped
before anything is written, and a `DEMO` account can never be created in a live tenant by accident.

The second guard is in the API: `DEMO` is not an assignable role. A restaurant's own administrator naming it in
an invitation or a role change is answered `400`, and the role picker in the console never offers it, so the
only way a `DEMO` account exists is the operator-only route this script calls, which derives the role set from
a fixed experience (`FULL`, `CASHIER` or `KITCHEN`) server-side rather than from the request.

## Menu photos and `-ReplaceImages`

The sixteen images live in `scripts/demo-assets/menu`, one 512x512 PNG per product, each a real food photograph
from Pexels used under the Pexels License. `SOURCES.md` in that folder records every photo's page, photographer
and licence, and how the files were produced. They are separate from `e2e/assets/menu`, which belongs to the e2e
tests and must not be changed.

A product that already carries an image keeps it, so an ordinary re-run uploads nothing and prints
`16 updated (0 images uploaded, 0 replaced)`. That is what makes the seed converge, and it is also why changing
the files in this folder has no effect on a tenant that was already seeded.

`-ReplaceImages` is the way to push new photos onto an existing tenant. For every product it uploads the file
from `-AssetsPath` and then updates the product to point at the new image; the API releases the image it
replaced once that update commits, so it is upload-then-set, never delete-then-upload, and a failed upload
leaves the product with the image it already had. It is still idempotent in the sense that matters — each run
ends with exactly one image per product — but it does re-upload all sixteen files every time, so use it when the
photos actually changed:

```powershell
./scripts/seed-demo-data.ps1 -ApiBaseUrl http://127.0.0.1:18080 -AllowLoopbackHttp -ReplaceImages
```

To use your own photos instead, keep the file names (`$script:DemoProducts` maps each product to its file by
name), or point `-AssetsPath` at another folder that uses the same names. The API accepts JPEG, PNG and WebP up
to 5 MiB, at most 12,000 px a side and 50 megapixels, and it inspects the bytes: the declared type must match
the real format, and metadata carrying markup or executable signatures is rejected. Re-encoding an image (which
drops its EXIF and XMP) is the simplest way to satisfy that.

## The activity stage (`-WithActivity`)

It drives the supported staff APIs as the demo **administrator**, never as the visitor, in this order:

1. open a shift with a PHP 2,000.00 float (skipped, with a note, when one is already open);
2. place twelve counter orders — a mix of takeout and dine-in — through `POST /api/staff/v1/orders`;
3. take **cash** on all but one, tendering the next whole hundred pesos so the console shows real change due.
   Cash only is deliberate: it is what keeps the demo tenant free of any payment-provider credential;
4. walk a spread of paid orders across the kitchen board, one transition at a time, re-reading the order's
   version before each step. The board shows `NEW`, `ACCEPTED`, `PREPARING` and `READY`; `COMPLETED` is not a
   board status, so the two completed orders appear in Orders, Transactions and Reports instead;
5. cancel one unpaid order and refund one paid order in full, so both appear in Transactions and the audit log;
6. take an X-read, which stores nothing and is free to repeat.

**Idempotency.** There is no marker to count: a staff order carries no order-level note and the order list
cannot search item notes. Convergence rests on the idempotency the endpoints already implement — every write
carries a request key derived deterministically from the slug, the kind of write and its ordinal, so a repeat is
answered `200 replayed` and creates nothing. The one carve-out: replaying the key of an order that was
**cancelled** is refused by design (the caller would be handed an order nobody is making), so the stage treats
that `409` as "already cancelled" and leaves it alone.

**`-CloseBusinessDay` is separate on purpose.** A Z-read locks its business date, after which a shift can no
longer be opened for that date — so taking one in the same pass would make the next `-WithActivity` run of the
same day fail at step 1. Run it once, when seeding for the day is finished; the demo then shows a closed day
under Z-reads, and the next day's run opens a fresh drawer.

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

With the read-only demo accounts and a fully populated console (what the demo chooser needs). Leave out any of
the three passwords and that account is reported as skipped:

```powershell
$env:QUICKDISH_OPERATOR_KEY = 'e2e-operator-key-at-least-32-characters'
$env:QUICKDISH_DEMO_ADMIN_PASSWORD = 'Demo-Password-123!'
$env:QUICKDISH_DEMO_VISITOR_PASSWORD = 'Demo-Visitor-123!'
$env:QUICKDISH_DEMO_CASHIER_PASSWORD = 'Demo-Cashier-123!'
$env:QUICKDISH_DEMO_KITCHEN_PASSWORD = 'Demo-Kitchen-123!'
./scripts/seed-demo-data.ps1 -ApiBaseUrl http://localhost:18080 -AllowLoopbackHttp -WithActivity
```

The summary names each account it created and says `skipped` for the rest. Give staff-web the **same**
passwords under the same names, plus `QUICKDISH_DEMO_CASHIER_EMAIL` and `QUICKDISH_DEMO_KITCHEN_EMAIL` for the
two new choices, and set `QUICKDISH_DEMO_LOGIN_ENABLED=true`; see
[`explore-demo.md`](explore-demo.md).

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
$env:QUICKDISH_DEMO_VISITOR_PASSWORD = '<demo visitor password from Infisical>'
$env:QUICKDISH_DEMO_CASHIER_PASSWORD = '<demo cashier password from Infisical>'
$env:QUICKDISH_DEMO_KITCHEN_PASSWORD = '<demo kitchen password from Infisical>'
./scripts/seed-demo-data.ps1 `
  -ApiBaseUrl http://127.0.0.1:18080 -AllowLoopbackHttp `
  -CustomerBaseUrl https://order.quickdishhub.app -StaffBaseUrl https://quickdishhub.app `
  -WithActivity
```

On a tenant that was seeded before, add `-ReplaceImages` to put the current photos on all sixteen products
(`-AssetsPath` defaults to `scripts/demo-assets/menu`, so pass it only to use another folder):

```powershell
./scripts/seed-demo-data.ps1 `
  -ApiBaseUrl http://127.0.0.1:18080 -AllowLoopbackHttp `
  -CustomerBaseUrl https://order.quickdishhub.app -StaffBaseUrl https://quickdishhub.app `
  -ReplaceImages
```

Only the demo tenant is ever touched: the slug-and-name guard above stops the run otherwise. Every demo
account password is read from Infisical on the server, never written into this repo or into a shell history file that
is kept.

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
slug, and uploads eight of the bundled photos in `scripts/demo-assets/menu`. It creates only the products it
cannot find, so it never replaces an image a product already has: use the PowerShell script with
`-ReplaceImages` for that. It runs on plain Node — no pnpm — but
`@playwright/test` and the chromium browser must be installed (`node_modules/.bin/playwright install chromium`
if the browser is missing).

Options (flag or environment variable): `--staff-url`/`E2E_STAFF_URL`, `--customer-url`/`E2E_CUSTOMER_URL`,
`--slug`/`QUICKDISH_DEMO_SLUG`, `--name`, `--email`/`QUICKDISH_DEMO_EMAIL`, `--display-name`,
`--password`/`QUICKDISH_DEMO_ADMIN_PASSWORD`, `--with-activity`, `--headed`. For any non-local target the admin
password must be supplied; no default password is shipped for live sites.

`--with-activity` runs the same stage as `-WithActivity` above, through the console's own endpoints, with the
same slug-and-name guard and the same deterministic request keys.

**It cannot create the read-only demo accounts.** They are minted only by the operator-only
`PUT /api/internal/v1/restaurants/{id}/demo-visitor` route, and this seeder deliberately holds no operator key.
Run the PowerShell script once per environment for that one step; everything else here works without it.

### First-time setup on a new machine
The script runs on plain Node, but the repo's dependencies and the Chromium browser must be installed once.
Run everything from the repo root.

1. Clone and enter the repo:
   ```bash
   git clone https://github.com/mark-aguirre/quick-dish.git
   cd quick-dish
   ```
2. Install dependencies. The repo is a pnpm workspace, but its root is not an npm-workspaces package, so a
   plain `npm install` at the root also works and installs `@playwright/test`:
   ```bash
   npm install          # or, to use pnpm without a global install: npx --yes pnpm install
   ```
   Windows note: `corepack enable pnpm` may fail with `EPERM ... C:\Program Files\nodejs` because it needs
   administrator rights to write its shims. That is why `npm install` (or `npx pnpm`) is the easier route —
   neither needs admin.
3. Download the browser Playwright drives:
   ```bash
   node_modules/.bin/playwright install chromium
   ```

### Running it
Mind the shell. The examples below are **bash / Git Bash**: the env var is set inline on the same command and
lines continue with a trailing `\`. In **PowerShell** use `$env:VAR = '...'` and a backtick `` ` `` for line
continuation instead. The runner must be on a host that can resolve the target domain (a locked-down corporate
network may not resolve `quickdishhub.app`).

Local e2e (verified), bash:
```bash
node scripts/seed-demo-data-playwright.mjs
```

Production, bash / Git Bash:
```bash
QUICKDISH_DEMO_ADMIN_PASSWORD='<demo admin password, 12+ chars>' \
node scripts/seed-demo-data-playwright.mjs \
  --staff-url=https://quickdishhub.app \
  --customer-url=https://order.quickdishhub.app \
  --slug=demo \
  --email=demo-admin@quickdish.test
```

Production, PowerShell:
```powershell
$env:QUICKDISH_DEMO_ADMIN_PASSWORD = '<demo admin password, 12+ chars>'
node scripts/seed-demo-data-playwright.mjs `
  --staff-url=https://quickdishhub.app --customer-url=https://order.quickdishhub.app `
  --slug=demo --email=demo-admin@quickdish.test
```
