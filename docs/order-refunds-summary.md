# Refund, void, cancel and staff order edit — summary

Roadmap item 3 of the feature-gap review (gap #1), branch `feat/order-refund-void-edit`. The full reasoning,
including every rejected alternative and all five design reviews, is in `docs/order-refunds-design.md`; this page
is the short version plus the operational detail a deployment needs.

## What shipped

A restaurant's `ADMIN` staff can cancel an order and refund a paid one in full, by a stated amount, or by whole
units of named lines. A cancel stops the kitchen, gives promotion capacity back and refunds the whole remaining
amount; a line refund takes those units off the ticket so the cook stops making them. The diner's status page says
what came back and why, and shows the claim link when the rail makes them collect the money themselves. The
kitchen board drops a cancelled ticket live and strikes out cancelled units. The Payments screen shows what was
refunded and what was really collected.

Two new operations under `/api/staff/v1/orders/{orderId}` (`cancel` and `refunds`, `ADMIN` only), the refund money
on five existing payloads, one Flyway migration (`V27__order_refunds.sql`) adding `order_staff_actions`,
`order_refunds` and `order_refund_lines`, a gateway refund port with a PayMongo adapter and a fake, webhook
settlement, and a reconciliation pass that finishes a refund whose answer was lost.

## How it is tested

The money logic is tested directly rather than through the screens. `RefundCalculatorTest` and
`RefundCalculationPersistenceIT` take the arithmetic apart — every mode, the frozen classification, the component
bounds, and the two identities no constraint covers (`vat_exempt = eligible_gross - eligible_base`,
`eligible_base >= 0`) on the hardest case, an amount refund of an order carrying both a promotion and a verified
statutory claim. `RefundLedgerIT` proves the database refuses what the service is not supposed to be able to do:
rewriting a refund's money, actor or reason, moving a status backwards, deleting a row, over-refunding a payment,
and counters that disagree with the rows they describe. `RefundWebhookIT` and `RefundReconciliationIT` cover the
two ways a refund finishes without the caller: the provider's verified event, and the pass that reads the
provider's own listing when no event ever arrived. `PromotionRefundReversalIT` covers what a refund gives back to
a campaign, including the analytics and index decisions of D48. `OrderRefundIT`, `OrderCancellationIT` and
`StaffOrderRefundAccessIT` cover the API: every refusal of the eligibility list, both caps, the replay in all its
shapes, and what a `KITCHEN` token may not see. `e2e/order-refunds.spec.ts` drives the whole stack in a browser.

Three facts about the suite are worth knowing before changing it:

- The cross-tenant cases for `order_refunds`, `order_refund_lines` and `order_staff_actions` live in
  `RefundLedgerIT` rather than in `TenantIsolationIT`, because a refund needs an order, a payment and a charged
  snapshot to exist at all, and those fixtures are private to the `payment` test package.
- `MigrationOnPopulatedDataIT`'s V26-to-V27 group seeds a published campaign with its counters but no redeemed
  reservation: a reservation needs an application whose adjustments reconcile with `order_items`, which is
  immutable once written, inside one deferred transaction. The redeemed-to-reversed counter move is proved
  against real rows in `PromotionRefundReversalIT` instead.
- The attribution index is proved by its definition and by an `explain` taken with sequential scans turned off. A
  table holding two reservations is read whole whatever indexes it has, so the measurement answers "is there an
  index this query can use" rather than "would the planner pick it on a year of data".

## Design decisions

**A refund is priced as the difference between two exact calculation snapshots.** The order's charged snapshot is
never touched. Each refund writes a `REFUND_REMAINDER` snapshot of what is still owed, and the refund's own
components are the previous snapshot minus that one, component by component. Successive differences telescope, so
an order's refunds plus its remaining payable always add up to what the diner was charged, however the refunds
were split and whatever order they were taken in. That is what lets a receipt state the VAT and the statutory
discount that went back, not just a total.

**Nothing re-decides what the diner was charged.** The statutory-versus-merchant choice was made and audited at
checkout, so a refund reproduces it: the eligible lines and the superseded campaigns are computed once from the
order as it was sold and frozen, while every peso is recomputed from the scaled facts. Freezing the amounts
instead would hand back a discount the sale forgave; recomputing the partition instead would refund a dish for
more than the diner paid for it.

**Before pricing anything, the calculator proves it can reproduce the charge.** It evaluates "nothing refunded"
and compares it to the charged snapshot column by column. A mismatch means the stored rows, or this build's policy
constants, no longer explain what the diner paid, so no refund is priced and nothing is sent.

**A cancel has two legs and only the fulfilment one is unconditional.** The order's own gates — the restaurant, the
version, a cancellable status, the caps — refuse the whole cancel. A money gate instead drops only the money leg:
the order is still cancelled, the kitchen still stops, the capacity still comes back, and the remaining amount
stays owed and visible rather than refused or waived. Tying the two together would mean a restaurant that has run
out of a dish cannot stop the cook for as long as the money leg is impossible, which for a refund already in
flight can be days.

**Promotion capacity comes back when the order's money does, cancel or no cancel.** A refund that leaves nothing
refundable moves every redeemed reservation of that order to `REVERSED`, so the unchanged limit rule
(`reserved + redeemed < maximum`) admits exactly one more order and no more. A partial refund gives nothing back,
and a refund the provider later rejects does not take the capacity away again: a campaign may admit one order too
many, never one too few. `reversed_*` is a reporting counter and is subtracted nowhere.

**The provider is never called inside a transaction.** Transaction A runs the gates under the payment's and then
the order's row lock, prices the refund and commits the row before anything is sent. The provider is then called
with no transaction open, and transaction B records what it said. An answer this product never hears leaves a
`REQUESTED` row the reconciliation pass finishes from the provider's own listing — a read, which moves no money
and can therefore be repeated.

**The one global lock order is refund row, then payment, then order.** Transaction A holds no refund-row lock
because it inserts one, so it starts at the payment; transaction B takes the refund row and the payment and never
touches the order. That is what keeps a staff refund and a webhook settling the same payment from deadlocking.

**A failed refund leaves the money chain but keeps the units off the ticket.** Its row and lines stay for ever as
the evidence that we tried, and nothing downstream counts it: not the snapshot chain, not the refundable amount,
not the order's established mode. `cancelledQuantity` does keep counting it, because the cook stopped making those
units the moment the ticket changed and a provider timeout does not put them back. So `cancelledQuantity` and
`quantity − refundableQuantity` are deliberately two numbers, and the staff screen shows both, labelled.

**An order uses either amounts or lines, never both.** The two carry different definitions of what remains, and
reconciling them would mean inventing fractional line quantities. A full refund is outside that quarrel: it needs
no definition of which units, so it is allowed after either and establishes neither.

**A refund of nothing is still a refund.** A free reward line is worth nothing, so refunding it computes zero: the
row is recorded as a settled void, the units leave the ticket, and the provider is never called. It is still a
staff decision with an actor and a reason.

**A sub-peso residue is reported, not rounded.** A cancel can leave 1–99 centavos the provider will not move. The
order says so and the copy tells the restaurant to settle it with the diner, rather than rounding it up — which
would over-refund and break the telescoping — or hiding it.

**The money arithmetic is bounded on two properties, not one.** A refund's proration multiplies a payable-sized
amount by a gross-sized component, and a promotion may discount up to 100%, so neither bound implies the other.
An order whose charged payable or charged gross is above its guard is refused with `409 refund-order-too-large`
before anything is computed, logged at `ERROR` with the order number, and classified as a money gate so a cancel
still stops the cook.

**A payment refunded in PayMongo's own dashboard is not adopted.** It arrives as `REFUND_UNTRACKED`, the payment is
noted `EXTERNAL_REFUND`, and further refunds on it are refused with `409 refund-unavailable`, because this
product's counters cannot know what is really left. The consequence is stated on the screen rather than hidden.

## Migration safety

`V27__order_refunds.sql` adds three tables, nullable columns and new constraints, and is safe on a populated
database: every added column is nullable or carries a default, every new check constraint holds for existing rows
(`cancelled_at` is null, the refund counters default to zero, `kind` defaults to `CHARGE`), and the one unique
index it adds (`payments_provider_payment_key`) is on a column whose existing values are distinct per restaurant.
`MigrationOnPopulatedDataIT` runs the whole chain against seeded data.

Two guard triggers make the ledger append-only: `order_refunds` refuses an update of money, actor or reason, a
backward status move, a delete and a second provider refund id; `order_refund_lines` and `order_staff_actions` are
immutable outright. A deferred reconciliation trigger refuses a payment whose refund counters disagree with its
refunds, and `payments_refund_within_amount` refuses an over-refund even with the service bypassed.

## New configuration and environment variables

Refunds (`quickdish.refund.*`), validated when the application starts so a missing or unsafe value stops the boot
instead of failing the first refund:

| Property | Environment variable | Default | What it is |
|---|---|---|---|
| `window-margin` | `QUICKDISH_REFUND_WINDOW_MARGIN` | `2d` | How much of every documented window to give away, so our refusal comes before the provider's |
| `max-order-payable` | `QUICKDISH_REFUND_MAX_ORDER_PAYABLE` | `2000000000` | The largest charged payable a refund may be computed for; also the contract's `amountCentavos` maximum |
| `max-order-gross` | `QUICKDISH_REFUND_MAX_ORDER_GROSS` | `2000000000` | The same guard on the charged gross, which a 100% campaign makes independent of the payable |
| `initial-backoff` | `QUICKDISH_REFUND_INITIAL_BACKOFF` | `5s` | How soon the safety net may first act on a committed refund, and its first backoff step |
| `max-backoff` | `QUICKDISH_REFUND_MAX_BACKOFF` | `5m` | The longest that backoff grows to |
| `max-attempts` | `QUICKDISH_REFUND_MAX_ATTEMPTS` | `8` | How many times the net sends one refund before keeping it failed |
| `pending-stale-after` | `QUICKDISH_REFUND_PENDING_STALE_AFTER` | `24h` | How long a refund the provider accepted may wait before the net reads it again |
| `lease` | `QUICKDISH_REFUND_LEASE` | `30s` | How long a worker holds a refund it is acting on |
| `caps.per-order` | `QUICKDISH_REFUND_CAP_PER_ORDER` | `10` | Money actions one order may carry, all time; applied to refunds only, so a cancel is always possible |
| `caps.per-restaurant-per-hour` | `QUICKDISH_REFUND_CAP_PER_RESTAURANT_PER_HOUR` | `60` | Money actions one restaurant may take in a rolling hour, on either operation |
| `reconciliation.interval` | `QUICKDISH_REFUND_RECONCILIATION_INTERVAL` | `2m` | How often a safety-net pass runs |
| `reconciliation.batch-size` | `QUICKDISH_REFUND_RECONCILIATION_BATCH_SIZE` | `100` | How many refunds one pass leases |
| `methods.<method>.window` | — | card 60d, gcash 180d, paymaya 365d, qrph 30d, unknown 30d | The provider's *documented* window per stored payment method, before the margin |
| `methods.<method>.refundable` | — | `true` | False for a method the provider cannot refund at all |
| `methods.<method>.partial` | — | `true` | False for a method that allows full refunds only |
| `methods.<method>.partial-on-day-of-payment` | — | `true`, except `paymaya` | False for a method whose partial refunds start the day after payment, in `Asia/Manila` |
| `provider-reasons.<reason>` | — | `CUSTOMER_CANCELLED`→`requested_by_customer`, `DUPLICATE_ORDER`→`duplicate`, rest→`others` | Which of the provider's four reason values each of our seven codes is sent as |

The per-method table is configuration rather than code because the provider publishes it and may move it: a
provider change is then a property change. `methods.unknown` must stay defined — a payment whose method the
provider never reported is refunded under it.

Payments (`quickdish.payment.*`), new in this work:

| Property | Environment variable | Default | What it is |
|---|---|---|---|
| `paymongo.refund-url` | `QUICKDISH_PAYMENT_PAYMONGO_REFUND_URL` | `https://api.paymongo.com/v1/refunds` | The refunds collection: a refund is created with `POST` here, a payment's refunds are listed with `GET` here, and one refund is read at `{refund-url}/{id}` |
| `paymongo.qrph-refund-url` | `QUICKDISH_PAYMENT_PAYMONGO_QRPH_REFUND_URL` | `https://refunds-api.paymongo.com/v1/refunds` | The refunds collection of the one rail the provider documents on a host of its own; used only when the payment's method is that rail |
| `fake.refund-outcome` | `QUICKDISH_PAYMENT_FAKE_REFUND_OUTCOME` | `succeeded` | What a refund asked of the fake gateway answers: `succeeded`, `pending` or `rejected`. The fake exists only under the `test` or `local-e2e` profile |
| `fake.refund-claim-link` | `QUICKDISH_PAYMENT_FAKE_REFUND_CLAIM_LINK` | `false` | Whether a fake refund also returns a claim link, which is how the rail that makes the diner claim the money is exercised without the provider |

## Rate limits

Both money operations spend the existing staff request budget and then two targeted caps counted from the order's
own action trail, so they are per restaurant rather than per process and survive a restart: `caps.per-order` (all
time, refunds only) and `caps.per-restaurant-per-hour` (a rolling hour, either operation). Exhausting either is
`429 refund-rate-limited` with `Retry-After: 300`. The refusal says nothing about which cap, how much is left or
any other order. The per-order cap is deliberately not applied to a cancel: an order that reached it must still be
cancellable, or a live ticket would sit on the kitchen board that no staff action can remove.

## Residual gaps

- **Adding items to a paid order.** Out of scope: the clean way is a second order on the same table, which is the
  table-tab and split-bill project (gap #4). Editing prices, modifiers or notes on a placed order stays impossible
  by design — the order snapshots are immutable, and the only honest edit is a line refund.
- **Disputes and chargebacks.** PayMongo refuses a refund of a disputed payment and has a separate dispute API.
  This work classifies that refusal and says so on screen; handling a dispute is its own feature with its own
  evidence-upload flow.
- **Brankas and UnionBank**, and the other four methods this product does not store. Only `card`, `gcash`,
  `paymaya` and `qrph` can reach a payment row, so a policy row for the rest would be dead configuration. Their
  published rules are recorded in the design so that enabling one later is a data change; two need more than a
  window, because a Brankas refund is paid to the restaurant's own bank account and UnionBank cannot be refunded
  at all.
- **A dashboard refund's unknowable remainder.** A refund entered in PayMongo's own dashboard is recorded as
  `REFUND_UNTRACKED` and is never written into `order_refunds`, because a money row with no actor and no reason
  does not belong in an append-only trail. That payment's `refundableCentavos` therefore overstates what is really
  left, so further refunds on it are refused and the administrator is told to settle it in the dashboard.
  Importing external refunds belongs with the audit-log and reporting work, where there is somewhere to review
  them.
- **The untested live provider.** Everything here is tested against a stub whose shapes come from PayMongo's own
  published examples, but whether PayMongo behaves as documented is a fact about PayMongo. The manual checklist
  below is the gate for the handful of claims that could still be wrong, and each of them is a property rather
  than code.
- **Finishing an owed money leg automatically.** When a provider rule blocks the refund of a cancel, the remaining
  amount stays owed and visible, and an administrator finishes it with one named action. Nothing creates that
  refund by itself, because every money move here has an actor and a reason.
- **A residue below the provider's 100-centavo minimum**, a diner refund email, a BIR credit note, refund-aware
  sales and promotion reporting, and a staff-facing view of the action trail. All recorded, none built.
- **Three end-to-end checks fail for reasons this work did not cause.** `pnpm e2e` ends with
  `staff-management.spec.ts:57` (an axe `color-contrast` finding on `--color-text-muted: #718a84`, which is
  byte-identical at `origin/main` and was last touched by commit `a80ec80`), `scan-order-pay-kitchen.spec.ts`
  (`:135` on one run, where the staff list holds the restaurant code `compose.yaml` fixes while
  `e2e/global-setup.ts` seeds a new slug on every run, and `:185` on the next, where a paid order's row stayed on
  `Awaiting payment` past the ten-second bound) and `security.spec.ts:150` (the flood test, which times out
  intermittently). All three fail the same way on a clean checkout of the same commit, none of them touches a
  refund, and the two in `scan-order-pay-kitchen.spec.ts` are the suite's own live-projection races rather than a
  stable failure. The colour token is a product decision and is deliberately left alone here; fixing the three
  belongs to its own change.
- **A failing test takes the two refund specs after it down with it.** The last full run ended 64 passed, 19
  skipped (the two gateway-configured scenarios on each browser, and the specs each browser does not own), 5
  failed: the three above plus `order-refunds.spec.ts:273` and `:313` on webkit, both of which failed inside
  Playwright's own artifact handling (`ENOENT ... .playwright-artifacts-2\traces\...`) rather than on an
  assertion. A worker that is restarted after a failure leaves the next test addressing the artifact directory of
  the worker that died, which is a Playwright-on-Windows behaviour and not a product fault: run on its own,
  `playwright test e2e/order-refunds.spec.ts` is 7 passed and 2 skipped on both chromium and webkit, with every
  refund axe check included.

## Manual PayMongo sandbox checklist

To be run by a human against a PayMongo **test** account whose keys are stored for one tenant, before the first
live refund, recording for each line the date, the request, the status and the exact response shape. Record the
results in `docs/runbooks/paymongo-webhooks.md` beside the method table.

The three open questions first, because each one is a property rather than code:

1. **Which create path works.** `POST` a refund to `https://api.paymongo.com/v1/refunds` and to
   `https://api.paymongo.com/refunds`, record which answers, and set `quickdish.payment.paymongo.refund-url`
   accordingly.
2. **Whether `requested_by_customer` is accepted.** Create one refund with it and one with `others`. If it is
   refused, set `quickdish.refund.provider-reasons` to the three-value mapping.
3. **Whether the QR Ph host is required.** Create a QR Ph refund at `https://refunds-api.paymongo.com/v1/refunds`
   and, separately, at the ordinary host, and record whether the ordinary host also returns a `transfer_link`. If
   it does, one URL property can serve both.
4. **Whether the listing answers on the same base.** `GET {refund-url}?data.attributes.payment_id=pay_…` and
   `GET {refund-url}/{refund id}` against the base step 1 settled. The safety net's only tool is the listing, and
   an unreachable provider is a quiet `WARN`, so a list URL on the wrong base is a net that fails silently.
5. **Which error vocabulary the sandbox returns.** Force an over-refund and a refund of an unknown payment id, and
   record whether the body carries `parameter_above_maximum` / `resource_not_found` or
   `refund_amount_exceeds_payment` / `payment_not_found`. The classification accepts both; this records which one
   is real.

Then the behaviour the design depends on:

6. Pay a test order by card and refund it in full through QuickDish. Confirm a `200`-class answer, an id matching
   `ref_`, a status among the documented four, the amount equal to the request, the order `CANCELLED`, the refund
   `SUCCEEDED` or `PENDING`, and the payment counters correct.
7. Repeat with a partial refund of the same payment, then a second partial refund that would exceed the remainder,
   and confirm QuickDish refuses the second before PayMongo is called.
8. Create a refund that stays `processing`, then ask for a second refund of the same payment. Confirm QuickDish
   refuses it with `409 refund-in-progress` without calling PayMongo, then confirm by hand that PayMongo would
   also have refused it with `resource_processing_state`. If PayMongo accepts it, record that.
9. `POST` a refund of 99 centavos by hand and record the error code.
10. Resend the same refund request with the same `Idempotency-Key` within the hour and record whether PayMongo
    returns the original refund. Then wait past 24 hours and resend again, and confirm it creates a second refund.
    If a second refund appears, refund it back and note the amount.
11. `GET` the payment's refunds for a payment with no refunds, one with two, and one with more than ten, and
    confirm `has_more` and `after` behave as documented and that `metadata.quickdish_refund_id` comes back on each
    entry. If it does not, the pass loses its exact key and falls back to amount matching, which must then be
    recorded as a known limitation.
12. Confirm `payment.refunded` arrives at the test endpoint, is verified with the restaurant's own secret and
    settles our row within the 10-second budget; confirm a `payment.refund.updated` carrying `processing` leaves
    the row `PENDING`; then redeliver from the dashboard and confirm the second delivery is a harmless repeat.
13. Refund a payment from PayMongo's dashboard, outside QuickDish, and confirm the event is recorded as
    `REFUND_UNTRACKED` with the payment carrying both `EXTERNAL_REFUND` and `reconciled_at`, and nothing invented.
14. Repeat step 6 for **GCash, Maya and QR Ph**. For each, record whether a partial refund is accepted, how long
    it takes to reach `succeeded`, and the oldest payment that can still be refunded. For Maya, attempt a partial
    refund on the day of payment and confirm it is refused. For QR Ph, confirm a `transfer_link` comes back, claim
    it as the diner and confirm the row reaches `SUCCEEDED`; then create a second one, let it expire, and confirm
    it becomes `failed` and the pass records it as `FAILED` rather than leaving it pending for ever.
15. Try a refund older than the configured window and confirm QuickDish refuses it without calling PayMongo.
16. Drain the test account's payout balance below a refund amount if the sandbox allows it, and confirm
    `available_balance_insufficient` is classified as the design's table says and shows its own staff sentence.
17. Force a timeout (block the API host, or point the refund URL at a sink) and confirm the refund stays
    `REQUESTED`, the caller gets `202` with the refund in the body, and the reconciliation pass settles it from
    the listing within two passes.
18. Confirm no log line, API response or problem detail from any of the above contains a secret key, a webhook
    secret, an unmasked provider id, a refund claim link or a diner value.
19. Only then switch the tenant to `LIVE` and repeat steps 6 and 12 with the smallest possible real amount — ₱1.00,
    the provider minimum — and reconcile it against the PayMongo dashboard.
