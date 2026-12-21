# Live e2e suite

Playwright tests that drive a **deployed** QuickDish staff console. Run with the root config:

```
pnpm e2e:live
```

## Environment

| Variable | Required | Purpose |
|---|---|---|
| `LIVE_RESTAURANT_CODE`, `LIVE_EMAIL`, `LIVE_PASSWORD` | always | Sign-in used by `global-setup.ts`. |
| `LIVE_STAFF_URL` | always for write suites | Base URL of the target environment. Defaults to `https://quickdishhub.app` (production) for read-only suites. |
| `LIVE_ALLOW_WRITES` | for write suites | Set to `1` to opt in to creating/changing/deleting real records. |

## Read-only vs write suites

Most suites (`orders`, `kitchen`, `payments`, `navigation`, `auth`, `discounts-tabs-reports`) only read,
so the default env is enough.

Suites that create, change or delete real records — `categories-crud`, `products-crud`, `tables-crud`,
`promotions-crud`, `settings`, `categories-advanced`, `menu-advanced`, `order-routing`, `tables-qr`, `diner-tab-flow`, `privacy-notice`, `shift-drawer` — call `requireWrites()` in a `beforeAll`. They **refuse to run** (fail fast)
unless **both**:

- `LIVE_ALLOW_WRITES=1` is set (explicit opt-in), and
- `LIVE_STAFF_URL` is set (so writes never happen through the default). Naming production
  (`https://quickdishhub.app`) explicitly is accepted; writes to the production test account are approved.

This means a plain run never writes to production and leaves no test data behind. To run the write
suites against a disposable environment:

```
LIVE_STAFF_URL=https://staging.example LIVE_ALLOW_WRITES=1 \
LIVE_RESTAURANT_CODE=... LIVE_EMAIL=... LIVE_PASSWORD=... pnpm e2e:live
```

## Cleanup

Write suites track the unique per-run names they create (`uniqueName` embeds a timestamp token) and
their `afterAll` removes **only those records** — never by bare `E2E` prefix — so a real record that
happens to share the prefix is never deleted.

Tables are the exception: the API retires a table ("Out of service") rather than deleting it, so an
opted-in `tables-crud`, `tables-qr` or `diner-tab-flow` run deliberately leaves one retired table each in the
target tenant.

## Ordering mode

`diner-tab-flow` switches the whole restaurant to Table tab, orders as a diner from its own table's chair link,
then closes that tab without payment ("Opened by mistake") and switches back to Pay per order. Its `afterAll`
repeats the close-and-restore even when a test failed. It changes a restaurant-wide setting, so never run it in
parallel with other write suites (the live config uses one worker). No payment is ever started.

## Shift and cash drawer
`shift-drawer` opens a real shift on the account, so it first checks whether one is already open and skips every
test if so. It records money in and out, counts exactly and closes the shift; `afterAll` closes a shift the suite
opened even when a test failed. Closed shifts stay in the shift history (no delete exists). It never takes a Z-read,
which would lock the business date for the real restaurant.

## Order routing by kitchen station
`order-routing` creates one station, one category and one product of its own, sets the station to each of the
three destinations, assigns the category, overrides the product, reads the kitchen board's picker and then
deletes all three. It never places an order, so nothing is cooked and nothing is paid.

Before the feature is deployed the station card has no destination control, so a `beforeAll` probe (read-only)
looks for it once and every test skips with that reason instead of failing. The skip stops applying by itself on
the first run after the deploy — there is no flag to clear.

## Privacy
`privacy` is read-only: it opens the register and the intake form but never submits, because a register row is a
legal record that cannot be deleted. `privacy-notice` creates one table (retired in `afterAll`, like the other
table suites) to reach the diner privacy notice from a chair link.
