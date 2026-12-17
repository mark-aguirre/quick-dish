# BIR-oriented receipts, credit notes and the tax identity — summary

Roadmap item 4 of the feature-gap review (gap #13), branch `feat/receipts`. The full reasoning, including every
rejected alternative, is in `docs/receipts-design.md`; this page is the short version plus the operational detail
a deployment needs.

## Legal compliance caveat

**This feature does not claim BIR accreditation.** Official BIR registration of the invoice format, a CAS or POS
permit, and an accountant's sign-off are required before any restaurant relies on it legally. Until a restaurant
enters its own permit information, every receipt is headed **"System-generated receipt"**, the contract's
`official` flag is false, and the standing non-accreditation notice is printed on the document. Entering a permit
changes the heading to "Official receipt" and prints the permit and series text verbatim; it does not make
QuickDish accredited, and the settings screen says so in those words.

## What shipped

A paid order has a receipt. The diner opens it from their order page at `/order/{orderId}/receipt`; an `ADMIN`
opens the restaurant's copy from the order details dialog and prints it. A fifth settings card holds the
restaurant's tax identity as its BIR Certificate of Registration (Form 2303) states it, including whether the
restaurant is VAT-registered — which now decides whether VAT is stripped from its prices at all.

Three new operations (`getOrderReceipt`, `getStaffOrderReceipt`, `recordReceiptPrint`), a `tax` block on the
existing settings document and `tax.vatRegistered` on the public menu, one Flyway migration
(`V28__receipts.sql`), one scheduled sweep, and the two receipt screens.

## Design decisions

Each decision below names its reason. The design doc carries the rejected alternative for each.

**Tax settings are columns on `restaurants`, inside the existing settings replace** (D1), because `V25` reserved
that extension point: the `PUT` is already a whole-document replace owned by `ADMIN`, and the tenant row is
already read and share-locked on the ordering path, so the VAT flag costs no extra query at checkout.
`RestaurantSettingsRequest.tax` is **required**, because exempting it from replace semantics would leave the TIN,
the permit and the series text unclearable.

**`vat_registration` is an enum (`VAT_REGISTERED`, `NON_VAT`) defaulting to VAT-registered** (D2), because every
existing restaurant is priced VAT-inclusive today, so the default keeps every existing order, snapshot and test
valid with no data change, and an enum leaves room for a later `VAT_EXEMPT_ENTITY`.

**The VAT rate stays a policy constant** (D3). The rate is national law; what became per-restaurant is whether it
applies. A per-restaurant rate would let a typo misprice a statutory discount.

**The registration travels into the calculator as a `TaxProfile` on all three call paths** (D4) — the direct
snapshot writer, the best-eligible selector and the refund calculator — because a profile that reached only the
direct path would leave non-VAT claimed orders priced with VAT stripped and every refund of one failing its own
remainder self-check. Compatibility constructors default to VAT-registered, so existing amounts and unit tests are
unchanged.

**For a non-VAT restaurant no VAT is stripped and the statutory 20% applies to the selling price** (D5), because a
non-VAT menu price contains no VAT to remove. Passing a multiplier of `1.00` would be arithmetically equal but
would read as a restaurant charging 0% VAT, and the receipt still has to print "Non-VAT sales" rather than
"VATable sales 0.00".

**The registration in force is frozen on `calculation_snapshots`, nullable, with null meaning VAT-registered**
(D6), because a receipt issued after a restaurant switched must still describe the sale as it was charged. No
historical row is rewritten.

**The number, the legal identity and the charged amounts are frozen on an immutable `receipts` row; lines,
promotions, the statutory block and credit notes are rendered live from append-only rows** (D7), because only the
mutable inputs need freezing — an address corrected tomorrow must not change a document already handed over —
while duplicating the whole order into a second schema would leave no reader able to say which copy is
authoritative. The one genuinely mutable render input, the printing staff member's display name, is denormalized
onto `receipt_prints` at print time.

**A claim decided after issue updates the printed claim status, never the amounts** (D7a), because the receipt
prints the claim's current status beside frozen money, which is what an auditor asking "was the Senior claim
accepted?" needs to read.

**Issue on the first read, plus a sweep for paid orders nobody opened** (D8), because allocating a gap-free number
inside the webhook transaction would put a per-restaurant serialization point on the payment hot path, and that
transaction can roll back after a provider side effect. The sweep means no completed sale is left without a
receipt.

**The number is the issue order, not the sale order** (D8a). Gap-freedom and immutability are the properties a
serial must have; strict chronology would require allocating inside the payment transaction. `issue-delay` of
`PT0S` and `paid_at`-ascending sweeping keep the divergence to one sweep interval, both times are printed, and any
future BIR report sorts by `paid_at`.

**One receipt per order, enforced by `unique (restaurant_id, order_id)` and never updated after insert** (D9), so
"allocated once, immutable" is a database fact rather than a convention. Two concurrent first reads race on that
key and the loser re-reads the winner's row (D11) rather than allocating a second number, which would burn one.

**The number comes from a `restaurant_receipt_counters` upsert whose row lock is held to commit** (D10), the same
statement `OrderNumbers` already uses: it creates and increments in one statement, serializes one restaurant's
issues, and gives the number back on a rollback — gap-free by construction, where a sequence would leak numbers
and `max+1` would be a lost-update bug.

**The number is a zero-padded 10-digit decimal with no invented series prefix** (D12), because the real series
belongs to the restaurant's own permit; a fabricated `OR-` prefix would look like an accreditation claim.

**Refunds are credit notes `{number}-CN{n}` on the same document, numbered over every refund row of the order**
(D13), so `-CN2` keeps meaning the same refund after a later failure. A `FAILED` refund is omitted and its ordinal
skipped, because printing it would state money went back that did not; `REQUESTED` and `PENDING` appear with their
status and are excluded from `refundedCentavos`.

**Print and "save as PDF" are the browser's own print dialog, driven by `@media print`** (D14). The console
already prints the QR sheet this way, every browser's dialog offers "Save as PDF", and a PDF library would add a
dependency to the process that handles payments, or ~300 kB to a diner bundle, for the same one-page output.

**No email delivery** (D15). The brief's condition is "only if the order already has a captured email", and no
order, claim or payment row holds a diner address — `V8` deliberately discards the provider payload that carries
it. A sender with nothing to send to would be dead code, so the hook is one method on the existing mail
abstraction and no email option is rendered.

**The diner route reuses `X-Order-Token`, and every way of not holding the order answers the same 404** (D16),
because it is the same capability check and the same non-disclosure rule as the order status route. A signed
receipt URL would be a second capability to mint, expire and leak.

**Staff prints are recorded and the next copy is marked a reprint** (D17), derived from the print rows rather than
from a counter on the immutable row. **Opening a receipt is not printing one** (D18): a diner read records
nothing, or the diner's own first print would be marked a reprint.

**The gate is the order's payment row, never order status** (D19): `payments.status = 'PAID'` with a `paid_at`.
Order status does not mean money arrived — a checkout cancelled before payment also reaches `CANCELLED` — so a
status-based gate would issue a receipt and burn a number for a sale that never happened. Everything else answers
`409 urn:quickdish:problem:receipt-not-available`.

**The diner's copy never carries the claim holder's name; the staff copy does** (D19a), because the order token is
a bearer capability anyone who scanned the chair may hold, and the existing public surface already withholds the
name.

**A cancelled, fully refunded order still gets a receipt** (D20): the sale happened and was reported, and a
reversal is a credit note, not a deletion.

**The amount block is a pure function of the frozen snapshot and lines that asserts its own identity** (D21). The
reconciliation to the charged total is an identity rather than an approximation, so the function fails loudly
instead of printing a document that does not add up.

**The TIN is stored digits-only and rendered `NNN-NNN-NNN[-NNN]`; input accepts dashes, spaces or neither** (D22),
so one canonical form is checkable and the display format is a single presentation decision. There is no
check-digit rule, because the BIR's TIN publishes no checksum and inventing one would reject valid numbers. A
refusal is always `400 urn:quickdish:problem:tax-settings-invalid` and never echoes the value typed.

**The public menu gained `tax.vatRegistered`** (D23), because the diner's breakdown says prices include 12% VAT,
and for a non-VAT restaurant that sentence is false. It is part of the menu ETag.

**Tax settings are `ADMIN` only; `KITCHEN` gets 403** (D24): it is the restaurant's tax identity, the same class
of data as its payment configuration.

## New environment variables

No new variables beyond the four the contract commit already added to `.env.example`. They are now read by
`ReceiptProperties` and validated at start-up, so a bad value stops the boot instead of failing the first sweep.

| Property | Environment variable | Default | What it is |
|---|---|---|---|
| `issue-sweep-enabled` | `QUICKDISH_RECEIPTS_ISSUE_SWEEP_ENABLED` | `true` | Whether paid orders nobody opened are issued a receipt, so no completed sale is left without one. Set false only where on-demand issue is what is being tested |
| `issue-delay` | `QUICKDISH_RECEIPTS_ISSUE_DELAY` | `PT0S` | How long after the payment settled the sweep may issue. Zero keeps the number close to the sale order, which it is not guaranteed to follow (D8a). Validated to 0–24 hours |
| `sweep-interval` | `QUICKDISH_RECEIPTS_SWEEP_INTERVAL` | `PT5M` | How often a pass runs. Validated to 1 second–24 hours |
| `sweep-batch-size` | `QUICKDISH_RECEIPTS_SWEEP_BATCH_SIZE` | `200` | How many orders one pass issues for, which bounds its work. Validated to 1–10000 |

`quickdish.receipts.sweep-initial-delay` (default `PT1M`) is defaulted inline like every other scheduled job and
is deliberately not in `application.yml` or `.env.example`.

The sweep is a plain scheduled job with no leader election, which is correct only under the README's
one-API-replica deployment. A second replica would corrupt nothing — one receipt per order is a unique key — but
both would sweep the same batch, so add a lock or disable the sweep on all but one replica first.

## How it is tested

`e2e/receipts.spec.ts` runs four journeys, each once in Chromium because each moves real money through the fake
gateway:

1. A paid order gets one gap-free number on the first read; the diner's page prints it headed "System-generated
   receipt" with the VAT classes and no non-VAT line; reading it again reads the same document; the restaurant's
   copy carries the same number and is marked "Reprint", with its print trail, once staff printed it.
2. A verified Senior Citizen claim prints its discount and a VAT of zero, and the holder's name is absent from the
   diner's copy while the console's copy names it.
3. A refund of a receipted order becomes credit note `{number}-CN1`, nets into Refunded and Net of refunds, and
   leaves the total charged on the document.
4. An administrator types the BIR identity: a mistyped TIN is refused in the browser and never reaches the server,
   the whole identity saves and heads the receipt "Official receipt", and a sale made while the restaurant is
   Non-VAT carries no VAT and is reported wholly as non-VAT sales.

Below that: `ReceiptAmountsTest`, `ReceiptNoticeTest` and `TaxSettingsValidationTest` for the pure rules,
`ReceiptIssueIT` and `ReceiptNumberConcurrencyIT` for issue and gap-freedom under parallel callers, and the
existing statutory, refund and settings suites for the VAT-by-registration change.

### The pre-existing contrast failure (out of scope)

`e2e/staff-management.spec.ts:57` holds the staff screens to critical **and serious** axe findings, and a serious
colour-contrast finding on `--color-text-muted` fails there today, before this work. It is a console-wide token
decision, not a receipt one, so this branch left the token alone; the receipt and settings screens are held to the
critical bar the rest of the suite uses, and the receipt's print rules set their own black on white rather than
overriding the token (design N5). Fixing the token is its own change, with its own pass over every screen that
reads it.

### Gate results

The full gate ran once on `f6ff709` in the `feat/receipts` worktree. Every command passed except the contrast
failure described above, which predates this branch.

| Command | Where | Result | Counts |
| --- | --- | --- | --- |
| `./mvnw.cmd verify` | `services/api` | pass | 1863 tests, 0 failures, 0 errors, 0 skipped (24:30 min) |
| `pnpm lint` | repo root | pass | 4 packages clean |
| `pnpm typecheck` | repo root | pass | 4 packages clean |
| `pnpm check:api` | repo root | pass | generated schema matches `contracts/openapi/quickdish.yaml` |
| `pnpm scan:secrets` | repo root | pass | 1007 files scanned, no findings |
| `pnpm test` | repo root | pass | 1563 tests, 103 files, all passed (74 api-client, 68 ui, 530 customer-web, 891 staff-web) |
| `pnpm build` | repo root | pass | all packages and apps built |
| `pnpm e2e` | repo root | 2 failed, 71 passed | both failures are `staff-management.spec.ts:57` (Chromium and WebKit), the known `--color-text-muted` contrast finding |

No receipt, credit-note, settings or payment spec failed, and no fix was needed for this run.

## Residual gaps

- **BIR accreditation, the CAS or POS permit application and the accountant sign-off** are not in the product. See
  the caveat above.
- **No email or SMS delivery of a receipt** (D15), until an order captures a diner address. The hook is one method
  on the mail abstraction.
- **No server-rendered PDF** (D14) and no attachable artefact; the browser's print dialog is the only output.
- **No statutory or VAT report** by day, claim type or sale class (gap #14). The receipt rows are the records such
  a report would read, sorted by `paid_at` (D8a); the report is its own design.
- **No per-restaurant VAT rate, VAT-exempt entity, service charge or tip** (gap #3). A service charge changes the
  VAT base and belongs with its own design.
- **No editing or voiding of an issued receipt.** It is immutable by construction; a reversal is a credit note.
- **No receipt for an unpaid, abandoned or cash order.** Cash and pay-at-counter are gap #5.
- **One numbering series per tenant** (gap #23). Multi-branch series would need a counter per branch.
- **No leader election for the issue sweep** (backlog N6). One API replica today.
- **The purchaser's name is not printed on any copy a diner holds** (D19a), pending a legal requirement, and then
  only on the staff copy.
- **The receipt number follows the issue order, not the sale order** (D8a). Both times are printed and a report
  must sort by `paid_at`.

## Review findings

The review of `feat/receipts` (diff `319cff7...HEAD`) returned **APPROVED** with no HIGH findings. The three
MEDIUM findings below were left as follow-up items on that branch and are **all three fixed** in the
`chore/cleanup` pass; each entry keeps the original finding and names what the fix was.

- **MEDIUM — the issue sweep can be permanently occupied by orders it can never issue.** **Fixed:** `due(...)`
  now also requires `exists (select 1 from orders o ... and o.frozen_calculation_snapshot_id is not null)`, so a
  pre-`V16` order is never selected and cannot occupy the batch. The on-demand read still answers the same
  `409`. `ReceiptIssueJob.due`
  (`ReceiptIssueJob.java:98-118`) selects paid orders with no receipt by `paid_at` ascending, limited to
  `sweep-batch-size`, while `ReceiptIssuer.issue` refuses an order with no frozen `CHARGE` snapshot
  (`predatesReceipts()`, `ReceiptIssuer.java:72-77`) without marking it, so such an order is re-selected on every
  pass. With as many pre-`V16` paid orders as the batch size (200 by default) the sweep never reaches newer
  orders and logs a `WARN` per order per pass; the on-demand path still issues on first read, so no receipt is
  unreachable. Adding `and o.frozen_calculation_snapshot_id is not null` to the `due(...)` predicate would remove
  both effects.
- **MEDIUM — the browser accepts a TIN the server refuses.** **Fixed:** the inline rule is now 9 or 12 digits
  exactly, and the contract pattern's branch suffix narrowed from `[0-9]{3,5}` to `[0-9]{3}`, so what the card
  accepts is what `normalizedTin` accepts. `taxError` in
  `apps/staff-web/src/features/settings/settings-view.ts` allows 9 digits or 12–14, and the contract pattern
  allows a 3–5 digit branch suffix, while `TaxSettings.normalizedTin` accepts only 9 or 12 digits and `tin` is
  `varchar(12)`. A 13- or 14-digit TIN passes the inline check and returns a 400 instead of an inline message.
  Narrowing the browser rule and the contract pattern to 9 or 12 digits fixes it.
- **MEDIUM — the tax block does not round-trip for a restaurant that entered no registered name.** **Fixed:**
  the settings `GET` now returns the display-name fallback the receipt already prints, and
  `TaxSettings.registeredName` is stated non-null in the contract, so the document the `GET` returns is one the
  replace accepts unchanged and no unrelated save writes the display name in by surprise.
  `RestaurantSettings.tax.registeredName` is nullable in the response (`quickdish.yaml:6988`) while
  `TaxSettingsRequest.registeredName` is required with `minLength: 1` and `TaxSettings.of` rejects a blank one, so
  a tenant that never opened the Tax and BIR card cannot send back what the `GET` returned. Only the console's own
  fallback (`taxDraftFromSettings` substituting `settings.name`) keeps the Settings save working, and it silently
  writes the display name into `tax_registered_name` on the next unrelated save. Returning the same fallback from
  the settings `GET`, or stating `registeredName` as non-null in `TaxSettings`, would make the two halves agree.
