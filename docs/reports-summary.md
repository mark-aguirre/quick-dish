# Sales and payment reports: what was built, what was decided, what is still missing

Roadmap item 6 of the feature-gap review (gaps #14 and #6). Branch `feat/reports`, worktree
`QuickDish-wt-reports`. The design and its full decision log are in `docs/reports-design.md`; this is the shorter
record of what shipped, what a reader should not assume, and what was checked by hand.

## 1. What shipped

An `ADMIN`-only Reports area in the staff console over eight read-only, tenant-scoped API operations.

| Report | Read | Export |
|---|---|---|
| Daily sales for a date range | `GET /api/staff/v1/reports/sales` | `.../sales/export.csv` |
| One cut of the window (item, category, hour, table, chair, payment method) | `GET /api/staff/v1/reports/breakdown` | `.../breakdown/export.csv` |
| Payments and reconciliation | `GET /api/staff/v1/reports/payments` | `.../payments/export.csv` |
| Senior and PWD statutory discounts | `GET /api/staff/v1/reports/statutory-discounts` | `.../statutory-discounts/export.csv` |

The console page is `/reports`: a date-range bar (Today, Yesterday, Last 7 days, This month, custom), summary
cards, tables, CSS bar charts, a per-section CSV download, and loading, empty and error states per section.

One migration, `V30__reports_indexes.sql`, adds one partial index on `payments (restaurant_id, paid_at)` for `PAID`
rows. No data is written, no column is added or dropped, nothing is backfilled.

## 2. The decisions a reader of these numbers needs to know

1. **A sale is a confirmed payment.** Only an order whose payment reached `PAID` is counted, and its business date
   is `payments.paid_at` in `Asia/Manila`. One payment per order is a database key, so nothing is counted twice.
2. **An order cancelled before payment never appears. An order cancelled after payment is still a sale**, with its
   refunds against it — the same rule the receipt applies.
3. **Money comes from the frozen `CHARGE` calculation** the payment was bound to, which is the row the receipt
   printed from. A report total is the sum of the receipts it covers, by construction.
4. **VAT comes from the frozen `receipts` rows**, not from a second calculation. A sale whose receipt is not yet
   issued is in the sales figures and not in the VAT ones; `receiptedOrderCount` and `pendingReceiptCount` say by
   how many, and the screen says so in words. In practice that is minutes, not days.
5. **A successful refund is subtracted on the day of the original sale**, whenever it settled. `REQUESTED` and
   `PENDING` refunds are reported separately and subtracted from nothing. A `FAILED` refund is counted nowhere.
6. **Item and category rows are line-level money**: menu value less that line's promotion discount. A statutory
   benefit and a refund belong to a whole order, so they are not in those rows and the page total for those two
   dimensions is below the window's net sales. Every other dimension is order-level and is real net sales.
7. **Category follows the product's current category.** Re-categorising a menu restates history by category — never
   by item and never by total. Table and chair group on the labels frozen on the order, so a rename restates
   nothing.
8. **The statutory report is aggregate only.** No customer name and no ID reference, masked or otherwise, is in it
   or in its export. A contract test asserts the schemas have no such property.
9. **Exports are server-generated**: UTF-8 with a byte-order mark, CRLF, amounts as two-decimal pesos, every cell
   starting with `=`, `+`, `-`, `@`, tab or CR prefixed with an apostrophe, and a 50,000-row cap that answers
   `409 urn:quickdish:problem:report-export-too-large` rather than truncating. One INFO log line per export names
   the report, the window, the row count, the restaurant and the request id — and nothing personal.
10. **Role and limits**: `ADMIN` on every route, in the contract, in the service, in the console's operation table
    and in its navigation. The exports stay in the existing `staff` rate-limit category, which is already keyed on
    the restaurant and the staff member.

## 3. Residual gaps

- **No ledger and no payout data.** `payments` carries the amount, what was refunded and what is pending, and
  nothing else: no provider fee, no settlement reference, no payout record. `providerFeesAvailable` and
  `payoutDataAvailable` are constant `false` and the screen tells the owner to reconcile the net figure against the
  PayMongo dashboard. Closing this is gap #6's own project, not a reporting change.
- **Service charge, since gap #3.** The sales summary and its CSV carry `serviceChargeCentavos` as its own card,
  column and line, summed from the rate each order snapshotted, and it is part of net sales because it is part of
  what the provider was charged. A restaurant charging none reads zero. `serviceChargeSupported` is constant
  `true`. It is deliberately absent from the breakdown by item, category or hour: see `docs/service-charge-summary.md`.
- **No staff audit table.** An export leaves a log line, not a row. A queryable "who exported what" needs the audit
  log of gap #15.
- **The statutory report is not a BIR-accredited return.** It is the totals an accountant needs; the format, the
  permit and the sign-off are still outside this product, exactly as the receipt says of itself.
- **A negative amount in a CSV reads as `'-2.50`.** The brief requires prefixing any cell that begins with `-`, and
  that rule wins over tidiness. Today only a refund-heavy net can be negative, which the refund rules already make
  rare.
- **Hourly rows cover only hours that saw a sale.** A quiet hour is absent rather than zero; a quiet *day* is
  present as zeros, because a day is the unit an owner reconciles.
- **The report sweep has no leader election.** Nothing here is scheduled, so this is not a new constraint, but the
  V30 index assumes the README's one-API-replica deployment like the rest of V1.
- **Pre-existing and out of scope**: the `--color-text-muted` contrast failure at `e2e/staff-management.spec.ts:57`.
  That token was not touched.

## 4. What was verified, and how

Backend, from `services/api`:

- `./mvnw --batch-mode --no-transfer-progress test -Dtest=ReportCsvTest,ReportRangeTest,SalesTotalsTest,OpenApiContractTest,ModuleBoundaryTest`
  — BUILD SUCCESS. Covers the CSV rules, the window rules, the day-sum identity, the contract shape and the
  module boundary with `reports` registered as a feature.
- `./mvnw --batch-mode --no-transfer-progress test -Dtest=ReportQueryIT` — 12 tests, 0 failures. Against a real
  Postgres: the sales total equals the sum of the seeded orders, the VAT block equals the issued receipts, an
  unreceipted sale is in one and not the other, a refund lands on the day of the sale, another restaurant's money
  is never counted, kitchen staff get 403 on all eight routes, an unbounded or backwards range is refused, and an
  export is BOM-led UTF-8 with the formula cell neutralised.
- `./mvnw --batch-mode --no-transfer-progress test -Dtest=MigrationOnPopulatedDataIT` — 32 tests, 0 failures,
  including the three new V29-to-V30 cases: no row, column or rule changes, the index is partial and valid, and the
  step is repeatable and works from nothing.

Console, from `apps/staff-web`:

- `pnpm exec vitest run --pool=threads` — 70 files, 933 tests, all passing.
- `pnpm typecheck` and `pnpm lint` — clean.
- `pnpm check:api` from the repo root — the generated client matches the contract.
- `packages/api-client`: `pnpm exec vitest run` (74 tests) and `pnpm typecheck` — clean.

## 5. Manual checks for the reviewer

1. Sign in as an administrator, open **Reports**, and confirm the four presets each change the window and the
   numbers, and that the custom dates refuse a backwards or over-wide range without calling the server.
2. Download each of the four CSVs and open them in Excel: the peso amounts and any accented dish name should be
   correct, and a dish named `=SUM(A1:A9)` must appear as text.
3. Compare one day's **Net sales** against the receipts issued for that day, and the **Net collected** figure in
   the reconciliation section against the same day in the Payments screen.
4. Refund part of an order from the Orders screen, then reload the report: the refund should appear on the day the
   order was *paid*, not today.
5. Sign in as kitchen staff and confirm Reports is absent from the navigation and `/reports` answers 403.
6. Keyboard-only pass over the page: every preset, the dimension selector, every download link and the pagination
   must be reachable and visibly focused.

## 6. Review findings (single reviewer pass, `bf33af2...HEAD`)

No HIGH findings. Tenant scoping, auth guards, reconciliation basis, CSV neutralisation and log hygiene were each
checked against the code and the schema:

- Every statement is scoped by `restaurant_id = :tenant` in its first predicate, including the refund, receipt,
  statutory-claim, order-line, product and category joins; no parameter can select another restaurant.
- `payments_restaurant_order_key`, `receipts_order_key` and `statutory_claims_order_key` are all unique on
  `(restaurant_id, order_id)`, so none of the left joins can multiply a day's money or double-count an order.
- `orders.table_label` is `not null`, so the table and chair dimensions cannot produce a null label that the Zod
  schema would reject; the nullable ones (`chair_label`, `payment_method`, category) are coalesced.
- Only ADMIN reaches anything: `@PreAuthorize("hasRole('ADMIN')")` on the controller and on both services, the
  route id is ADMIN-only in `staff-access.ts`, the page calls `requireStaffRoute("reports")`, and every proxied
  operation declares `roles: ADMIN`. Export paths sit under `/api/staff`, so the existing `staff` rate-limit
  category already covers them.
- The one log line carries restaurant id, report, window, row count and request id: no email, display name,
  customer name or order token.
- The breakdown's grouping expression is a literal from a closed enum; the window and tenant stay bound parameters.

### MEDIUM

1. A negative CSV amount is written as `'-2.50`, because the formula-prefix rule covers `-`. A spreadsheet reads
   that cell as text, so a refund-heavy export cannot be summed in place. Fixing it needs a rule that admits a
   numeric-looking leading `-`, which changes the file users receive; left as a product decision (also in §3).
   **Still open** after the `chore/cleanup` pass, for that reason: it trades CSV-injection hardening against
   spreadsheet arithmetic, and which way that goes is the user's call.
2. `eachBreakdownRow` streams row by row through the callback, but the JDBC driver still buffers the whole result
   set, so the 50,000-row cap, not the callback, is what bounds memory. **Fixed as a documentation defect** in the
   `chore/cleanup` pass: `ReportExportService` claimed "a year of item rows never sits on the heap", which was
   false, and now names the cap as the bound. Making the driver stream too needs a fetch size on the statement,
   which `JdbcClient` does not expose per query; that is left open.
3. A failure after the export's headers are committed (a dropped connection mid-stream) produces a truncated
   `200` CSV with no error marker. The row cap is checked before the first byte, so only an infrastructure fault
   can cause it. **Still open** — HTTP cannot retract a committed `200`, so closing it means a trailer, a
   checksum footer or a staged file, each a product decision about what users receive.
4. The contract and the Zod schema declare `averageOrderValueCentavos` as `min(0)` while the Java type is signed.
   A day's refunds cannot exceed its collections today, so the case is unreachable, but a future over-refund would
   fail client validation for the whole section rather than display a negative figure. **Fixed** in the
   `chore/cleanup` pass: the `minimum: 0` and the Zod `.min(0)` are gone, matching `netSalesCentavos`, which the
   figure is derived from and which was already signed.

### NIT

1. A breakdown request runs the window query three times: row count, dimension net, then the page itself.
   **Still open:** collapsing them into one pass is a query rewrite with its own correctness risk, not a cheap fix.
2. Hourly rows omit an hour with no sale, unlike the daily rows, which are filled in with zeros. **Still open:**
   zero-filling changes the rows a user downloads, which is a product decision.
3. `ReportCsv` writes the BOM from the constructor, so constructing one already commits the response headers
   through the sink; the two steps are ordered correctly but only by convention. **Fixed** in the `chore/cleanup`
   pass: `ReportCsv` now takes the `CsvSink` itself and opens it, BOM first, on the first row written, so
   constructing one commits nothing and the row-count check cannot end up after the headers by accident.
