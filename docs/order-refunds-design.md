# Refund, void, cancel and staff order edit

Roadmap item 3 of the feature-gap review (`.agents/tasks/quickdish-feature-gap-review.md`, gap #1). Branch
`feat/order-refund-void-edit`, worktree `QuickDish.worktrees/order-refunds`. Items 1 and 2 (restaurant settings and
the pause switch, `docs/restaurant-settings-design.md`; staff management, password reset and the email sender,
`docs/staff-management-design.md`) are merged on `main`, and this design follows their conventions: the contract
first, one Flyway step with a populated-database test, three layers of role enforcement, tenant scoping on every
query, handwritten Zod schemas annotated against the generated contract types, and a decision log that names the
rejected alternative.

## 1. Overview

Today a QuickDish order cannot be undone. `OrderStatus` goes `AWAITING_PAYMENT -> NEW -> PREPARING -> COMPLETED`
with `PAYMENT_FAILED` as the only way out, `Payment` has no state past `PAID`, and the words "refund" and "cancel"
appear nowhere in `services/api/src/main`. The V1 spec put it out of scope, and
`docs/superpowers/specs/2026-12-05-discount-compliance-selection-design.md` section 15 records it plainly: "No
refund path exists anywhere in the service". A dish that runs out after the diner paid, a diner who paid for the
wrong chair, and a diner who changes their mind all end the same way: the restaurant keeps money it cannot give
back through the product.

This work adds the operational other half of the money path:

- **Cancel an unpaid order.** An `ADMIN` closes the order's hosted checkout at the provider first, and only a
  confirmed close writes the new terminal status `CANCELLED`. Nothing is cancelled on a guess, so a diner who is
  mid-payment can never end up paying for a cancelled order.
- **Cancel a paid order, which always refunds it in full.** PayMongo Hosted Checkout captures on payment, so there
  is no authorisation to void; a "void" here is a full refund plus a cancelled order, done in that order of
  decision and recorded as one staff action. The kitchen leg is unconditional and the money leg is best effort: on
  the one path where PayMongo will not take the refund now — it refuses a second refund of a payment while one is
  processing — the order is still cancelled and the amount stays owed and visible rather than refused or waived
  (D47), because a restaurant that has run out of a dish cannot be made to wait three days to stop the cook.
- **Full and partial refunds** through PayMongo's refund API with the tenant's own encrypted credentials, by amount
  or by line, with provider idempotency, webhook settlement through the existing inbox and worker, and a
  reconciliation pass that resolves refunds stuck in a pending state.
- **Staff order edit, which is exactly one thing: refunding lines.** Removing a line or reducing its quantity is a
  line refund that also marks those units as not to be prepared, so the kitchen ticket and the money move together.
  Adding items to a paid order stays out of scope (§12) with the reason.
- **A recalculated VAT, promotion and statutory snapshot per refund.** Each refund writes one new immutable
  `calculation_snapshots` row describing what the order still owes, and the refund's own component amounts are the
  difference between the previous snapshot and that one. Receipts and reports can therefore always state what was
  charged, what went back, and what remains, and the three always reconcile exactly.
- **A proportional share of the dine-in service charge, added by roadmap item 9.** A refund gives back the food and
  drink plus the same proportion of what remains of the order's service charge, allocated from the remainder by
  `ServiceCharge.share` through the half-up `RefundCalculator.allocate` this document's own proration already uses.
  Successive refunds therefore telescope and can never return more than was charged, and the refund that takes the
  last of the base returns exactly the last of the charge. A full refund returns all of it. Line amounts stay the
  food and drink only, because the charge belongs to no one dish; the charge is stated on the refund itself as
  `serviceChargeCentavos`, which the components identity now carries as a fourth term. See
  `docs/service-charge-summary.md` D8 and D9 for the rule and the alternatives weighed.
- **A money record that a ledger can be built on.** `order_refunds` (money and provider state) and
  `order_staff_actions` (who, why, when, for every staff order action including an unpaid cancel) are insert-only
  with forward-only status, guarded by database triggers, with the payment's refunded and pending totals kept in
  step by a deferred constraint trigger so over-refunding is impossible at the storage layer.
- **Staff UI and diner UI.** The Orders screen grows a confirm dialog with a mandatory reason and refund history;
  the Payments screen shows refunded totals and state; the diner's status page shows cancelled, partly refunded and
  refunded clearly; the kitchen board loses a cancelled ticket live over the existing SSE stream and shows cancelled
  quantities on an amended one. The kitchen two-tap flow (`NEW -> PREPARING -> COMPLETED`) is untouched.

**Technology stack (locked once this design is approved).** No new runtime or test dependency. Java 21 with Spring
Boot 4.2.0, Spring Data JPA for entities, `JdbcClient` for hand-written SQL, Flyway on Postgres 17, `RestClient`
over the JDK HTTP client for the provider call (the same client PayMongo checkout already uses), Jackson 3
(`tools.jackson`) for provider JSON, Micrometer for counters; Next.js App Router with React 19, TypeScript and Zod
in `apps/staff-web` and `apps/customer-web`, `@quickdish/ui` primitives, `@quickdish/api-client` generated by
`openapi-typescript`; JUnit 5, AssertJ, Testcontainers and ArchUnit for the API, Vitest with Testing Library for
the apps, Playwright for end to end. Money stays `long` centavos in Java, `bigint` in Postgres and `number` integer
centavos on the wire; `BigDecimal` is used only inside `StatutoryDiscountCalculator`, exactly as it already does,
and **the refund proration is exact `long` arithmetic** — `allocate(x, n, d) = (2 × x × n + d) / (2 × d)` with
`Math.multiplyExact`, which is `round_half_up(x × n / d)` without a rational type (§6.4). `RefundCalculator`
introduces no `BigDecimal` and no floating point anywhere.

**PayMongo's documentation was retrieved and is quoted with sources.** §7 is a sourced table: every claim about the
refund endpoint, the request body, the reason values, the refund object, the list filter, the webhook event names,
the idempotency header and the per-method windows and partial-refund support carries the URL it came from and the
date it was read. Three facts found there changed the design materially and are called out where they land: PayMongo
refuses a second refund while one is still processing on the same payment (§3.3 rule 8), the provider minimum is
100 centavos (§6.4), and a QR Ph refund returns a claim link the diner has three days to use rather than money that
moves by itself (§6.3). §11 remains the manual sandbox gate, now reduced to the handful of facts the documentation
genuinely does not settle.

## 2. Decision log

Each decision names the alternative that was rejected and why. The user approved this work in advance and is
asleep; nothing here waits for an answer.

| # | Decision | Reason | Rejected alternative |
|---|---|---|---|
| D1 | **One new order status, `CANCELLED`. Refund state is not an order status.** | Fulfilment and money are different questions, and conflating them breaks the kitchen. A partly refunded order is still being cooked, a fully refunded order may already have been eaten, and a cancelled order is one nobody will serve. `CANCELLED` answers "will the kitchen make this?", while the refund tables answer "how much money went back?", and the API exposes a derived `refundState` beside the status. `OrderStatus.kitchenSuccessor()` returns empty for it and `isOnKitchenBoard()` is false, so the two-tap flow gains no branch. | Statuses `REFUNDED` and `PARTIALLY_REFUNDED`: they would make the kitchen board, the board's hint reducer, `kitchenSuccessor`, the public timeline and every status filter depend on money, and a partly refunded order would have to be both `PREPARING` and `PARTIALLY_REFUNDED` at once. |
| D2 | **A staff cancel of an unpaid order writes `CANCELLED`, not the existing `PAYMENT_FAILED`.** | `PAYMENT_FAILED` means "the checkout closed and nobody paid", which the expiry pass and the reconciliation note already own. A cancel is a deliberate act by a named person with a reason code, and the diner should read "the restaurant cancelled this order", not "payment didn't go through". Keeping them apart also keeps the two code paths' reports honest. | Reusing `PAYMENT_FAILED`: no new status value, but the restaurant could never tell abandoned carts from orders it cancelled, and the diner's page would blame the payment. |
| D3 | **Cancelling a paid order always refunds the remaining refundable amount in full.** There is no "cancel without refunding", and no switch that keeps the money. The one case where the refund cannot be *sent* in the same breath is the provider's own one-refund-at-a-time rule and its three siblings, and then the money leg stays owed and loud rather than being waived (D47). | Keeping a diner's money for food the restaurant has decided not to serve is the one outcome this feature must not make easy, and a product switch for it would be used by accident. If a restaurant genuinely needs to keep the money (a no-show policy, say), the honest path is to serve nothing and not cancel, or to refund and take a new payment. | A `refund: false` flag on cancel: one boolean away from silently pocketing a paid order, and impossible to audit after the fact. |
| D4 | **"Void" is not a separate operation.** The UI says "Cancel order" and the design records that PayMongo Hosted Checkout captures at payment, so there is no authorisation to void. | `POST /v2/checkout_sessions` as this service uses it has no auth-and-capture split: the webhook that pays an order reports a captured `pay_...`. The only reversal the provider offers is a refund, so inventing a void verb would give staff two buttons with one behaviour. | Exposing `void` and `refund` separately and mapping both to the refund API: two names, one effect, and a support conversation about which one to press. |
| D5 | **The refund is modelled per payment, not per order**, in `order_refunds` with a foreign key to both. | The provider refunds a payment, the invariant that matters ("never give back more than was taken") is a property of the payment, and every order has at most one payment (`payments_restaurant_order_key`). Carrying the order id too keeps every staff query one join shorter and lets the order page list its refunds directly. | A refund hanging off the order only: the over-refund check would have to re-derive which payment the money came from on every call, and a future second payment per order (the table-tab project) would silently break the invariant. |
| D6 | **Refund status is `REQUESTED -> PENDING -> SUCCEEDED / FAILED`, forward only, with `REQUESTED` carrying a lease.** PayMongo's `pending` and `processing` both map to our `PENDING`. | It mirrors the payment path that already works here: a row exists before the network call (so a lost answer is recoverable), a lease keeps a second caller off it, and the provider's own answer or its webhook closes it. `PENDING` exists because an e-wallet refund is not instant and the diner's page must be able to say "we're returning your money" truthfully; collapsing PayMongo's two in-flight states into it is right because the two carry the same instruction to us (wait, then read again) and the same sentence to the diner, and PayMongo's own guidance for both is "check again after a few minutes" (§7). | Two states (`SUCCEEDED`/`FAILED`) written only after the provider answers: a crash between the call and the commit would leave money moved at PayMongo and no record of it in QuickDish, which is the one failure that cannot be reconciled later. Mirroring `processing` as a fourth status of our own: a second waiting state nobody branches on differently, in a column a trigger has to police. |
| D7 | **Every refund amount is the difference between two exact calculation snapshots**, never a percentage applied to the refund itself. | Successive differences telescope, so the sum of an order's refunds plus its remaining payable always equals the charged amount exactly, no matter how the refunds were split or in what order. Rounding can move at most one centavo between two refund rows; it can never drift from the total. The remaining snapshot is produced by the audited `StatutoryDiscountCalculator` from the remaining line amounts, so it reproduces how the order was priced instead of re-deriving VAT by hand. | Prorating the order-level VAT and discount directly onto each refund: every refund rounds independently, so three partial refunds and a final one can leave a one or two centavo hole against the payment, which is exactly the kind of difference that makes a BIR receipt unexplainable. |
| D8 | **A refund writes a new `calculation_snapshots` row and the order's own frozen snapshot is never touched.** | The database already forbids touching it: `orders_frozen_calculation_consistent` requires the frozen and current snapshot ids to be equal, and `protect_frozen_order_calculation` refuses any change to `total_centavos` or either pointer once a payment has started. That rule is correct (what was charged is history), so the post-refund state has to live somewhere else: on the refund row, pointing at its own snapshot. A `kind` column (`CHARGE` / `REFUND_REMAINDER`) marks which is which. | Rewriting the order's snapshot pointer and total: it would need the V15 trigger relaxed, which is the one guarantee that an order's charged amount cannot be edited after payment. |
| D9 | **An order uses either line-based refunds or amount-based refunds, never both.** The mode is established by the newest **non-`FAILED`** `AMOUNT` or `LINES` refund of the payment — the same row set the chain head and `c(line)` read (§3.3) — and the other of those two then answers `409 refund-mode-conflict`. A failed attempt therefore leaves the order with no mode at all, so a restaurant whose first line refund was rejected can still refund an amount; the alternative would read a different row set two rules apart and would punish a staff member for the provider's answer. **`FULL` is always allowed, establishes no mode, and is permitted in both modes**, because it needs no definition of "which units" — it returns everything still refundable. | The line mode recomputes the remainder from the remaining line quantities, and the amount mode reduces the remainder proportionally. Mixing those two makes the two definitions of "what remains" disagree, and reconciling them would mean inventing fractional line quantities. `FULL` is outside the quarrel: it drives the remainder to zero whichever way the earlier refunds were expressed, which is also what makes the cancel-paid flow (D3, "there is no cancel without refunding") legal after refunds of either mode. The restriction is invisible in practice: a restaurant that removes a sold-out dish keeps removing dishes, and one that gives a goodwill discount keeps giving amounts. | Supporting `AMOUNT` and `LINES` on one order by subtracting accumulated amount reductions from the line computation: it can drive a component negative, and no staff member could predict the resulting per-line VAT. Letting `FULL` lock a mode: it would make a cancel impossible on exactly the orders that most need one. |
| D10 | **A line refund is the whole of "staff order edit".** There is no separate edit endpoint. | `order_items` and `order_item_modifiers` are immutable by database trigger (`refuse_order_snapshot_change`), deliberately, so an edit can never rewrite what the diner was shown and charged. The only edit that is both expressible and honest is "these units will not be made, here is the money for them", which is a refund with lines. Everything else an edit could mean either changes money upward (out of scope, D11) or changes nothing. | A general `PATCH /orders/{id}` that rewrites lines: it would require dropping the immutability triggers, and a receipt would stop being reproducible. |
| D11 | **Adding items to a paid order is out of scope.** | It needs a second payment for one order, and the product has exactly one payment per order (`payments_restaurant_order_key`), one hosted checkout session per payment, and no way to top up a captured PayMongo session. The clean way to add food is a second order on the same table, which is the table-tab and split-bill project (gap #4). Faking it by cancel-and-reorder would refund a verified payment and send the diner back through checkout for the whole basket. | A second payment row per order: it changes the unique key, the webhook candidate lookup, settlement, the expiry pass and every money total in the product, for a case the tab project has to redesign anyway. |
| D12 | **Two new write operations only: `POST /orders/{orderId}/cancel` and `POST /orders/{orderId}/refunds`.** Refund history rides on the existing payloads (`StaffOrderDetail.refunds`, totals on `StaffOrderSummary` and `StaffPayment`). | The Orders screen needs the history where it already loads the order, and the Payments screen needs the totals where it already loads the payment. Two more read operations would be two more proxy entries, two more Zod schemas and two more round trips for data the caller has already asked for. The per-order refund cap (D28) keeps the embedded list bounded. | A `GET /orders/{orderId}/refunds` and a `GET /payments/{paymentId}/refunds`: more contract surface, more console plumbing, no new information. |
| D13 | **There is no retry endpoint. Retrying a failed refund means creating another refund** with a fresh `clientRequestId`. For that retry to be worth anything, **a `FAILED` refund is excluded from the money chain**: the remainder snapshot a new refund starts from, and the cumulative refunded quantity per line, are both computed over non-`FAILED` refunds only (§6.4). | A `FAILED` refund is terminal by D6, and the provider has to be asked with a new idempotency key or it will answer with the old failure (its key is also dead after 24 hours, §7). "Try again" in the UI is therefore the same create call, so the API keeps one way to move money instead of two. Excluding the failed row from the chain is what makes the retry mean anything: a failed refund moved no money, so the order still owes exactly what it owed before, and an identical retry must compute the same non-zero amount. If the failed row stayed in the chain the retry would compute zero, and `order_refunds_zero_amount_is_a_void` would record it as a successful void — staff would read "Refund sent" and the diner would get nothing. | `POST /refunds/{refundId}/retry`: a second path that mutates a row the guard trigger says is terminal, and a second idempotency story to get right. Deleting or rewriting the failed row so the chain stays linear: it destroys the evidence that we tried, which is the whole point of an append-only trail. |
| D14 | **One global lock order over three resources: refund row, then payment, then order.** | `PaymentSettlement` locks the payment and then calls `OrderPaymentRelease`, which locks the order. A refund that locked in the other order would complete a deadlock cycle with a webhook settling concurrently, and the loser would be either a diner's payment or a staff refund. This work adds a third resource, the refund row, and it has to have a place in the same order or the statement is no longer a statement: three paths lock it and then write the payment behind it (transaction B, `RefundSettlement` and the reconciliation pass), so the refund row goes **first**. Transaction A holds no refund-row lock — it inserts — so it starts at the payment, and none of the three refund-row paths touches the order, which is why no cycle exists today and why it still will not after someone adds a fourth path (§6.3 step 3, §6.6). | Locking the order first because the request is addressed by order id: the natural reading of the URL, and a deadlock under exactly the load that matters (a busy lunch where webhooks and staff actions overlap). |
| D15 | **The database makes it impossible to give back more than this product took, as recorded by this product's own refunds**, with `payments.refunded_centavos` and `payments.refund_pending_centavos`, a check that their sum never exceeds `amount_centavos`, and a deferred constraint trigger proving both equal the refunds behind them. The qualification is not a hedge: the counters are a function of `order_refunds`, so a refund QuickDish did not create cannot be in them, and a refund made in PayMongo's own dashboard is exactly that case (§6.7's `REFUND_UNTRACKED`). There the **provider** is the binding limit, and §9.1 stops offering a refund the product can no longer size. | A service-level check under a row lock is correct until someone adds a second write path; a check constraint is correct for every writer forever, including a migration, a repair script and a future ledger. The pattern is already proven here: `promotion_usage_counters` keeps exactly this kind of counter honest with a deferred reconciliation trigger. Stating the limit precisely matters as much as having it: an unqualified "over-refunding is impossible" would let a reader trust `refundableCentavos` after a dashboard refund, when the only thing standing behind it is PayMongo answering `parameter_above_maximum`. | Only the in-service check: one forgotten lock, one new code path or one manual `update` away from refunding more than was paid, which is a real loss the provider will happily process twice. Inventing a refund row for a dashboard refund so the counters cover it too: a money row with no actor and no reason, written into a trail whose whole value is that every row has both. |
| D16 | **Idempotency has two layers: a caller `clientRequestId` unique per restaurant, and a provider `Idempotency-Key` of `quickdish:refund:{refundId}`.** | They solve different problems. The client key stops a double-tapped confirm button from creating two refunds (a replay returns `200` with the existing refund instead of `201`), exactly as `orders.client_request_id` does for checkout. It is stored on **both** rows a money action writes — `order_refunds.client_request_id` and `order_staff_actions.client_request_id` — because three of a cancel's four shapes write no refund row at all and the replay has to work for them too (§6.3). The provider key stops a retry after a timeout from moving money twice. Deriving the provider key from our own row id makes it stable across retries and traceable in PayMongo's dashboard. | Only the provider key: two taps create two refund rows with two keys, and PayMongo refunds twice, correctly. Only the client key: a timeout retry creates a second provider refund. |
| D17 | **The safety net reconciles by asking the provider to list the payment's refunds, never by blindly resending.** | The one thing that could turn a stuck refund into a double refund is resending a request whose first attempt we cannot see. Listing is a read: it tells us whether a refund of that amount exists, and only when none does is the request sent again (bounded attempts with backoff, then `FAILED` with `RETRIES_EXHAUSTED`). It also makes the net independent of whether `Idempotency-Key` is honoured on `POST /refunds`, which §7 cannot verify from here. | Re-POSTing with the same idempotency key and trusting it: correct if the provider honours the header on that endpoint, and a double refund if it does not. |
| D18 | **The refund reconciliation pass is a new component, `RefundReconciliationJob`, not a third pass inside `PaymentReconciliationJob`.** | That job's documented contract is "it leaves notes; it never decides", because an unpaid PayMongo session stays payable and closing it would lose a real payment. The refund pass must decide: the provider's answer about a refund is authoritative, and a refund stuck in `REQUESTED` is money a diner is waiting for. Mixing a deciding pass into a never-deciding job would make that comment false and invite the next change to decide something it should not. | Extending the existing job: one fewer class, and the loss of the clearest safety property in the payment feature. |
| D19 | **A full refund reverses the order's promotion redemptions; a partial refund does not.** Reversal is a new terminal reservation state (`REVERSED`) plus `reversed_*` counters. **The capacity rule is not changed: it stays `reserved + redeemed < maximum` in all three places that write it**, and `reversed_*` is a reporting counter only. | A fully refunded order did not consume a limited campaign, so holding one of its "first 100 diners" slots would be wrong and the restaurant would notice. A partial refund did deliver the deal on what the diner kept, and a fraction of a redemption is not a thing a merchant can read: counting it would stop "redemptions" meaning "orders that received this deal". The capacity rule needs no arithmetic change because the existing counter filters are disjoint: V19's reconciliation defines `redeemed_* = sum(...) filter (where state = 'REDEEMED')`, so the moment a row moves `REDEEMED -> REVERSED` it leaves `redeemed_*` and the capacity frees itself. Subtracting `reversed_*` on top of that would free the same slot twice, and would also have forced matching edits to `PromotionQueryService.java:245-247` and `PromotionReservationService.PromotionUsage.exhausted` (line 109), which both read the limit as `reserved + redeemed`. Leaving all three alone is both correct and the smaller change. | Counting the capacity as `reserved + redeemed - reversed` with the existing `REDEEMED` filter: double-frees every reversal, so a campaign capped at 100 would admit 101 orders after one refund. Widening the redeemed filter to `state in ('REDEEMED','REVERSED')` and then subtracting: arithmetically equivalent to doing nothing, at the cost of three coordinated code changes and a reader having to prove the two moves cancel. Prorating the campaign budget on a partial refund: arithmetically possible (the budget is centavos), but the redemption count and the budget would then tell different stories about the same campaign. Giving nothing back on a full refund: the simplest code, and a limited campaign that burns slots on orders that were annulled. |
| D20 | **Promo-code counters need no separate work.** | There is no per-code counter in this schema: a promo code is an activation mode on a promotion revision (`promotion_revisions.activation_mode`, `promo_code`), its limits live on the revision (`maximum_redemptions`, `maximum_budget_centavos`), and its usage is counted through the same `promotion_reservations` rows as an automatic deal. D19 therefore restores a promo code's capacity by construction. | Adding a code-level counter table "for completeness": a second source of truth for the same number. |
| D21 | **An unpaid cancel releases the order's promotion holds immediately, with a new release reason `CANCELLED`.** | The order can never be paid (the cancel only commits after the provider confirms the session is closed), so holding capacity for up to the 30-minute hold would keep a deal unavailable to the next diner for no reason. `PromotionReservationService.release(tenant, orderId, reason, now)` (line 192) already releases all of one order's live holds, which is exactly this; only the reason value is new. (`releaseApplications(...)`, line 205, is the superseded case, which names individual applications — an unpaid cancel has no application ids to collect.) | Leaving it to `PromotionReservationExpiryJob`: correct eventually, and a sold-out-looking deal for half an hour. |
| D22 | **A refund does not re-decide a statutory claim.** The remaining snapshot keeps the claim's type and status with reduced amounts, and the claim row is untouched. | The claim was decided, the discount was really granted, and the evidence must stay exactly as it was for a BIR question later. `statutory_claims` is terminal after a decision by database trigger anyway (`enforce_statutory_claim_transition`). Reversing a verified claim would also destroy the audit trail of the sale that happened. | Cancelling the claim on a full refund: it would rewrite a terminal row (the trigger refuses it), and it would erase the record that the restaurant did grant a statutory discount on that day. |
| D23 | **Refund eligibility is a per-method policy taken from PayMongo's published table (§7), held as configuration, with a conservative margin.** Each method gets its documented window reduced by a `quickdish.refund.window-margin` (default 2 days) and its documented partial-refund support; an unknown or unlisted method is refused. | The documentation gives a real per-method table, so guessing is no longer necessary and the earlier pessimistic defaults were wrong in both directions — they would have refused every QR Ph refund (PayMongo allows it, 30 days, partial included) and every GCash partial (allowed, 180 days), while allowing a card refund at 90 days that PayMongo cuts off at 60. The margin exists because the provider's clock, not ours, decides `allowed_date_exceeded`, and a refusal we issue ourselves is a clean `409` with a sentence, whereas one PayMongo issues arrives after a refund row exists and a staff member has already said "done". Keeping it as configuration means a provider change is a property change, and §11 becomes a verification rather than a discovery. | Hard-coding the table: an operator would need a new image when PayMongo moves a window. Trusting the provider to be the only gate: the refusal arrives too late and a 4xx we misread as retryable would loop. Keeping the earlier pessimistic defaults now that the facts are known: it would ship a product that cannot refund the two most-used payment methods in the Philippines. |

| D24 | **A refund needs a `PAID` payment with a known `provider_payment_id`.** A `CREATING` or `PENDING` payment answers `409 order-not-paid` and the staff member is pointed at cancel instead. | PayMongo's refund API addresses a payment, so without that id there is nothing to refund; and an unpaid order has a better remedy (close the session, which is what cancel does, and which no refund can do). A `PAID` payment whose event carried no payment id is a provider-side gap: it answers `409 refund-unavailable` and logs for an operator rather than guessing an id. | Queuing a refund against a pending payment to fire when it settles: a promise to move money later, made before we know the money arrived, with no way to tell a diner what happened in between. |
| D25 | **The unpaid-cancel race with a late payment is resolved by the provider, not by us.** Cancel inspects the payment under a lock, asks the gateway to expire the session with no transaction open, and writes `CANCELLED` only on a confirmed `EXPIRED`; `ONGOING` answers `409 order-payment-live` and `PAID` answers `409 order-already-paid`. | This is the exact three-step shape `PaymentExpiryService` already uses, for the same reason: a session PayMongo still reports as payable may be paid a second later, and that payment (money the restaurant has) must still be able to release its order. Cancelling first would leave a verified webhook trying to release a cancelled order, which settles as `ORDER_NOT_AWAITING_PAYMENT` and strands the diner's money. | Cancelling locally and letting the webhook sort it out: it cannot. The order is terminal, the payment is `PAID`, and only an operator with database access can repair it. |
| D26 | **A failed refund does not un-cancel the order or un-void a line.** The failure is surfaced loudly and retried by creating another refund. | The kitchen-facing part of the decision has already happened in the real world: the cook stopped making the dish the moment the ticket changed. Putting a cancelled order back on the board because PayMongo timed out would be worse than owing a refund we can see and retry. The state is visible on the order (a failed refund banner), counted in metrics and listed by the reconciliation pass. | Rolling the cancel back on a provider rejection: a ticket reappears on the board minutes after the cook binned it, and the diner has been told the order is cancelled. |
| D27 | **Refund events are accepted through the existing webhook inbox and worker**, with a new `RefundSettlement` beside the untouched `PaymentSettlement`, chosen by the stored event type. | The inbox is the proven exactly-once seam: verify, store, acknowledge, then settle once from the row under `FOR UPDATE SKIP LOCKED`. Adding a second settler keeps the paid path, which is the one that releases orders, unmodified. The webhook candidate lookup gains one key (the refund event names a payment, not a checkout session), and that key is made single-valued by a new partial unique index on `payments (provider, environment, provider_payment_id)`. | Handling refund events in a separate controller with its own verification: a second place that decides whether a request really came from PayMongo. Extending `PaymentSettlement` with refund branches: the method that releases paid orders becomes the method that also moves refunds. |
| D28 | **Two targeted caps on top of the existing `staff` rate-limit category: 60 money actions per hour per restaurant and 10 per order.** Both are counted from `order_staff_actions`, not in memory. | The category budget (300 staff requests a minute) stops a flood but not a slow loop, and these calls move money at a third party. Counting rows in the window makes the cap per tenant rather than per process, survives a restart, needs no change to `RateLimitFilter` (which the brief asks to leave alone), and is the same shape as the per-account mail caps in the staff-management design. Ten refunds on one order is already pathological; one an hour per table is generous. | A new rate-limit category: the brief asks for the existing ones, and a path-based limiter cannot express "per restaurant per hour". Only the category budget: 300 refund attempts a minute from one stolen session. |
| D29 | **`KITCHEN` gets no refund access at all**, not even read. The kitchen sees cancelled tickets disappear and cancelled quantities on a ticket, and nothing about money. | Money is financial administration, which this product has consistently kept to `ADMIN` (payments, discount claims, settings, staff). A cook has no action to take on a refund amount, and the console's own operation table already restricts order reads to `ADMIN` even though the API allows `KITCHEN`. The brief's default is none, and nothing argues against it. | Read-only refund visibility for `KITCHEN`: every colleague's refund history on the least-privileged screen, for information the cook cannot use. |
| D30 | **Role enforcement is three layers and the refund paths are matched before the existing order rule.** `SecurityConfiguration` gets `/api/staff/v1/orders/*/cancel` and `/api/staff/v1/orders/*/refunds` as `hasRole("ADMIN")` **above** the `/api/staff/v1/orders/**` rule that grants `ADMIN` or `KITCHEN`, and the controller and service repeat `@PreAuthorize("hasRole('ADMIN')")`. | Spring Security takes the first matching rule, so a more specific matcher placed after a broader one is dead configuration that silently grants `KITCHEN` the right to refund. Stating the order here, and asserting it in `OpenApiContractTest` plus an integration test that calls both paths with a `KITCHEN` token, is what keeps it from regressing. | A separate path prefix such as `/api/staff/v1/refunds`: it avoids the ordering trap but hides the fact that a refund is an action on one order, and it would need its own rate-limit reasoning. |
| D31 | **The diner is told on the status page and by nothing else. No refund email is built.** | QuickDish captures no diner email anywhere: there is no email column on `orders`, the checkout request has no email field, and the webhook inbox deliberately does not store the customer details PayMongo collects (`V8` says so in as many words, and the checkout request sets `send_email_receipt=false`). The brief's condition "only if an email is already captured on the order" is therefore never met, and harvesting it from a provider payload we have decided not to keep would be a privacy regression dressed as a feature. The status page already polls and already stops at a final status, so it is a working channel. | Reading the payer's email out of the paid webhook to mail them: it reverses a deliberate privacy decision, adds a stored personal identifier with no retention rule, and still misses anyone who paid by QR Ph without an email. The extension point is one field: if a future release captures an email at checkout, `EmailKind` gains `DINER_REFUND` and the dispatcher is already there. |
| D32 | **The diner sees a fixed public sentence per reason code, never the staff note, actor or reason code itself.** | "Cancelled" with no reason is a support call, and free staff text on a public page is an injection and a professionalism risk at once. A server-side map from the seven reason codes to seven sentences gives the diner the why with no free text, no identity and nothing to sanitise. | Showing the staff note: arbitrary prose written for colleagues, rendered to a stranger. Showing nothing: every cancelled order becomes a question for the waiter. |
| D33 | **The kitchen stream gains one event type, `order-amended`, and the status hint enum gains `CANCELLED`.** A cancelled order is removed by the existing "status is not a board status" rule; an amended one triggers a board refetch. | A line void changes the ticket's items, which the hint payload deliberately does not carry (the stream carries hints, not data). The recovery path for "your copy of this ticket is stale" already exists and is a board read, so the event's whole job is to trigger it, which is one listener line in `useKitchenEvents` and one constant in `KitchenEvent`. Reusing `order-status-changed` with an unchanged status would update the version and leave the removed dish on the ticket. | Publishing `snapshot-required` to every client of the tenant on a line void: it works, and it makes every screen in the restaurant refetch because one ticket changed. Carrying the lines in the event: the stream would start duplicating the board, and the one-replica memory note would become a data-consistency note. |
| D34 | **The FAKE gateway refunds in process, with a configured default outcome and a local-only endpoint to settle a pending refund.** `quickdish.payment.fake.refund-outcome` is `succeeded` by default; `POST /api/test/v1/refunds/{refundId}/complete` drives a pending fake refund to succeeded. | The e2e suite has to exercise both the instant path and the asynchronous one, and the existing `POST /api/test/v1/payments/{sessionId}/complete` is the established shape for "a local test drives a provider outcome", including the `X-E2E-Secret` constant-time check, the `local-e2e & !prod & !production` profile and a path Caddy never routes. Keeping the fake's refund memory in process matches what a fake is for. | Magic amounts that mean "fail" (for example any amount ending in 13): invisible coupling between test data and gateway behaviour, and a real restaurant's ₱x.13 refund failing in a local demo. A mock HTTP server for PayMongo in the e2e stack: a fourth service and a second protocol to maintain for two endpoints. |
| D35 | **New log lines mask provider identifiers with `ProviderIds.mask`.** | The brief requires no unmasked provider identifiers in logs, responses or error messages, and the masking helper already exists for the staff screens. Note the inconsistency it exposes: `PayMongoGateway` logs `providerSessionId` unmasked today on the checkout path (`V8` records that provider ids are not secrets). Changing that line is not part of this work; the new code holds the stricter line, and §12 records the observation. | Matching the existing unmasked style for consistency: it would ship a new violation of a stated requirement in order to look tidy. |
| D36 | **One Flyway step, `V27__order_refunds.sql`, with an explicit pre-populated-data check** before the one statement that could fail on existing rows. | The house convention is one migration per feature with a `MigrationOnPopulatedDataIT` case, and the only statement here that is not purely additive is the new unique index on `payments (provider, environment, provider_payment_id)`. A `do $$ ... raise exception` block that counts duplicates first turns a cryptic index failure into a sentence naming the remedy. | Splitting into several migrations: nothing here can be applied independently. Trusting the index to fail loudly by itself: it names a constraint, not a cause, and an operator mid-deployment deserves better. |
| D37 | **A refund whose computed amount is zero is still recorded, as a void.** It never reaches the provider and is `SUCCEEDED` on the spot. | Two ordinary cases compute to zero: taking a free promotion reward line off the ticket, and cancelling an order whose refundable amount earlier refunds already exhausted. Both still have to stop the kitchen making those units, and both are still a staff decision with an actor and a reason. Recording them as a zero-amount refund keeps one code path, one row shape and one place the voided quantities live, and sending zero to PayMongo (which would refuse it) is skipped rather than attempted. A zero *amount-mode* refund is meaningless and the request schema requires at least one centavo. The one case with no refund row at all is an order with no **payment** row — a zero-pay order a promotion covered completely — where there is no payment to refund and nothing for `order_refunds.payment_id` to reference; its cancel still takes the paid flow and still reverses its `REDEEMED` reservations (§3.3 rule 4, §6.3, §6.5). | Refusing a line selection that is worth nothing: the free dish stays on the ticket and the cook makes it. Voiding the lines with no row at all: the voided quantities would have nowhere to live, and the action trail would point at a refund that does not exist. |
| D38 | **A refund that cannot reach the provider answers `202 Accepted` with the refund in `REQUESTED`, not `503`.** A paid cancel in the same position answers `202` with the order detail. | The refund exists, it is committed, nothing is lost and the reconciliation pass will finish it, so "accepted, not yet settled" is the literal truth and `202` is the status that means it. It is also the only shape that can carry a body: `ApiProblemException` refuses a non-4xx status in its constructor, `ApiProblemHandler.typeOf` reads a problem code only from `ApiProblemException` (so a `ServiceUnavailableException` would render `type` as `service-unavailable`, not `refund-provider-unavailable`), and an RFC 9457 `ProblemDetail` has nowhere to put an `OrderRefund` — which the console needs in order to show the refund it has just created as "being confirmed". Dropping the `503` removes the one response in the earlier draft that could not be built, and `refund-provider-unavailable` leaves §5.4 with it. | `503` with a problem code bolted onto `ServiceUnavailableException`: two lines of framework change to produce a response that tells the console an error happened when nothing went wrong, and from which it cannot recover the refund id. `409`: it asserts the refund did not happen, which is false and would invite a staff member to create a second one. |
| D39 | **A provider rejection on a paid cancel still answers `200` with the cancelled order, not an error.** The refund row is `FAILED` and the console reads that from `refunds`. | The cancel succeeded: the order is cancelled, the kitchen has stopped, the promotion capacity is back. Only the money leg failed, and D26 says that leg does not roll the cancel back. Answering `409` would hand the console a `ProblemDetail` instead of the order it must now display, and would tell the administrator that nothing happened when the cook has already binned the dish. The failed refund is loud in its own right (§9.1's danger notice and "Try again"), which is the accurate message: cancelled, but the diner has not been paid back yet. | `409 refund-provider-rejected` for a cancel: the console loses the order state it needs, and the one true sentence becomes unsayable. |
| D40 | **PayMongo serialises refunds per payment, so QuickDish refuses a new refund while one of the payment's refunds is `REQUESTED` or `PENDING`** (`409 refund-in-progress`). On a *cancel* the same gate drops the money leg instead of refusing the operation, because the kitchen cannot wait for it (D47). | PayMongo documents `resource_processing_state` / `resource_pending_state` as "a previous refund request for this payment is still {processing\|pending}" (§7), so a second concurrent refund is refused by the provider regardless. Refusing it ourselves, under the payment lock, turns a provider rejection that would leave a `FAILED` row and a staff member who has been told the money was sent into a `409` with a sentence and no row at all. It also collapses the hardest concurrency case in the design: with at most one in-flight refund per payment, the refundable amount read under the payment lock cannot go stale between the read and the provider call. | Letting the provider refuse: a `FAILED` row for something that was never wrong, and a retry loop that cannot succeed until the first refund settles. Queuing the second refund locally: a promise to move money at an unknown later time, which D24 already rejects for the same reason. |
| D41 | **A computed refund amount between 1 and 99 centavos is refused** (`409 refund-below-provider-minimum`). Zero is still a void (D37). | PayMongo's documented minimum is 100 centavos — "a positive integer with minimum amount of 100" (§7). A one-peso floor sits below any plausible menu line, so the case only arises on a nearly-free promoted line, and the honest answer is a sentence telling the administrator to refund more lines or cancel the order instead. | Rounding up to 100: it returns more than the diner paid for those units, breaks `order_refunds_components_reconcile` and breaks the telescoping identity D7 rests on. Sending it anyway: PayMongo answers `400`, the row ends `FAILED`, and the staff screen cannot explain why. Recording it as a void: the units leave the ticket and the diner silently loses up to 99 centavos they are owed. |
| D42 | **QR Ph refunds are supported, and the `transfer_link` PayMongo returns is treated as the diner's claim ticket**: stored, shown to the owning `ADMIN` and on that order's own status page, never logged, never in an error message, never in a metric. | QR Ph is the one documented method where a refund does not move money by itself: PayMongo returns a `transfer_link`, the refund stays `processing` until the diner claims it, and the link dies after three days (§7). Refusing QR Ph outright would leave a widely used Philippine method unrefundable, which is the gap this work exists to close; accepting it and discarding the link would take the money out of the restaurant's balance and never deliver it. The link is a bearer capability, so it is scoped exactly like the order it belongs to — the diner already reaches their status page with the same unguessable `public_id` — and `provider_transfer_link` joins `ProviderIds` on the list of values that never reach a log or a `toString`. | Refusing `qrph`: the product cannot refund one of the country's main rails. Storing the link and showing it to staff only: no diner email is captured anywhere (D31), so a staff member has no way to pass it on and the money sits unclaimed until it expires. Mailing it: there is no address to mail. |
| D43 | **The provider request carries `notes` naming the order and `metadata.quickdish_refund_id` naming our row.** Neither carries a staff note, a diner value or a credential. | The restaurant reads its own PayMongo dashboard, and a refund that says only "₱142.86" is unmatchable there; "QuickDish order #1043" is the restaurant's own data going to the restaurant's own account, which is not a leak. `metadata` gives the reconciliation pass an exact key instead of matching a listing entry by amount alone — two ₱100 refunds of one payment are otherwise indistinguishable, which is precisely the case where a wrong match would double-refund. Both fields are documented on the create endpoint and echoed on the refund object (§7). | Sending nothing: the safety net has to match on amount, which is ambiguous exactly when it matters. Sending the staff note: prose written for colleagues, leaving our control into a third party's dashboard and its logs, with no retention rule. Using a `PYM_`-prefixed metadata key: PayMongo reserves and strips those. |
| D44 | **`BestEligibleDiscountSelector` gains two pure methods, `classification(SelectionFacts)` and `candidates(SelectionFacts, StatutoryClaimType, Classification)`, and the refund path computes the classification once from the charged input and reuses it for every scaled evaluation.** The eligible set and the superseded set are frozen at what the diner was charged under; they never move as lines are refunded. | Two things have to be true, and the earlier draft only got the first. First, the eligibility rules must exist once: `classify` excludes a line a retained campaign discounted, a line a campaign added (`source = 'PROMOTION_REWARD'`) and any line with a `bundle_instance_id`, and `statutoryCandidate` works from retained-plus-kept discounts, so a second implementation would price bundle, BOGO and superseded-deal orders by a different model than the sale. Second, those rules must be evaluated on the **charged** input, not on the scaled one. `dropped` calls an application superseded when its footprint over the *current* eligible set is positive (`BestEligibleDiscountSelector.java`: `classify` at 99-115, `dropped` at 122-146), so refunding an eligible line to zero drives that footprint to zero and flips a superseded application back to kept — which adds merchant discount to the remainder, drives the refund's merchant component negative (refused by `order_refunds_amounts_non_negative`, a `500`) and over-refunds the diner by the discount that was forgone at checkout on lines they are keeping. Freezing the classification removes both hazards: the refund reuses the audited rules *and* the audited reading of them. Splitting `select(...)` into `classification` then `candidates` then `decide` is still a pure refactor, provable against every existing selector fixture. **Frozen means the partition, not the amounts:** `candidates(...)` recomputes `footprints`, `retainedByLine` and `keptByLine` from the facts it is handed and takes only the frozen sets and counts from the `Classification` (§6.4), because a frozen *amount* footprint would price a fully refunded line at a negative gross. | A second derivation written out in the refund calculator: two pricing models that agree on plain orders and silently disagree on promoted ones. Recomputing the classification on the scaled input (the earlier draft): the worked counter-example in §6.4 over-refunds a ₱2.00 line by ₱0.10 and the error grows with the forgone discount. Calling `select(...)` itself: it re-decides between the two options, which a refund must never do, and it can throw `UnlawfulDiscountPreferenceException` on an order that was lawful when it was sold. |
| D45 | **The refund calculator verifies itself twice: it computes the remainder for "nothing refunded" first and refuses to proceed unless it equals the charged snapshot component for component, and it refuses any refund whose own components are not each `>= 0` and `<=` the previous snapshot's same component.** Either mismatch is an internal error — a `500`, logged, no refund row, no provider call. | D7's whole correctness argument is that refunds are differences between consecutive snapshots that telescope to the charged amount. That argument holds only if the recomputation reproduces the charged snapshot at the starting point, which is an assumption about stored data (the selection row, the adjustment rows, the eligibility flags, and the policy constants the row was priced under) that no constraint enforces. The starting-point check costs one extra pure evaluation and makes the assumption loud; it is also what makes copying `calculation_version` and `policy_version` from the previous snapshot truthful rather than a label (§6.4). The component bounds are the second line: they are the invariant D44's frozen classification establishes, so asserting them turns any future regression in the scaling into a refusal before money moves rather than a negative component the database notices later as a `500`. | Trusting the recomputation: the first refund of an order whose stored rows do not reproduce its snapshot would quietly carry the whole difference between two pricing models. Checking only the starting point: the earlier draft did exactly that, and the classification hazard of D44 lives at `c > 0` where it cannot see. Checking either only in tests: the orders that break it are the odd ones in production, not the ones in a fixture. |
| D46 | **The kitchen board gets one predicate, `leavesBoard(status)`, used at all four places that currently test `COMPLETED`.** A `CANCELLED` hint for an order with a pending completion settles that completion without restoring the ticket. | `KitchenBoard.tsx` compares `event.status === "COMPLETED"` at four sites — the hint reducer in `applyBoard` (line 183), the pending-completion branch of the two-tap grace period (line 257), the removal branch (line 271) and the refetch-and-refocus branch (line 283) — and three of them mean "this order has left the board". Changing one and not the others is how a cancelled ticket stays on a screen, so the condition becomes one named predicate and the brief's requirement that the two-tap workflow not regress is met by construction: for a non-`CANCELLED` status the predicate is exactly the old comparison. The pending-completion case needs a decision of its own, and settling is right: the cook has already tapped twice, the order is terminal `CANCELLED`, and sending the queued `targetStatus: "COMPLETED"` would earn the existing `409` from `OrderRules.illegalTransition` and show an error after the undo window closed. `settle` drops the scheduled completion without restoring the ticket, which is the outcome that matches reality. | Editing the hint reducer alone: a cancelled order disappears on a board refetch and comes back on the next hint. `undo` instead of `settle` in the pending-completion case: the ticket returns to the board seconds after the order was cancelled. Leaving the queued completion to fire: a `409` the cook cannot act on. |
| D47 | **A cancel has two legs, and only the fulfilment leg is unconditional.** The order's own gates (tenant, `expectedVersion`, a cancellable status, the caps) refuse the whole operation; every *money* gate instead drops the money leg, leaving the order cancelled and the remaining refundable amount **owed and visible** rather than refused or waived. The response is then `202` with the cancelled order. | The two legs are different facts. The fulfilment decision is already true in the kitchen the moment it is taken, and the money is a separate obligation the restaurant still owes. Tying them together means a restaurant that has run out of a dish cannot stop the cook for as long as the money leg is impossible — which for an in-flight QR Ph refund is up to three days (D42), and up to 24 hours for an e-wallet. The two gates that really bite are rule 7 (PayMongo refuses a second refund of a payment while one is processing, §7.8 `resource_processing_state`) and D41's 1–99 centavo residue, and in both the money cannot be *sent*, so refusing the cancel buys nothing and costs a live ticket nobody will serve. Nothing is waived: "owed" needs no new column, because a `CANCELLED` order with `refundableCentavos > 0` is exactly that, the staff screen leads with it, §6.13 gauges it, and finishing it is one named staff act with an actor and a reason — the same shape as every other money move here. | Keeping the refusal (the earlier draft's accidental behaviour): a cancelled-in-reality order stays on the board for days with no documented action. Automatically creating the owed refund from the reconciliation pass once the blocker settles: it reads well until it meets a `FAILED` refund, which D26 and D13 deliberately leave to a human, and it would make the pass a money-moving writer rather than a settler. Writing an `owed_centavos` column: a second source of truth for `amount - refunded - pending`. |
| D48 | **`PromotionAnalyticsService` keeps reporting what was sold: its attribution filter widens to `r.state in ('REDEEMED', 'REVERSED')`, V27 swaps the partial index that filter depends on, and `reverse(...)` leaves `settled_at` at the redemption time.** | Leaving the service alone would have done the opposite of what §6.5 claimed. Its attribution CTE filters `r.state = 'REDEEMED'` (`PromotionAnalyticsService.java:59-86`, the filter at line 82), so the instant D19 moves a reservation to `REVERSED` that order leaves the campaign's paid orders, catalog gross, promotion discount, post-promotion sales and statutory totals — a merchant comparing yesterday's report with today's would watch history shrink with no explanation. A campaign report answers "what did this deal sell"; netting refunds off revenue is a different question that belongs to the sales report (gap #14), where the refund rows are already waiting for it. `settled_at` needs the same care for the same reason: `settle(...)` rewrites it on every state move, so a reversal that reused it would move the order into a different date window and change a *closed* report. `reverse` therefore writes `state`, `release_reason` and `updated_at` only, and the reversal's own time is on the refund row and the action row. The widened filter also drags an index with it, which is the part that is easy to miss: V22 built `promotion_reservations_redeemed_idx` as a partial index on `where state = 'REDEEMED'` for this one query, and a filter of `state in ('REDEEMED','REVERSED')` does not imply that predicate, so the planner would stop using it entirely and fall back to `promotion_reservations_promotion_idx` on `(restaurant_id, promotion_id, state, created_at)`, an index that ends in `created_at` rather than `settled_at`. V27 therefore swaps it for `promotion_reservations_attributed_idx` with the same columns and both states (§4.1 statement 8). | Accepting the drop and documenting it: it makes every campaign report unreproducible after any refund, for no gain. Keeping `settled_at` as "when this row last moved": one refund silently rewrites which month a sale belongs to. Widening the filter and leaving V22's index in place: one line of SQL that quietly removes the index V22 exists for, on the screen V22 was written to make fast. |
| D49 | **The staff order payload gets its own line schema, `StaffOrderItem`, carrying `orderItemId` and `refundableQuantity`; `PublicOrderItem` keeps only `cancelledQuantity`.** | `StaffOrderDetail.items` is `$ref PublicOrderItem` (`quickdish.yaml:5717-5720`) and `PublicOrderItem` has no identifier at all (line 5423 onward), so the line mode that D10 says *is* staff order edit had no value to put in `RefundLineRequest.orderItemId` — the console could not build the request. `PublicOrderItem` is also the diner's payload (line 5342), so hanging `refundableQuantity` on it would publish a staff-only money number to every diner. One `allOf` extension fixes both: the staff line is the public line plus the two fields the restaurant needs. The order item id is not a secret (it is the restaurant's own key, and `order_refund_lines` names it), but it has no business on a diner's payload either. | Putting `orderItemId` on `PublicOrderItem`: the diner's page gains an identifier it has no use for, and `refundableQuantity` would follow. Addressing refund lines by `position` instead of by id: `position` is stable, but every refusal and every stored row would then name a number that is only meaningful against a second fetch of the order, and `order_refund_lines` would lose its foreign key to `order_items`. |

## 3. Status model and allowed transitions

### 3.1 Order status

`OrderStatus` gains exactly one value, `CANCELLED`, appended to the enum, to `orders_status_valid`, to
`order_status_events_status_valid` and to the contract's `OrderStatus` schema.

| From | To | Who | Condition |
|---|---|---|---|
| `AWAITING_PAYMENT` | `NEW` | verified webhook (`OrderPaymentRelease.release`) | unchanged |
| `AWAITING_PAYMENT` | `PAYMENT_FAILED` | expiry pass, reconciliation close | unchanged |
| `AWAITING_PAYMENT` | **`CANCELLED`** | `ADMIN` cancel | the provider confirmed the session is closed (`HostedCheckoutExpiry.EXPIRED`), or there never was a session |
| `NEW`, `ACCEPTED`, `PREPARING`, `READY` | `PREPARING` / `COMPLETED` | kitchen two-tap | unchanged |
| `NEW`, `ACCEPTED`, `PREPARING`, `READY` | **`CANCELLED`** | `ADMIN` cancel | a full refund of the remaining refundable amount is requested in the same transaction (D3); allowed with nothing to refund when the order was zero-pay or already fully refunded, and allowed with the money still owed when a provider rule blocks the refund (D47) |
| `COMPLETED` | — | — | terminal for fulfilment; refunds are still allowed (§3.3) |
| `PAYMENT_FAILED`, `CANCELLED` | — | — | terminal |

`OrderStatus.kitchenSuccessor()` returns empty for `CANCELLED` and `isOnKitchenBoard()` is false, so a cook who
taps a ticket that was cancelled a second earlier gets the existing `409` from
`OrderRules.illegalTransition` and the board drops the ticket on the next hint. A `COMPLETED` order cannot be
cancelled: the food was handed over, and saying otherwise in the data would be a lie. Refunding it is still
allowed, which is the real remedy for "the diner complained afterwards".

Two public paths must refuse a cancelled order explicitly rather than by accident:

- `CheckoutService` replay (same `clientRequestId`): answers `409 order-cancelled` instead of returning the
  cancelled order, so the diner starts again with a fresh request key.
- `PaymentCheckoutService.startExisting` and `startCheckout`: an explicit status check answers `409
  order-cancelled`. The payment row being `EXPIRED` would refuse most cases already, but a zero-pay cancelled order
  has no payment row at all.

### 3.2 Payment status

`PaymentStatus` gains no value. Refund state is held in two new columns and the refund rows:

| Column | Meaning |
|---|---|
| `refunded_centavos` | sum of this payment's `SUCCEEDED` refunds |
| `refund_pending_centavos` | sum of its `REQUESTED` and `PENDING` refunds |

`refundable = amount_centavos - refunded_centavos - refund_pending_centavos`, and
`refunded + pending <= amount` is a check constraint (D15). A fully refunded payment stays `PAID`: it was paid, and
the money that went back is its own fact. The staff-facing `refundState` (`NONE`, `PENDING`,
`PARTIALLY_REFUNDED`, `FULLY_REFUNDED`) is derived in the view layer from those three numbers and is never stored,
so it cannot disagree with them.

### 3.3 Refund status

| From | To | Who | Condition |
|---|---|---|---|
| — | `REQUESTED` | `RefundService` transaction A | eligibility passed, amount computed, counters updated, lease taken |
| — | `SUCCEEDED` | `RefundService` transaction A | the computed amount is zero and the request voids lines (D37); `settled_at` is set, there is no provider id and the provider is never called |
| `REQUESTED` | `SUCCEEDED` | transaction B (provider said `succeeded`), `RefundSettlement` (webhook), `RefundReconciliationJob` | — |
| `REQUESTED` | `PENDING` | transaction B (provider said `pending` or `processing`) | the provider accepted it and is working on it |
| `REQUESTED` | `FAILED` | transaction B (provider rejected), reconciliation after `maxAttempts` | `failure_code` recorded |
| `PENDING` | `SUCCEEDED` / `FAILED` | webhook or reconciliation | — |
| `SUCCEEDED`, `FAILED` | — | — | terminal; enforced by the guard trigger |

**A `FAILED` refund leaves the money chain.** Its row and its `order_refund_lines` stay for ever (they are the
evidence that we tried), and its `REFUND_REMAINDER` snapshot stays because `calculation_snapshots` is immutable,
but nothing downstream counts it:

- the remainder snapshot a new refund starts from is the `resulting_snapshot_id` of the most recent
  `REQUESTED`, `PENDING` or `SUCCEEDED` refund of this payment, or the order's charged snapshot when there is
  none;
- the cumulative refunded quantity `c(line)` and `refundableQuantity(line)` count `order_refund_lines` of
  non-`FAILED` refunds only;
- `payments.refunded_centavos` and `refund_pending_centavos` never counted it (a failure releases the pending
  total), so `refundable` from the payment counters and the remaining payable from the snapshot chain stay equal,
  which is what D7 requires;
- the order's **mode** (rule 8) is not established by it either: the mode is the `kind` of the newest non-`FAILED`
  `AMOUNT` or `LINES` refund of the payment, which is the same row set the chain head and `c(line)` use, so a
  rejected `LINES` attempt leaves the order with no mode and an `AMOUNT` refund is still allowed (D9).

`cancelledQuantity` on the kitchen, diner and staff payloads is the one number that **does** keep counting a failed
refund's lines, because it answers a different question: the cook stopped making those units the moment the ticket
changed and a provider timeout does not put them back (D26). So `cancelledQuantity(line)` and
`q - refundableQuantity(line)` are deliberately two numbers, and they differ exactly by the units of failed
refunds. The staff screen shows both, labelled (§9.1).

Eligibility, checked in transaction A in this order, each with its own problem code (§5.4):

1. the order belongs to the signed-in restaurant (otherwise the same `404` as an unknown id);
2. `expectedVersion` matches the order's version (`409 order-changed`);
3. the order is not `CANCELLED` with nothing left to refund (`409 order-cancelled`);
4. a payment exists, is `PAID`, has a `provider_payment_id`, has not been refunded outside QuickDish
   (`reconciliation_code` is not `EXTERNAL_REFUND`, D15), and belongs to the deployment's active payment
   environment (`409 order-not-paid`, `409 refund-unavailable` for the two provider-side cases,
   `409 payment-environment-inactive`);
5. `paid_at` is inside the method's window from the policy (`409 refund-window-closed`);
6. the payment method is refundable, and allows a partial refund when this one is partial, under the policy of §7
   (`409 refund-not-supported-for-method`, `409 partial-refund-not-supported-for-method`);
7. no other refund of this payment is `REQUESTED` or `PENDING` (`409 refund-in-progress`, D40);
8. the requested mode agrees with the order's established mode, which is the `kind` of the newest non-`FAILED`
   `AMOUNT` or `LINES` refund of this payment — `AMOUNT` and `LINES` conflict with each other, `FULL` conflicts
   with neither and establishes nothing, and a `FAILED` attempt establishes nothing either (D9)
   (`409 refund-mode-conflict`);
9. the amounts are inside their bounds: the order's charged payable is at most
   `quickdish.refund.max-order-payable`, above which the exact `long` proration could overflow
   (`409 refund-order-too-large`, §6.4) — checked first, because it is the precondition for computing anything —
   and then the computed amount is at most `refundable` (`409 refund-exceeds-refundable`) and is either zero with
   lines to void (D37) or at least 100 centavos (`409 refund-below-provider-minimum`, D41);
10. the per-order and per-restaurant caps are not exhausted (`429 refund-rate-limited`).

**The list refuses the whole of `createOrderRefund`, but only part of a cancel** (D47). For a cancel the ten rules
split in two, and `RefundService` runs them as two groups rather than as one list:

| Group | Rules | What a failure does to `createOrderRefund` | What it does to `cancelStaffOrder` |
|---|---|---|---|
| **Fulfilment gates** — facts about the order itself | 1, 2, 3, 10, and the status check of §3.1 | refuses with its own code | refuses the whole cancel with its own code; nothing is written |
| **Money gates** — facts about whether this payment can be refunded now | 4 (`refund-unavailable`, `payment-environment-inactive`), 5, 6, 7, 9's ceiling and 9's lower bound | refuses with its own code: the money *is* the request | **drops the money leg.** The order is cancelled, the kitchen is stopped, the promotion redemptions are reversed, the `CANCEL_PAID` action row is written with `refund_id = null`, no refund row is created, and the response is `202` with `refundableCentavos > 0` saying what is still owed |
| Rule 8 (mode) | — | refuses | never applies: `FULL` conflicts with no mode (D9) |

**Rule 4's `order-not-paid` is not in the money group, and it routes a cancel by the payment row rather than by the
payment's status.** An order whose payment row exists and is `CREATING` or `PENDING` takes the unpaid-cancel flow,
which is a different set of steps (§6.3): there is a live provider session to close, and closing it is the whole
point. An order with **no payment row at all** takes the *paid*-cancel flow with an empty money leg. That is the
zero-pay order a promotion covered completely: `PaymentCheckoutService` routes it to
`ZeroPayOrderRelease.confirm(...)`, which releases it through `OrderPaymentRelease` and **redeems** its promotion
reservations in the same transaction, so the order is `NEW`, has no payment and holds `REDEEMED` rows. Sending it
down the unpaid flow would be wrong in two ways: `PaymentExpiryService.inspect(...)` has no session to close, and
the unpaid flow gives capacity back through `release(...)`, which by construction only touches rows that are still
`RESERVED` — so the campaign would keep a redemption slot and a budget charge for an order that was annulled,
which is exactly what D19 exists to prevent. The paid flow calls `reverse(...)`, which is the move `REDEEMED` rows
need. So the rule is: no payment row means `CANCEL_PAID` with `refund_id = null`, no refund row, no remainder
snapshot and no provider call (D37), and the action trail still names the act. Only two of the money gates can
realistically bite on a cancel. Rule 7 can,
because PayMongo serialises refunds per payment and a QR Ph refund can sit in flight for three days, and rule 9's
lower bound can, when earlier refunds left a 1–99 centavo residue. The windows of rule 5 cannot, because a
cancellable order is minutes old, and rule 6 cannot, because a cancel is always a full refund and every stored
method allows one immediately — including Maya, whose same-day restriction is a partial-refund rule (§7.7). What
is left is a missing `provider_payment_id`, an inactive payment environment, or an order above the arithmetic
ceiling of rule 9, which mean a provider-side gap, a misconfiguration or an order this product cannot price a
refund of: all three are logged at `ERROR` (§6.9) and get the same treatment for the same reason, that the cook
has stopped either way.

`order_staff_actions.action` is `CANCEL_PAID` in all of these cases, and the order's own numbers say which
happened: a cancelled order with `refundableCentavos = 0` is settled, and one with `refundableCentavos > 0` and no
`REQUESTED` or `PENDING` refund owes the diner money and says so on both screens (§9.1, §9.3).

**Rule 3 lets an owed-money cancel past, so `cancelStaffOrder` needs its own answer for it.** Rule 3 refuses only
a `CANCELLED` order with nothing left to refund, because `createOrderRefund` must still be able to finish an open
money leg on an order that is already cancelled (D47). A second *cancel* of that order reaches §3.1's status check
instead, where `CANCELLED` is terminal, and the answer is `409 order-not-cancellable` — widened in §5.4 to say so
— with the sentence pointing the administrator at `Refund…`. The console does not rely on that: §9.1 hides
"Cancel order" on a `CANCELLED` order and leaves only the refund action, so the refusal is the backstop rather
than the path.

## 4. Data model and migration

### 4.1 `V27__order_refunds.sql`

Written in the file's house style: a header comment explaining what the step is for and why each unusual thing is
safe, UUID keys generated by the application, `timestamptz`, `restaurant_id` on every row, unique keys that start
with `restaurant_id`, composite `(restaurant_id, id)` references, whole PHP centavos in `bigint`, and `NO ACTION`
(the default) on every foreign key so financial history can never be removed by a cascade.

**1. The new order status.**

```sql
alter table orders
    drop constraint orders_status_valid,
    add constraint orders_status_valid check (status in (
        'AWAITING_PAYMENT', 'PAYMENT_FAILED', 'NEW', 'ACCEPTED', 'PREPARING', 'READY', 'COMPLETED',
        'CANCELLED'));
alter table order_status_events
    drop constraint order_status_events_status_valid,
    add constraint order_status_events_status_valid check (status in (
        'AWAITING_PAYMENT', 'PAYMENT_FAILED', 'NEW', 'ACCEPTED', 'PREPARING', 'READY', 'COMPLETED',
        'CANCELLED'));
```

**2. The payment's refund totals and the refund-safe provider key.**

```sql
alter table payments
    add column refunded_centavos       bigint not null default 0,
    add column refund_pending_centavos bigint not null default 0;
alter table payments
    add constraint payments_refund_amounts_non_negative check (
        refunded_centavos >= 0 and refund_pending_centavos >= 0),
    add constraint payments_refund_within_amount check (
        refunded_centavos + refund_pending_centavos <= amount_centavos);

-- A refund webhook names a payment, not a checkout session, so the lookup that finds which restaurant's secret to
-- verify with needs this key to be single-valued. One PayMongo payment settles one session and a session belongs to
-- one payment row, so no existing database can hold a duplicate; the check below says so in a sentence instead of
-- leaving an operator with an index name.
do $$
declare
    duplicates bigint;
begin
    select count(*) into duplicates from (
        select provider, environment, provider_payment_id
          from payments
         where provider_payment_id is not null
         group by provider, environment, provider_payment_id
        having count(*) > 1) d;
    if duplicates > 0 then
        raise exception 'V27 cannot run: % provider payment ids are held by more than one payment row. '
                        'Resolve them before migrating (each PayMongo payment settles exactly one payment).',
                        duplicates
            using errcode = 'integrity_constraint_violation';
    end if;
end;
$$;
create unique index payments_provider_payment_key
    on payments (provider, environment, provider_payment_id)
    where provider_payment_id is not null;

alter table payments
    drop constraint payments_reconciliation_code_valid,
    add constraint payments_reconciliation_code_valid check (
        reconciliation_code is null
        or reconciliation_code in ('STALE_UNPAID', 'ABANDONED_CREATING', 'EXTERNAL_REFUND'));
```

**3. The staff action trail.** Insert-only, one row per staff act on an order, including the ones that move no
money. It is the provenance a future ledger and a future audit log both need, and it is what the per-tenant rate
cap counts.

```sql
create table order_staff_actions (
    id            uuid primary key,
    restaurant_id uuid         not null references restaurants (id),
    order_id      uuid         not null,
    action        varchar(30)  not null,
    reason_code   varchar(30)  not null,
    note          varchar(280),
    actor_id      uuid         not null,
    refund_id     uuid,
    -- The caller's own key, so a double-tapped confirm is a replay of the act rather than a second act. Nullable
    -- because the expiry pass and reconciliation write actions with no caller behind them.
    client_request_id uuid,
    created_at    timestamptz  not null,
    constraint order_staff_actions_restaurant_id_id_key unique (restaurant_id, id),
    constraint order_staff_actions_client_request_key unique (restaurant_id, client_request_id),
    constraint order_staff_actions_order_fk foreign key (restaurant_id, order_id)
        references orders (restaurant_id, id),
    constraint order_staff_actions_actor_fk foreign key (restaurant_id, actor_id)
        references staff_users (restaurant_id, id),
    constraint order_staff_actions_action_valid check (action in (
        'CANCEL_UNPAID', 'CANCEL_PAID', 'REFUND_FULL', 'REFUND_AMOUNT', 'REFUND_LINES')),
    constraint order_staff_actions_reason_valid check (reason_code in (
        'CUSTOMER_CANCELLED', 'ITEM_UNAVAILABLE', 'WRONG_ORDER', 'KITCHEN_ERROR', 'DUPLICATE_ORDER',
        'PRICE_DISPUTE', 'OTHER')),
    -- A free-text note is optional except for OTHER, where it is the only explanation there is.
    constraint order_staff_actions_note_valid check (
        (reason_code <> 'OTHER' and (note is null or char_length(btrim(note)) between 1 and 280))
        or (reason_code = 'OTHER' and char_length(btrim(note)) between 1 and 280)),
    constraint order_staff_actions_note_printable check (note is null or note !~ '[[:cntrl:]]'),
    -- An unpaid cancel never names a refund; every explicit refund action always does. A paid cancel is the one
    -- action that may go either way, and only for one reason: an order with no payment row at all (a zero-pay
    -- order) is cancelled with nothing to refund (D37). That last rule is about rows in another table, so
    -- RefundService owns it (§6.11) and this constraint deliberately stops short of it.
    constraint order_staff_actions_refund_matches_action check (
        (action = 'CANCEL_UNPAID' and refund_id is null)
        or (action in ('REFUND_FULL', 'REFUND_AMOUNT', 'REFUND_LINES') and refund_id is not null)
        or (action = 'CANCEL_PAID'))
);
create index order_staff_actions_order_idx on order_staff_actions (restaurant_id, order_id, created_at);
create index order_staff_actions_tenant_window_idx on order_staff_actions (restaurant_id, created_at);
```

`refund_id` is deliberately not a foreign key in the same statement: the refund row is written first in the same
transaction, and the constraint is added after `order_refunds` exists (below), so the file reads top to bottom.

**4. The refunds.**

```sql
create table order_refunds (
    id                              uuid primary key,
    restaurant_id                   uuid        not null references restaurants (id),
    order_id                        uuid        not null,
    payment_id                      uuid        not null,
    -- The post-refund calculation of the order, written in the same transaction as this row.
    resulting_snapshot_id           uuid        not null,
    kind                            varchar(20) not null,
    status                          varchar(12) not null,
    -- What the diner gets back, and the components it is made of. The identity below is the whole point of the
    -- table: a receipt can state the VAT and the statutory discount that went back, not just a total.
    amount_centavos                 bigint      not null,
    gross_centavos                  bigint      not null,
    merchant_discount_centavos      bigint      not null,
    vat_exempt_centavos             bigint      not null,
    statutory_discount_centavos     bigint      not null,
    currency                        varchar(3)  not null default 'PHP',
    reason_code                     varchar(30) not null,
    actor_id                        uuid        not null,
    client_request_id               uuid        not null,
    provider                        varchar(20) not null,
    environment                     varchar(4)  not null,
    provider_refund_id              varchar(120),
    provider_reason                 varchar(30) not null,
    -- QR Ph refunds come back as a link the diner has three days to claim, and nothing moves until they do
    -- (D42, §7). It is a bearer capability: it is never logged, never in an error message and never in a metric.
    provider_transfer_link          varchar(512),
    failure_code                    varchar(40),
    attempt_count                   integer     not null default 0,
    lease_expires_at                timestamptz,
    next_attempt_at                 timestamptz,
    requested_at                    timestamptz not null,
    settled_at                      timestamptz,
    created_at                      timestamptz not null default now(),
    updated_at                      timestamptz not null default now(),
    constraint order_refunds_restaurant_id_id_key unique (restaurant_id, id),
    constraint order_refunds_client_request_key unique (restaurant_id, client_request_id),
    constraint order_refunds_provider_refund_key unique (provider, environment, provider_refund_id),
    constraint order_refunds_order_fk foreign key (restaurant_id, order_id)
        references orders (restaurant_id, id),
    constraint order_refunds_payment_fk foreign key (restaurant_id, payment_id)
        references payments (restaurant_id, id),
    constraint order_refunds_snapshot_fk foreign key (restaurant_id, resulting_snapshot_id)
        references calculation_snapshots (restaurant_id, id),
    constraint order_refunds_actor_fk foreign key (restaurant_id, actor_id)
        references staff_users (restaurant_id, id),
    constraint order_refunds_kind_valid check (kind in ('FULL', 'AMOUNT', 'LINES')),
    constraint order_refunds_status_valid check (status in ('REQUESTED', 'PENDING', 'SUCCEEDED', 'FAILED')),
    constraint order_refunds_provider_valid check (provider in ('PAYMONGO', 'FAKE')),
    constraint order_refunds_environment_valid check (environment in ('TEST', 'LIVE')),
    constraint order_refunds_currency_php check (currency = 'PHP'),
    constraint order_refunds_amounts_non_negative check (
        amount_centavos >= 0 and gross_centavos >= 0 and merchant_discount_centavos >= 0
        and vat_exempt_centavos >= 0 and statutory_discount_centavos >= 0),
    -- A refund of nothing is a void: it takes units off the ticket that cost the diner nothing (a free reward
    -- line, or a cancel after earlier refunds already returned everything). It is never sent to the provider and
    -- is settled on the spot, so it can carry no provider id. An amount refund of zero is meaningless and the
    -- request schema already forbids it (D37).
    constraint order_refunds_zero_amount_is_a_void check (
        amount_centavos > 0
        or (kind in ('FULL', 'LINES') and provider_refund_id is null and status = 'SUCCEEDED')),
    -- PayMongo's documented minimum is 100 centavos (§7), so a row between 1 and 99 could never have been sent.
    -- RefundService refuses that range with 409 refund-below-provider-minimum (D41); this says so in storage too.
    constraint order_refunds_amount_meets_provider_minimum check (
        amount_centavos = 0 or amount_centavos >= 100),
    -- A claim link belongs to a refund that reached the provider, and only ever to one that did.
    constraint order_refunds_transfer_link_needs_provider check (
        provider_transfer_link is null or provider_refund_id is not null),
    constraint order_refunds_transfer_link_is_https check (
        provider_transfer_link is null or provider_transfer_link ~ '^https://[A-Za-z0-9._~:/?#\[\]@!$&''()*+,;=%-]{3,500}$'),
    -- The same identity the calculation snapshots reconcile by, read as a difference.
    constraint order_refunds_components_reconcile check (
        amount_centavos = gross_centavos - merchant_discount_centavos - vat_exempt_centavos
            - statutory_discount_centavos),
    constraint order_refunds_reason_valid check (reason_code in (
        'CUSTOMER_CANCELLED', 'ITEM_UNAVAILABLE', 'WRONG_ORDER', 'KITCHEN_ERROR', 'DUPLICATE_ORDER',
        'PRICE_DISPUTE', 'OTHER')),
    -- Only the four values PayMongo documents are ever sent; our own codes stay internal.
    constraint order_refunds_provider_reason_valid check (provider_reason in (
        'duplicate', 'fraudulent', 'requested_by_customer', 'others')),
    constraint order_refunds_refund_id_format check (
        provider_refund_id is null or provider_refund_id ~ '^(rf|ref)_[A-Za-z0-9_]{8,100}$'),
    constraint order_refunds_attempts_non_negative check (attempt_count >= 0),
    -- A settled row says when, a waiting row does not; a failed row says why.
    constraint order_refunds_settled_consistent check (
        (status in ('REQUESTED', 'PENDING') and settled_at is null)
        or (status in ('SUCCEEDED', 'FAILED') and settled_at is not null)),
    constraint order_refunds_failure_consistent check (
        (status = 'FAILED') = (failure_code is not null)),
    -- A lease belongs to a row some worker is responsible for, which is both waiting states: transaction A leases
    -- a REQUESTED row, and the reconciliation pass leases a stale PENDING one before it asks the provider (§6.8).
    -- A terminal row never carries one, which is what transaction B and the pass both clear.
    constraint order_refunds_lease_only_while_unsettled check (
        status in ('REQUESTED', 'PENDING') or lease_expires_at is null)
);
create index order_refunds_order_idx on order_refunds (restaurant_id, order_id, created_at);
create index order_refunds_payment_idx on order_refunds (restaurant_id, payment_id, created_at);
-- The reconciliation pass reads across restaurants because it serves all of them; every row it then writes is
-- addressed by its own restaurant id and id.
create index order_refunds_unsettled_idx on order_refunds (next_attempt_at, requested_at, id)
    where status in ('REQUESTED', 'PENDING');

alter table order_staff_actions
    add constraint order_staff_actions_refund_fk foreign key (restaurant_id, refund_id)
        references order_refunds (restaurant_id, id);

create table order_refund_lines (
    id                 uuid primary key,
    restaurant_id      uuid        not null references restaurants (id),
    order_id           uuid        not null,
    refund_id          uuid        not null,
    order_item_id      uuid        not null,
    -- How many units of that line this refund took back, and what they were worth.
    quantity           integer     not null,
    gross_centavos     bigint      not null,
    amount_centavos    bigint      not null,
    created_at         timestamptz not null default now(),
    constraint order_refund_lines_restaurant_id_id_key unique (restaurant_id, id),
    constraint order_refund_lines_refund_item_key unique (restaurant_id, refund_id, order_item_id),
    constraint order_refund_lines_refund_fk foreign key (restaurant_id, refund_id)
        references order_refunds (restaurant_id, id),
    constraint order_refund_lines_item_fk foreign key (restaurant_id, order_id, order_item_id)
        references order_items (restaurant_id, order_id, id),
    constraint order_refund_lines_quantity_positive check (quantity > 0),
    constraint order_refund_lines_amounts_non_negative check (
        gross_centavos >= 0 and amount_centavos >= 0)
);
create index order_refund_lines_item_idx on order_refund_lines (restaurant_id, order_id, order_item_id);
```

**5. Append-only enough.** A refund row's money, actor, reason, order, payment and snapshot never change, nothing
is ever deleted, and the status only moves forward. The guard is the same shape as
`guard_promotion_reservation_state`.

```sql
create function guard_order_refund_change() returns trigger
    language plpgsql as
$$
begin
    if tg_op = 'DELETE' then
        raise exception 'Order refunds are a permanent record'
            using errcode = 'integrity_constraint_violation';
    end if;
    if old.restaurant_id <> new.restaurant_id or old.order_id <> new.order_id
       or old.payment_id <> new.payment_id or old.resulting_snapshot_id <> new.resulting_snapshot_id
       or old.kind <> new.kind or old.amount_centavos <> new.amount_centavos
       or old.gross_centavos <> new.gross_centavos
       or old.merchant_discount_centavos <> new.merchant_discount_centavos
       or old.vat_exempt_centavos <> new.vat_exempt_centavos
       or old.statutory_discount_centavos <> new.statutory_discount_centavos
       or old.currency <> new.currency or old.reason_code <> new.reason_code
       or old.actor_id <> new.actor_id or old.client_request_id <> new.client_request_id
       or old.provider <> new.provider or old.environment <> new.environment
       or old.provider_reason <> new.provider_reason or old.requested_at <> new.requested_at then
        raise exception 'What an order refund records cannot change'
            using errcode = 'integrity_constraint_violation';
    end if;
    if old.status <> new.status and not (
           (old.status = 'REQUESTED' and new.status in ('PENDING', 'SUCCEEDED', 'FAILED'))
        or (old.status = 'PENDING' and new.status in ('SUCCEEDED', 'FAILED'))) then
        raise exception 'An order refund cannot move from % to %', old.status, new.status
            using errcode = 'integrity_constraint_violation';
    end if;
    -- The provider's own id and the claim link it may issue are each written once, when they become known.
    if old.provider_refund_id is not null and new.provider_refund_id is distinct from old.provider_refund_id then
        raise exception 'A provider refund id cannot change'
            using errcode = 'integrity_constraint_violation';
    end if;
    if old.provider_transfer_link is not null
       and new.provider_transfer_link is distinct from old.provider_transfer_link then
        raise exception 'A refund claim link cannot change'
            using errcode = 'integrity_constraint_violation';
    end if;
    return new;
end;
$$;
create trigger order_refunds_guard
    before update or delete on order_refunds
    for each row execute function guard_order_refund_change();

create function refuse_order_refund_line_change() returns trigger
    language plpgsql as
$$
begin
    raise exception 'Order refund lines are immutable'
        using errcode = 'integrity_constraint_violation';
end;
$$;
create trigger order_refund_lines_immutable
    before update or delete on order_refund_lines
    for each row execute function refuse_order_refund_line_change();

create function refuse_order_staff_action_change() returns trigger
    language plpgsql as
$$
begin
    raise exception 'Order staff actions are an append-only record'
        using errcode = 'integrity_constraint_violation';
end;
$$;
create trigger order_staff_actions_immutable
    before update or delete on order_staff_actions
    for each row execute function refuse_order_staff_action_change();
```

**6. The counters cannot lie.** Deferred, so a refund row and its payment counters are written in one transaction
and checked when that transaction commits, exactly like `promotion_usage_counters`.

```sql
create function check_payment_refund_reconciliation() returns trigger
    language plpgsql as
$$
declare
    succeeded bigint;
    waiting   bigint;
begin
    select coalesce(sum(amount_centavos) filter (where status = 'SUCCEEDED'), 0),
           coalesce(sum(amount_centavos) filter (where status in ('REQUESTED', 'PENDING')), 0)
      into succeeded, waiting
      from order_refunds
     where restaurant_id = new.restaurant_id and payment_id = new.payment_id;
    if not exists (
        select 1 from payments p
         where p.restaurant_id = new.restaurant_id and p.id = new.payment_id
           and p.refunded_centavos = succeeded and p.refund_pending_centavos = waiting) then
        raise exception 'Payment refund totals do not match their refunds'
            using errcode = 'integrity_constraint_violation';
    end if;
    return null;
end;
$$;
create constraint trigger order_refunds_reconcile
    after insert or update on order_refunds
    deferrable initially deferred
    for each row execute function check_payment_refund_reconciliation();
-- The payment side of the same proof, keyed by the row that changed. The guard is scoped so an ordinary payment
-- update (a lease, a session, a settlement) does not pay for this query.
create function check_payment_refund_totals() returns trigger
    language plpgsql as
$$
declare
    succeeded bigint;
    waiting   bigint;
begin
    select coalesce(sum(amount_centavos) filter (where status = 'SUCCEEDED'), 0),
           coalesce(sum(amount_centavos) filter (where status in ('REQUESTED', 'PENDING')), 0)
      into succeeded, waiting
      from order_refunds
     where restaurant_id = new.restaurant_id and payment_id = new.id;
    if new.refunded_centavos <> succeeded or new.refund_pending_centavos <> waiting then
        raise exception 'Payment refund totals do not match their refunds'
            using errcode = 'integrity_constraint_violation';
    end if;
    return null;
end;
$$;
create constraint trigger payments_refund_totals_reconcile
    after update on payments
    deferrable initially deferred
    for each row when (new.refunded_centavos is distinct from old.refunded_centavos
                       or new.refund_pending_centavos is distinct from old.refund_pending_centavos)
    execute function check_payment_refund_totals();
```

**7. Snapshot provenance.** Nothing else about `calculation_snapshots` changes: a `REFUND_REMAINDER` row is an
ordinary row of that table and must satisfy every constraint already on it. §6.4 gives the value of every one of
its columns for both refund modes, which is the only way that is true.

The table also carries two identities that are **not** constraints — `vat_exempt = eligible_gross - eligible_base`,
and `discount = round_half_up(20% x eligible_base)` — because `StatutoryDiscountCalculator` makes them true of
every `CHARGE` row by construction. No migration can add them: the second is deliberately false of an amount-mode
remainder row, for the reason §6.4 gives (the refund's statutory component has to telescope). The first is true of
every row this design writes, and because the database cannot police it, §6.4 makes the calculator derive
`eligible_base` from it and D45 asserts it before the insert. An implementer who prorates all three components
independently will produce rows every constraint accepts and no receipt can explain.

```sql
alter table calculation_snapshots
    add column kind varchar(20) not null default 'CHARGE';
alter table calculation_snapshots
    add constraint calculation_snapshots_kind_valid check (kind in ('CHARGE', 'REFUND_REMAINDER'));
```

**8. Promotion capacity reversal.**

```sql
alter table promotion_usage_counters
    add column reversed_redemptions       bigint not null default 0,
    add column reversed_discount_centavos bigint not null default 0;
alter table promotion_usage_counters
    add constraint promotion_usage_counters_reversed_non_negative check (
        reversed_redemptions >= 0 and reversed_discount_centavos >= 0);

alter table promotion_reservations
    drop constraint promotion_reservations_state_valid,
    add constraint promotion_reservations_state_valid check (
        state in ('RESERVED', 'REDEEMED', 'RELEASED', 'REVERSED')),
    drop constraint promotion_reservations_reason_valid,
    add constraint promotion_reservations_reason_valid check (
        release_reason is null or release_reason in ('EXPIRED', 'SUPERSEDED', 'CANCELLED', 'REFUNDED')),
    drop constraint promotion_reservations_reason_with_state,
    add constraint promotion_reservations_reason_with_state check (
        (state in ('RELEASED', 'REVERSED')) = (release_reason is not null));
```

Exactly three constraints change, and the two that look as though they should are deliberately left alone:
`promotion_reservations_settled_with_state` is `(state = 'RESERVED') = (settled_at is null)` and
`promotion_reservations_lease_only_while_reserved` is `state = 'RESERVED' or lease_expires_at is null`, both of
which already admit `REVERSED` word for word. Dropping and re-adding them with identical text would change nothing
and leave the next reader hunting for the difference.

`settled_at` therefore keeps meaning **when the reservation was redeemed**, not when it last moved. `reverse(...)`
writes `state`, `release_reason` and `updated_at` only and never touches it, which is what keeps a closed campaign
report in the date window it was closed in (D48, §6.5). The reversal's own time is on the refund row and the staff
action row, so nothing is lost.

The V19 state guard and reconciliation function are replaced (`create or replace function`) so that
`REDEEMED -> REVERSED` is allowed and the two new counters are proved alongside the four that already exist. Every
existing row has `reversed_* = 0` and an empty `REVERSED` set sums to `0`, so every existing campaign still
reconciles the moment the step finishes.

```sql
create or replace function guard_promotion_reservation_state() returns trigger ... -- adds one allowed move:
--   old.state = 'REDEEMED' and new.state = 'REVERSED'
create or replace function check_promotion_usage_reconciliation() returns trigger ... -- adds two sums, changes none:
--   reversed_redemptions       = coalesce(sum(redemptions)        filter (where state = 'REVERSED'), 0)
--   reversed_discount_centavos = coalesce(sum(discount_centavos)  filter (where state = 'REVERSED'), 0)
```

**And the analytics index is swapped, because D48 widens the predicate it was built for.** V22 created
`promotion_reservations_redeemed_idx on promotion_reservations (restaurant_id, promotion_id, settled_at) where
state = 'REDEEMED'`, with a header comment saying it exists for exactly one query: the attribution CTE of
`PromotionAnalyticsService`, which filters that predicate plus a `settled_at` range. D48 widens the filter to
`state in ('REDEEMED', 'REVERSED')`, which no longer implies `state = 'REDEEMED'`, so Postgres cannot use a partial
index with that predicate at all and the campaign report would fall back to
`promotion_reservations_promotion_idx` on `(restaurant_id, promotion_id, state, created_at)` — an index that ends
in `created_at` rather than `settled_at`, which is the exact row-by-row date filtering V22 was written to remove. Widening the service without swapping the index is therefore
an unmeasured plan regression, so the migration does both:

```sql
-- Analytics attributes a sale whether or not it was later reversed (D48), so the index that serves that query has
-- to admit both states or the planner cannot use it at all. Same columns, same purpose, one more state.
drop index promotion_reservations_redeemed_idx;
create index promotion_reservations_attributed_idx
    on promotion_reservations (restaurant_id, promotion_id, settled_at)
    where state in ('REDEEMED', 'REVERSED');
```

**The four existing filters are left exactly as V19 wrote them**, in particular
`redeemed_count = coalesce(sum(redemptions) filter (where state = 'REDEEMED'), 0)`. The filters are disjoint, so a
row that moves `REDEEMED -> REVERSED` leaves `redeemed_*` and enters `reversed_*` in the same breath: the capacity
a reversal frees is freed by the move itself. `reversed_*` is therefore a reporting counter and nothing more, and
the capacity rule stays `reserved + redeemed < maximum` in all three places that express it — this trigger,
`PromotionQueryService.java:245-247` and `PromotionReservationService.PromotionUsage.exhausted` (line 109), none of
which changes (D19). Subtracting `reversed_*` from that sum would free every reversal's slot a second time.

**9. The webhook inbox accepts refund events.**

```sql
alter table payment_webhook_events
    alter column provider_session_id drop not null,
    add column provider_refund_id    varchar(120),
    add column refund_status         varchar(20),
    add column refund_amount_centavos bigint;
alter table payment_webhook_events
    add constraint payment_webhook_events_refund_id_format check (
        provider_refund_id is null or provider_refund_id ~ '^(rf|ref)_[A-Za-z0-9_]{8,100}$'),
    -- All four statuses PayMongo documents for a refund (§7); 'pending' and 'processing' both mean "wait".
    add constraint payment_webhook_events_refund_status_valid check (
        refund_status is null or refund_status in ('pending', 'processing', 'succeeded', 'failed')),
    add constraint payment_webhook_events_refund_amount_positive check (
        refund_amount_centavos is null or refund_amount_centavos > 0),
    -- A session event always names its session; a refund event always names its refund.
    add constraint payment_webhook_events_identifiers_match_type check (
        (event_type like 'checkout\_session.%' and provider_session_id is not null)
        or (event_type like 'payment.refund%' and provider_refund_id is not null));
```

Existing rows are all `checkout_session.payment.paid` with a session id, so the new check validates trivially.

### 4.2 Why this is safe on an already-populated database

| Statement | Why it cannot lose or block anything |
|---|---|
| `orders_status_valid` and `order_status_events_status_valid` replaced | The allowed set only grows, so no existing row can violate the new check. Postgres validates it with one sequential scan of each table under an `ACCESS EXCLUSIVE` lock measured in milliseconds at V1 data sizes (one tenant's months of orders), and no row is rewritten. |
| `payments` gains two `not null default 0` columns | A constant default is stored in the catalogue in Postgres 11 and later: no table rewrite, no row touched. |
| `payments_refund_within_amount` | `0 + 0 <= amount_centavos` and `amount_centavos > 0` is already a constraint, so every existing row conforms. |
| `payments_provider_payment_key` (unique, partial) | The only statement that could fail on real data, so the explicit `do` block counts duplicates first and raises a sentence naming the cause and the remedy. Duplicates cannot exist by construction (one PayMongo payment settles one checkout session, and `payments_restaurant_order_key` plus `payments_provider_session_key` make a session belong to one payment row), and the index is partial so the many `null` ids are not indexed at all. |
| `payments_reconciliation_code_valid` replaced | Values only grow; `STALE_UNPAID` and `ABANDONED_CREATING` rows stay valid. |
| three new tables, two new indexes each | Purely additive. Their foreign keys target `(restaurant_id, id)` keys that already exist (`orders_restaurant_id_id_key`, `payments_restaurant_id_id_key`, `calculation_snapshots_restaurant_id_id_key`, `order_items_restaurant_order_id_id_key`, and `staff_users_restaurant_id_id_key` from V1). |
| `calculation_snapshots.kind` | Constant default, catalogue-only. The table's immutability trigger is a row-level DML trigger and is not involved in DDL, and no row is rewritten, so nothing fires. |
| `promotion_usage_counters` gains two defaulted columns; three `promotion_reservations` checks are widened (`state_valid`, `reason_valid`, `reason_with_state`) | All additive. The widened checks admit every old value unchanged, and the two checks that already admit `REVERSED` word for word (`settled_with_state`, `lease_only_while_reserved`) are deliberately left alone rather than dropped and re-added identically. |
| `promotion_reservations_redeemed_idx` dropped and `promotion_reservations_attributed_idx` created | An index swap, not a data change: no row is read, rewritten or locked for writing beyond the brief `ACCESS EXCLUSIVE` on the index itself, and the new index has the same columns and one more allowed state. The two statements are adjacent so no window exists in which the attribution query has no index; at V1 data sizes the build is milliseconds either way. Nothing reads the old name (V22 created it for one query, which §6.5 changes in the same release). |
| `guard_promotion_reservation_state` and `check_promotion_usage_reconciliation` replaced | The triggers keep pointing at the same function names, so no trigger is dropped and recreated. The guard only widens the allowed moves. The reconciliation adds two sums and changes none of the four it already had, and both new sums are `0` for every existing campaign (an empty `REVERSED` set), so every existing counter still proves out unchanged. |
| `payment_webhook_events.provider_session_id` loses `not null`; three columns and four checks added (a refund event stores its payment id in the **existing** `provider_payment_id` column, `V8__payment_webhook_inbox.sql:51`, so the inbox row names both identifiers and the §6.7 comparison has a stored side) | Dropping `not null` is a catalogue change. The new type-versus-identifier check holds for every stored row, which is a paid session event with a session id. |
| Order of statements | Tables before the foreign keys that reference them, and `order_staff_actions.refund_id`'s key added after `order_refunds` exists, so the file applies cleanly top to bottom and reads in the order a person would ask the questions. |

`MigrationOnPopulatedDataIT` gains a V26 to V27 group. It migrates to V26, seeds a realistic tenant — a paid order
with items and modifiers, its `PAID` payment with a `pay_...` id, a second `PAID` payment belonging to a `FAKE`
provider row carrying a `pay_fake_...` id of the shape §8 generates (so the new unique index is proved against both
the real and the fake id format), a charged calculation snapshot, a published promotion with a `REDEEMED`
reservation and its counters, two staff members — then migrates one step and asserts:
row counts across the seeded tables are unchanged; `refunded_centavos` and `refund_pending_centavos` are `0`;
`calculation_snapshots.kind` is `CHARGE` everywhere; the promotion counters still satisfy the replaced
reconciliation function (proved by forcing a no-op `update` on the counter row inside a transaction); the new unique
index accepts the seeded payment id and refuses a second row claiming it;
`promotion_reservations_attributed_idx` exists with both states in its predicate and
`promotion_reservations_redeemed_idx` is gone; inserting a refund whose amount exceeds
the payment is refused by `payments_refund_within_amount`; `orders` accepts `CANCELLED` and still refuses
`REFUNDED`; a `payment_webhook_events` refund row with no session id is accepted and one with neither identifier is
refused; and the whole step is repeatable (`clean`, migrate to 27 again).

## 5. API and contract changes

`contracts/openapi/quickdish.yaml` is edited **first**, then `pnpm generate:api` regenerates
`packages/api-client/src/generated/schema.d.ts`, and `pnpm check:api` must be clean before anything else is
committed.

### 5.1 New tag and operations

A new tag after `Staff Payments`, because the surface has a different role than `Staff Orders`:

```yaml
- name: Order Refunds
  description: >-
    Cancelling an order and refunding a payment. Restaurant administrators (ADMIN) only; kitchen staff have no
    access, not even read. Every refund is a difference between two stored calculations, so the VAT, promotion and
    statutory components of what went back are recorded beside the amount.
```

| Operation | Method and path | Request | Success | Notes |
|---|---|---|---|---|
| `cancelStaffOrder` | `POST /api/staff/v1/orders/{orderId}/cancel` | `CancelOrderRequest` | `202 StaffOrderDetail` when the refund is still `REQUESTED` or the money leg was dropped; `200 StaffOrderDetail` otherwise, including a refund the provider accepted as `PENDING` | `ADMIN`. Unpaid: closes the provider session first. Paid: refunds the remaining refundable amount in full. A replay of the same `clientRequestId` returns the same order, with the same `200`-or-`202` rule (§6.3). A provider rejection still answers `200`: the order is cancelled and its `refunds` entry is `FAILED` (D39). A money gate the provider imposes answers `202` with the amount still owed and no new refund (D47). |
| `createOrderRefund` | `POST /api/staff/v1/orders/{orderId}/refunds` | `RefundRequest` | `201 OrderRefund`, `202 OrderRefund` when it is still `REQUESTED`, or `200 OrderRefund` on a replay | `ADMIN`. `mode` is `FULL`, `AMOUNT` or `LINES`. The `201` carries **no** `Location`: D12 gives a refund no addressable URL of its own, so the header would point at a path that answers nothing; the refund is in the body and the order's own `GET` carries it in `refunds` afterwards. |

Both answer `400`, `401`, `403`, `404` (`StaffOrderNotFound`, the same body as an unknown id), `409` (the problem
codes in §5.4) and `429`. Neither answers `503`: a provider the request could not reach is a `202` carrying the
refund, because the refund is committed and the reconciliation pass will finish it (D38). The three success codes
mean exactly three different things and the console branches on them: `200` the refund already existed (or, on a
cancel, the cancel is done and nothing is left open), `201` the provider has decided (`SUCCEEDED` or `PENDING`, or
a zero-amount void), `202` **this product has not yet heard a decision**. `202` is therefore narrower than "not
settled": a refund PayMongo accepted as `PENDING` is a decision, so it is a `201` on `createOrderRefund` and a
`200` on `cancelStaffOrder`, and the diner's money is on its way. For `cancelStaffOrder` the `202` covers exactly
two situations, and the body tells them apart without a fourth status code: a refund in `refunds` that is still
`REQUESTED` means the provider has not answered, and no new refund with `refundableCentavos > 0` means a money gate
blocked the leg and the restaurant still owes it (D47).

The `Orders`, `Staff Orders`, `Staff Payments` and `Kitchen` tag descriptions gain one sentence each: that an order
may now end `CANCELLED`, that order and payment payloads carry refund totals, and that the stream has an
`order-amended` hint.

### 5.2 New schemas

| Schema | Shape |
|---|---|
| `OrderActionReason` | enum `CUSTOMER_CANCELLED, ITEM_UNAVAILABLE, WRONG_ORDER, KITCHEN_ERROR, DUPLICATE_ORDER, PRICE_DISPUTE, OTHER` |
| `RefundMode` | enum `FULL, AMOUNT, LINES` |
| `RefundStatus` | enum `REQUESTED, PENDING, SUCCEEDED, FAILED` |
| `RefundState` | enum `NONE, PENDING, PARTIALLY_REFUNDED, FULLY_REFUNDED` (derived; never stored) |
| `CancelOrderRequest` | `clientRequestId` (`ClientRequestId`), `expectedVersion` (int64 ≥ 0), `reasonCode` (`OrderActionReason`), `note` (string, 1–280, required when `reasonCode` is `OTHER`). `additionalProperties: false` |
| `RefundRequest` | the four above plus `mode` (`RefundMode`), `amountCentavos` (see below, required for `AMOUNT`, forbidden otherwise), `lines` (array 1–50 of `RefundLineRequest`, required for `LINES`, forbidden otherwise). `additionalProperties: false` |
| `RefundLineRequest` | `orderItemId` (uuid, the `StaffOrderItem.orderItemId` of the line), `quantity` (int 1–99) |
| `StaffOrderItem` | `allOf: [PublicOrderItem]` plus `orderItemId` (uuid) and `refundableQuantity` (integer ≥ 0). The staff line shape (D49) |
| `OrderRefund` | `id`, `orderId`, `paymentId`, `mode`, `status`, `reasonCode`, `note` (nullable), `amountCentavos`, `grossCentavos`, `merchantDiscountCentavos`, `vatExemptCentavos`, `statutoryDiscountCentavos`, `currency` (`PHP`), `lines` (array of `OrderRefundLine`), `providerRefundId` (nullable, masked), `claimLink` (nullable, the QR Ph `transfer_link`, D42), `failureCode` (nullable), `requestedBy` (uuid), `requestedByName` (string), `requestedAt`, `settledAt` (nullable), `createdAt`, `updatedAt` |
| `OrderRefundLine` | `orderItemId`, `name` (the sold snapshot name), `quantity`, `grossCentavos`, `amountCentavos` |
| `PublicOrderRefund` | `state` (`RefundState`), `refundedCentavos`, **`refundPendingCentavos`**, `currency`, `cancelledAt` (nullable), `reason` (one fixed sentence or null), `claimLink` (nullable, D42). `refundPendingCentavos` is in `required`: it is the total of this order's `REQUESTED` and `PENDING` refunds — what is on its way back but has not landed, and for a QR Ph refund what the claim link is worth — and without it §9.3's two in-flight sentences ("We're returning ₱142.86…", "Claim your ₱142.86 refund") can only render ₱0.00, because `refundedCentavos` counts `SUCCEEDED` refunds only (§3.2) and a QR Ph refund stays `processing` until the diner claims it (§7.9). It is the diner's own money; the staff-only numbers (`refundableCentavos`, `refundCount`, `refundsUnavailable`) stay off the public payload |
| `OrderAction` | enum `CANCEL_UNPAID, CANCEL_PAID, REFUND_FULL, REFUND_AMOUNT, REFUND_LINES` — the five values of `order_staff_actions_action_valid` and of the Java `OrderAction`, declared so `StaffOrderDetail.lastAction` has a type |
| `StaffOrderLastAction` | object, `required: [action, reasonCode, note, actorName, at]`: `action` (`OrderAction`), `reasonCode` (`OrderActionReason`), `note` (`type: [string, 'null']`, max 280), `actorName` (string), `at` (date-time). `lastAction` itself stays out of `StaffOrderDetail.required`, because a `KITCHEN` caller does not receive it (§5.3) |
| `RefundsUnavailableReason` | enum `EXTERNAL_REFUND, NO_PROVIDER_PAYMENT_ID` (derived; never stored). Why this order's payment cannot be refunded through the product at all, as opposed to how much is left: `EXTERNAL_REFUND` when the payment's `reconciliationCode` says it was refunded in PayMongo's dashboard, so `refundableCentavos` overstates the remainder (D15, §6.7); `NO_PROVIDER_PAYMENT_ID` when the paid webhook carried no payment id (D24). Null in every ordinary case. It exists because `refundableCentavos > 0` is otherwise the console's only signal, and in both of these states that number is not something to offer a staff member (§9.1) |

**`amountCentavos` narrows `OrderCentavos`, so it is written as the file already writes a narrowed money bound.**
`OrderCentavos` carries `minimum: 0` (`quickdish.yaml:5295`). This contract is `openapi: 3.1.0`, where a `$ref` may
legally carry siblings (the file does exactly that with `description` on `lineTotalCentavos`), but a *narrowing*
numeric bound beside a `$ref` is read differently by different tools in this chain, and the file's own precedent
for one is `allOf` (`averagePaidOrderCentavos`, line 3605). So:

```yaml
amountCentavos:
  allOf: [{ $ref: '#/components/schemas/OrderCentavos' }]
  minimum: 100
  maximum: 2000000000
  description: >-
    Required for AMOUNT and forbidden otherwise. At least PayMongo's documented minimum of 100 centavos. The
    maximum is only a sanity ceiling; the real limit is the order's refundable amount, which the service checks
    and refuses with refund-exceeds-refundable.
```

**The ceiling is the arithmetic guard's, not a money limit.** An earlier draft wrote `maximum: 100000000`, which is
a *unit price* bound (`products_price_valid`) and smaller than what an order can total: one ₱1,000,000 product at
quantity 2 totals `2 × 10⁸` centavos, so a ₱1,500,000 amount refund of it would have been refused with a `400` for
shape while sitting below `refundableCentavos`. The contract's maximum is therefore the default of
`quickdish.refund.max-order-payable` (§6.4), the bound that keeps `allocate`'s `2 × x × n` inside `long`, and
`RefundProperties` validates at startup that the configured value never exceeds it so the contract and the service
cannot drift. Anything above the order's own refundable amount is a `409`, which is the refusal that can state the
real number.

**`StaffOrderItem` is the staff line shape** (D49), and `StaffOrderDetail.items` points at it instead of at
`PublicOrderItem`:

```yaml
StaffOrderItem:
  allOf:
    - $ref: '#/components/schemas/PublicOrderItem'
    - type: object
      required: [orderItemId, refundableQuantity]
      properties:
        orderItemId:
          type: string
          format: uuid
          description: >-
            The stored line a refund names. The restaurant's own identifier for its own order; never shown to a
            diner and never a token.
        refundableQuantity:
          type: integer
          minimum: 0
          description: >-
            Units of this line still refundable. It differs from quantity - cancelledQuantity by the units of
            refunds that failed, which left the ticket but moved no money.
```

Three `OrderRefund` fields have no column on `order_refunds` and are joined when the view is assembled: `note`
comes from `order_staff_actions.note` by `refund_id`, `requestedByName` from `staff_users` by `actor_id`, and
`OrderRefundLine.name` from `order_items.product_name` by `order_item_id`. `providerRefundId` is already masked
when it crosses out of `payment` (§6.1), so `ProviderIds.mask` stays package-private.

### 5.3 Changes to existing schemas

| Schema | Change |
|---|---|
| `OrderStatus` | `CANCELLED` added to the enum, with a sentence: the restaurant cancelled the order; the kitchen never sees it again, and a paid order that is cancelled is refunded in full. |
| `StaffOrderSummary` | `refundState`, `refundedCentavos` (both nullable, see below), `cancelledAt` (nullable) |
| `StaffOrderDetail` | the three above plus `refundableCentavos`, `refundPendingCentavos` (both nullable), `refunds` (array of `OrderRefund`, max 10), `lastAction` (nullable, `$ref` **`StaffOrderLastAction`**, §5.2), `refundsUnavailable` (nullable, new enum `RefundsUnavailableReason`, below); and `items` now `$ref`s **`StaffOrderItem`** instead of `PublicOrderItem` (D49) |
| `PublicOrderItem`, `KitchenOrderItem` | `cancelledQuantity` (integer ≥ 0): how many units of this line a refund took back and the kitchen must not make. It is the one refund-shaped number a diner and a cook both need, so it sits on the shared line schema; `orderItemId` and `refundableQuantity` do not (D49) |

**`cancelledQuantity` joins `required` on both line schemas.** It is always computable — zero when nothing was
refunded — for every caller of every role, so it is a plain `integer` rather than a union with `null`, and the
`required` lists become `PublicOrderItem.required = [name, quantity, unitPriceCentavos, note, lineTotalCentavos,
merchantDiscountCentavos, netLineTotalCentavos, modifiers, cancelledQuantity]` (today's list is at
`quickdish.yaml:5426`) and `KitchenOrderItem.required = [name, quantity, note, modifiers, cancelledQuantity]`
(5549). The same sentence settles `StaffOrderItem`'s two fields, which §5.2 already puts in that schema's own
`required`: `orderItemId` and `refundableQuantity` are sent to **every** caller of `getStaffOrder`, an `ADMIN` and
a `KITCHEN` token alike (the kitchen needs to know which units not to make, and the order item id is the
restaurant's own key, not money), so neither is ever omitted and neither needs a null union. The omission rule
below is about
`StaffOrderSummary` and `StaffOrderDetail`, whose refund fields a `KITCHEN` caller genuinely does not receive —
not about the line schemas.

**What a `KITCHEN` caller sees is one rule, and it is a server rule.** `SecurityConfiguration` grants
`/api/staff/v1/orders/**` to `ADMIN` **or** `KITCHEN`, so a kitchen token can call `getStaffOrder` and
`listStaffOrders` directly; the console happening to restrict those screens to `ADMIN` is defence in depth, not the
rule. For a `KITCHEN` caller the view layer therefore **omits** `refundState`, `refundedCentavos`,
`refundableCentavos`, `refundPendingCentavos`, `refundsUnavailable` and `lastAction`, and `refunds` is an empty
array. `cancelledAt`,
`cancelledQuantity`, `orderItemId` and `refundableQuantity` stay: the kitchen needs to know which units not to
make, and the order item id is the restaurant's own key, not money.

**Omitted means optional, not merely nullable, and this contract spells nullability the 3.1 way.** A property that
stays in `required` has to be present even when it is null, so an omitted field and a nullable field are two
different contracts. Each field a `KITCHEN` caller does not receive is therefore **absent from `required`** and
typed `type: [integer, 'null']` or `type: [string, 'null']` — the union form this file uses throughout (3.1; there
is no `nullable: true` anywhere in `quickdish.yaml`) — and `.nullish()` in Zod, so one schema parses both roles'
payloads. `OpenApiContractTest` asserts the `required` lists of `StaffOrderSummary` and `StaffOrderDetail`
explicitly, not just their property sets, and `StaffOrderRefundAccessIT` asserts the omission field by field with a
kitchen token rather than trusting the console (D29).
| `StaffPayment` | `refundState`, `refundedCentavos`, `refundPendingCentavos`, `refundableCentavos`, `refundCount`; `reconciliationCode` gains `EXTERNAL_REFUND` |
| `StaffPaymentSummary` | `refundedCentavos` (the window's refunded total) and `netCollectedCentavos` (`collectedCentavos - refundedCentavos`) |
| `PublicOrder` | `refund` (`PublicOrderRefund`, never null; `state: NONE` for an order with no refunds) |
| `KitchenEvent.type` | `order-amended` added; the `status` field may now be `CANCELLED` |
| `PaymentMethodName` | unchanged; the refund capability policy is server configuration, not contract |

`OpenApiContractTest` gains cases for the two operations (tag, `ADMIN` security, the response set, `additionalProperties: false` on both requests, every new problem code declared), for the exact property sets **and
`required` lists** of `StaffOrderSummary`, `StaffOrderDetail`, `StaffOrderItem`, `StaffPayment`, `PublicOrder` and
`KitchenOrderItem`, for the rule that `PublicOrder.items` resolves to a schema carrying **neither** `orderItemId`
**nor** `refundableQuantity` while `StaffOrderDetail.items` carries both (D49), and for the rule the suite already
enforces: no schema property name may look like a secret, token or credential.

### 5.4 Problem codes

Deliberate refusals carry a stable `type` the console branches on instead of reading prose. All are `409` unless
stated.

| Code | Meaning |
|---|---|
| `order-changed` | the `expectedVersion` is stale; reload and try again |
| `order-cancelled` | the order is already cancelled (also returned by checkout replay and payment start) |
| `order-already-paid` | cancel was asked for an unpaid order whose payment arrived meanwhile |
| `order-payment-live` | the provider would not confirm the checkout session is closed, so nothing was changed |
| `order-not-paid` | a refund was asked for an order with no confirmed payment |
| `order-not-cancellable` | the order is `COMPLETED`, `PAYMENT_FAILED` or already `CANCELLED` — including a `CANCELLED` order that still owes a refund, which rule 3 deliberately lets past so `createOrderRefund` can finish the money leg (D47); finish it with `Refund…` rather than by cancelling again |
| `refund-unavailable` | the payment cannot be refunded through the product: it is paid but carries no provider payment id, or it was refunded outside QuickDish (`reconciliationCode` is `EXTERNAL_REFUND`), so the remaining amount is unknowable here (D15, §6.7) |
| `refund-calculation-unavailable` | the order's stored discount selection is missing, so what the diner was charged cannot be reproduced and no refund amount can be computed honestly; an operator must look at it (§6.4) |
| `request-key-reused` | the `clientRequestId` has already been used for a different order. New code: `OrderRules.requestKeyReused()` carries none and renders as `conflict`, so the refund path raises its own from `RefundRules` with the same sentence (§6.3) |
| `refund-window-closed` | the payment is older than the configured refund window |
| `refund-not-supported-for-method` | the method cannot be refunded under the capability policy |
| `partial-refund-not-supported-for-method` | the method allows full refunds only |
| `refund-mode-conflict` | the order already has refunds of the other mode (D9) |
| `refund-exceeds-refundable` | the amount is more than what is left to refund |
| `refund-order-too-large` | the order's charged payable exceeds `quickdish.refund.max-order-payable` **or** its charged gross exceeds `quickdish.refund.max-order-gross` (both default ₱20,000,000), above which the exact `long` proration of §6.4 could overflow. Raised from `RefundRules` before anything is computed, on `createOrderRefund` and on the money leg of a cancel; an operator's case, not a staff member's |
| `refund-line-unknown` | a line id is not this order's, or the quantity exceeds what is left on it |
| `refund-in-progress` | another refund of this payment is still `REQUESTED` or `PENDING`; PayMongo refuses concurrent refunds of one payment (D40). Returned by `createOrderRefund` only: on a cancel this gate drops the money leg instead (D47) |
| `refund-below-provider-minimum` | the computed amount is between 1 and 99 centavos, below PayMongo's documented minimum of 100 (D41). `createOrderRefund` only, for the same reason |
| `refund-provider-rejected` | PayMongo refused the refund; the refund row is `FAILED` and may be created again. Only `createOrderRefund` returns it: a cancel whose refund is rejected answers `200` (D39) |
| `refund-rate-limited` | `429` with `Retry-After`; the per-order or per-restaurant cap is exhausted |

There is no `refund-provider-unavailable`: that case is a `202` with the refund in `REQUESTED` (D38).

Every code in this table is declared on the two operations' error responses in the contract, and
`OpenApiContractTest` asserts the list — including the three this revision adds, `refund-calculation-unavailable`,
`request-key-reused` and the widened meaning of `refund-unavailable` — so a refusal the service can raise and the
contract does not name fails the build rather than reaching the console as an unrecognised `type`.

## 6. Server design

### 6.1 Files

| File | Module | What it does |
|---|---|---|
| `ordering/OrderStatus.java` | ordering | adds `CANCELLED`; `kitchenSuccessor` and `isOnKitchenBoard` exclude it |
| `ordering/Order.java` | ordering | adds `cancel(Instant)` with the state guard (from `AWAITING_PAYMENT`, `NEW`, `ACCEPTED`, `PREPARING`, `READY` only) |
| `ordering/OrderAmendment.java` (new, public) | ordering | the port the money side calls, every method `@Transactional(propagation = MANDATORY)` like `OrderPaymentRelease`: `cancel`, `voidLines`, `lockedState`, **`recordAction`** and **`actionCounts`** (signatures below). It owns the order row, the timeline entry, the action trail and the `OrderStatusChangedEvent` / new `OrderAmendedEvent` |
| `ordering/OrderStaffAction.java`, `OrderStaffActionRepository.java` (new) | ordering | the action trail entity and its tenant-scoped repository. **Reached only through `OrderAmendment`**; no class outside `ordering` names either type |
| `ordering/StaffOrderActionController.java` (new) | ordering | the two operations; `@PreAuthorize("hasRole('ADMIN')")`; transport only |
| `ordering/StaffOrderViews.java`, `PublicOrderView.java`, `PublicOrderService.java`, `StaffOrderService.java` | ordering | the new response fields, `cancelledQuantity` and `refundableQuantity` per line, the refund list for an `ADMIN` caller and the field omission for a `KITCHEN` one (§5.3). It receives refunds from `payment` with `providerRefundId` already masked, so `ProviderIds.mask` does not become visible outside `payment` |
| `ordering/KitchenOrderService.java`, `KitchenOrderView.java` | ordering | `cancelledQuantity` on the ticket; the board query already filters by `isOnKitchenBoard` statuses |
| `ordering/OrderRules.java` | ordering | the class becomes `public final class OrderRules` (it is package-private today, `OrderRules.java:11`, so a `public` method on it would still be unreachable from `payment` and `RefundService` would not compile), and exactly three order-shaped refusals become `public` so `payment` can raise them: `orderChanged()` (it already exists), and the new `orderCancelled()` and `orderNotCancellable()`. Every other member stays package-private |
| `payment/RefundRules.java` (new, package-private) | payment | every `refund-*` and `order-not-paid` refusal, each with its problem code. They belong here because the eligibility list runs in `RefundService`, and `OrderRules` is a package-private class in another feature |
| `payment/RefundService.java` (new, public) | payment | the use case: three steps, never a transaction across the provider call |
| `payment/Refund.java`, `RefundRepository.java`, `RefundStore.java` (new) | payment | the entity, its tenant-scoped repository and the SQL that moves the payment counters under the payment lock |
| `payment/RefundLineQuery.java` (new, public) | payment | the **only** thing `ordering` reads of `payment`'s refund tables, so `order_refund_lines` has exactly one owner and `cancelledQuantity` exactly one source. Both methods `@Transactional(propagation = MANDATORY)`: `Map<UUID, Integer> cancelledQuantities(TenantId, UUID orderId)` — units of each line a refund has taken off the ticket, by `order_items.id`, counting failed refunds too (§3.3) — and `Map<UUID, Integer> refundableQuantities(TenantId, UUID orderId)` — `quantity - c(line)`, counting non-`FAILED` refunds only. `PublicOrderService`, `KitchenOrderService` and `StaffOrderService` call it; no class in `ordering` ever names `order_refunds` or `order_refund_lines` in SQL |
| `payment/RefundRequestCommand.java`, `RefundOutcome.java` (new) | payment | the validated input and the discriminated result |
| `payment/RefundPolicy.java`, `RefundProperties.java` (new) | payment | the window and the per-method capability table, bound from `quickdish.refund.*` and validated at startup |
| `payment/CreateRefundCommand.java`, `ProviderRefund.java`, `RefundListing.java` (new) | payment | the gateway's input and output values; no credentials, no customer text |
| `payment/PaymentGateway.java` | payment | **two** methods added: `createRefund` and `listRefunds`. There is deliberately no `refundCapabilities()`: §3.3 rule 6 is decided entirely by `RefundPolicy` from `quickdish.refund.methods.*` (§7.7), so a port method reporting the same thing would have no caller and would give a provider a second, silent way to widen what QuickDish offers. A fake-gateway test that wants a method refused configures the property, which is the same code path a real deployment runs |
| `payment/PayMongoGateway.java` | payment | the refund create, list and retrieve calls of §7, with `Idempotency-Key: quickdish:refund:{refundId}`, the same failure classification and the same no-redirect client |
| `payment/FakePaymentGateway.java` | payment | §8 |
| `payment/RefundSettlement.java` (new) | payment | settles a stored refund webhook event, beside the untouched `PaymentSettlement` |
| `payment/PaymentWebhookWorker.java` | payment | dispatches a claimed event to `PaymentSettlement` or `RefundSettlement` by its stored type |
| `payment/PayMongoEvent.java`, `WebhookInboxStore.java`, `WebhookCandidateLocator.java`, `PaymentWebhookInboxService.java` | payment | the refund event fields, the refund columns, the payment-id lookup, the two new accepted types |
| `payment/RefundReconciliationJob.java` (new) | payment | the safety net (§6.8) |
| `payment/StaffPaymentService.java`, `StaffPaymentViews.java` | payment | refund totals, state and the window's refunded sum |
| `discount/RefundCalculator.java` (new) | discount | pure; scales the order's priced facts to the remaining quantities, asks `BestEligibleDiscountSelector.candidates(...)` for the remainder **under the charged classification**, verifies it against the charged snapshot and returns the refund's components (§6.4) |
| `discount/BestEligibleDiscountSelector.java` | discount | two new public methods, `classification(SelectionFacts)` and `candidates(SelectionFacts, StatutoryClaimType, Classification)`, returning the classification and both candidates without deciding between them. `select(...)` is rewritten to call them and then `decide(...)`, so the eligibility rules exist once *and* a refund can hold them still (D44) |
| `discount/SelectionFacts.java` (new, public) | discount | the claim-free facts one order was priced from: `record SelectionFacts(List<SelectionLine> lines, List<SelectionApplication> applications, List<SelectionAdjustment> adjustments)`, reusing `SelectionInput`'s three nested record types as they are. It is what the two new selector methods take, and the only shape in which a no-claim order can be priced |
| `discount/OrderFacts.java` (new, package-private) | discount | `record OrderFacts(SelectionFacts facts, PricedLineKeys keys)` with a nested `record PricedLineKeys(Map<Integer, UUID> orderItemIdByPosition, Map<Integer, Integer> quantityByPosition)`: the facts plus the two per-position values a refund needs and a quote cannot have |
| `discount/StatutoryDiscountService.java` | discount | one new public method, `recordRefundRemainder(...)` (signature in §6.4), and the read behind it: a new private `OrderFacts orderFacts(TenantId, UUID)` which is the existing `selectionFacts(...)` query widened to select `i.id` and `i.quantity`, with `selectionFacts(tenant, orderId, claimType, claimStatus, preference)` kept as a thin wrapper that builds a `SelectionInput` from `orderFacts(...).facts()` for the claimed path only |
| `discount/CalculationSnapshot.java` | discount | the `kind` column, and a second package-private factory that takes the `calculation_version` and `policy_version` to copy instead of reading the constants (§6.4) |
| `promotion/PromotionReservationService.java` | promotion | `@Transactional(propagation = Propagation.MANDATORY) public void reverse(TenantId tenant, UUID orderId, Instant now)` — `MANDATORY` like `redeem` and unlike `release`, because V27's deferred trigger proves all six counters at the commit of the transaction that wrote the rows, so a `reverse` that could start its own transaction would make the refund and the reversal separable (§6.5). Plus the `REVERSED` value on the private `State` enum, the `CANCELLED` and `REFUNDED` values on `ReleaseReason`, and two more deltas on the private `moveCapacity(...)` |
| `promotion/PromotionAnalyticsService.java` | promotion | one line: the `ATTRIBUTED` CTE's filter becomes `r.state in ('REDEEMED', 'REVERSED')` (D48) |
| `payment/PaymentExpiryService.java` | payment | the widened entry point of §6.3, so the "is this session really dead?" question stays in one place |
| `kitchen/KitchenEvent.java` | kitchen | adds `ORDER_AMENDED = "order-amended"` beside the existing `SNAPSHOT_REQUIRED`, `ORDER_RELEASED` and `ORDER_STATUS_CHANGED` (lines 25-27), a factory for it, and the new type in the record's Javadoc list |
| `kitchen/TenantOrderEventBroker.java` | kitchen | a fourth `@TransactionalEventListener(phase = AFTER_COMMIT)` beside `onStaffAccessRevoked` (198), `onOrderReleased` (209) and `onOrderStatusChanged` (216): `onOrderAmended(OrderAmendedEvent)` publishes an `order-amended` hint to that tenant's connected screens carrying the order id, number and version and **no line data**, because the stream carries hints and the board refetches (D33) |
| `common/observability/QuickDishMetrics.java` | common | the refund counters and gauges |
| `common/security/SecurityConfiguration.java` | common | the two `ADMIN` matchers placed above the existing orders rule (D30) |
| `common/web/TooManyRequestsException.java` | common | one new constructor, `TooManyRequestsException(String clientMessage, long retryAfterSeconds, String problemCode)`, forwarding to `super(TOO_MANY_REQUESTS, clientMessage, problemCode)`. Without it the rendered `type` is `too-many-requests` and `refund-rate-limited` could not exist |

**`SelectionInput` and `SelectionInput.SelectionLine` are deliberately absent from that table: neither changes.**
They are the audited shape of a claimed selection, `SelectionInput`'s canonical constructor requires a non-null
`claimStatus`, and `SelectionInput.fromEvaluation` builds one for a pre-checkout quote that has no order and no
line ids at all. Putting `order_items.id` and `quantity` on `SelectionLine` would therefore change the audited
record *and* force a null id on the quote path, so the refund's two extra per-line values live in
`OrderFacts.PricedLineKeys` instead, keyed by line position, and nothing on the quote path ever needs them.
`select(input)` reaches the new methods by wrapping its own three lists —
`new SelectionFacts(input.lines(), input.applications(), input.adjustments())` — which needs no accessor on the
record and no new field, so every existing selector fixture and `fromEvaluation` keep compiling untouched. The
refund path never builds a `SelectionInput`.

**Module boundaries hold, and the action trail is the reason `OrderAmendment` has six methods rather than three.**
`ModuleBoundaryTest.featuresDoNotUseEachOthersEntitiesOrRepositories` is a type-level ArchUnit rule: a class in
`ph.quickdish.api.payment` may not depend on a type in `ph.quickdish.api.ordering` that is annotated `@Entity` or
assignable to `Repository`. But `order_staff_actions` lives in `ordering` while the two classes that write and
count its rows are `RefundService` and `PaymentExpiryService`, both in `payment`. The table stays in `ordering` —
it is a trail of acts on an *order*, it is read by the order views, and its foreign keys are the order and the
staff user — and `payment` reaches it only through the port:

```java
/** Moves a cancellable order to CANCELLED, writes its timeline entry, bumps version, publishes the status event. */
void cancel(TenantId tenant, UUID orderId, long expectedVersion, Instant at);

/** Bumps version, writes the timeline entry and publishes OrderAmendedEvent. Writes no refund rows: they are
 *  payment's, and the voided quantities are read back through RefundLineQuery (§6.1). */
void voidLines(TenantId tenant, UUID orderId, long expectedVersion, Instant at);

/** The order's status and version under a row lock, for the gates of §3.3 rules 2 and 3. */
LockedOrder lockedState(TenantId tenant, UUID orderId);

public record LockedOrder(OrderStatus status, long version, String orderNumber) { }

/** Appends one staff action to this order's trail and returns its id. */
UUID recordAction(TenantId tenant, UUID orderId, StaffActionRecord action);

/** How many money actions this order and this restaurant have in the window, for the D28 caps. */
ActionCounts actionCounts(TenantId tenant, UUID orderId, Instant since);

public record StaffActionRecord(OrderAction action, OrderActionReason reason, String note, UUID actorId,
        UUID refundId, UUID clientRequestId, Instant at) { }
public record ActionCounts(long forThisOrder, long forThisRestaurantInWindow) { }

/** The action this caller key already wrote for this restaurant, if any. The cancel replay of §6.3 reads it. */
Optional<StaffActionRef> findActionByClientRequestId(TenantId tenant, UUID clientRequestId);

public record StaffActionRef(UUID id, UUID orderId, OrderAction action, UUID refundId) { }
```

`clientRequestId` is null for the two callers with no caller key — the expiry pass and reconciliation — which is
why the column is nullable, and `order_staff_actions_client_request_key` is a plain unique constraint rather than a
partial index because Postgres treats nulls as distinct, so any number of pass-written rows coexist.

`RefundService` and `PaymentExpiryService` call only these; neither names `OrderStaffAction` or
`OrderStaffActionRepository`. Apart from that, `payment` calls `OrderAmendment`, `StatutoryDiscountService` and
`PromotionReservationService`, which are public application services, exactly as `PaymentSettlement` already calls
`OrderPaymentRelease` and `PromotionReservationService`; `ordering`'s controller calls `payment`'s `RefundService`
the same way. `ModuleBoundaryTest` therefore needs no new rule and no exemption — but §10.2 asserts it green with
the new classes in place, because "no change needed" is exactly the claim this design got wrong once. Every new
repository method names `RestaurantId`, and every new `@Entity` implements `TenantScoped`, which the same test
requires.

### 6.2 The gateway port

```java
/** Creates a refund of one captured payment. Called without a transaction; safe to repeat for one refund id. */
ProviderRefund createRefund(CreateRefundCommand command);

/** Every refund the provider holds for one payment. A read: it moves no money and is safe to repeat. */
RefundListing listRefunds(ListRefundsCommand command);
```

The port stops there. Per-method eligibility (§3.3 rule 6) is `RefundPolicy`'s alone, read from
`quickdish.refund.methods.*`, so there is exactly one place that decides what may be refunded and one way to
test it.

`CreateRefundCommand` carries the tenant, the environment, the refund id (which the idempotency key derives from),
the provider payment id, the payment method, the amount in centavos, the mapped provider reason, and the order
number that becomes the provider's `notes` (D43). It carries no credentials (the gateway looks them up for the
tenant through `PaymentCredentialService.findForCheckout`, unchanged), no staff note, no reason code of ours and no
diner value, and its `toString` prints only the refund id, the environment and the amount. The payment method is
present because the gateway needs it to choose the refund host for QR Ph (§7).

`ProviderRefund` is `(providerRefundId, status, amountCentavos, claimLink)` where `status` is `SUCCEEDED`,
`PENDING` or `FAILED` — PayMongo's `pending` and `processing` both map to `PENDING` (D6) — and `claimLink` is the
`transfer_link` of a QR Ph refund or null (D42). It is validated on construction: the id must match
`(rf|ref)_[A-Za-z0-9_]{8,100}`, the amount must be positive and must equal the requested amount, the currency must
be `PHP`, and a `claimLink` must be an absolute `https` URL of at most 512 characters. An answer that fails
validation is a `PaymentGatewayException(RETRYABLE, "UNSAFE_RESPONSE", ...)`, so a strange provider answer leaves
our row `REQUESTED` for the reconciliation pass rather than being written as a success. A status value PayMongo
documents but we did not expect would be the same thing, which is why §7 lists all four.

`PayMongoGateway` reuses everything the checkout path already has: the no-redirect JDK client, the per-call
credential lookup, HTTP Basic with the secret key as the username, a 64 KiB capped body read, timeouts from
`quickdish.payment.paymongo.*`, and the failure classification (timeouts, network errors, 408, 409, 425, 429 and
5xx are `RETRYABLE`; other non-2xx and unsafe bodies are `REJECTED`). Nothing of the response body or the key ever
reaches a log or an exception message.

### 6.3 The flows

**Cancel an unpaid order.** Three steps, no transaction around the network call, mirroring
`PaymentExpiryService`:

**`PaymentExpiryService` owns all three steps, for a staff cancel as well as for the expiry pass.** It already owns
them for the expiry pass and for reconciliation, and its reason for being three steps is exactly the reason a staff
cancel needs them (nothing is closed on a guess). It is widened rather than copied:

```java
/**
 * Must be called without a transaction: it opens its own around the provider call.
 *
 * @param closure ABANDONED writes PAYMENT_FAILED (the expiry pass and reconciliation, unchanged);
 *                CANCELLED_BY_STAFF writes CANCELLED
 * @param cancel  null for ABANDONED; for CANCELLED_BY_STAFF it carries what the staff action needs
 */
public Outcome expireUnpaidCheckout(TenantId tenant, UUID orderId, Closure closure, StaffCancel cancel);

/**
 * @param expectedVersion the order version the caller proved in step 1 and must still hold in step 3
 * @param clientRequestId the caller's key, stored on the action row so a double tap is a replay (§6.3)
 */
public record StaffCancel(long expectedVersion, UUID actorId, OrderActionReason reason, String note,
        UUID clientRequestId) { }
```

The existing two-argument `expireUnpaidCheckout(tenant, orderId)` stays as a delegate passing
`(Closure.ABANDONED, null)`, so no existing caller changes.

1. **Inspect (transaction).** Lock the payment row if there is one, then the order row (D14). Refuse a status that
   cannot be cancelled, a stale `expectedVersion`, and an exhausted cap. Decide whether there is a provider session
   to close. This is the existing private `inspect(...)` plus the three staff checks.
2. **Close at the provider (no transaction).** `expireHostedCheckout`. `EXPIRED` continues; `PAID` answers `409
   order-already-paid`; `ONGOING`, or any `PaymentGatewayException`, answers `409 order-payment-live` and changes
   nothing.
3. **Write (transaction), re-validating everything first.** The transaction that proved step 1 has committed, so
   between the two the kitchen can tap a ticket twice (`NEW -> PREPARING -> COMPLETED`, and `COMPLETED` is not
   cancellable) and another administrator can act. The write step therefore locks the payment and then the order
   again and re-asserts that the status is one of `AWAITING_PAYMENT`, `NEW`, `ACCEPTED`, `PREPARING`, `READY` and
   that `version` is still `expectedVersion`; otherwise it rolls back with `409 order-changed` (a version move) or
   `409 order-not-cancellable` (a status move) having changed nothing. That is safe and idempotent: the provider
   session is already expired, which is a state the order was heading for anyway and which no later payment can
   undo. The existing private `close()` already re-reads and filters the payment under a lock, which is the
   pattern; the order and the version join it. Having re-validated, in one transaction: payment `CREATING`/
   `PENDING` to `EXPIRED`; the order to `CANCELLED` through `OrderAmendment` with its next timeline entry; a
   pending statutory claim cancelled through `StatutoryDiscountService.cancelPendingClaim`; the order's promotion
   holds released through `PromotionReservationService.release(tenant, orderId, CANCELLED, now)` (D21); one action
   trail row through `OrderAmendment.recordAction` with `action = 'CANCEL_UNPAID'` and `refund_id = null`, which is
   how `PaymentExpiryService` writes it without naming an `ordering` entity (§6.1). No refund row — nothing was
   paid. After commit the kitchen broker publishes nothing, because the order never reached the board.

**Cancel a paid order.** One decision, two effects, in one transaction plus the provider call:

1. **Transaction A.** Lock payment, then order. Run the **fulfilment gates** of §3.3, which refuse the whole call,
   then the **money gates**, which decide only whether there is a money leg (D47). Compute the full remaining
   refundable amount and its components from the snapshot chain (§6.4). Insert the `calculation_snapshots`
   `REFUND_REMAINDER` row (every money column zero for a full refund, the non-money columns copied — §6.4), the
   `order_refunds` row as `REQUESTED` with its lease, `next_attempt_at = now + quickdish.refund.initial-backoff`
   and `kind = 'FULL'`, the `order_refund_lines` rows, the action
   trail row with `action = 'CANCEL_PAID'`; move the payment's `refund_pending_centavos`; move the
   order to `CANCELLED` with its timeline entry; reverse the order's promotion redemptions (D19). Commit. After
   commit, publish `OrderStatusChangedEvent` with `CANCELLED`, which the existing broker turns into an
   `order-status-changed` hint and the board turns into a removed ticket.

   **When a money gate says no** (D47), the same transaction does everything except the money: no remainder
   snapshot, no refund row, no refund lines, no counter move, and the action trail row carries
   `refund_id = null`. The order is still `CANCELLED`, the holds are still reversed, the board still drops the
   ticket, and the response is `202` with `refundableCentavos` stating what the restaurant still owes. The staff
   screen leads with that (§9.1) and §6.13's `quickdish.refund.owed` gauge counts it, so an owed leg is visible in
   the console and in monitoring rather than only in the response of the call that created it.
2. **Provider call.** `createRefund`.
3. **Transaction B.** Lock the refund row, then the payment whose counters it moves — the global lock order of
   D14 is **refund row, payment, order**, and transaction B, `RefundSettlement` and the reconciliation pass all
   take the first two and none of them touches the order. `SUCCEEDED` (move `refund_pending_centavos` to `refunded_centavos`),
   `PENDING` (keep the pending total, clear the lease, set `next_attempt_at`, store a `claimLink` if one came
   back), or `FAILED` (release the pending total, record `failure_code`). The order stays cancelled in every case
   (D26), so the answer is `200` with the cancelled order and its `refunds` entry carrying the outcome (D39). A
   `PaymentGatewayException` of kind `RETRYABLE`, and a transaction B that cannot commit, both leave the row
   `REQUESTED` and answer `202` with the same body, which the console reads as "being confirmed" (D38).

**The lines a `FULL` refund writes.** One `order_refund_lines` row per line with units left:
`quantity = order_items.quantity - c(line)`, where `c` counts non-`FAILED` refunds (§3.3). Their `gross_centavos`
and `amount_centavos` come from the one per-line rule §6.4 states for every mode, so the line amounts sum
**exactly** to the refund's `amount_centavos` by construction rather than by luck. That definition works after
`AMOUNT` refunds too, where no line quantity was ever reduced: `c(line)` is zero for every line, the quantities are
the full ones, and the cumulative allocation spreads the (already reduced) remaining payable across them — which
is also the one case where a line's `gross_centavos` exceeds the refund's own, for the reason §6.4 gives. The
staff screen shows `amount_centavos` per line, because that is the money, and `gross_centavos` only in the
tooltip that explains it.

A cancel whose computed amount is zero skips steps 2 and 3, in one of two shapes. When the order **has** a payment
row and earlier refunds already returned everything refundable, the row is written `SUCCEEDED` with `settled_at`
set and no provider id in transaction A (§3.3). When the order has **no payment row at all** — the zero-pay order
a promotion covered completely — there is nothing to refund and no refund row is written: the `CANCEL_PAID` action
row alone records the cancel with a null `refund_id` (D37). That second case still takes this flow and not the
unpaid one, for the reason §3.3 gives under rule 4: its promotion reservations are `REDEEMED`, so the capacity has
to come back through `reverse(...)`, which transaction A calls, and not through the unpaid flow's `release(...)`,
which would silently leave the redemption consumed. Everything else in transaction A is unchanged — no remainder
snapshot, no counter move, no provider call, the order to `CANCELLED` with its timeline entry, and the ticket
dropped from the board.

**Refund by amount or by line.** The same three steps without the order status change. For `LINES`, step 1 also
calls `OrderAmendment.voidLines`, which writes **no** quantities of its own: it bumps the order's `version`, writes
the timeline entry and publishes `OrderAmendedEvent` after commit, while `RefundService` writes the
`order_refund_lines` rows in the same transaction. The voided quantities therefore have exactly one source, which
the three view services read back through `RefundLineQuery` (§6.1, §6.11). `TenantOrderEventBroker.onOrderAmended` — a fourth
`@TransactionalEventListener(AFTER_COMMIT)` beside the three it already has (§6.1) — turns that event into the
`order-amended` hint on the tenant's SSE stream, so the kitchen refetches the board and the ticket shows the
cancelled quantity (D33). A line void publishes **only** that hint and no `order-status-changed`, because the
order's status did not move. For `AMOUNT`, nothing kitchen-facing changes.

**Cancel replay.** A cancel has four shapes and only one of them writes a refund row, so the caller key cannot
live on `order_refunds`: an unpaid cancel writes none, a zero-pay cancel writes none (D37), and a paid cancel whose
money leg was dropped writes none (D47). The key therefore lives on the one row every cancel writes, the action
row (`order_staff_actions.client_request_id`, §4.1 statement 3). A `cancelStaffOrder` whose `clientRequestId`
already names an `order_staff_actions` row of this restaurant returns that row's order instead of acting: `200`
when the order owes nothing, and `202` with `refundableCentavos > 0` when a money leg is still open (D47). A key
that names a row on a **different** order is `409 request-key-reused`. The check runs through
`OrderAmendment.findActionByClientRequestId` **before** §3.3's rules — in transaction A for a paid cancel and in
step 1's transaction for an unpaid one, which is why the port method is `MANDATORY` like the rest of it (§6.1) — so
a replay can never meet rule 3 and a double-tapped confirm on an unpaid or zero-pay cancel can never come back as
`409 order-cancelled` over a cancel that succeeded. The same rule covers the expiry pass by construction: its rows carry a null key and so match
nothing.

**Refund replay.** A `createOrderRefund` whose `clientRequestId` already names a refund of **this** order returns
that refund with `200` **whichever operation created it**, because the key identifies the act and not the endpoint;
a key naming an action row of this restaurant with no refund row, or a row on another order, is
`409 request-key-reused`. Every refund writes **both** rows with the
same key — the refund row and its action row — so the two unique constraints agree by construction, and a
`createOrderRefund` whose key names an action row but no refund row (a key a cancel used) is
`409 request-key-reused` rather than a constraint violation at insert time, because the refund path runs the same
`findActionByClientRequestId` check before it writes. A key reused for a *different* order is `409
request-key-reused`, raised from `RefundRules` with that problem code (§5.4) and the same sentence
`OrderRules.requestKeyReused()` already uses. The code is new: the existing refusal carries no problem code, so it
renders `type` as the status slug `conflict`, which the console cannot branch on. `OrderRules.requestKeyReused()`
is left exactly as it is — changing the `type` of an established checkout refusal is a contract change this work
has no reason to make — and `RefundRules` states the code for the new path only.

### 6.4 VAT, promotion and statutory recalculation

The order's charged snapshot (`orders.frozen_calculation_snapshot_id`) is untouched.

**The chain.** The *previous remainder* is the `resulting_snapshot_id` of the most recent `REQUESTED`, `PENDING` or
`SUCCEEDED` refund of this payment, or the order's charged snapshot when there is none. A `FAILED` refund's
snapshot is skipped (§3.3, D13). Likewise `c(line)`, the cumulative refunded quantity of a line *including this
refund*, counts `order_refund_lines` of non-`FAILED` refunds only, and `c_before(line)` is the same count
excluding this refund.

**`RefundCalculator` neither re-derives nor re-reads which lines a statutory discount may touch** (D44). It
rebuilds the order's priced facts — the same `lines`, `applications` and `adjustments`
`StatutoryDiscountService.selectionFacts` builds at checkout from `order_items`, `order_promotion_applications`
and `order_promotion_adjustments` — **scaled to the remaining quantities**, and hands them to
`BestEligibleDiscountSelector.candidates(...)` together with the classification computed **once, from the unscaled
facts**. The scaling is the only new arithmetic:

| `SelectionFacts` field | Remaining value |
|---|---|
| `position`, `taxTreatment`, `statutoryDiscountEligible`, `promotionRewardLine` (`source = 'PROMOTION_REWARD'`), `bundleLine` (`bundle_instance_id is not null`) | copied unchanged |
| `SelectionAdjustment.discountCentavos` for an adjustment of `A` on a line with quantity `q` | `A - allocate(A, c, q)`, then clamped per line (below) |
| `SelectionLine.lineTotalCentavos` (`L`) | `(L / q) × (q - c)` |
| `SelectionLine.merchantDiscountCentavos` | the sum of that line's scaled adjustments after the clamp, which keeps the invariant that a line's merchant discount is what the adjustments on it took off |
| `SelectionApplication.discountCentavos` | the sum of that application's scaled adjustments across all lines, after the clamp |
| `claimType` | copied from the charged snapshot's claim, and null for an order that has none |

**`allocate` is exact `long` arithmetic, not a rational.** For a numerator `n` and a denominator `d > 0`,

```java
/** round_half_up(x * n / d) in long arithmetic: no BigDecimal, no double, no rounding mode to get wrong. */
static long allocate(long x, long n, long d) {
    return Math.addExact(Math.multiplyExact(Math.multiplyExact(2L, x), n), d) / Math.multiplyExact(2L, d);
}
```

so a line's cumulative share is `allocate(A, c, q)` and an amount-mode component's share is
`allocate(x, a, prev.payable)` (below).

**The operand bound is the order total, and it needs two explicit guards rather than an argument.** The order
total is capped by `products_price_valid` (`V3__catalog.sql:69`, at most 10⁸ centavos a unit),
`modifier_options_delta_valid` (`V3__catalog.sql:116`, at most 10⁸ centavos an option) times
`OrderRules.MAX_OPTIONS_PER_LINE` (100), `OrderRules.MAX_QUANTITY` (99) and `OrderRules.MAX_LINES` (50), which
together put the ceiling at about `5 × 10¹³` centavos — `PricedOrder`'s own documented invariant
(`PricedOrder.java:9-11`) counts the modifier deltas into a line total, so a bound that omits them understates it
by two orders of magnitude. `OrderCentavos` itself carries only `minimum: 0` (`quickdish.yaml:5295-5299`) and its
description says plainly that an order total can exceed a single price, so there is no 10⁸ ceiling on a total
anywhere in the repo.

**`allocate`'s two operands are not both payable-sized, which is why one guard is not enough.** `share(x)`
multiplies a payable-sized `a` by a **gross**-sized `x` (`prev.merchant`, `prev.vat_exempt` and `prev.discount`
are all bounded by the gross, not the payable), and the per-line rule `allocate(A, cumG_i, G)` does the same —
a payable-sized `A` times a gross-sized `cumG_i`. So the arithmetic is inside `long` only when **both** the charged
payable and the charged gross are bounded. A promotion may discount up to 100%
(`promotion_revisions_percentage_valid`, `V17__merchant_promotions.sql:69-70`), so neither bound implies the
other: an order with a `10¹⁰`-centavo gross and a 95.4% campaign has a payable of only `4.6 × 10⁸` and would pass
a payable-only guard while `2 × payable × gross` overflows.

So the refund path refuses the order before it computes anything, on **two** bounds. `RefundRules` refuses a
refund (and the money leg of a cancel) on an order whose charged snapshot has `payable_centavos` above
`quickdish.refund.max-order-payable` **or** `gross_centavos` above `quickdish.refund.max-order-gross` (both
default `2_000_000_000` centavos, ₱20,000,000) with `409 refund-order-too-large` (§5.4), logged at `ERROR` with
the order number so an operator sees it, and classified as a **money gate** so a cancel still stops the cook
(D47). Two bounds of `2 × 10⁹` give `2 × payable × gross ≤ 8 × 10¹⁸ < Long.MAX_VALUE`, which is the property
`allocate` needs; `multiplyExact` is then only a backstop for a future bound change, which is the role it can
actually hold. `RefundProperties` validates at startup that both values are positive and at most `2_000_000_000`,
so neither guard can be configured above the limit it exists to enforce, and the contract's own
`amountCentavos.maximum` equals `max-order-payable`'s default so the two cannot drift.

The unit amount `L / q` is exact because `PricedOrder.PricedLine` is built as `quantity × (unit price + chosen
option deltas)` at checkout, which is that record's documented invariant.
`order_items_line_total_valid` is **not** the basis and proves nothing here: it is
`check (line_total_centavos >= quantity * unit_price_centavos)`, an inequality, deliberately, because modifier
deltas push the line total above the base, and an inequality cannot establish divisibility. The real guard is
therefore in code: the calculator asserts the division is exact and raises an internal error if a legacy row
disagrees, which §6.9's calculator-assertion row covers. Allocating from the **cumulative** quantity rather than
per refund is what makes the allocation monotone, exact at both ends (`c = 0` gives `0`, `c = q` gives `A`) and
free of drift however the refunds were split; this refund's own share of any `A` is
`allocate(A, c, q) - allocate(A, c_before, q)`.

**The money a refund writes per line, in both modes.** `order_refund_lines.gross_centavos` and `amount_centavos`
are defined once, here, for `FULL`, `LINES` and the lines of a cancel alike. For the lines this refund covers,
numbered `1..k` in `order_items.position` order, let `G_i` be the line's refunded gross and `G` their sum:

```
G_i   = (L_i / q_i) × quantity_i            # quantity_i is this refund's own units of that line
G     = G_1 + … + G_k
gross_centavos(i)  = G_i
amount_centavos(i) = allocate(A, cumG_i, G) − allocate(A, cumG_(i−1), G)      # cumG_i = G_1 + … + G_i
```

where `A` is the refund's own `amount_centavos` and `cumG_0 = 0`. Because the per-line amounts are **differences of
one cumulative allocation**, they sum to `A` exactly — `allocate(A, G, G) = A` and `allocate(A, 0, G) = 0` — so the
property §9.1 relies on is a consequence of the formula rather than a hope about rounding. Allocating each line
independently would not have that property and is the mistake this paragraph exists to prevent. `G = 0`, where
every refunded line is worth nothing (a free reward line), is D37's zero-amount void: `A` is zero, every line
amount is zero, and no division by `G` is performed.

`amount_centavos` is the only per-line number that has to sum to anything, and `gross_centavos` deliberately does
not. A line's `gross_centavos` is the catalog gross of the units taken back, which equals the refund's own
`gross_centavos` in line mode but is **larger** than it on a `FULL` refund that follows an `AMOUNT` refund: the
earlier amount refund reduced the order's remaining gross without taking any unit off any line, so the lines still
carry their full catalog value while the money left to return is smaller. That is why the staff screen shows
`amount_centavos` per line as the money and `gross_centavos` only in the tooltip that explains it (§9.1), and why
no constraint ties the line grosses to the refund's gross.

**A line carrying several adjustments is clamped.** `selectionFacts` aggregates adjustments per
*(application, line position)*, so one line can carry `k` of them, each rounded on its own. The roundings can keep
more than the line does: with `q = 3`, `c = 1` and three applications of 100 centavos each on a 300-centavo line,
the scaled discounts are `3 × (100 − 33) = 201` against a scaled line total of 200, which would make the line's net
`−1` and surface as a `500` from inside `StatutoryCalculation`. So the scaled adjustments of one line are clamped
so that their sum never exceeds that line's scaled total, with the surplus taken off the **largest** scaled
adjustment first and ties broken by `applicationId` order, which makes the clamp deterministic. The surplus is
asserted to be at most `k / 2` centavos — each adjustment's rounding residual is under half a centavo — and
anything larger is a calculator bug and an internal error.

**The classification is frozen** (D44). `classification(facts)` is computed from the `c = 0` facts the self-check
already builds, and that one `Classification` value is passed into every scaled evaluation:

```java
/** Which lines the statutory benefit may reach, and which comparable applications it forgoes. Pure. */
public Classification classification(SelectionFacts facts);

/** Both candidates for one input, evaluated under a classification the caller fixes. Pure. */
public Candidates candidates(SelectionFacts facts, StatutoryClaimType claimType, Classification classification);

public record Classification(Set<Integer> eligiblePositions, Set<UUID> supersededApplicationIds,
        long supersededDiscountCentavos, int excludedRewardLineCount) { }
public record Candidates(StatutoryCalculation merchant, StatutoryCalculation statutory,
        long statutoryBenefitCentavos, long keptMerchantDiscountCentavos) { }
// select(input): SelectionFacts f = new SelectionFacts(input.lines(), input.applications(), input.adjustments());
//                return decide(..., candidates(f, input.claimType(), classification(f)));
// SelectionInput gains no accessor and no field: select(...) wraps its own three lists (§6.1).
```

`Classification` carries the superseded discount total as well as the ids because `DiscountSelection` reports both
(`merchantDiscountForgoneCentavos`), so `select(...)` still has everything it had and the split stays a refactor.
The refund path uses only the sets and the positions: it writes no selection row.

**Which values come from the classification, and which are recomputed — the division of labour is the whole of
D44's correctness.** `candidates(facts, claimType, classification)` recomputes `footprints(facts)`,
`retainedByLine` and `keptByLine` from its **`facts` argument** on every call. It takes from `classification` only
the frozen sets and counts: `eligiblePositions` is used in place of calling `classify(...)` again, and the
comparable applications are partitioned by membership of `supersededApplicationIds` instead of by re-measuring
each one's eligible footprint, so `keptByLine` is the **scaled** footprint of the comparable applications the
charged selection kept. `supersededDiscountCentavos` and `excludedRewardLineCount` are carried for `select(...)`'s
own return value and never enter the arithmetic. **No amount is ever taken from `classification`.**

That split is not a stylistic preference; reading it the other way builds a negative line gross on an ordinary
order. `statutoryCandidate(...)` prices each line as
`lineTotalCentavos − (retainedByLine[position] + keptByLine[position])`
(`BestEligibleDiscountSelector.java:166-175`), and both maps are amounts. Take a VATable, statutory-eligible ₱3.00
line and a non-eligible ₱1.00 line, one comparable 10% application whose only adjustment is `{non-eligible line:
10}`, and a verified Senior claim. That application's eligible footprint is zero, so `dropped(...)` keeps it and
`keptByLine = {non-eligible line: 10}`. Refund the non-eligible line in full and its scaled line total is 0; a
frozen `keptByLine` would still say 10, so `Math.subtractExact(0, 10)` hands `StatutoryCalculation` a line gross
of `−10` — an internal error on an unremarkable order. Recomputing `keptByLine` from the scaled facts over the
frozen superseded-id set gives 0 and the right answer, while the *partition* stays exactly as the sale decided it,
which is what the counter-example below needs. The frozen half is the partition; the recomputed half is every
peso.

**A fully refunded line keeps its classification while contributing zero gross and zero discount.** That is the
whole point, and it is not a detail: `dropped` calls an application superseded when its footprint over the
*current* eligible set is positive, so scaling an eligible line to zero would flip that application back to kept
and hand the diner, in the refund, a merchant discount that was forgone at checkout on lines they are keeping.
Worked counter-example, which is in `RefundCalculatorTest`: a ₱1.00 beer that is not statutory-eligible and a
₱2.00 adobo that is, one automatic 10% application with adjustments `{beer: 10, adobo: 20}`, a verified Senior
claim with the statutory option selected, so the application is superseded and the charged snapshot is gross 300,
merchant 0, eligible gross 200, eligible base 179, VAT-exempt 21, statutory 36, payable 243. Refunding the adobo in
full, **with the classification frozen**, gives a remainder of gross 100, merchant 0, VAT-exempt 0, statutory 0,
payable 100, so the refund is gross 200, merchant 0, VAT-exempt 21, statutory 36, amount 143 — exactly what the
diner paid for that dish (`200 − 21 − 36`). Recomputing the classification on the scaled facts would instead make
the application kept, giving a remainder with merchant 10 and payable 90: a refund of 153 against the 143 the diner
paid, and a merchant component of `0 − 10 = −10` that `order_refunds_amounts_non_negative` refuses outright. The
error is the forgone discount on the retained lines, so it scales with the bill, not with the rounding.

The remainder is then the candidate named by the stored `order_discount_selections.selected_option` (`MERCHANT` or
`STATUTORY`), never a fresh decision: the choice was made and audited at checkout and a refund may not revisit it
(D22). An order whose snapshot carries a `claim_id` but for which `StatutoryDiscountService.storedSelection`
returns null — which no current path produces, but which the reader should not have to guess about — is refused
rather than guessed at, because the only honest statement is that we cannot tell which of two lawful prices the
diner was charged. The refusal is `409 refund-calculation-unavailable` (§5.4) with an `ERROR` log naming the order
number (§6.9). It has its own code and is raised from `discount`: `recordRefundRemainder` declares
`@throws ApiProblemException` for it, so the refusal travels as a `409` rather than becoming an
`IllegalStateException` and a `500`, and it is not folded into `refund-unavailable`, which §5.4 defines for a
payment-side cause and would otherwise render one `type` for two unrelated problems. It is deliberately **not** one
of §3.3's ten eligibility rules either: the rules are facts about the order and the payment that are checked before
anything is computed, while this is the calculation itself reporting that it cannot proceed. The D45 self-check
would catch the same order a moment later; refusing on the missing row names the cause instead of the symptom.

**An order with no statutory claim is scaled the same way and priced by the no-claim path.** `SelectionInput`
requires a non-null `claimStatus` and its own Javadoc says `claimType` is "null only on the no-claim path, which
never reaches the selector", so a no-claim order cannot be represented as a `SelectionInput` at all — which is why
`candidates(...)` takes `SelectionFacts` and a nullable `StatutoryClaimType` rather than a `SelectionInput`
(§6.1). For such an order the remainder is `candidates(scaledFacts, null, charged).merchant()`, and that is not an
approximation of how the order was charged: `merchantCandidate(...)` builds
`StatutoryCalculationInput` lines of `lineTotal − merchantDiscount` with a null claim type and then
`withMerchantDiscount(...)`, which is exactly what `StatutoryDiscountService.createRegularSnapshot` did at
checkout (`calculator.calculate(input(null, priced, merchant)).withMerchantDiscount(...)`). A null claim type
yields eligible gross 0, VAT-exempt 0, discount 0 and `payable = gross − merchant`, so the two agree by
construction, and D45's self-check proves it per order rather than by this argument. `SelectionInput` itself is
built only for a claimed order, as it always was.

One consequence of freezing the classification is worth naming, because the earlier draft claimed the opposite: a
line a retained campaign discounted stays promotion-locked even after it is fully refunded. Its gross and its
discount are both zero, so it contributes nothing to any amount, and `excludedRewardLineCount` no longer moves
either — which is also tidier, because no `order_discount_selections` row is written for a remainder snapshot and
that field has nowhere to go.

**The self-check (D45).** Before anything else, the calculator evaluates the remainder for `c = 0` on every line
and compares it to the charged snapshot, column by column, for the five money components and `eligible_gross`,
`eligible_base` and `non_eligible`. A mismatch means the stored rows — or the policy constants in this build — no
longer reproduce what the diner was charged, so the telescoping property D7 rests on does not hold for this order:
it raises an internal error, which is a `500` with the generic detail, an `ERROR` log naming the order number and
the component that disagreed, no refund row and no provider call. That check is also what makes copying
`calculation_version` and `policy_version` onto the remainder row truthful rather than decorative: if
`StatutoryPolicy` or `StatutoryDiscountCalculator` had moved since the sale, the reproduction would fail and no row
would be written at all, so a row that *is* written was produced by the arithmetic its copied labels name.

**And the refund's own components are bounded.** After the remainder is computed, each of the five components of
the refund (`gross`, `merchant`, `vatExempt`, `statutory`, `amount`) is asserted to be `>= 0` and `<=` the
previous snapshot's same component before anything is written, together with the two identities the remainder row
itself must satisfy (`vat_exempt = eligible_gross - eligible_base` and `eligible_base >= 0`, below). These are the invariants the frozen classification
establishes; asserting them makes any future regression in the scaling a loud refusal instead of a negative number
the database rejects as a `500` (D45).

**The remainder snapshot, column by column.** A `REFUND_REMAINDER` row is an ordinary `calculation_snapshots` row
and must satisfy all of V15's and V18's constraints, including the two that reference the *generated*
`post_promotion_gross_centavos` column. Every column, for both modes:

| Column | Line mode | Amount mode (`share(x) = allocate(x, a, prev.payable)`) |
|---|---|---|
| `id` | a new UUID | a new UUID |
| `restaurant_id`, `order_id` | the order's | the order's |
| `kind` | `REFUND_REMAINDER` | `REFUND_REMAINDER` |
| `calculation_version`, `policy_version` | copied from `prev`, which the D45 self-check proves truthful | the same |
| `claim_id`, `claim_type`, `claim_status` | copied from `prev` | copied from `prev` |
| `provisional` | `false` | `false` |
| `promotion_policy_version` | copied from `prev` whenever the remaining `merchant_discount_centavos` is non-zero, and copied anyway when `prev` has one (it costs nothing and keeps the chain readable) | same |
| `gross_centavos` | from the recomputation | `prev.gross - grossΔ` |
| `merchant_discount_centavos` | from the recomputation | `prev.merchant - merchantΔ` |
| `vat_exempt_centavos` | from the recomputation | `prev.vat_exempt - vatΔ` |
| `discount_centavos` | from the recomputation | `prev.discount - statutoryΔ`, deliberately **not** re-derived as 20% of the new base (below) |
| `eligible_gross_centavos` | from the recomputation | `prev.eligible_gross - share(prev.eligible_gross)`, then clamped down to `gross - merchant` if it exceeds it |
| `eligible_base_centavos` | from the recomputation | `eligible_gross - (prev.vat_exempt - vatΔ)` — this row's own `eligible_gross` minus this row's own `vat_exempt`, **derived last and never prorated** (below) |
| `non_eligible_centavos` | `(gross - merchant) - eligible_gross`, **derived last and never prorated** | the same derivation |
| `payable_centavos` | from the recomputation | `prev.payable - a` |
| `created_at` | now | now |

**A `FULL` refund has no column of its own because it needs none.** It is passed as
`amountCentavos = prev.payable`, which the amount mode's `a == prev.payable` branch takes exactly, with no
rounding anywhere, so every money column of the remainder is zero and the refund's own components are `prev`
itself; `remaining` is null. The line mode would reach the same all-zero row (every remaining quantity is zero, so
the calculator recomputes zero), but routing `FULL` through the amount branch means one code path and no
dependence on that coincidence. This is also why D9 can say `FULL` establishes no mode: it is expressed in the
amount mode's arithmetic but asserts nothing about which units were taken.

Deriving `non_eligible_centavos` last, from the other two numbers rather than by proration, is what makes
`calculation_snapshots_non_eligible_reconciles` hold: that constraint compares it to
`post_promotion_gross_centavos - eligible_gross_centavos`, and `post_promotion_gross_centavos` is generated as
`gross_centavos - merchant_discount_centavos`, so writing the same expression is the only value that can satisfy
it. Clamping `eligible_gross` rather than `non_eligible` is what makes
`calculation_snapshots_eligible_within_post_promotion_gross` hold while keeping `non_eligible` non-negative. The
clamp is asserted to move by at most one centavo; more than that is a calculator bug and an internal error. In line
mode none of this needs clamping, because the recomputation produces a self-consistent snapshot by construction —
it is the same calculator that produced the charged one.

**`eligible_base` is derived for the same reason, and that keeps two statutory identities true that no constraint
covers.** `StatutoryDiscountCalculator` computes `eligible_base = vatable_base + eligible_not_vatable_gross` and
`vat_exempt = eligible_vatable_gross − vatable_base`, and `eligible_gross` is the sum of both eligible parts, so
every `CHARGE` row satisfies **`vat_exempt = eligible_gross − eligible_base`** exactly; and `discount` is
`round_half_up(20% × eligible_base)` beside it. Neither identity is a check constraint, so neither is visible to
the database, and prorating `vat_exempt`, `eligible_gross` and `eligible_base` with three independent half-up
roundings would break the first of them by a centavo or two — a remainder row stating a VAT-exempt amount that is
not the gap between its own two bases. Amount mode therefore prorates **two** of the three (`vatΔ` and
`eligible_gross`) and derives the third from them, which makes the identity hold by construction, exactly as
deriving `non_eligible` last makes the generated-column constraint hold. Line mode is immune because the calculator
produces the whole row.

`discount_centavos` is the one number deliberately left *not* re-derived: it stays `prev.discount − statutoryΔ`,
even though `round_half_up(20% × eligible_base)` may differ from it by a centavo. Re-deriving it would break
D7 — the refund's own statutory component is `prev.discount − remainder.discount`, and successive differences only
telescope to the charged statutory total if each remainder's discount is the previous one minus what went back.
Keeping the subtraction keeps the refunds reconcilable; re-deriving would keep one row internally prettier and make
the chain unexplainable. An amount-mode remainder is, in other words, an exact record of what is still owed, not a
re-pricing of a smaller order; a line-mode remainder is both, because the calculator produced it.

D45's bounds check therefore asserts two more things on every written remainder row, in both modes:
`vat_exempt = eligible_gross − eligible_base` and `eligible_base >= 0`. Both are one line each and both are a
calculator bug if they fail, so they raise the same internal error (a `500`, logged, no row, no provider call).

**Amount mode.** The staff member names an amount `a` with `0 < a <= refundable` and `a >= 100` (D41). With `prev`
the previous remainder, every share is the same exact `long` helper as the line mode —
`share(x) = allocate(x, a, prev.payable)`, which is `round_half_up(x × a / prev.payable)` with no rational type:

- `merchantΔ = share(prev.merchant)`, `vatΔ = share(prev.vat_exempt)`, `statutoryΔ = share(prev.discount)`;
- `grossΔ = a + merchantΔ + vatΔ + statutoryΔ`, which makes the refund row's identity
  (`order_refunds_components_reconcile`) exact by construction;
- the remainder's money columns are `prev` minus each delta, which satisfies
  `calculation_snapshots_payable_reconciles` because the same identity holds on both sides;
- `a == prev.payable` is handled as a full refund: every component is taken exactly, with no rounding at all;
- the calculator asserts `grossΔ <= prev.gross`, each delta within its component, and every resulting column
  non-negative, and raises an internal error (a `500`, logged, no refund row) if an assertion fails, because that
  would mean the calculator is wrong rather than the input.

In both modes the refund's own components are the previous snapshot minus the remainder, component by component,
and the refund's amount is the payable difference.

**The seam between `payment` and `discount`.** `payment` owns `order_refunds` and `order_refund_lines`, so it owns
`c(line)` and the chain head; `discount` owns the snapshot, the calculator and the selector. One method joins them,
and nothing crosses in the other direction — the discount module reads no table of `payment`'s:

```java
/**
 * Prices what this order still owes after one refund, writes it as a REFUND_REMAINDER snapshot of the order, and
 * returns it together with the refund's own components. Runs in the caller's transaction (MANDATORY), writes no
 * order_discount_selections row and never moves orders.frozen_/current_calculation_snapshot_id.
 *
 * @param previousSnapshotId the chain head: the resulting_snapshot_id of the newest REQUESTED, PENDING or
 *        SUCCEEDED refund of this payment, or the order's frozen snapshot when it has none
 * @param remaining units left per order_items.id after this refund, every line of the order present (line mode);
 *        null in amount mode and for a FULL refund
 * @param amountCentavos the staff-named amount (amount mode); null in line mode. A FULL refund passes
 *        prev.payable here, which the a == prev.payable branch takes exactly, so the remainder is all zeros
 * @throws ApiProblemException 409 refund-calculation-unavailable when the order's stored discount selection is
 *         missing, so the charged price cannot be reproduced and an operator has to look at it
 * @throws IllegalStateException when the D45 self-check, a component bound or a remainder identity fails: a 500,
 *         no row, no provider call
 */
@Transactional(propagation = Propagation.MANDATORY)
public RefundRemainder recordRefundRemainder(TenantId tenant, UUID orderId, UUID previousSnapshotId,
        Map<UUID, Integer> remaining, Long amountCentavos, Instant now);

/** The new snapshot, and the refund that the move from the previous one to it represents. */
public record RefundRemainder(UUID snapshotId, long amountCentavos, long grossCentavos,
        long merchantDiscountCentavos, long vatExemptCentavos, long statutoryDiscountCentavos) { }
```

`RefundService` computes `remaining` (`order_items.quantity - c(line)`, from its own rows) and reads the chain head
from `order_refunds`, then passes both. `remaining` is keyed by `order_items.id` because that is what a refund line
names; the calculator maps those ids to line positions through `orderFacts(tenant, orderId)`, the existing
`selectionFacts(...)` query widened to select `i.id` and `i.quantity` and to return both halves separately (§6.1):

```java
/** The facts one order was priced from, plus the stored line each position came from and how many units it sold. */
private OrderFacts orderFacts(TenantId tenant, UUID orderId);
record OrderFacts(SelectionFacts facts, PricedLineKeys keys) {
    record PricedLineKeys(Map<Integer, UUID> orderItemIdByPosition, Map<Integer, Integer> quantityByPosition) { }
}
```

The claimed checkout path keeps calling `selectionFacts(tenant, orderId, claimType, claimStatus, preference)`,
which is now one line over `orderFacts(...)` — it builds the `SelectionInput` from `facts()` and ignores `keys()`.
The refund path calls `orderFacts(...)` directly and uses both, so the no-claim case needs no `claimStatus` and the
quote path keeps its own constructor. Exactly one of `remaining` and `amountCentavos` may be non-null, asserted on
entry.

**Worked example 1: a plain order, one line refunded.** 2 × Pork sisig at ₱250.00 and 1 × Iced tea at ₱60.00. No
promotion, no claim. Charged: gross 56 000, payable 56 000. One sisig is sold out, so staff refund 1 × Pork sisig.
Remaining lines: sisig 25 000 and tea 6 000, so the remainder is gross 31 000, payable 31 000. The refund row:
gross 25 000, merchant 0, VAT-exempt 0, statutory 0, amount 25 000. The diner gets ₱250.00 back and the kitchen
ticket reads "2 × Pork sisig (1 cancelled)".

**Worked example 2: a verified Senior Citizen claim, one line refunded.** 2 × Chicken adobo at ₱200.00 and 1 ×
Soft drink at ₱50.00, all VATable and all statutory-eligible. Charged: gross 45 000; VATable base
`45 000 / 1.12 = 40 178.571…` rounds to 40 179; VAT-exempt 4 821; statutory discount `20% × 40 179 = 8 035.8`
rounds to 8 036; payable 32 143. Staff refund 1 × Chicken adobo. The remainder recomputes from 25 000: base 22 321,
VAT-exempt 2 679, statutory 4 464, payable 17 857. The refund row: gross 20 000, merchant 0, VAT-exempt
`4 821 − 2 679 = 2 142`, statutory `8 036 − 4 464 = 3 572`, amount `32 143 − 17 857 = 14 286`. The identity holds
(`20 000 − 2 142 − 3 572 = 14 286`), and the figure matches what that dish alone would have cost a senior
(`20 000 / 1.12 × 0.8 = 14 285.71…`). This is the brief's "VAT-exempt amounts and discount allocations prorated per
line" question answered by recomputation rather than proration, which is why the result is the per-line truth and
not an apportioned approximation.

**Worked example 3: a promotion, the merchant option granted, an amount refund.** 3 × Pancit at ₱150.00 with an
automatic 10% deal. Charged: gross 45 000, merchant 4 500, post-promotion gross 40 500, VAT-exempt 0, statutory 0,
payable 40 500 (the claimant's statutory option was the worse one, so it was not granted). Staff give ₱100.00 back
as goodwill: `f = 10 000 / 40 500`, `merchantΔ = round(1 111.11) = 1 111`, `vatΔ = 0`, `statutoryΔ = 0`,
`grossΔ = 11 111`. The remainder is gross 33 889, merchant 3 389, post-promotion gross 30 500, payable 30 500,
which is exactly `40 500 − 10 000`. No line is voided and the kitchen sees nothing.

**Worked example 4: two refunds never over-refund or drift.** Continuing example 2, the payment is 32 143 and
14 286 has gone back, so `refundable = 17 857`. The diner then cancels, which refunds the remaining 17 857 in full.
Total refunded 32 143, exactly the payment, which `payments_refund_within_amount` would have refused to exceed.

Now split it the other way, one adobo at a time and then the drink:

| Step | Remainder payable after it | Refund amount |
|---|---|---|
| charged (2 adobo + 1 drink) | 32 143 | — |
| refund adobo #1 | 17 857 | `32 143 - 17 857 = 14 286` |
| refund adobo #2 | 3 571 | `17 857 - 3 571 = 14 286` |
| cancel, refunding the remaining drink | 0 | `3 571 - 0 = 3 571` |

`14 286 + 14 286 + 3 571 = 32 143` — the payment exactly. The intermediate rows differ from the two-refund split;
the total cannot. The property is general: each refund is a difference between consecutive snapshots, so the
refunds plus the remaining payable telescope to the charged amount whatever the order and however the splitting was
done. Rounding can move at most one centavo between two adjacent refund rows and can never leave the sum.

**Worked example 5: a line refund below the provider minimum.** A "buy two coffees, get a biscuit free" campaign
left a biscuit line priced 5 000 with a merchant discount of 5 000, so its share of the payable is zero. Refunding
just the biscuit computes an amount of zero, which is a void: the units leave the ticket, the row is `SUCCEEDED`
with no provider id and PayMongo is never called (D37). Now take a different order where a 99% voucher left one
line worth 60 centavos of payable. Refunding that line alone computes 60, which is below PayMongo's minimum of 100,
so it is refused with `409 refund-below-provider-minimum` and the copy tells the administrator to refund more lines
or cancel the order (D41). Nothing is written and nothing is sent.

**The statutory claim itself is not re-decided** (D22), and a refund never changes `statutory_claims`,
`order_promotion_applications`, `order_promotion_adjustments`, `order_discount_selections` or `order_items`. No
`order_discount_selections` row is written for a remainder snapshot, because a refund does not re-choose between
the merchant and statutory options; readers already treat a snapshot with no selection as "no selection recorded"
(`StatutoryDiscountService.storedSelection` returns null), and V23's agreement trigger fires only on insert into
that table.

### 6.5 Promotion capacity

| Event | What happens to the order's reservations |
|---|---|
| unpaid cancel (a payment row that is `CREATING` or `PENDING`) | every `RESERVED` hold becomes `RELEASED` with reason `CANCELLED`, and `reserved_*` falls (D21) |
| cancel of a zero-pay order (no payment row) | every `REDEEMED` row becomes `REVERSED` with reason `REFUNDED`, exactly as a full refund does, because `ZeroPayOrderRelease` redeemed them. This is why the cancel takes the paid flow (§3.3 rule 4, §6.3): the unpaid flow's `release(...)` touches only `RESERVED` rows and would leave the redemption consumed for ever |
| full refund (with or without a cancel) | every `REDEEMED` row becomes `REVERSED` with reason `REFUNDED`. The row leaves the `redeemed_*` filter and enters `reversed_*`, so `redeemed_*` falls by the reversal and the unchanged limit check (`reserved + redeemed < maximum`) admits one more order. `reversed_*` is a reporting counter and is **not** subtracted anywhere (D19) |
| partial refund | nothing (D19) |
| a refund that later `FAILED` | nothing is put back: the reversal already happened and the capacity is free, which is the safe direction (a campaign may admit one more order, never one fewer) |

**What `reverse` writes.** `PromotionReservationService.reverse(tenant, orderId, now)` walks the order's holds in
promotion-id order (the existing `heldBy(...)`, which is what keeps every caller locking campaigns in the same
order), and for each row that is `REDEEMED`:

1. takes `lockCounters(tenant, promotionId)`, exactly as `redeem` and `releaseApplications` do;
2. moves the row to `REVERSED` with `release_reason = 'REFUNDED'` — **without touching `settled_at`** (D48), so
   this is its own `update` rather than a call to the shared `settle(...)`, which rewrites that column. Like
   `settle(...)` it is conditional on the row still being `REDEEMED` and returns false when another transaction got
   there first, in which case the counters are left alone;
3. moves the counters by `(0, 0, -redemptions, -discountCentavos, +redemptions, +discountCentavos)`.

`moveCapacity` therefore takes two more deltas — `reversedRedemptions` and `reversedDiscountCentavos` — and adds
two `set` clauses; every existing call passes `0, 0` for them. Moving the counters in the same transaction as the
rows is not optional: V27's replaced reconciliation trigger proves all six counters against the rows at commit, so
a row that moved without its counters rolls the transaction back. The net effect on capacity is that
`redeemed_*` falls and `reversed_*` rises by the same amount, which is why the unchanged
`reserved + redeemed < maximum` rule admits exactly one more order per reversal and no more (D19).

`PromotionAnalyticsService` changes in exactly one line of SQL — its `ATTRIBUTED` CTE filters
`r.state in ('REDEEMED', 'REVERSED')` instead of `r.state = 'REDEEMED'` (`PromotionAnalyticsService.java:82`) —
and that line costs a second change in the migration: the partial index V22 built for this predicate has to be
swapped for one that admits both states, or the planner cannot use it and the report loses its `settled_at` index
(§4.1 statement 8). The two go together and neither is correct alone. Leaving the filter alone would have dropped
every fully refunded order out of its campaign's paid orders, catalog gross, promotion discount, post-promotion
sales and statutory totals — the opposite of what this section used to claim. With the widened filter and a
`settled_at` that a reversal does not move, a campaign's report keeps describing what the deal sold, including the
one order that was later annulled. Netting refunds off revenue is a different question and belongs to the sales
report (gap #14, §12), which has every component it needs on `order_refunds`.

### 6.6 Concurrency and idempotency

| Race | What stops it |
|---|---|
| a double-tapped confirm button, refund | `order_refunds_client_request_key`; the second request returns the first refund with `200` |
| a double-tapped confirm button, cancel | `order_staff_actions_client_request_key`; the second request returns that action's order with `200`, or `202` when a money leg is still open. It is a separate key because three of a cancel's four shapes write no refund row (§6.3) |
| two administrators refunding at once | the payment row lock in transaction A serialises them, the refundable amount is read under it, and `payments_refund_within_amount` is the backstop if a future path forgets the lock. The loser also meets rule 7: the winner's refund is `REQUESTED`, so the loser gets `409 refund-in-progress` (D40) |
| a second refund while the first is still with the provider | rule 7 again, now across requests minutes apart: PayMongo itself refuses a refund of a payment that has one `processing` (§7), so QuickDish refuses first and no row is created |
| a refund and a kitchen transition at once | the order row lock plus `expectedVersion`; the loser gets `409 order-changed` or the existing `409` from the kitchen path |
| a cancel and a paid webhook at once | the webhook holds the payment lock first and releases the order; the cancel then sees `PAID` and answers `409 order-already-paid`. The reverse order is impossible by D14 |
| a lost provider answer (timeout) | the row stays `REQUESTED` with a lease; the reconciliation pass lists the payment's refunds and settles from what the provider actually holds (D17) |
| a repeated refund webhook | `payment_webhook_events_event_key` plus the refund row's forward-only status: a second `payment.refunded` for a `SUCCEEDED` refund settles as `REFUND_ALREADY_SETTLED` |
| two workers on one event | `claimNextDue` with `FOR UPDATE SKIP LOCKED`, unchanged |
| two reconciliation passes on one refund | the lease (`lease_expires_at`) plus `FOR UPDATE SKIP LOCKED` on the lease query |
| a deadlock between settlement and refund | one global lock order over all three resources: refund row, then payment, then order (D14). Transaction A inserts its refund row and so starts at the payment; transaction B, `RefundSettlement` and the reconciliation pass take the refund row first and the payment second, and none of them locks the order |

### 6.7 Webhook handling

`PayMongoEvent` gains four fields (`refundId`, `refundStatus`, `refundAmountCentavos`, `refundPaymentId`), parsed
with the same discipline as today: lenient about what is missing, strict about the format of what it keeps
(`(rf|ref)_[A-Za-z0-9_]{8,100}`, **`pending|processing|succeeded|failed`**, a positive integral amount, `pay_...`).
All four documented statuses are in the allowlist, and `processing` in particular is **not** optional: it is the
status a QR Ph refund sits in for up to three days (§7.3, §7.9, D42), so dropping it would store
`refund_status = null`, settle the most common QR Ph event as `MALFORMED_EVENT` and leave an operator a `FAILED`
inbox row for a refund that is behaving exactly as documented. `RefundSettlement` maps both waiting values,
`pending` and `processing`, to the outcome `REFUND_STILL_PENDING` and leaves our row `PENDING` (D6). Two more
types are acted on, `payment.refunded` and `payment.refund.updated`; everything else is still acknowledged and
ignored.

`PaymentWebhookInboxService` keeps its order of work exactly as it is, and its post-verification consistency check
gains a refund form rather than losing its meaning. Today the service refuses to store an event unless
`event.eventId() != null && sessionId.equals(event.sessionId())` — the check that the identifier it used for the
pre-verification candidate lookup is the identifier the *signed* body names, which is what stops an unverified
lookup key from being written beside a verified body. A refund event carries no checkout session, so that
comparison cannot serve the two new types and something has to replace it. For `payment.refunded` and
`payment.refund.updated` the stored event requires a non-null `eventId` **and** that the body's refund identifier
agrees with the one the candidate lookup was made with: `refundPaymentId` when the lookup went through
`findByProviderPaymentId`, `refundId` when it went through `findByProviderRefundId`. Anything else is
acknowledged and ignored exactly as today, with no row written and one identical `401` or `200` as the existing
code decides — the branch is a comparison, not a new failure mode. The rule is one `switch` on the stored type
beside the existing line, and `PayMongoEventTest` and `RefundWebhookIT` cover both agreements and both
disagreements.

The one other change is the pre-verification lookup: `WebhookCandidateLocator` gains
`findByProviderPaymentId(provider, environment, paymentId)`, which the service uses
when the body names no checkout session but does name a refund's payment, and
`findByProviderRefundId(provider, environment, refundId)` as a second
try for a body that names only a refund we already know. Both take the provider, like the existing
`find(provider, environment, providerSessionId)` — without it neither lookup is single-valued by the key it cites,
and the fake gateway writes `pay_fake_…` ids into the same column (§8). Both return only `(tenant, paymentId)`,
both are single-valued by a unique key (the new `payments_provider_payment_key` and
`order_refunds_provider_refund_key`),
and nothing from the request is stored, changed or logged before the signature has been verified with that
restaurant's own secret. Every failure is still one identical `401`.

`PaymentWebhookWorker` dispatches a claimed row by its stored `event_type`: `checkout_session.payment.paid` to
`PaymentSettlement` (untouched), `payment.refunded` and `payment.refund.updated` to `RefundSettlement`. Outcomes:

| Code | Processed? | Meaning |
|---|---|---|
| `REFUND_SUCCEEDED`, `REFUND_FAILED` | yes | our row moved to its terminal state and the payment counters moved with it |
| `REFUND_STILL_PENDING` | yes | the event says `pending`; nothing to do |
| `REFUND_ALREADY_SETTLED` | yes | a repeat of an event we have acted on |
| `REFUND_UNTRACKED` | yes | a refund QuickDish never created, which is a refund made in PayMongo's own dashboard. No refund row is invented (it would have no actor and no reason); the payment is noted as described below, with a `WARN` line and a counter, and the Payments screen says "refunded outside QuickDish". The counters cannot move with it — the deferred trigger proves them against `order_refunds` and would refuse a counter that disagrees — so from that moment the payment's `refundableCentavos` **overstates** what is left, which is why a payment noted `EXTERNAL_REFUND` stops accepting refunds altogether (below) |
| `REFUND_AMOUNT_MISMATCH`, `PAYMENT_NOT_FOUND`, `ENVIRONMENT_NOT_ACTIVE`, `MALFORMED_EVENT` | no | kept as `FAILED` for an operator, as today |

`REFUND_UNTRACKED` is deliberately a processed outcome: retrying it can never change the answer, and a growing
`FAILED` backlog of events about dashboard refunds would hide the ones that matter.

**Noting an untracked refund writes both reconciliation columns.** V8 enforces
`payments_reconciliation_consistent check ((reconciliation_code is null) = (reconciled_at is null))`, so the update
is `reconciliation_code = 'EXTERNAL_REFUND', reconciled_at = now`; writing the code alone would fail the
constraint. The column holds one value, and `EXTERNAL_REFUND` **overwrites** an earlier `STALE_UNPAID` or
`ABANDONED_CREATING`: a refund made outside the product is the more actionable fact, and nothing is lost because a
`PAID` payment is not a candidate for either of the other two passes — `PaymentReconciliationJob`'s stale pass
looks at unpaid sessions and its abandoned pass at `CREATING` rows, so a payment that can carry `EXTERNAL_REFUND`
could only have been noted before it was paid. The job's own "note a payment once" scans are unaffected: they
filter on status, not on the code.

**And a payment noted `EXTERNAL_REFUND` is closed to further refunds.** `RefundRules` refuses
`createOrderRefund` and the money leg of a cancel on such a payment with `409 refund-unavailable`, before the
gateway is reached, and §9.1 disables the refund actions with the sentence of §9.3. The reason is the gap D15 now
names: `refundableCentavos` is computed from counters that can only know QuickDish's own refunds, so after a ₱500
dashboard refund of a ₱1 000 payment the product still believes ₱1 000 is available. Offering it would promise a
staff member money that is not there and leave a `FAILED` row when PayMongo answers `parameter_above_maximum` — a
refusal that is correct but arrives after the administrator was told the refund was possible. Refusing first is
the honest version of the same answer, and resolving it is an operator's job with the dashboard open (§12).

### 6.8 The safety net

`RefundReconciliationJob` runs on its own timer (`quickdish.refund.reconciliation.interval`, default 2 minutes,
initial delay 1 minute), never throws out of its scheduled method, and is bounded by a batch size. Each pass:

1. leases up to `batchSize` refunds that are `REQUESTED` with `next_attempt_at <= now` and no live lease — which
   is why transaction A writes `next_attempt_at` on insert rather than leaving it null: in Postgres
   `null <= now()` is unknown, so a row whose transaction B never ran would otherwise be invisible to this query
   for ever, and it is exactly the row the pass exists for (§6.3) — or
   `PENDING` and older than `pending-stale-after` (default 24 hours, or 4 days for a refund carrying a claim link,
   because the diner has three of them to use it — D42), using `FOR UPDATE SKIP LOCKED` exactly like the promotion
   expiry pass, and commits the lease before doing any network work. A `PENDING` row may carry a lease because
   `order_refunds_lease_only_while_unsettled` admits both waiting states (§4.1); the earlier draft's constraint
   allowed it only on `REQUESTED`, which would have rolled this pass back on every stale `PENDING` refund — that
   is, on every QR Ph claim link, the rows the pass exists for. A terminal row never carries a lease, which
   transaction B and step 3 both clear;
2. for each, calls `listRefunds` for its payment with no transaction open. The listing is paged: PayMongo's default
   limit is 10 and the per-order cap is also 10, so the pass sets the limit explicitly and follows `after` until
   `has_more` is false (§7);
3. settles in a short transaction. A listed refund is matched to our row by `metadata.quickdish_refund_id` first
   (D43), then by `provider_refund_id` when we already know it, and only then by amount — and an amount-only match
   is accepted only when exactly one listed refund of that amount is unaccounted for, because two ₱100 refunds of
   one payment are otherwise indistinguishable. A match decides the row. A `REQUESTED` row the provider does not
   know about at all is sent again (`attempt_count + 1`, exponential backoff from `initial-backoff`, capped at
   `max-backoff`), and after `max-attempts` (default 8) is kept as `FAILED` with `RETRIES_EXHAUSTED`. A refund the
   provider reports as `failed` is `FAILED` with the provider's own error code (§7), including the QR Ph case where
   the claim link expired unused;
4. updates the gauges: how many refunds are pending, how many are stuck past the stale window, how many failed.

A refund is never marked `FAILED` on our own clock. Even a claim link whose three days have passed waits for the
provider to say `failed`, because only PayMongo knows whether the diner reached the form in time.

It decides, unlike `PaymentReconciliationJob`, and D18 says why that lives in a separate class. It reads across
restaurants because it serves all of them, and every row it writes is addressed by its own restaurant id and id.

### 6.9 Error handling, operation by operation

| Operation and failure | Recoverable? | What the caller gets | Logged |
|---|---|---|---|
| cancel / refund, order of another restaurant or unknown | — | `404` with the same body as an unknown id | `DEBUG`, no ids |
| cancel / refund, stale `expectedVersion` | yes, reload | `409 order-changed` | nothing |
| cancel, status not cancellable | no | `409 order-not-cancellable` | nothing |
| cancel unpaid, provider says `ONGOING` or raises | yes, later | `409 order-payment-live`; nothing changed | `WARN` with kind and code only |
| cancel unpaid, provider says `PAID` | yes, refund instead | `409 order-already-paid` | `INFO` |
| refund, payment not `PAID` | yes, cancel instead | `409 order-not-paid` | nothing |
| refund, no provider payment id | no, needs an operator | `409 refund-unavailable` | `ERROR` with the masked payment id |
| refund, the payment was refunded outside QuickDish (`EXTERNAL_REFUND`) | no, needs an operator with the PayMongo dashboard | `409 refund-unavailable`; the gateway is never reached (§6.7) | `WARN` with the masked payment id |
| refund, the order's stored discount selection is missing | no, needs an operator | `409 refund-calculation-unavailable`, raised from `recordRefundRemainder`; nothing written, no provider call | `ERROR` with the order number |
| refund, window closed or method unsupported | no | `409 refund-window-closed` / `…-not-supported-for-method` | `INFO` with the method name |
| refund, amount above refundable | yes, with a smaller amount | `409 refund-exceeds-refundable` (the body states the refundable amount; it is the caller's own money, not another tenant's data) | nothing |
| refund / cancel money leg, the order's charged payable is above `max-order-payable` | no, needs an operator | `409 refund-order-too-large`; nothing computed, nothing written, no provider call. On a cancel it is a money gate, so the order is still cancelled and the amount is owed (D47) | `ERROR` with the order number and the payable |
| refund, unknown line or quantity too high | yes | `409 refund-line-unknown` (never echoing the id) | nothing |
| refund, mode conflict | no | `409 refund-mode-conflict` | nothing |
| refund, cap exhausted | yes, later | `429 refund-rate-limited` with `Retry-After` | `WARN` with the tenant's action count only |
| `createOrderRefund`, another refund of the payment is in flight | yes, later | `409 refund-in-progress` (D40) | nothing |
| `createOrderRefund`, computed amount is 1–99 centavos | yes, with more lines | `409 refund-below-provider-minimum` (D41) | nothing |
| `cancelStaffOrder`, a money gate refuses while the order is cancellable (a refund in flight, a 1–99 centavo residue) | yes: refund the rest once the blocker clears | `202` with the cancelled order, `refundableCentavos > 0` and no new refund in `refunds` (D47) | `INFO` with the gate's code and the owed amount |
| `cancelStaffOrder`, a money gate refuses for a provider-side or configuration fault (no `provider_payment_id`, inactive environment) | needs an operator | the same `202` | `ERROR` with the masked payment id; the order is cancelled and the money is owed |
| provider refuses (`REJECTED`) on `createOrderRefund` | no; create another refund | `409 refund-provider-rejected`; the row is `FAILED` with a stable `failure_code` mapped from the provider's error code (§7) | `WARN` with kind and code, never a provider body |
| provider refuses (`REJECTED`) on `cancelStaffOrder` | no; create another refund | `200` with the cancelled order; its `refunds` entry is `FAILED` with the code (D39) | `WARN` with kind and code |
| provider says the balance is too low (`available_balance_insufficient`) | yes, once the balance is replenished | `409 refund-provider-rejected` with its own `failure_code` and its own staff sentence; the row is `FAILED` | `WARN` with the code |
| provider unreachable or times out (`RETRYABLE`) | yes, automatically | `202` with the refund in `REQUESTED`, so the console says the refund is being confirmed (D38) | `WARN` with kind and code |
| provider answers something unsafe | yes, automatically | as above; nothing is written as a success | `WARN` `UNSAFE_RESPONSE` |
| transaction B cannot commit | yes, automatically | `202`; the row stays `REQUESTED` (transaction A committed it) and the pass finishes it | `ERROR` with the error class name only |
| refund webhook unverifiable | — | one identical `401` | `WARN` for a signature or timestamp failure, `DEBUG` otherwise |
| refund webhook about an unknown refund | — | `200 processed` (`REFUND_UNTRACKED`) | `WARN` plus a counter |
| reconciliation cannot reach the provider | yes, next pass | — | `WARN`, pass continues |
| calculator assertion fails | no; a bug | `500` with the generic detail, no refund row | `ERROR` with the order number and the assertion name |

A `RETRYABLE` provider failure deliberately answers `202` rather than `409` or `503`: the refund exists and is
committed, nothing is lost, the reconciliation pass will finish it, and the honest message to a staff member is "we
are confirming this with PayMongo", not "it failed" (D38).

### 6.10 Validation of every external input

| Input | Rule | On failure |
|---|---|---|
| `orderId` path segment | a UUID; the console's own route checks it too | Spring's `400`, then the shared `404` for an order the tenant does not have |
| `clientRequestId` | required, canonical UUID (the existing `CanonicalUuidDeserializer` and `ClientRequestId` schema) | `400` |
| `expectedVersion` | required, `int64`, `>= 0` | `400` |
| `reasonCode` | required, one of the seven enum values | `400` (an unknown value never reaches the service) |
| `note` | optional, 1–280 characters after trimming, no ISO control characters, required when `reasonCode` is `OTHER` | `400` naming the field, never echoing the value |
| `mode` | required, one of three | `400` |
| `amountCentavos` | required for `AMOUNT`, forbidden otherwise; integer at least `100`, so a staff member who types an amount below the provider minimum is corrected by the schema rather than by a `409` (zero is refused here too, so only a line void can be worth nothing). The schema's upper bound is the arithmetic ceiling of §6.4 (`2000000000`, the default of `quickdish.refund.max-order-payable`), not a money rule; the real upper bound is the order's refundable amount | `400` for shape, `409 refund-exceeds-refundable` for the real bound, `409 refund-order-too-large` when the order itself is above the ceiling. `409 refund-below-provider-minimum` is reserved for a **computed** `LINES` or `FULL` amount in the 1–99 range (D41), which no request shape can express |
| `lines` | required for `LINES`, forbidden otherwise; 1–50 entries; each `orderItemId` a UUID of this order, each `quantity` 1–99 and at most what is left on that line; no duplicate line ids | `400` for shape, `409 refund-line-unknown` for content |
| request body size | the console proxy caps JSON at 1 MiB before the API sees it; the API's own limits are unchanged | `413` from the proxy |
| `X-Request-ID` | unchanged (1–64 characters from `A-Z a-z 0-9 . _ -`, otherwise replaced) | replaced silently |
| provider refund answer | id format, status in the allowlist, amount equal to the request, currency `PHP` | `RETRYABLE UNSAFE_RESPONSE`; nothing written as success |
| refund webhook body | the existing signature verification first, then every field matched against its documented format; `livemode` must agree with the endpoint | one `401`, or acknowledged and ignored |

Nothing the caller sends chooses a restaurant: the tenant is always `TenantContext.requireTenantId()` from the
verified access token, and the actor is always the subject of that token, never a body field.

### 6.11 Invariants and who owns them

| Invariant | Owner | Why there |
|---|---|---|
| refunded + pending never exceeds the payment, counting **this product's own refunds** | database (`payments_refund_within_amount`) plus the deferred reconciliation triggers | the one rule whose violation is a real loss; it must hold for every writer forever, including a repair script (D15). The counters are a function of `order_refunds`, so the one gap is a refund made outside QuickDish, where the provider is the binding limit instead — the product stops offering refunds on that payment rather than pretending to know the remainder (§6.7, §9.1, §12) |
| a refund's components reconcile to its amount | database (`order_refunds_components_reconcile`) | it is pure arithmetic, so the cheapest correct place is the row itself |
| a remainder snapshot reconciles | database (the existing `calculation_snapshots` reconciliation checks), with §6.4's column table as the thing that makes the insert satisfiable | reusing the charged snapshots' own constraints is why the refund path cannot invent an impossible calculation; the column table is what stops the amount mode leaving `non_eligible_centavos` undefined against a generated column |
| the recomputation reproduces the charged snapshot at the starting point | `RefundCalculator`, before any write (D45) | it is an assumption about stored rows that no constraint can express, and if it is false every refund of that order is wrong by the same hidden amount |
| a refund row's money, actor and reason never change; status only moves forward | database (`order_refunds_guard`) | "append-only enough for a ledger" is a storage property, not a code convention |
| refund lines and staff actions are never changed or deleted | database triggers | same reason; they are the audit trail |
| only an `ADMIN` of the owning restaurant may cancel or refund | `SecurityConfiguration` (first matching rule), controller `@PreAuthorize`, service `@PreAuthorize` | three layers is the house pattern, and D30 records the matcher-ordering trap |
| every query is scoped by `restaurant_id` | repositories (method names carry `RestaurantId`, enforced by `ModuleBoundaryTest`) and hand-written SQL that always binds the tenant | fail-closed by convention and by an architecture test |
| an order's refunds are all one mode | `RefundService` under the payment lock | it is a product rule about a set of rows, which a check constraint cannot express; the lock makes the read-then-write safe |
| a cancelled order can never be paid | `PaymentExpiryService` (the provider confirms), plus the explicit status refusals on checkout and payment start | only the provider knows whether a session is dead (D25) |
| a paid cancel either writes a refund or leaves the amount visibly owed — it never silently keeps the money | `RefundService` writes both legs in transaction A when the money leg is requestable, and when it is not, the owed amount is `refundableCentavos` on a `CANCELLED` order, which the views derive and no code has to remember (D47) | one transaction is the only way a refund and a cancel cannot disagree. It is not a check constraint because two exceptions are legitimate and both live in other tables: a zero-pay order has no payment row and therefore no refund (D37), and a cancel whose money leg a provider rule blocks has none yet (D47) — which is why `order_staff_actions_refund_matches_action` deliberately allows `CANCEL_PAID` either way (§4.1), and why the owed amount is derived from the payment's counters rather than stored |
| at most one refund of a payment is in flight | `RefundService` under the payment lock (D40) | it is a product rule about a set of rows that mirrors a provider rule; the lock makes the read-then-write safe, and a constraint cannot express "at most one row in these two statuses" without a partial unique index on a mutable status, which the guard trigger would then have to police too |
| `cancelledQuantity` and `refundableQuantity` have exactly one source, `order_refund_lines`, read through `RefundLineQuery` | `payment` owns both tables; `ordering`'s three view services read them only through that port (§6.1, §6.3) | `ModuleBoundaryTest` is type-level over `@Entity` and `Repository` types, so hand-written SQL in `ordering` over `payment`'s tables would pass the build silently; §10.2 therefore asserts that no class in `ordering` names `order_refunds` or `order_refund_lines` in SQL |
| the kitchen board shows only board statuses | `OrderStatus.isOnKitchenBoard` and the board query | one predicate, used by the query and the client's reducer |
| no secret, token or unmasked provider id leaves the process | the view layer (`ProviderIds.mask`), the command and event `toString` overrides, and the log lines (D35) | the same discipline the payment feature already holds |

### 6.12 Rate limits

Authenticated staff requests already fall in the existing `staff` category (300 per minute, keyed on the verified
restaurant and subject), so the two new routes need no change to `RateLimitFilter` or `RateLimitProperties`. On top
of that, `RefundService` counts `order_staff_actions` rows before it writes one:

| Cap | Default | Property |
|---|---|---|
| money actions per restaurant per hour | 60 | `quickdish.refund.caps.per-restaurant-per-hour` |
| actions per order, all time | 10 | `quickdish.refund.caps.per-order` |

**The per-order cap is not applied to `cancelStaffOrder` at all.** The per-restaurant cap is a one-hour window, so
"try again later" is a real remedy and it stays a fulfilment gate on both operations. The per-order cap has no
window: an order that has reached ten money actions — which ordinary use reaches, because D10 makes a line refund
*the* staff order edit and D13 makes every retry of a failed refund another action row — would become impossible to
cancel, leaving a live ticket on the kitchen board that no staff action can remove, which contradicts D47's rule
that the fulfilment leg of a cancel is unconditional. A cancel is one bounded act per order anyway (§3.1 makes
`CANCELLED` terminal, so there can be at most one). `createOrderRefund` keeps both caps.

Both answer `429 refund-rate-limited` with `Retry-After` through `TooManyRequestsException`, which gains one
constructor that takes and forwards a `problemCode` — without it the rendered `type` would be `too-many-requests`
and the code `OpenApiContractTest` is asked to assert could not exist (§6.1). The refusal says nothing about other
orders or tenants.

The counts are indexed (`order_staff_actions_tenant_window_idx`, `order_staff_actions_order_idx`) and run inside
the transaction that already holds the order lock. **That serialises the per-order cap but not the per-restaurant
one**: two refunds on two different orders hold two different order locks and can both read 59. The overshoot is
accepted and bounded — at most one extra money action per concurrent request, and the number of concurrent
requests is itself bounded by the `staff` rate-limit category (300 per minute for the restaurant), so the real
ceiling is 60 plus a burst, not 60 plus anything. Taking a transaction-scoped advisory lock on the restaurant, as
`CheckoutService` already does for `(restaurant, clientRequestId)`, would close the gap exactly; it is rejected
because it serialises every money action in the restaurant to protect a cap whose purpose is to catch a slow
runaway loop, not to be exact at the boundary.

### 6.13 Logging and metrics

New log lines carry the order number, the refund id, the mode, the status, the amount in centavos and a stable
code, plus `ProviderIds.mask(...)` for any provider identifier (D35). They never carry the staff note, an actor's
email, a credential, a provider response body, a checkout URL or a refund claim link (D42). `QuickDishMetrics` gains
`quickdish.refund.requested` (tagged by mode), `quickdish.refund.settled` (tagged by status),
`quickdish.refund.failed` (tagged by failure code), and gauges for pending, stuck and failed refunds, which the
reconciliation pass updates on every run exactly as the webhook worker already does for its backlog. One more
gauge, `quickdish.refund.owed`, counts `CANCELLED` orders whose payment still has a refundable amount and no
`REQUESTED` or `PENDING` refund — the money legs D47 left open. It is the operator's half of the same answer the
staff screen gives an administrator, and it should normally be zero: a non-zero value that does not fall is a
restaurant that cancelled orders and has not finished paying them back.

## 7. PayMongo's refund API, from the documentation

Every claim below was read from PayMongo's own documentation on **13 December 2026** and is given with the page it
came from. The same table belongs in `docs/runbooks/paymongo-webhooks.md` beside the existing webhook notes, and
the resulting defaults belong in `.env.example` and the deployment scripts. Sources:

| Key | Page | Last updated (as published) |
|---|---|---|
| **[R1]** | `https://developers.paymongo.com/docs/refunds` — Refund resource | — |
| **[R2]** | `https://developers.paymongo.com/reference/create-a-refund` | 2026-10-14 |
| **[R3]** | `https://developers.paymongo.com/reference/retrieve-a-refund` | — |
| **[R4]** | `https://developers.paymongo.com/reference/list-all-refunds` | — |
| **[R5]** | `https://developers.paymongo.com/docs/idempotent-requests` | 2025-09-01 |
| **[R6]** | `https://developers.paymongo.com/docs/webhooks` — Webhooks resource | 2026-12-11 |
| **[R7]** | `https://docs.paymongo.com/docs/payment-acceptance-refunds` — Refunds guide | 2026-09-04 |
| **[R8]** | `https://docs.paymongo.com/docs/qrph-refunds` — QRPH Refunds | 2026-09-07 |
| **[R9]** | `https://docs.paymongo.com/docs/payment-acceptance-errors-refund` — Refund errors | 2026-05-21 |

### 7.1 The endpoint

| Fact | Source |
|---|---|
| Create: `POST /refunds` on server `https://api.paymongo.com`, HTTP Basic with the secret key as the username. Success is **`200`**, not `201`. | [R2] |
| The same guide writes the URL as `https://api.paymongo.com/v1/refunds`. | [R7] |
| A QR Ph refund is created at a **different host**: `https://refunds-api.paymongo.com/v1/refunds`. | [R8] |
| Retrieve: `GET /refunds/{id}`. List: `GET /refunds`. | [R3], [R4] |

**The three documented create URLs disagree, so the path is configuration, not code.**
`quickdish.payment.paymongo.refund-url` defaults to `https://api.paymongo.com/v1/refunds` and
`quickdish.payment.paymongo.qrph-refund-url` to `https://refunds-api.paymongo.com/v1/refunds`, both validated at
startup as absolute `https` URLs. The default follows [R7] and [R8] because those are the two pages that show a
complete working request; the reference's bare `/refunds` [R2] is listed in §11 as the first thing to settle in the
sandbox, and settling it is a property change. The gateway chooses the QR Ph host when the payment method is
`qrph` and the ordinary one otherwise, which is the only place the method affects the call.

**`refund-url` is the refunds collection URL, and the other two calls are derived from it.** `listRefunds` issues
`GET` against it with the query parameters of §7.4, and a retrieve goes to `{refund-url}/{id}`, so settling §11
step 1 settles all three and the safety net cannot be left pointing at a base the provider does not answer on
(§6.9's "reconciliation cannot reach the provider" row is a quiet `WARN`, which is exactly the failure a separate,
unconfigured list URL would produce for ever). §11 gains a line confirming the listing answers on the configured
base.

### 7.2 The request

| Fact | Source |
|---|---|
| Body is `data.attributes` with `amount`, `payment_id` and `reason` **required**, `notes` and `metadata` optional. | [R2] |
| `amount` is an integer in centavos, "a positive integer with minimum amount of 100", and "can be less than or equal to the amount of the corresponding Payment resource". | [R1], [R2] |
| `amount` must be "≤ original payment amount minus previous refunds", and "multiple partial refunds can be issued on the same payment as long as the total doesn't exceed the original". | [R7] |
| `reason` is one of `duplicate`, `fraudulent`, `requested_by_customer`, `others`. | [R1], [R2], [R8] |
| The refunds guide lists only three (`duplicate`, `fraudulent`, `others`). | [R7] |
| `notes` is free text, maximum 255 characters. | [R1], [R2] |
| `metadata` is a string-valued dictionary; keys beginning `PYM_` are reserved and stripped. | [R1], [R2] |
| Only a payment in `paid` status can be refunded. | [R7], and [R9] `resource_failed_state` |
| A refund does not go through if the upcoming payout balance cannot cover it; refunds of already-paid-out transactions come off the next payout. | [R7] |

The minimum of 100 centavos is D41. The one disagreement that matters is `requested_by_customer`: it appears on
three pages and is missing from one, so the mapping of our seven reason codes to PayMongo's values is a property
(`quickdish.refund.provider-reasons`) defaulting to the four-value set, and §11 verifies it. If the sandbox refuses
`requested_by_customer`, the property maps those codes to `others` with no code change. `notes` carries
`QuickDish order #<orderNumber>` and `metadata` carries `quickdish_refund_id` (D43) — nothing else, no staff note
and no diner value.

### 7.3 The refund object

| Fact | Source |
|---|---|
| `id` has the prefix `ref_` (examples `ref_vPSqdAPD2pmtKj6Ac5SRfXjs`, `ref_6W6F9Gi82YiApC4cBEzYq4nu`). | [R1], [R2], [R3], [R4], [R8] |
| `status` is one of **`pending`, `processing`, `succeeded`, `failed`** — four values, not three. | [R1] |
| `pending`: "just created and will be processed soon"; `processing`: "PayMongo is still processing"; both advise checking again after a few minutes. `succeeded`: "the refund request has been successfully sent to our payment partner". `failed`: "was not able to be processed successfully … try to refund the transaction again". | [R1] |
| Other attributes: `amount`, `currency` (`PHP` only), `livemode`, `notes`, `payment_id`, `payout_id`, `reason`, `metadata`, `created_at`, `updated_at`, and on newer examples `balance_transaction_id`, `available_at`, `refunded_at`. | [R1], [R2], [R3] |
| `transfer_link` is **not** on the refund-resource page: it appears on the create and list reference pages and is documented in full as the QR Ph claim link. | [R2], [R4], [R8] |

Four statuses collapse to our three: `pending` and `processing` both become `PENDING` (D6). The `ref_` prefix is
what the examples show; the design's `^(rf|ref)_[A-Za-z0-9_]{8,100}$` accepts it and keeps `rf_` as a tolerated
historical form, which costs nothing. `balance_transaction_id`, `payout_id`, `available_at` and `refunded_at` are
read and ignored: they describe PayMongo's settlement of the refund, which the restaurant reads in its own
dashboard, and storing them would be a second source of truth for money we do not hold.

### 7.4 Listing refunds, which is the safety net's only tool

| Fact | Source |
|---|---|
| `GET /refunds` with the **required** query parameter `data.attributes.payment_id`. | [R4] |
| Pagination is `data.attributes.before`, `data.attributes.after` and `data.attributes.limit`; **the default limit is 10**. The response carries `has_more` and `data`. | [R4] |

The parameter name is `data.attributes.payment_id`, not `payment_id`. The default limit of 10 equals our own
per-order cap, so a payment at the cap could be truncated on the first page: the pass sets the limit explicitly and
follows `after` until `has_more` is false (§6.8).

### 7.5 Idempotency

| Fact | Source |
|---|---|
| `Idempotency-Key` is supported on creation requests; a repeat with the same key returns the original result. | [R5] |
| A key may be any high-entropy string up to 255 characters; UUID v4 is recommended. | [R5] |
| Mismatched parameters under the same key are **rejected**. | [R5] |
| **Keys expire after 24 hours**; reusing one after that processes a new request. | [R5] |
| Idempotency applies to creation only; do not send the header on retrieve or list. | [R5] |

`quickdish:refund:{refundId}` is 46 characters, well inside the limit, stable across retries and traceable in the
dashboard. The 24-hour expiry is the sourced justification for D17: beyond a day the header protects nothing, so
the reconciliation pass must read the payment's refunds before it ever resends. The "mismatched parameters are
rejected" rule is also why the refund row's money is immutable — a resend always carries the same amount.

### 7.6 Webhooks

| Fact | Source |
|---|---|
| The refund event types are **`payment.refunded`** and **`payment.refund.updated`**. | [R6] |
| The endpoint must answer `200`–`209` with a JSON body, within **10 seconds**. | [R6] |
| Each failed delivery is retried up to 12 times; three consecutive events that exhaust their retries disable the webhook, as do 12 consecutive skipped deliveries. | [R6] |
| **PayMongo does not re-send missed events.** Merchants are told to implement their own fallback. | [R6] |
| The URL must be public HTTPS by domain name; redirects are not followed and the URL is re-checked before every delivery. | [R6] |

Both event types match the design. The 10-second budget is already met by the inbox pattern (verify, store,
acknowledge, settle later from the row), which is why the worker is separate from the endpoint. "PayMongo does not
re-send missed events" upgrades `RefundReconciliationJob` from a safety net to a requirement: a webhook outage of a
few minutes permanently loses the settlement events for every refund in it, and only the pass can recover them.

### 7.7 Eligibility and timelines per method [R7]

PayMongo publishes a table for ten methods. QuickDish stores only four — `payments_method_valid` (V11) allows
`card`, `gcash`, `paymaya`, `qrph` and nothing else — so the policy has four keys plus a fallback, and the other
six rows are recorded here only because a future method would need them.

| PayMongo method | Documented window | Partial refunds | Time to reflect |
|---|---|---|---|
| Debit / credit card | 60 days | yes, except installments (full only) | up to 30 days |
| GCash | 180 days | yes | within 24 hours |
| Maya | 12 months | yes, but **full only on the day of payment**; partial from 12:00 AM the next day | within 24 hours |
| QR Ph | 30 days | yes | real time under ₱50 000, next banking day above |
| GrabPay | 90 days | yes | within 24 hours |
| ShopeePay | 365 days | yes | within 24 hours |
| BPI online banking | 30 days | yes | at least 3 banking days |
| BillEase | 60 days | yes | within 24 hours |
| BDO, Metrobank, Landbank (Brankas) | 30 days | yes | up to 5 banking days, **paid to the merchant's bank account, not the diner's** |
| UnionBank online banking | — | **no** | — |

The resulting `quickdish.refund.methods.*` policy, which is the whole of what the service enforces:

| Key | Window | Partial | Extra rule |
|---|---|---|---|
| `card` | 58 days | yes | — |
| `gcash` | 178 days | yes | — |
| `paymaya` | 363 days | yes, **from the day after `paid_at`** | a *partial* refund is refused on the calendar day of `paid_at` in `BusinessZone.ID` (`409 partial-refund-not-supported-for-method`) and allowed from midnight onwards; a **full** refund is allowed on any day inside the window, including the day of payment |
| `qrph` | 28 days | yes | the refund returns a claim link and settles only when the diner uses it (D42) |
| *null or unknown* | 28 days | yes | the tightest window of the four |

Three corrections to the earlier draft, each the opposite of the guess it replaces: GCash allows partial refunds
over 180 days (the draft said full-only over 30), QR Ph is refundable with partial support (the draft said not
refundable at all), and a card refund is cut off at 60 days, not the 90 the draft would have allowed. The two-day
margin on each window (`quickdish.refund.window-margin`) exists because PayMongo's clock decides
`allowed_date_exceeded`, not ours (D23).

**A payment whose method is unknown is refunded under the tightest rule, not refused.** `payments.payment_method`
is nullable by design — V11 says "checkout does not reveal the rail" and only a verified event fills it in — so a
`PAID` payment can legitimately carry no method. Refusing those would block refunds for a provider-side gap the
restaurant cannot fix, so the fallback is the shortest documented window of the four stored methods (28 days) with
partial refunds allowed, and the provider remains the final word: a payment that is older than *its* real window
comes back as `allowed_date_exceeded`, which is a clean `REJECTED` with a sentence (§7.8). The alternative —
assuming the longest window — would send requests PayMongo refuses, after telling a staff member the refund was on
its way.

**Maya's same-day rule is a partial-refund rule, not a window.** A partial refund of a `paymaya` payment on the
calendar day of `paid_at` is refused with `409 partial-refund-not-supported-for-method` and the copy "A Maya
payment can only be refunded in full on the day it was paid. Try a partial refund tomorrow." A full refund is
allowed immediately, which is also why this rule can never block a cancel (D47): a cancel is always a full refund.
The day boundary is evaluated in the product's business time zone, `BusinessZone.ID` (`Asia/Manila`), which is the
only zone the product has — `common/time/BusinessZone.ID` and `tenant/OpeningHours.TIME_ZONE` are both that
constant and `RestaurantSettingsViews` returns the constant rather than a stored value, so there is no
per-restaurant time-zone column and an implementer should not go looking for one. The margin does not apply to this
rule because it is a boundary PayMongo states exactly ("starting 12:00 AM the following day").

The six unstored methods are recorded above so that adding one later is a data change rather than research. Two of
them would need more than a number, and the notes belong with the table while the source is fresh: a Brankas refund
is paid into the **restaurant's** bank account and the restaurant must settle with the diner itself [R7], so it
would need its own staff warning and a different sentence on the diner's page; and UnionBank cannot be refunded at
all [R7], with [R9] adding that the restriction is temporary and that the merchant must settle outside PayMongo.
Neither is reachable today, and §12 records them as out of scope rather than as dead configuration.

### 7.8 Error codes, and how each is classified [R9]

| Provider code | Meaning | Our classification | `failure_code` / response |
|---|---|---|---|
| `provider_processing_error` | the provider is unavailable or errored | `RETRYABLE` | row stays `REQUESTED`, `202` (D38) |
| `resource_processing_error` | unknown error at PayMongo | `RETRYABLE` | as above |
| `resource_processing_state`, `resource_pending_state` | another refund of this payment is still processing or pending | `REJECTED` | `PROVIDER_REFUND_IN_FLIGHT`; should be unreachable because rule 7 refuses first (D40) |
| `available_balance_insufficient` | the refund exceeds the available payout balance | `REJECTED` | `BALANCE_INSUFFICIENT`, with its own staff sentence; retry after the balance is replenished |
| `allowed_date_exceeded` | too old for this method | `REJECTED` | `WINDOW_CLOSED`; should be unreachable because rule 5 refuses first |
| `parameter_above_maximum` | amount above the payment, above the remaining refundable, or "only full amounts are allowed" | `REJECTED` | `AMOUNT_NOT_ALLOWED`; rules 9 and 6 should refuse first |
| `payment_method_not_allowed` | card installment; PayMongo must process it | `REJECTED` | `METHOD_NEEDS_PAYMONGO`, with copy telling the administrator to contact PayMongo |
| `resource_disputed_state` | the cardholder has disputed the payment | `REJECTED` | `PAYMENT_DISPUTED`; a dispute is a different process (§12) |
| `resource_failed_state` | only a `paid` payment can be refunded | `REJECTED` | `PAYMENT_NOT_PAID`; rule 4 should refuse first |
| `resource_not_found` | the payment does not exist | `REJECTED` | `PAYMENT_UNKNOWN`, `ERROR` logged with the masked id |
| `livemode_mismatched` | the payment's mode does not match the key's | `REJECTED` | `ENVIRONMENT_MISMATCH`, `ERROR` logged; a credentials or environment fault |
| `parameter_invalid` | refunds are not allowed for payments with a source type | `REJECTED` | `METHOD_NOT_REFUNDABLE` |
| `refund_not_allowed` | Shopify transactions only via their dashboard | `REJECTED` | `METHOD_NOT_REFUNDABLE`; not reachable from this product |
| `payment_not_found` | the `payment_id` does not exist or is not in this account | `REJECTED` | `PAYMENT_UNKNOWN` (the [R7] vocabulary for `resource_not_found`) |
| `refund_amount_exceeds_payment` | the requested amount exceeds what is available to refund | `REJECTED` | `AMOUNT_NOT_ALLOWED` (the [R7] vocabulary for `parameter_above_maximum`) |
| `payment_not_refundable` | the payment is in a state that does not allow refunds | `REJECTED` | `PAYMENT_NOT_PAID` (the [R7] vocabulary for `resource_failed_state`) |
| anything else, or an unparseable body | — | `RETRYABLE` `UNSAFE_RESPONSE` | row stays `REQUESTED`; nothing recorded as success |

**PayMongo documents two vocabularies for refund errors and the classification must accept both.** The fourteen
codes above come from [R9]; the guide page [R7] — the source of §7.7's whole method table — ends with three
different names for three of the same failures, and the classification maps them to the same rows. Without them
`refund_amount_exceeds_payment` (the over-refund §6.7 says follows a dashboard refund) would fall to the last row,
be resent to `max-attempts` and be recorded as `RETRIES_EXHAUSTED` while the staff screen said "we're confirming
this refund" about an order that can never be refunded. §11 records which vocabulary the sandbox actually returns.

Classifying an unknown 4xx body as `RETRYABLE` rather than `REJECTED` is deliberate and is the safe direction: the
pass then reads the payment's refunds before doing anything, so a refund that actually succeeded is found and
settled instead of being recorded as a failure the staff member retries.

### 7.9 QR Ph refunds behave differently [R8]

| Fact | Source |
|---|---|
| A QR Ph refund returns a `transfer_link` that the **customer** must open and submit a form on; the link is valid for **3 days**. | [R8] |
| The refund is `processing` once the link is generated and only becomes `succeeded` when the customer claims it; an expired or declined transfer makes it `failed`. | [R8] |
| Partial refunds are supported and leave the dashboard payment "Partially Refunded". | [R8] |
| The merchant's wallet must hold enough available balance. | [R8] |

This is D42. It is the one method where "refunded" in QuickDish cannot mean "the diner has the money", so the
refund stays `PENDING` until PayMongo says otherwise, the diner's status page shows the claim link and says what to
do with it, and the staff screen shows the link with a copy button for the case where the diner is still at the
table.

## 8. FAKE gateway behaviour

**First, a fake payment has to be refundable at all.** `TestPaymentCompletionService.complete` is the only way a
fake payment becomes `PAID`, and today it writes `status`, `paid_at`, `updated_at` and `version` and **no
`provider_payment_id`**. D24 answers `409 refund-unavailable` for a `PAID` payment with no provider payment id, so
as it stands every refund in §10.4 would be refused and the fake `listRefunds` would have nothing to key on. The
fix is a deterministic id derived from the session, in the same shape the fake session id already uses and
conforming to the existing `payments_provider_payment_id_format` check (`^pay_[A-Za-z0-9_]{8,100}$`). It is **two**
additions to `payment/testing/TestPaymentCompletionService.java`, not one line: the class imports `MessageDigest`
for the constant-time secret comparison but has no digest helper of its own.

```java
jdbc.update("update payments set status='PAID', paid_at=?, provider_payment_id=?, updated_at=?, "
        + "version=version+1 where id=?",
        databaseNow, "pay_fake_" + fingerprint(sessionId), databaseNow, row.get("payment_id"));

/** pay_fake_<first 12 bytes of sha256(sessionId) in hex>: 24 hex characters, stable, one per session. */
private static String fingerprint(String sessionId) {
    try {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(sessionId.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest, 0, 12);
    } catch (NoSuchAlgorithmException e) {
        throw new IllegalStateException("SHA-256 is required to run the fake payment gateway", e);
    }
}
```

`MessageDigest` and `StandardCharsets` are already imported there; `java.util.HexFormat` and
`java.security.NoSuchAlgorithmException` are the two new imports (`getInstance` throws a checked exception, which
is why the helper carries the `try`). The new `payments_provider_payment_key` unique index is
satisfied by construction: one checkout session belongs to one payment row
(`payments_restaurant_order_key` plus `payments_provider_session_key`), and the id is a function of the session, so
one session yields one payment and one derived id. `MigrationOnPopulatedDataIT` seeds a row of this shape so the
index is proved against the fake format as well as the real one (§4.2).

`FakePaymentGateway` exists only under the `test` or `local-e2e` profile, never with `prod` or `production`, and
only when `quickdish.payment.gateway=fake`. It gains:

- `createRefund`: a deterministic id, `ref_fake_` plus the first 12 bytes of the SHA-256 of the refund id, so the
  same refund always gets the same provider id. The outcome comes from `quickdish.payment.fake.refund-outcome`
  (`succeeded` by default, or `pending` or `rejected`), and the refund is remembered in an in-process map keyed by
  the provider payment id so `listRefunds` can report it. With `quickdish.payment.fake.refund-claim-link=true` it
  also returns an `https://transfer.example.test/<refund id>` claim link, which is how the QR Ph path of D42 is
  exercised without PayMongo. It uses no credentials, so a restaurant with no PayMongo keys can still be exercised
  end to end — which is now true, because the payment it refunds carries an id.
- `listRefunds`: the refunds this process created for that payment, which is exactly the scope a fake should have.

The fake reports no capabilities, because the port has no such method: the configured `quickdish.refund.methods.*`
policy is the only per-method gate and it applies under the fake exactly as it does in production, so a test that
wants a method or a partial refused configures the property.

The fake deliberately does **not** enforce the 100-centavo minimum, the per-payment serialisation or the windows:
those are QuickDish's own refusals (D40, D41, D23) and a test that wants to prove them must see them come from
`RefundService`, not from a fake pretending to be a provider.

`TestRefundController` (`POST /api/test/v1/refunds/{refundId}/complete`) drives a `pending` fake refund to
`succeeded` and then settles our row the way a webhook would. It is the same shape as the existing
`TestPaymentController`: the `local-e2e & !prod & !production` profile, a constant-time `X-E2E-Secret` comparison
against `quickdish.e2e.server-secret`, a path the Caddyfile never routes, and a path prefix the rate limiter never
counts. `SecurityConfiguration` permits it only under the same profile expression that already permits
`/api/test/v1/payments/*/complete`, and `ProductionProfileSafetyTest` gains a case asserting the bean cannot exist
under a production profile.

## 9. UI plan

### 9.1 `apps/staff-web`

**Routing, access and the proxy table.** No new screen. `STAFF_OPERATIONS` in `lib/backend-proxy.ts` gains
`cancelStaffOrder` and `createOrderRefund`, both `roles: ADMIN`, `body: "json"`, `response: "json"`. The existing
`app/api/orders/[...path]/route.ts` gains an explicit `POST` dispatch, following the four-shape pattern of the
settings route: `[orderId, "cancel"]` and `[orderId, "refunds"]` map to the two operations, and anything else is
this app's own `404`, so a path from the browser can never choose a backend operation the console has no screen
for.

**The Orders screen.** `OrderDetailsDialog.tsx` grows two parts. A "Refunds" section lists the order's refunds
(amount, mode, status, reason, who, when) with a failed refund shown as a danger notice and a "Try again" button.
An actions footer holds "Cancel order" (when the status allows) and "Refund…" (when `refundableCentavos > 0`),
both opening a new `RefundDialog` built on the existing `AccessibleDialog`:

- a mode chooser, with the mode the order has already established preselected and the other disabled with a hint
  (D9);
- for `LINES`, a list of the order's lines — each identified by `StaffOrderItem.orderItemId`, which is the value
  `RefundLineRequest.orderItemId` carries and which only the staff payload has (D49) — with a quantity stepper
  bounded by that line's `refundableQuantity`, and a running total computed on the server's own numbers
  (`lineTotalCentavos / quantity`);
- for `AMOUNT`, one amount field validated against `refundableCentavos`;
- a required reason select and a note field that becomes required for "Other";
- a confirm button that states the exact amount ("Refund ₱142.86"), is disabled while in flight, and sends one
  `clientRequestId` generated when the dialog opened, so a double tap is a replay and not a second refund;
- refusals mapped from the problem code to the console's own sentence, never backend prose, through the existing
  `AdminApiError.code` path.

The dialog branches on the response status as well as the body (§5.1): `201` shows the settled result, `202` shows
"We're confirming this refund with PayMongo." and leaves the refund visible as pending, and `200` means the refund
already existed and is shown as it is. A refund that comes back with a `claimLink` shows it with a copy button and
the sentence of §9.3, because for QR Ph that link **is** the refund (D42).

**A cancel whose money leg is still owed** (D47) is the one `202` that carries no new refund, and the console tells
the two apart from the body rather than from the status: a `CANCELLED` order with `refundableCentavos > 0` and no
`REQUESTED` or `PENDING` entry in `refunds` owes the diner money. `OrderDetailsDialog` then leads with a danger
notice naming the amount and keeps "Refund…" enabled with `FULL` preselected, so finishing the money leg is one
tap once the blocker clears. **"Cancel order" is hidden on a `CANCELLED` order** — including this one, where money
is still owed — rather than being left to the server's `409 order-not-cancellable` (§3.3, §5.4): the only act left
on the order is the refund, and offering a button whose single outcome is an error banner is how an administrator
learns to distrust the screen. The same notice is what an administrator sees on reopening the order later, because it
is derived from the order's own numbers and not from the response of the call that cancelled it.

**An order whose payment cannot be refunded through the product offers no refund action at all.** When
`refundsUnavailable` is `EXTERNAL_REFUND`, "Refund…" is disabled with the sentence of §9.3 and the "Refunded
outside QuickDish" warning is shown; when it is `NO_PROVIDER_PAYMENT_ID`, it is disabled with its own sentence. The
dialog reads one field rather than inferring the state from `refundableCentavos`, which in both cases is a number
the product computed from counters it knows to be incomplete (D15, §6.7) — an enabled button over it would promise
money PayMongo will refuse. The order can still be **cancelled** in both states: the fulfilment leg is
unconditional and the money leg drops with its reason logged (D47), so the cook stops either way and the amount is
reported as owed.

The per-line display distinguishes the two quantities of §3.3: the stepper is bounded by `refundableQuantity`, and
a line whose `cancelledQuantity` exceeds it shows "1 cancelled, refund failed" so the administrator can see that
the unit is off the ticket but the money has not moved.

**The Payments screen.** `PaymentList.tsx` gains a refunded column and a state badge, `PaymentSummaryCards.tsx`
gains "Refunded" and "Net collected", and `PaymentDetailsPanel.tsx` gains the refund block plus the "refunded
outside QuickDish" note when `reconciliationCode` is `EXTERNAL_REFUND`, with a link to the order for the history.

**The kitchen board.** `kitchen-schema.ts`: the event status enum gains `CANCELLED` and the item schema gains
`cancelledQuantity`. `useKitchenEvents.ts` registers `order-amended` on the existing `onSnapshot`, which is one
line beside the `snapshot-required` and `order-released` registrations already there. `OrderTicket.tsx` shows
"2 × Pork sisig (1 cancelled)" with the cancelled part struck through and spoken as text, never colour alone.

`KitchenBoard.tsx` compares `event.status === "COMPLETED"` at **four** places, not one, and three of them mean "this
order has left the board". A single predicate replaces the comparison at all four so that the two-tap workflow
cannot regress by omission (D46):

```ts
// A status that is not a kitchen board status: the server's OrderStatus.isOnKitchenBoard, client side.
const leavesBoard = (status: string) => status === "COMPLETED" || status === "CANCELLED";
```

| Line | Site | Change |
|---|---|---|
| 183 | `applyBoard`, the hint reducer: a hint newer than the snapshot drops the order | `if (leavesBoard(hint.status)) return [];` |
| 257 | `changed`, the pending-completion branch of the two-tap grace period | `if (pendingCompletion && leavesBoard(event.status))` — see below |
| 271 | `changed`, the removal branch | `if (leavesBoard(event.status))` filters the order out |
| 283 | `changed`, the refetch-and-refocus branch after a removal | `if (leavesBoard(event.status))` |

For a status other than `CANCELLED` the predicate is exactly the old comparison, so the `NEW -> PREPARING ->
COMPLETED` path is byte-for-byte unchanged.

**What a `CANCELLED` hint does while a completion is pending** (line 257) is the one case that needs a decision,
and the answer is `settleScheduledCompletion(event.orderId)` — the same call the `COMPLETED` branch makes. The cook
has already tapped twice, the order is now terminal `CANCELLED`, and letting the queued
`{ targetStatus: "COMPLETED" }` request fire would earn the existing `409` from `OrderRules.illegalTransition` and
show an error after the undo window had closed. `settle` drops the scheduled completion **without** restoring the
ticket, which is what reality looks like: the dish is not being made and the order is gone. `undo` would be wrong —
it calls `restoreCompletion`, putting the ticket back on the board seconds after the order was cancelled. The
announcement differs by status: "Order 1043 completed." stays, and a cancel says "Order 1043 was cancelled."

**Zod.** `admin-schemas.ts` must carry every new field, because Zod strips what it does not know. The
`z.ZodType<components["schemas"][...]>` annotations make a missed field a typecheck failure rather than a silently
empty screen: `orderStatus` gains `CANCELLED`, `orderSummarySchema` gains the three refund fields,
`staffOrderDetailSchema` gains the refund list, `refundsUnavailable` (without it Zod strips the one field the
dialog's disabled state reads, so the console would offer a refund PayMongo refuses) and, on its inline item
object, `cancelledQuantity`,
**`orderItemId`** and `refundableQuantity` (the last two are what make `StaffOrderItem` usable from the console at
all, and without `orderItemId` in the Zod object Zod strips the only value a line refund can name — D49),
`paymentSchema` gains the five payment refund fields and the new reconciliation code, `paymentSummarySchema` gains
two totals, and new `orderRefundSchema` / `orderRefundLineSchema` are added — the refund schema including
`claimLink`. The fields a `KITCHEN` caller does not receive (§5.3) are `.nullish()` in Zod, which matches both
halves of their contract shape: optional (absent from `required`) and `type: [..., 'null']`. One schema therefore
parses both roles' payloads. `admin-schemas.test.ts` gains a case
per schema asserting no field is stripped, and one asserting a kitchen-shaped payload with those fields absent
still parses.

### 9.2 `apps/customer-web`

`order-schema.ts` adds `CANCELLED` to both status enums, the per-item `cancelledQuantity`, and the `refund` object
(state, refunded amount, cancelled time, the fixed public sentence or null), with the same bounded string lengths
the file already uses. `order-model.ts` adds the `CANCELLED` entry to `STATUS_COPY`, includes it in
`isFinalStatus` (so polling stops), and keeps `TIMELINE_STEPS` as it is: a cancelled order renders like
`PAYMENT_FAILED`, with the current step marked as not completed, which the timeline already supports.
`OrderStatus.tsx` gains a refund card above the items when `refund.state !== "NONE"`, and the item rows show the
cancelled quantity. When `refund.claimLink` is present the card leads with it as a primary action, because for a QR
Ph refund nothing happens until the diner uses it and it dies in three days (D42). `OrderActions` for `CANCELLED`
offers "Order again" when the scene record is still in session storage, and otherwise the existing "scan the QR
code" sentence.

The claim link is reachable only on that order's own status page, which the diner already holds by its unguessable
`public_id`, and it is never rendered in a shared or printed artefact.

### 9.3 Copy

Sentence case, active voice, no exclamation marks, no internal status names, and nothing that promises a timeline
we do not control.

| Where | Copy |
|---|---|
| staff action buttons | "Cancel order", "Refund…", "Try again" |
| refund dialog title | "Refund this order" / "Cancel this order" |
| mode labels | "Refund in full", "Refund an amount", "Refund items" |
| disabled mode hint | "This order already has item refunds, so amounts aren't available." |
| reason label and options | "Reason", then "The diner cancelled", "An item wasn't available", "Wrong order", "Kitchen error", "Duplicate order", "Price dispute", "Other" |
| note | "Add a note" / "Add a note (required)" |
| confirm | "Refund ₱142.86", "Cancel order and refund ₱321.43", "Cancel order" |
| staff success | "Refund sent.", "We're confirming this refund with PayMongo.", "Order cancelled." |
| staff refusals | "The order changed. Refresh and try again.", "This order has no confirmed payment. Cancel it instead.", "This payment is too old to refund.", "This payment method can't be refunded.", "This payment method allows full refunds only.", "You can only refund up to ₱178.57.", "A refund for this order is still being processed. Wait for it to finish.", "A refund has to be at least ₱1.00. Refund more items or cancel the order.", "That's too many refunds for now. Try again later." |
| staff refusals, the seven codes the table above does not cover | `order-payment-live`: "This order is still being paid. Try again in a moment." `order-already-paid`: "This order was paid just now, so it can't be cancelled without a refund. Refund it instead." `order-not-cancellable`: "This order can't be cancelled any more." `refund-provider-rejected`: "PayMongo refused this refund. Nothing was sent back to the diner." `refund-order-too-large`: "This order is too large to refund here. Ask your administrator to contact support." `refund-calculation-unavailable`: "We can't work out this order's refund. Ask your administrator to contact support." `request-key-reused`: "That request was already used. Refresh and try again." |
| staff refusals, the fallback | An unrecognised problem code shows "Something went wrong. Refresh and try again." and is logged by the console; the backend `detail` is never rendered (§9.1) |
| staff refusals, method-specific (§7.7, §7.8) | "A Maya payment can only be refunded in full on the day it was paid. Try a partial refund tomorrow.", "Your PayMongo balance is too low to send this refund. Try again once it's topped up.", "PayMongo has to process refunds for card installments. Contact PayMongo support.", "This payment is being disputed, so it can't be refunded." |
| staff claim link (QR Ph) | "Send this link to the diner so they can claim ₱142.86. It works for 3 days." |
| staff failed-refund notice | "This refund failed. The order stays cancelled and the diner hasn't been paid back." |
| staff owed-money notice (D47) | "This order is cancelled, but ₱142.86 hasn't been refunded yet. Refund it once the earlier refund finishes." |
| staff owed-money notice, sub-peso residue (D47, D41) | "This order is cancelled. ₱0.60 is left over, which is below PayMongo's ₱1.00 minimum, so settle it with the diner directly." |
| staff line with a failed refund | "1 cancelled, refund failed" |
| payments screen | "Refunded", "Net collected", "Refunded outside QuickDish. Check your PayMongo dashboard." |
| staff notice, refunded outside QuickDish (D15, §6.7) | "This payment was refunded in PayMongo, so QuickDish can't tell what is left. Check your dashboard." |
| staff notice, no provider payment id (D24) | "PayMongo didn't send a payment reference for this order, so it can't be refunded here. Contact PayMongo support." |
| kitchen ticket | "1 cancelled" |
| diner, cancelled | headline "Order cancelled", body "The restaurant cancelled this order. Nothing more will be prepared." |
| diner, refund card | "Refunded ₱321.43", "Partly refunded: ₱142.86 of ₱321.43", "We're returning ₱142.86 to the way you paid. Banks and e-wallets can take a few days." |
| diner, claim link (QR Ph) | "Claim your ₱142.86 refund" with the body "Open this link and fill in where to send the money. The link works for 3 days." |
| diner, public reasons (D32) | "The diner asked to cancel.", "An item wasn't available.", "The order was wrong.", "The kitchen couldn't make this order.", "This was a duplicate order.", "The price was corrected.", "The restaurant cancelled this order." |

## 10. Test plan

### 10.1 Unit (no database, no Spring)

- `RefundCalculatorTest`: the five worked examples of §6.4; cumulative allocation is monotone and exact at both
  ends; refunding every line yields a zero remainder and an amount equal to the payable; splitting a refund never
  changes the total; the amount mode's identity holds for every amount from 100 to the payable of several orders
  (a loop, not a sample); a claim that was rejected is calculated with no claim type; the assertions fire on
  impossible input.
- `RefundCalculatorTest`, the frozen-classification case (D44): the §6.4 counter-example — an eligible ₱2.00 line
  and a non-eligible ₱1.00 line under one comparable 10% application, statutory option selected — refunded line by
  line, asserting the refund is 143 with a merchant component of 0 and not 153 with `−10`; the same order refunded
  the other way round; and a case where the only eligible line is refunded in two steps, asserting the two refunds
  sum to what that line cost. Plus the property that every refund component is `>= 0` and `<=` the previous
  snapshot's, over every fixture.
- `RefundCalculatorTest`, **the recomputed half of the frozen classification** (§6.4): a VATable statutory-eligible
  ₱3.00 line and a non-eligible ₱1.00 line under one comparable 10% application whose only adjustment is
  `{non-eligible line: 10}`, with a verified Senior claim, so the application is *kept* rather than superseded.
  Refunding the non-eligible line in full asserts that the refund's merchant component equals the **scaled** kept
  discount, that every component is `>= 0`, and that the calculator never builds a negative line gross — which is
  what fails if `keptByLine` or `retainedByLine` is taken from the `Classification` instead of recomputed from the
  scaled facts. The mirror case lives in `BestEligibleDiscountSelectorTest` (below).
- `RefundCalculatorTest`, the per-line money of §6.4: the stored `amount_centavos` of a multi-line refund sums to
  the refund's own `amount_centavos` **exactly**, over every split of several orders — including an order with a
  free reward line among the refunded lines (where that line's share is zero and the others still sum to the
  total), a `FULL` refund that follows an `AMOUNT` refund (where the line grosses deliberately exceed the refund's
  gross), and the all-zero case where `G = 0`. A deliberately independent per-line rounding is asserted to be
  caught by the same property, which is what makes the test worth having.
- `RefundCalculatorTest`, the amount-mode remainder identities (§6.4): for every amount from 100 to the payable of
  a promoted, statutory-claimed order, the written remainder satisfies
  `vat_exempt = eligible_gross - eligible_base` and `eligible_base >= 0`, and `discount` equals
  `prev.discount - statutoryΔ` even where that differs from `round_half_up(20% × eligible_base)` — the deliberate
  non-identity, asserted so that a later "fix" has to argue with a test instead of breaking D7.
- `RefundCalculatorTest`, the per-line adjustment clamp: three applications of 100 centavos on a 300-centavo line
  with `q = 3, c = 1` keeps a scaled discount sum of 200, not 201, the surplus comes off the largest adjustment,
  the result is independent of input order, and the clamp is never more than `k / 2` centavos.
- `RefundCalculatorTest`, the no-claim path: an order with no claim priced through
  `candidates(facts, null, charged).merchant()` reproduces what `createRegularSnapshot` wrote at checkout, for a
  plain order and for a promoted one.
- `AllocateTest`: `allocate(x, n, d)` is `round_half_up(x × n / d)` for every small triple by exhaustive
  comparison against `BigDecimal` in the test only, is monotone in `n`, is exact at `n = 0` and `n = d`, and
  overflows loudly rather than wrapping. **The boundary of §6.4's guard**: `allocate` succeeds at
  `payable = 2³¹ − 1` and throws at `2³¹ + 1`, and `RefundRules` refuses an order whose charged payable is above
  `max-order-payable` with `409 refund-order-too-large` **before** the calculator is entered, so the throw is
  unreachable through the service; plus `RefundProperties` refusing a configured value above `2_000_000_000` at
  startup.
- `RefundCalculatorTest`, the D45 property, which is the one that proves finding 3 closed: for a plain order, a
  promoted order, a statutory-selected order containing a bundle line and a promotion reward line, an order whose
  percentage deal the statutory benefit superseded, and an order with a rejected claim, `remainder(c = 0)` equals
  the charged snapshot **component for component** — all five money columns plus `eligible_gross`, `eligible_base`
  and `non_eligible`. A deliberately corrupted adjustment row makes the self-check raise rather than refund.
- `BestEligibleDiscountSelectorTest` additions: `select(input)` returns **exactly** what it returned before the
  split, on every existing fixture, which is the assertion that makes D44's extraction provably a refactor and the
  one that would fail if `SelectionInput` or `SelectionLine` had been widened instead (§6.1);
  `candidates(facts, claimType, classification(facts))` returns the same two candidates `select(...)` compares, on
  the same fixtures; and `classification(...)` reports the eligible positions and superseded application ids each
  fixture's selection already implies. One fixture is added for the division of labour of §6.4 — a selection with
  **one kept and one superseded** comparable application — asserting that `select(input)` is unchanged after the
  split, and that `candidates(...)` called with the same facts and that classification reproduces the kept
  application's footprint from the facts rather than from the classification (the same facts give the same
  answer, so the assertion is that the two agree where the old code had only one path). `SelectionInput.fromEvaluation`'s own fixtures are included unchanged, which
  is what proves the quote path never needs `order_items.id` or `quantity`.
- `RefundPolicyTest`: window arithmetic at the boundary with the margin applied, each of the four stored methods'
  capabilities from the §7.7 policy table, a null method falling back to the 28-day window with partial allowed,
  and the defaults exactly as §7.7 documents them. The Maya rule is asserted **in both directions**, because
  inverting it is the one way to get it wrong: a *full* refund of a `paymaya` payment is accepted on the calendar
  day of `paid_at` and again on day 5, while a *partial* refund of the same payment is refused on the day of
  `paid_at` and accepted one minute after midnight — all four cases evaluated in the product's business time zone
  (`BusinessZone.ID`, `Asia/Manila`, the only zone there is).
- `RefundGateSplitTest`: each of the ten eligibility rules classified as a fulfilment gate or a money gate exactly
  as §3.3's table says, so a rule added later has to choose one (D47).
- `RefundReasonMappingTest`: each of the seven codes maps to one of PayMongo's four values; the `others`-only
  fallback mapping is also complete; the staff note is absent from the command's fields and from its `toString`.
- `ProviderRefundTest`: the `ref_` id format, all four PayMongo statuses mapped to our three, amount equality with
  the request, a `transfer_link` accepted only as absolute `https`, hostile and truncated bodies, and a status
  value outside the documented four treated as `UNSAFE_RESPONSE`.
- `RefundFailureClassificationTest`: every provider error code of §7.8 maps to the classification and
  `failure_code` the table gives, and an unrecognised code is `RETRYABLE`.
- `PayMongoEventTest` additions: refund events parsed; **one case per documented status value** (`pending`,
  `processing`, `succeeded`, `failed`) kept as given, and a fifth value dropped; malformed refund ids dropped; no
  exception on hostile input.
- `OrderStatusTest` additions: `CANCELLED` has no kitchen successor and is not on the board.
- `RefundRequestValidationTest`: every rule in §6.10, with messages that never echo a value.
- `RefundRateCapTest`: the two caps counted at and over the boundary.

### 10.2 Integration (Testcontainers, Postgres 17)

- `OrderCancellationIT`: unpaid cancel with a confirmed close; `ONGOING` and `PAID` refusals change nothing; a
  `COMPLETED` order refused; promotion holds released with reason `CANCELLED` through `release(...)`; a pending claim
  cancelled; checkout replay and payment start refused afterwards; the timeline entry and the action row written
  once. **The step 1 / step 3 race**: a kitchen transition committed between the inspect and the write is refused
  with `409 order-not-cancellable`, a version bump with `409 order-changed`, and in both cases the order is left
  exactly as the kitchen left it while the provider session stays expired (§13.5 finding 7).
- `OrderCancellationIT`, **the zero-pay order**, which is the case two sections used to route two ways (§3.3 rule 4,
  §6.3): a promoted order a campaign covered completely, released through `ZeroPayOrderRelease` with no `payments`
  row and `REDEEMED` reservations, is cancelled and the result is the *paid* flow with an empty money leg — the
  action row is `CANCEL_PAID` with a null `refund_id`, no refund row and no remainder snapshot exist, the gateway
  is never called, the reservation is `REVERSED` with reason `REFUNDED`, all six counters move and reconcile, and
  one further checkout succeeds on a `maximum_redemptions = 1` campaign where it would otherwise have been refused
  for ever. Asserting the freed slot is the point: the unpaid flow's `release(...)` would have left the row
  `REDEEMED` and the test green on everything except the campaign.
- `OrderCancellationIT`, **the cancel replay in all four shapes** (§6.3): a replayed unpaid cancel and a replayed
  zero-pay cancel each return the cancelled order rather than `409 order-cancelled`, with exactly **one**
  `order_staff_actions` row and no provider call on the second request; a replayed paid cancel whose money leg was
  dropped returns `202` with the owed amount and creates no second action row and no refund row; a replayed paid
  cancel that did refund returns the same order with the same refund; and the same `clientRequestId` sent against a
  **different** order is `409 request-key-reused`. Also the status codes of §5.1 asserted in both directions: a
  cancel whose refund the fake accepts as `PENDING` is `200`, and one whose refund stays `REQUESTED` is `202`.
- `OrderCancellationIT`, **cancelling an already-cancelled order**: on a `CANCELLED` order with nothing owed, and
  on one that still owes a money leg, a second cancel is refused with `409 order-not-cancellable` and writes
  nothing, while `createOrderRefund` on the owed one still succeeds — which is the pair rule 3 and §5.4 exist to
  keep apart (§3.3).
- `OrderCancellationIT`, **the two legs of a paid cancel** (D47): with an earlier refund of the same payment still
  `PENDING`, a cancel answers `202`, the order is `CANCELLED`, the ticket leaves the board, the redemptions are
  reversed, the `CANCEL_PAID` action row carries `refund_id = null`, **no** refund row and **no** remainder
  snapshot were written, the gateway was never called, `refundableCentavos > 0` on the response, and the
  `quickdish.refund.owed` gauge counts the order; then the pending refund settles and a `FULL` refund of the
  remainder succeeds and drives `refundableCentavos` to zero. The same shape for a 60-centavo residue, which stays
  owed for ever and is asserted to be reported, not refused, and never sent. And the counter-case: a fulfilment
  gate (a stale `expectedVersion`) still refuses the whole cancel with `409 order-changed` and writes nothing.
- `OrderRefundIT`: full, amount and line refunds end to end against a stub gateway; a replayed `clientRequestId`
  returns `200` with the same refund; two concurrent refunds produce one winner and the loser gets
  `409 refund-in-progress`; an amount above the refundable refused; `AMOUNT` after `LINES` and `LINES` after
  `AMOUNT` both refused, while `FULL` is accepted after either (D9); the window and the method policy refused; an
  unpaid and a `PENDING` payment refused; a computed amount of 60 centavos refused with
  `409 refund-below-provider-minimum`; a provider rejection leaves `FAILED` with the counters released and, on a
  cancel, answers `200` with the order still cancelled (D39); a provider timeout leaves `REQUESTED` and answers
  `202` (D38); the per-order and per-tenant caps refuse; a line selection worth nothing (a free reward line) voids
  the units, records a zero-amount `SUCCEEDED` refund with `settled_at` set, and never calls the gateway (asserted
  against a gateway stub that fails the test if it is called).
- `OrderRefundIT`, **a failed attempt establishes no mode** (D9): a `LINES` refund the provider rejects, followed
  by an accepted `AMOUNT` refund of the same order, which succeeds — the assertion that rule 8 reads the same
  non-`FAILED` row set as `c(line)` and the chain head. The mirror case, an accepted `LINES` refund followed by an
  `AMOUNT` one, is still `409 refund-mode-conflict`.
- `OrderRefundIT`, **the arithmetic ceiling** (§6.4): a ₱2,000,000 order (one ₱1,000,000 product at quantity 2)
  accepts an `AMOUNT` refund of ₱1,500,000, which the earlier contract maximum would have refused with a `400`;
  and an order whose charged payable is above `max-order-payable`, seeded directly, is refused with
  `409 refund-order-too-large` with no provider call, while a cancel of it is still cancelled with the amount owed
  (D47).
- `OrderRefundIT`, the failed-refund retry (§13.5 finding 4): a `LINES` refund that the provider rejects, followed by an
  identical retry with a fresh `clientRequestId`, produces a **second non-zero refund of the same amount** that
  reaches the gateway; the chain skipped the failed row, `refunded + pending <= amount` throughout, and
  `cancelledQuantity` counts the failed refund's units while `refundableQuantity` does not.
- `RefundCalculationPersistenceIT`: the remainder snapshot satisfies every `calculation_snapshots` constraint for a
  plain order, a promoted order, a verified claim and a rejected claim; **and an amount-mode refund of an order
  that has both a promotion and a verified statutory claim**, which is the case that fails without §6.4's column
  table (§13.5 finding 2) — `non_eligible_centavos`, `eligible_gross_centavos` and `eligible_base_centavos` all written
  and reconciling against the generated `post_promotion_gross_centavos`, **and** the two identities no constraint
  covers asserted on the written row (`vat_exempt = eligible_gross - eligible_base`, `eligible_base >= 0`), which
  is the part the database cannot catch and the part three independent prorations would break (§4.1 statement 7).
  The order's frozen snapshot and total are
  unchanged; `payments.amount_centavos` equals the frozen snapshot's `payable_centavos`, which is what D7's
  telescoping assumes; no `order_discount_selections` row is written; `kind` is `REFUND_REMAINDER`.
- `RefundLedgerIT`: the guard triggers refuse an update of money, actor or reason, a backward status move, a delete,
  and a second `provider_refund_id`; the deferred reconciliation triggers refuse a counter that disagrees;
  `payments_refund_within_amount` refuses an over-refund even with the service bypassed; and
  `order_staff_actions_client_request_key` refuses a second action row with one restaurant's key while admitting
  any number of rows with a null key (the expiry pass's own, §4.1 statement 3).
- `RefundLedgerIT`, **the three-resource lock order** (D14): a transaction B and a refund webhook settling the same
  payment concurrently serialise rather than deadlock, and so do two reconciliation passes against a payment whose
  transaction B is in flight — both take the refund row before the payment, which is the order D14 now states.
- `RefundWebhookIT`: a verified `payment.refunded` settles the row; a `payment.refund.updated` carrying
  `processing` leaves it `PENDING`; a repeat is `REFUND_ALREADY_SETTLED`; an untracked refund is
  `REFUND_UNTRACKED` and notes the payment with **both** `reconciliation_code = 'EXTERNAL_REFUND'` and
  `reconciled_at` set, including over an existing `STALE_UNPAID` note; a bad signature is one `401`;
  an event for the other environment is ignored; the payment-id candidate lookup finds the right tenant and
  nothing else. **After the `EXTERNAL_REFUND` note**, `createOrderRefund` and the money leg of a cancel are both
  refused with `409 refund-unavailable` by the service without the gateway being reached at all (asserted against
  a gateway stub that fails the test if it is called), which is the gap D15 names and §9.1 gates.
- `RefundWebhookIT`, the stored-event consistency check (§6.7): a verified `payment.refunded` whose body names a
  different refund payment id than the candidate lookup used is **not** stored and changes nothing, the same for a
  `payment.refund.updated` whose `refundId` disagrees, and the agreeing versions of both are stored — the refund
  equivalent of the `sessionId.equals(event.sessionId())` check the paid path has always had.
- `RefundReconciliationIT`: a stuck `REQUESTED` settled from a listing matched by `metadata.quickdish_refund_id`;
  a listing of two refunds of the same amount where only one is ours, matched by metadata and not by amount; an
  amount-only match accepted when it is unambiguous and refused when it is not; a listing that shows nothing
  resent with backoff and finally `FAILED` with `RETRIES_EXHAUSTED`; a long-`PENDING` refund settled; a paged
  listing of more than ten refunds followed to the end; two passes cannot take the same row; the gauges move.
  **The `PENDING` lease**: a stale `PENDING` refund is leased and committed without the transaction being refused,
  which is the case `order_refunds_lease_only_while_unsettled` exists for and which the earlier draft's constraint
  would have rolled back; and settling it clears the lease, after which no row in a terminal state carries one.
- `PromotionRefundReversalIT`: a full refund reverses redemptions and frees capacity for the next checkout; a
  partial refund does not; the counters reconcile after each (all six, which is what the replaced V27 trigger
  proves, so a `reverse` that moved rows without counters would roll the transaction back); a `FAILED` refund does
  not un-reverse. **Analytics (D48)**: a campaign's reported paid orders, catalog gross, promotion discount,
  post-promotion sales, statutory total and paid sales are **unchanged** by a reversal, and the reversed order
  stays in the date window it was *paid* in — asserted by reversing an order whose `settled_at` is in a closed
  window and reading the report for that window again, which is the case a `reverse` that reused `settle(...)`
  would break. **The index swap** is asserted the way V22's own commit justified itself: the attribution query's
  plan for a campaign with the widened filter is read with `explain` and must still be an index scan on
  `promotion_reservations_attributed_idx` rather than a scan that filters `settled_at` row by row, and
  `promotion_reservations_redeemed_idx` no longer exists (§4.1 statement 8, D48). **The
  double-free case (§13.5 finding 1)**: on a campaign with `maximum_redemptions = 1` whose only order is fully refunded,
  exactly **one** further checkout succeeds and a second is refused — asserted through `PromotionQueryService` (the
  menu-visibility read) and through `reserve` (the checkout write), because both express the limit and neither
  changed.
- `StaffOrderRefundAccessIT`: a `KITCHEN` token is refused on both write routes; on `getStaffOrder` and
  `listStaffOrders` it receives `refunds` as an empty array and `refundState`, `refundedCentavos`,
  `refundableCentavos`, `refundPendingCentavos`, `refundsUnavailable` and `lastAction` absent, field by field, while `cancelledAt`,
  `cancelledQuantity`, `orderItemId` and `refundableQuantity` are present (§5.3). "Absent" is asserted as the JSON
  key being missing, not as a null, which is why §5.3 keeps those fields out of `required` and why
  `OpenApiContractTest` checks the `required` lists rather than only the property sets. An `ADMIN` of another
  restaurant gets the same `404` as an unknown id; the three enforcement layers each refuse on their own.
- `RefundClaimLinkIT`: a fake refund that returns a claim link stores it, exposes it to an `ADMIN` and on the
  order's public status page, omits it for a `KITCHEN` caller, and never writes it to a log (asserted against a
  captured appender) (D42).
- `TenantIsolationIT` additions: cross-tenant cases for `order_refunds`, `order_refund_lines` and
  `order_staff_actions`, including the composite foreign keys refusing another restaurant's order, payment,
  snapshot and staff member.
- `MigrationOnPopulatedDataIT` additions: §4.2.
- `OpenApiContractTest` additions: §5.3.
- `ModuleBoundaryTest`: no new rule and no exemption, and **green with every new class in place** — asserted, not
  assumed (§6.1). In particular no class in `payment` depends on `OrderStaffAction` or
  `OrderStaffActionRepository`: `RefundService` and `PaymentExpiryService` reach the action trail only through
  `OrderAmendment.recordAction` and `actionCounts`. Every new entity implements `TenantScoped` and every new
  repository method names `RestaurantId`, which the same test requires.
- `KitchenSseIT` addition: a cancel closes the ticket for a connected screen, and a line void produces **exactly
  one** `order-amended` frame and **no** `order-status-changed` one — the assertion that
  `TenantOrderEventBroker.onOrderAmended` exists and that the status path was not reused for an amendment (D33,
  §6.1).

### 10.3 Web (Vitest)

`admin-schemas.test.ts` (no new field stripped, per schema), `order-view` and `payment-view` formatting of the new
totals, `RefundDialog` (reason required, note required for Other, amount bounded, line steppers bounded, one
`clientRequestId` per dialog, confirm disabled while in flight, each problem code mapped to its own sentence),
`OrderDetailsDialog` (refund history, failed-refund notice, the owed-money notice, actions hidden when not
allowed, and "Refund…" disabled with its own sentence for each `refundsUnavailable` value while "Cancel order"
stays enabled), `PaymentList` and
`PaymentSummaryCards`, and on the customer side `order-schema` (the new fields survive parsing), `order-model`
(`CANCELLED` copy and final status) and `OrderStatus` (the refund card, the claim-link card and the cancelled
timeline).

`KitchenBoard` gets a case for each of the four `leavesBoard` sites (D46): a `CANCELLED` hint removes the ticket
from the live list; a `CANCELLED` hint newer than a board snapshot keeps it removed across a refetch; a
`CANCELLED` hint for an order whose completion is pending settles that completion and does **not** restore the
ticket; and the whole `NEW -> PREPARING -> COMPLETED` two-tap sequence, including undo inside the grace period,
still behaves exactly as it does today. Plus: an `order-amended` event refetches, and a cancelled quantity renders
as text.

`RefundDialog` also asserts the three success codes: `201` shows the settled amount, `202` shows the "confirming"
sentence with the refund still pending, `200` shows the existing refund without creating another.

Two more web cases cover the fixes that are only visible in the browser. `admin-schemas.test.ts` asserts that a
staff order detail payload keeps `orderItemId` through parsing, because a stripped id makes the line mode
unbuildable with no type error to warn anyone (D49), and that a kitchen-shaped payload with the omitted keys
genuinely absent still parses. `OrderDetailsDialog` asserts the owed-money notice of D47: a `CANCELLED` order with
`refundableCentavos > 0` and no in-flight refund shows the notice with the amount and keeps "Refund…" enabled with
`FULL` preselected, the sub-peso variant shows the "settle it with the diner" sentence instead, and a `CANCELLED`
order with `refundableCentavos = 0` shows neither. It also asserts that **"Cancel order" is absent on a
`CANCELLED` order** in both of those states, so the one refusal §5.4 widened (`order-not-cancellable` on an
already-cancelled order) is a backstop the console never reaches, and that the cancel dialog keeps one
`clientRequestId` for its lifetime so a double tap is the replay §6.3 defines rather than a second act.

### 10.4 End to end (Playwright, fake gateway)

`e2e/order-refunds.spec.ts`, following `restaurant-settings.spec.ts` and `staff-management.spec.ts`:

1. a diner scans, orders, pays through the fake checkout, and the ticket appears on the kitchen board;
2. an administrator refunds one line with a reason; the diner's page shows "Partly refunded" with the amount, and
   the kitchen ticket shows the cancelled unit after the `order-amended` refetch;
3. a second paid order is cancelled; the kitchen board drops the ticket live, the diner's page shows "Order
   cancelled" with the full refund and the public reason sentence, and the Payments screen shows the refunded total
   and net collected;
4. an unpaid order is cancelled and a later checkout attempt with the same request key is refused;
5. with `refund-outcome=pending`, a refund shows "we're confirming this refund" until the test endpoint settles it;
   and while it is pending the administrator cancels the order: the kitchen board drops the ticket, the order shows
   the owed-money notice with the amount, and after the test endpoint settles the pending refund a `FULL` refund
   finishes the money leg and the notice goes (D47);
6. with `refund-claim-link=true`, a refund shows the claim link to the administrator and on the diner's status
   page, and the diner's page leads with "Claim your refund" (D42);
7. a `KITCHEN` user sees no refund actions and no refund amounts — and the spec asserts this against the API
   directly with a kitchen token as well as in the UI, because the API is where the rule lives (§5.3);
8. axe passes on the refund dialog, and the refund notices are live regions.

Every refund step above depends on the fake payment carrying a `provider_payment_id`, which §8 now makes it do;
without that change steps 2, 3, 5 and 6 would all be refused with `409 refund-unavailable`.

### 10.5 Running it

`pnpm lint`, `pnpm typecheck`, `pnpm check:api`, `pnpm scan:secrets`, `pnpm test`,
`./mvnw -f services/api/pom.xml verify` (which includes `ModuleBoundaryTest`, `OpenApiContractTest` and
`MigrationOnPopulatedDataIT`), then `pnpm e2e` against the local stack with the fake gateway. The final commit
records the counts, as the previous two items did.

### 10.6 What is easy and what is hard to test

Easy and worth the most: the calculator (pure, so the money rules are provable by loop rather than by example, and
the D45 self-check turns the one assumption it rests on into an assertion), the database guards (a few `insert` and
`update` statements prove the ledger properties), and the refusal matrix (one integration test per row of §6.9).
Testable with a stub gateway, which the payment feature already does: timeouts, rejections, unsafe answers, every
error code of §7.8, pending refunds, claim links and the reconciliation pass.

Hard and deliberately not attempted here: the live PayMongo refund API. The documentation of §7 is now the
specification the stub is written against, so the stub's shapes are taken from real published examples rather than
guesses, but whether PayMongo behaves as documented is a fact about PayMongo. §11 is the gate for exactly the
handful of claims that could still be wrong, and each of them is a property rather than code — which is the
property that keeps a wrong fact cheap.

Still untested automatically, and accepted: whether PayMongo honours its documented per-method windows to the day
(the two-day margin absorbs a small error), and whether the create path is `/refunds` or `/v1/refunds` (§7.1
records that the documentation says both; §11 step 1 settles it and it is a property).

## 11. Manual PayMongo sandbox checklist

§7 is sourced, so this list is no longer a discovery exercise. It is the verification of the claims that could
still be wrong in practice and of the three things the documentation itself leaves open. To be run by a human
against a PayMongo **test** account whose keys are stored for one tenant, before the first live refund, recording
for each line the date, the request, the status and the exact response shape. Record the results in
`docs/runbooks/paymongo-webhooks.md` beside the §7 table.

**The three open questions, first, because each one is a property.**

1. **Which create path works.** `POST` a refund to `https://api.paymongo.com/v1/refunds` and to
   `https://api.paymongo.com/refunds` and record which answers. [R2] says the second, [R7] the first (§7.1). Set
   `quickdish.payment.paymongo.refund-url` accordingly and record the answer in the runbook so the next reader
   does not have to repeat it.
2. **Whether `requested_by_customer` is accepted.** Create one refund with it and one with `others`. [R7] omits it
   while [R1], [R2] and [R8] list it (§7.2). If it is refused, set `quickdish.refund.provider-reasons` to the
   three-value mapping.
3. **Whether the QR Ph host is required.** Create a QR Ph refund at `https://refunds-api.paymongo.com/v1/refunds`
   and, separately, at the ordinary host, and record whether the ordinary host also returns a `transfer_link`. If
   it does, one URL property can serve both and the method-dependent host choice becomes dead configuration.
4. **Whether the listing answers on the same base.** `GET {refund-url}?data.attributes.payment_id=pay_…` and
   `GET {refund-url}/{refund id}` against the base step 1 settled, and record that both answer. The safety net's
   only tool is the listing (D17), and §6.9 makes an unreachable provider a quiet `WARN`, so a list URL on the
   wrong base is a net that fails silently for ever (§7.1).
5. **Which error vocabulary the sandbox returns.** Force an over-refund and a refund of an unknown payment id, and
   record whether the body carries [R9]'s `parameter_above_maximum` / `resource_not_found` or [R7]'s
   `refund_amount_exceeds_payment` / `payment_not_found`. The classification accepts both (§7.8); this records
   which one is real.

**Then the behaviour the design depends on.**

4. Pay a test order by card. Refund it in full through QuickDish. Confirm: a `200`-class answer (§7.1 says `200`,
   not `201`), an id matching `ref_`, a status among the documented four, the amount equal to the request, the
   order `CANCELLED`, the refund `SUCCEEDED` or `PENDING`, and the payment counters correct.
5. Repeat with a partial refund of the same payment, then a second partial refund that would exceed the remainder,
   and confirm QuickDish refuses the second one before PayMongo is called.
6. **Confirm the per-payment serialisation of D40.** Create a refund that stays `processing`, then ask for a second
   refund of the same payment. Confirm QuickDish refuses it with `409 refund-in-progress` without calling
   PayMongo, and then confirm by hand (a direct `POST`) that PayMongo would also have refused it with
   `resource_processing_state`. If PayMongo accepts it, record that: the refusal is still a reasonable product
   rule, but it stops being a mirror of the provider's and D40's reasoning should be revisited.
7. **Confirm the 100-centavo minimum of D41.** `POST` a refund of 99 centavos by hand and record the error code.
8. Resend the same refund request with the same `Idempotency-Key` within the hour and record whether PayMongo
   returns the original refund. Then **wait past 24 hours and resend again**, and confirm it creates a second
   refund — [R5] says keys expire, and this is the behaviour that makes D17's list-before-resend mandatory rather
   than merely prudent. If a second refund appears, refund it back and note the amount.
9. `GET` the payment's refunds with `data.attributes.payment_id` and confirm the listing shape the reconciliation
   pass parses, for a payment with no refunds, one with two, and one with more than ten (that `has_more` and
   `after` behave as [R4] describes). Confirm `metadata.quickdish_refund_id` comes back on each entry (D43); if it
   does not, the pass loses its exact key and falls back to amount matching, which must then be recorded as a
   known limitation.
10. Confirm `payment.refunded` arrives at the test endpoint, is verified with the restaurant's own secret, and
    settles our row within the 10-second budget; confirm a `payment.refund.updated` carrying `processing` leaves
    the row `PENDING`; then redeliver from the dashboard and confirm the second delivery is a harmless repeat.
11. Refund a payment from PayMongo's dashboard, outside QuickDish, and confirm the event is recorded as
    `REFUND_UNTRACKED` with the payment carrying both `EXTERNAL_REFUND` and `reconciled_at`, and nothing invented.
12. Repeat step 4 for **GCash, Maya and QR Ph**, which are the three methods whose §7.7 rules are most specific.
    For each record whether a partial refund is accepted, how long it takes to reach `succeeded`, and the oldest
    payment that can still be refunded. For Maya, attempt a partial refund on the day of payment and confirm it is
    refused (§7.7). For QR Ph, confirm a `transfer_link` comes back, claim it as the diner, and confirm the row
    reaches `SUCCEEDED`; then create a second one and **let it expire** to confirm it becomes `failed` and our
    pass records it as `FAILED` rather than leaving it pending for ever (D42).
13. Try a refund older than the configured window and confirm QuickDish refuses it without calling PayMongo.
14. Drain the test account's payout balance below a refund amount if the sandbox allows it, and confirm
    `available_balance_insufficient` is classified as the table in §7.8 says and shows its own staff sentence.
15. Force a timeout (block the API host, or point the refund URL at a sink) and confirm the refund stays
    `REQUESTED`, the caller gets `202` with the refund in the body (D38), and the reconciliation pass settles it
    from the listing within two passes.
16. Confirm no log line, API response or problem detail from any of the above contains a secret key, a webhook
    secret, an unmasked provider id, a refund claim link or a diner value.
17. Only then switch the tenant to `LIVE` and repeat steps 4 and 10 with the smallest possible real amount — which
    is ₱1.00, the provider minimum — and reconcile it against the PayMongo dashboard.

## 12. Out of scope

- **Adding items to a paid order** (D11). The clean way is a second order on the same table, which is the table-tab
  and split-bill project (gap #4).
- **Editing prices, modifiers or notes on a placed order.** The order snapshots are immutable by design, and D10
  explains why the only honest edit is a line refund.
- **Cash or over-the-counter refunds.** There is no cash flow in the product yet (gap #5), so a refund is always a
  provider refund. When cash arrives, `order_refunds.provider` is the seam: a `CASH` provider with no gateway call.
- **A general audit log and a staff-facing view of `order_staff_actions`** (gap #15). The rows are written and
  documented for SQL; the screen, filters, paging and retention belong with the audit-log work.
- **Refund-aware sales and promotion reporting** (gaps #6 and #14). The numbers are all recorded, and the report
  that nets them is the reporting project. `PromotionAnalyticsService` keeps answering "what did this campaign
  sell", which is why D48 widens its filter rather than letting refunds quietly shrink it; a campaign report that
  also shows what came back is the reporting project's job.
- **Finishing an owed money leg automatically** (D47). When a provider rule blocks the refund of a cancel, the
  remaining amount stays owed, visible on the order, in the copy and on the `quickdish.refund.owed` gauge, and an
  administrator finishes it with one named action. QuickDish does not create that refund by itself, because every
  money move here has an actor and a reason, and the one component that could do it (the reconciliation pass) is
  deliberately a settler rather than a writer. A background chaser is a reasonable follow-on once there is an
  operations queue to put it in.
- **Returning a residue below PayMongo's 100-centavo minimum** (D41, D47). A cancel can leave 1–99 centavos that
  the provider will not move. The design reports it and tells the restaurant to settle it at the table rather than
  rounding it up (which would over-refund and break D7's telescoping) or hiding it.
- **Reconciling a refund made outside QuickDish** (D15, §6.7). A refund entered in PayMongo's own dashboard arrives
  as `REFUND_UNTRACKED` and is not written into `order_refunds`, because a money row with no actor and no reason
  does not belong in an append-only trail. The consequence is stated rather than hidden: that payment's
  `refundableCentavos` overstates what is really left, so the product refuses further refunds on it and tells the
  administrator to settle it in the dashboard. Importing external refunds — with a synthetic actor, a reconciliation
  screen and a way to adopt them into the counters — is a follow-on that belongs with the audit-log and reporting
  work, where there is somewhere to review them.
- **A BIR credit note or amended receipt** (gap #2). This design records every component a credit note needs
  (gross, promotion, VAT-exempt and statutory amounts per refund, with the actor, reason and time), and the receipt
  artefact itself is roadmap item 4.
- **Partially reversing a promotion's budget**, and the corner case where a partial refund removes exactly the line
  a free-item or BOGO campaign added (D19). The workaround is a full refund and a new order; the case is rare and
  the alternative makes "redemptions" ambiguous.
- **A diner refund email** (D31). No diner email is captured anywhere in the product; the extension point is one
  `EmailKind` value.
- **Reversing the unmasked `providerSessionId` in the existing checkout log line** (D35). New code holds the
  stricter line; changing the old one is a separate, low-risk cleanup.
- **Disputes and chargebacks.** PayMongo refuses a refund of a disputed payment (`resource_disputed_state`, §7.8)
  and has a separate dispute API. This design classifies that refusal and says so in the UI; handling a dispute is
  its own feature with its own evidence-upload flow.
- **The six payment methods QuickDish does not store.** `payments_method_valid` allows `card`, `gcash`, `paymaya`
  and `qrph`, so GrabPay, ShopeePay, BPI, BillEase, Brankas and UnionBank cannot reach a payment row and their
  policy rows would be dead configuration. §7.7 records their published rules so that enabling one later is a data
  change, and notes the two that would need more than a window: a Brankas refund is paid to the restaurant's own
  bank account, and UnionBank cannot be refunded at all.
- **Multi-replica operation.** The kitchen stream is still one process's memory, as the existing design records;
  nothing here makes that worse, and the refund worker and reconciliation pass are already safe on several
  instances (`FOR UPDATE SKIP LOCKED` and leases).

## 13. Responses to the design reviews

Four reviews so far, all in `.agents/tasks/order-refunds/` (`design-review.json`, `design-review.md`). Where an
older response and a newer fix disagree, the newer review wins and the older row says so.

### 13.1 Review 5 — `CHANGES_REQUESTED` (0 HIGH, 6 MEDIUM, 9 NIT) against commit `4c75f59`

All six MEDIUMs are fixed here, and the NITs that change what an implementer would write are fixed with them.

| # | Fix |
|---|---|
| 1 MEDIUM | §6.4 now states the real shape of `allocate`'s operands (a payable-sized number times a **gross**-sized one, because `prev.merchant`, `prev.vat_exempt` and `prev.discount` are bounded by the gross) and adds the second guard, `quickdish.refund.max-order-gross`, beside `max-order-payable`. Both default to `2_000_000_000`, both are validated at startup, both raise `409 refund-order-too-large` as a money gate, and together they give `2 × payable × gross ≤ 8 × 10¹⁸`. The order-total ceiling is corrected to ≈ `5 × 10¹³` centavos, naming `modifier_options_delta_valid` × `MAX_OPTIONS_PER_LINE` as the term the earlier figure omitted. §5.4 names both bounds. |
| 2 MEDIUM | Transaction A now writes `next_attempt_at = now + quickdish.refund.initial-backoff` on insert, and §6.8 step 1 says why: `null <= now()` is unknown in Postgres, so the row whose transaction B never ran — the one the safety net exists for — would otherwise be invisible for ever and would strand `refund_pending_centavos` against every later refund of that payment. |
| 3 MEDIUM | §6.12 states that the per-order cap is **not** applied to `cancelStaffOrder` at all, with the reason (an order at ten money actions would become uncancellable and leave a live ticket no staff action can remove, which contradicts D47). The per-restaurant cap, which has a one-hour window, stays a fulfilment gate on both operations. |
| 4 MEDIUM | `payment/RefundLineQuery.java` is the one read port `ordering` uses for `cancelledQuantity` and `refundableQuantity`, `OrderAmendment.voidLines` is stated to write no quantities, and §6.11 carries the invariant with the `ModuleBoundaryTest` gap that makes it worth asserting in SQL. |
| 5 MEDIUM | `PublicOrderRefund` gains `refundPendingCentavos` in `required`, which is what §9.3's "We're returning ₱142.86" and "Claim your ₱142.86 refund" render from; `refundedCentavos` counts `SUCCEEDED` refunds only and a QR Ph refund never reaches that state until the diner claims it. |
| 6 MEDIUM | `PaymentGateway.refundCapabilities()` is dropped. Rule 6 is `RefundPolicy`'s alone, under the fake gateway too, and §8 no longer claims otherwise. |
| 7–15 NIT | `OrderRules` becomes a `public final class` (a `public` method on a package-private class would not compile from `payment`); `cancel`, `voidLines` and `lockedState` have signatures and the method count is corrected to six; the `201` carries no `Location`; the seven missing problem codes have copy and an unrecognised code has a stated fallback sentence; §7.8 carries [R7]'s three alternative error names mapped to the same rows; §7.1 derives the list and retrieve URLs from `refund-url` and §11 gains two steps; the candidate locators take the provider; `OrderAction` and `StaffOrderLastAction` are declared schemas; and the refund replay returns `200` for a key that names a refund of this order whichever operation created it. |

### 13.2 Review 4 — `CHANGES_REQUESTED` (0 HIGH, 3 MEDIUM, 8 NIT) against commit `b363401`

All 11 findings are fixed. None is backlogged, none is disputed and none is downgraded. The review closed all 13
of review 3's findings and found nothing it had reopened. Two of its three MEDIUMs are the same kind of defect in
different places — a contract stated in prose that three of the four code paths underneath it cannot honour — and
the third is the first finding in four reviews to catch a claim about the repo that is simply not in the repo
(`OrderCentavos` has no maximum). I re-read every line it cites: `products_price_valid` is
`between 0 and 100000000` on a **unit price** (`V3__catalog.sql:69`), `OrderRules.MAX_QUANTITY` is 99 (line 14) and
`MAX_LINES` is 50 (line 16), `OrderCentavos` carries `minimum: 0` and a description that says a total may exceed a
single price, `promotion_reservations_promotion_idx` is `(restaurant_id, promotion_id, state, created_at)`
(`V19:69-70`), `KitchenEvent` declares three type constants at lines 25-27, `TenantOrderEventBroker` has three
`AFTER_COMMIT` listeners at 198, 209 and 216, `PublicOrderItem.required` has eight entries (`quickdish.yaml:5426`)
and `KitchenOrderItem.required` four (5549), and `statutoryCandidate(...)` prices a line as
`lineTotal − (retainedByLine + keptByLine)` with both maps built from amounts (166-175). Every one held.

| # | Severity | Response |
|---|---|---|
| 1 | MEDIUM | Fixed, taking the review's wording. §6.4 gains a paragraph that divides the labour explicitly: `candidates(facts, claimType, classification)` recomputes `footprints`, `retainedByLine` and `keptByLine` from its `facts` argument on every call and takes from `classification` only the frozen sets and counts, with `supersededApplicationIds` replacing the re-measurement of each comparable application's eligible footprint; **no amount is ever taken from the classification**. The review's counter-example is written out with the `Math.subtractExact(0, 10)` outcome it produces, because that is the sentence an implementer needs. The three-component spelling of `Classification` is deleted and the four-component record stands. D44 gains the one-line version ("frozen means the partition, not the amounts"). `RefundCalculatorTest` gains the kept-application case asserting a scaled merchant component, no negative line gross and non-negative components; `BestEligibleDiscountSelectorTest` gains the one-kept-one-superseded fixture asserting `select(input)` is unchanged. |
| 2 | MEDIUM | Fixed, taking the review's SQL and its rule verbatim in substance. `order_staff_actions` gains `client_request_id uuid` and `order_staff_actions_client_request_key unique (restaurant_id, client_request_id)`, nullable so the expiry pass (which has no caller) still inserts and Postgres's distinct-nulls rule admits any number of such rows. `StaffActionRecord` and `PaymentExpiryService.StaffCancel` both carry the key, `OrderAmendment` gains `findActionByClientRequestId`, and §6.3 states the cancel replay as its own paragraph before §3.3's rules: `200` when nothing is owed, `202` with the owed amount when a money leg is open, `409 request-key-reused` for a key naming another order. One thing the review did not raise follows from the same change and is stated with it: a refund writes **both** rows with the key, so `createOrderRefund` runs the same lookup and answers `409 request-key-reused` for a cancel's key instead of hitting a constraint violation at insert. `OrderCancellationIT` gains the four replay shapes. |
| 3 | MEDIUM | Fixed, all three edits, with the guard the review asked for rather than the overflow argument. §6.4 now states the real bound (unit price ≤ 10⁸ × 99 units × 50 lines ≈ `5 × 10¹¹`, and `OrderCentavos` with only `minimum: 0`), explains that `2 × x × a` therefore throws above `2³¹` centavos on an order the schema permits, and introduces `quickdish.refund.max-order-payable` (default `2_000_000_000`) enforced by `RefundRules` as `409 refund-order-too-large` before anything is computed — so the property is what keeps the arithmetic inside `long` and `multiplyExact` is only a backstop. The code joins §5.4, §6.9 (`ERROR`, order number and payable) and §3.3 rule 9 as a **money** gate, so a cancel of such an order still stops the kitchen and reports the amount owed (D47). `amountCentavos`'s `maximum` becomes `2000000000`, with the paragraph naming the ₱2,000,000-order case the old `100000000` would have refused with a `400`, and `RefundProperties` validates at startup that the configured ceiling never exceeds the contract's. `AllocateTest` gains the `2³¹ ∓ 1` boundary and `OrderRefundIT` the ₱1,500,000 refund. |
| 4 | NIT | Fixed, taking the review's three-resource order. D14 is restated as "refund row, then payment, then order", with transaction A starting at the payment because it inserts, and §6.3 step 3 and §6.6's deadlock row both repeat it. `RefundLedgerIT` gains the concurrent transaction-B-and-webhook case. |
| 5 | NIT | Fixed, both halves. §5.4's `order-not-cancellable` now reads "`COMPLETED`, `PAYMENT_FAILED` or already `CANCELLED` (including a `CANCELLED` order that still owes a refund — finish the money leg with `Refund…`)", §3.3 gains a short paragraph explaining why rule 3 lets that order past and §3.1's status check catches it, and §9.1 hides "Cancel order" on a `CANCELLED` order so the refusal is the backstop rather than the path. Asserted in `OrderCancellationIT` and in the `OrderDetailsDialog` Vitest case. |
| 6 | NIT | Fixed, taking the review's decision. D9: the mode is the `kind` of the newest **non-`FAILED`** `AMOUNT` or `LINES` refund of the payment — the same row set the chain head and `c(line)` use — so a failed attempt leaves the order with no mode. §3.3's `FAILED` paragraph gains it as a fourth bullet and rule 8 says it inline. `OrderRefundIT` gains the rejected-`LINES`-then-accepted-`AMOUNT` case and keeps the accepted-`LINES`-then-`AMOUNT` refusal beside it. |
| 7 | NIT | Fixed. §6.4 gains a paragraph under the column table: a `FULL` refund is passed as `amountCentavos = prev.payable`, which the `a == prev.payable` branch takes exactly, so every money column is zero and `remaining` is null; it also notes that routing `FULL` through the amount branch means one code path rather than relying on the line mode reaching the same row by coincidence, and why that is consistent with D9. The `@param amountCentavos` Javadoc says the same. |
| 8 | NIT | Fixed, taking the review's wording. §5.1's cell reads "`202` when the refund is still `REQUESTED` or the money leg was dropped; `200` otherwise, including a refund the provider accepted as `PENDING`", and the paragraph on the three codes now defines `202` as "this product has not yet heard a decision" rather than "not settled", which is what makes `PENDING` a `201`/`200`. Both asserted in `OrderCancellationIT`. |
| 9 | NIT | Fixed in all three places, naming the four columns in two of them: `promotion_reservations_promotion_idx` is `(restaurant_id, promotion_id, state, created_at)`, "an index that ends in `created_at` rather than `settled_at`". The conclusion is unchanged. |
| 10 | NIT | Fixed, taking the review's sentence. §5.3 states that `cancelledQuantity` is always computable, joins `required` on both `PublicOrderItem` and `KitchenOrderItem` as a plain `integer`, and spells out both resulting lists against the current ones. The same paragraph settles `StaffOrderItem.orderItemId` and `refundableQuantity` — with one correction to the review's reasoning, which assumed a kitchen caller never meets `StaffOrderItem`: it does, because `SecurityConfiguration` grants `getStaffOrder` to `KITCHEN` and §5.3 deliberately keeps both fields for it, so they are required for the same reason rather than for a different one. |
| 11 | NIT | Fixed, taking the review's two rows. §6.1 gains `kitchen/KitchenEvent.java` (adds `ORDER_AMENDED` beside the three constants at lines 25-27) and `kitchen/TenantOrderEventBroker.java` (a fourth `AFTER_COMMIT` listener beside those at 198, 209 and 216, publishing a hint with no line data), and §6.3 names `onOrderAmended` as the thing that turns `OrderAmendedEvent` into the hint and states that a line void publishes no `order-status-changed`. `KitchenSseIT` asserts exactly one `order-amended` frame and none of the other. |

The review's two unverified-citation notes are taken as well: D48's `PromotionAnalyticsService.java:65-90` is the
CTE whose filter is at line 82, and D44's `BestEligibleDiscountSelector.java:100-150` spans `classify` (99-115) and
`dropped` (122-146). Both now read as the review wrote them where they are quoted. §7's PayMongo facts remain as
review 3 read them from the live pages on 13 December 2026; this review had no network access and §11 is still the
gate for the three the documentation leaves open.

### 13.3 Review 3 — `CHANGES_REQUESTED` (0 HIGH, 7 MEDIUM, 6 NIT) against commit `927cefa`

All 13 findings are fixed. None is backlogged and none is disputed. The review re-checked review 2's 15 findings
and closed 13 outright, two "closed but incomplete" — the incomplete halves are its findings 3 and 5 below. It was
the first review with network access, so §7's PayMongo facts were read from the live pages rather than taken on
trust; every one of them held except the two this revision corrects (findings 4 and 12). Every code claim it made
that I re-read against the worktree was accurate, including the two statutory identities of finding 1, which I
re-derived from `StatutoryDiscountCalculator` (`eligible_base = vatable_base + eligible_not_vatable_gross` and
`vat_exempt = eligible_vatable_gross - vatable_base`, so `vat_exempt = eligible_gross - eligible_base` exactly).

| # | Severity | Response |
|---|---|---|
| 1 | MEDIUM | Fixed, taking the review's fix. Amount mode now prorates two components and derives the third: `vat_exempt` and `eligible_gross` are prorated as before, and `eligible_base = eligible_gross - (prev.vat_exempt - vatΔ)` is derived last and never prorated — the same reasoning that already made `non_eligible` derived. §6.4 adds a paragraph stating both identities, why only one of them can be preserved, and why `discount_centavos` is deliberately **not** re-derived as 20% of the new base (the refund's statutory component has to telescope, D7; re-deriving it would make the chain unexplainable in exchange for a prettier single row). D45's bounds check gains `vat_exempt = eligible_gross - eligible_base` and `eligible_base >= 0` on every written remainder row, §4.1 statement 7 now says plainly that the table carries two identities no constraint covers and which of them is deliberately false in amount mode, and `RefundCalculatorTest` and `RefundCalculationPersistenceIT` both assert them — the latter on the promoted, statutory-claimed amount-mode case. |
| 2 | MEDIUM | Fixed, taking the review's rule verbatim in substance. §6.4 now defines the per-line money once, for every mode: `gross_centavos = G_i` and `amount_centavos = allocate(A, cumG_i, G) - allocate(A, cumG_(i-1), G)`, with the note that differences of one cumulative allocation sum to `A` exactly so the property is a consequence of the formula rather than a hope about rounding, and that `G = 0` is D37's void. §6.3 now references that rule instead of citing a §6.4 paragraph that did not exist. One thing the review's fix left implicit and the text now states: `gross_centavos` per line deliberately does **not** sum to the refund's own gross on a `FULL` refund that follows an `AMOUNT` refund, because the amount refund reduced the remaining gross without taking a unit off any line — so only `amount_centavos` is tied to anything, which is also why no constraint ties the grosses. `RefundCalculatorTest` gets the sum property over several splits, including a free reward line among the refunded lines and that `FULL`-after-`AMOUNT` case. |
| 3 | MEDIUM | Fixed, taking the review's types with one simplification. New `discount/SelectionFacts.java` (public, the three lists, reusing `SelectionInput`'s nested record types) and `discount/OrderFacts.java` (package-private, `OrderFacts(SelectionFacts facts, PricedLineKeys keys)` with `PricedLineKeys(Map<Integer, UUID> orderItemIdByPosition, Map<Integer, Integer> quantityByPosition)`); the private `selectionFacts(...)` becomes a private `orderFacts(TenantId, UUID)` — the same query with `i.id` and `i.quantity` added — which the refund path calls directly and which `selectionFacts(...)` wraps for the claimed path only. The contradiction is gone because `SelectionInput` and `SelectionLine` are now stated to be **untouched**, with a paragraph in §6.1 saying why (the audited record keeps its shape and `fromEvaluation` keeps compiling with no null ids), and they are deliberately absent from the files table. The simplification: no `facts()` accessor is added either — `select(input)` wraps its own three lists inline, so `SelectionInput` really is unchanged rather than nearly unchanged. `BestEligibleDiscountSelectorTest` asserts `select(input)` is unchanged on every existing fixture, including `fromEvaluation`'s. |
| 4 | MEDIUM | Fixed, taking the review's cell. §7.7's policy table now reads, for `paymaya`: partial "yes, from the day after `paid_at`", with the extra rule stating the refusal in the direction the service enforces it and that a full refund is allowed on any day inside the window. The inverted cell was the one an implementer would have transcribed into `RefundProperties`, so `RefundPolicyTest` is rewritten to assert all four corners explicitly — full accepted on day 0 and day 5, partial refused on day 0 and accepted one minute after midnight Manila time — and the bullet says that inverting it is the one way to get this rule wrong. §7.7's prose and §3.3 were already right and are unchanged. |
| 5 | MEDIUM | Fixed, taking the review's SQL. V27 statement 8 now drops `promotion_reservations_redeemed_idx` and creates `promotion_reservations_attributed_idx` with the same columns and `where state in ('REDEEMED','REVERSED')`, with the reason in a comment, and the text explains the predicate-implication rule that makes the swap necessary (a widened filter does not imply the partial index's predicate, so the planner falls back to an index that ends in `created_at` rather than `settled_at` — the row-by-row date filtering V22 existed to remove). §4.2 records it as an index swap with no row rewrite and notes the two statements are adjacent so no window exists without an index; §6.5 and D48 no longer call the change "exactly one place"; `MigrationOnPopulatedDataIT` asserts the old index is gone and the new one exists; and `PromotionRefundReversalIT` re-measures the plan with `explain`, as the V22 commit did. |
| 6 | MEDIUM | Fixed, deciding it the review's way. An order with **no payment row** takes the paid-cancel flow with an empty money leg — `CANCEL_PAID`, `refund_id = null`, no refund row, no remainder snapshot, no provider call, and `reverse(...)` called because `ZeroPayOrderRelease` left the reservations `REDEEMED` — while rule 4's unpaid routing applies only when a payment row exists and is `CREATING` or `PENDING`. §3.3's rule 4 note is rewritten to say that and to name the consequence of the other choice (the unpaid flow's `release(...)` touches only `RESERVED` rows, so the campaign would keep a redemption slot and a budget charge for an annulled order, which is what D19 exists to prevent); §6.3's last paragraph splits the zero-amount cancel into its two shapes; §6.5's table gains the zero-pay row; D37 names the no-payment-row case. `OrderCancellationIT` gets the case, asserting the freed slot on a `maximum_redemptions = 1` campaign, because every other assertion would pass with the wrong routing. |
| 7 | MEDIUM | Fixed, all three parts, plus the contract field the UI gate needs. D15 and §6.11 now state the invariant as what it is — never give back more than this product took, **as recorded by this product's own refunds** — and name the external refund as the one case where the provider, not the database, is the binding limit. §6.7 says a payment noted `EXTERNAL_REFUND` is closed to further refunds (`409 refund-unavailable`, before the gateway), and §5.4's entry for that code is widened to both causes. §9.1 disables "Refund…" with the review's sentence (§9.3), and because `StaffOrderDetail` carried no payment reconciliation code, it gains one derived nullable field, `refundsUnavailable` (`RefundsUnavailableReason`: `EXTERNAL_REFUND`, `NO_PROVIDER_PAYMENT_ID`), `ADMIN`-only and in the Zod schema — without it Zod would strip the one field the disabled state reads. The cancel stays enabled in both states, because the fulfilment leg is unconditional (D47). §12 records reconciling an out-of-product refund as out of scope with its reason and its consequence, and `RefundWebhookIT` asserts the refusal never reaches the gateway. |
| 8 | NIT | Fixed with the review's wording. §6.4 now says `L / q` is exact because `PricedOrder.PricedLine` is built as `quantity × (unit price + option deltas)` at checkout, states that `order_items_line_total_valid` is an inequality that proves nothing here and why it is one (modifier deltas), and points at the calculator's own assertion and §6.9's row as the actual guard. |
| 9 | NIT | Fixed by taking the review's first option. `request-key-reused` is added to §5.4 and raised from `RefundRules` with that problem code; §6.3 says the code is new, that `OrderRules.requestKeyReused()` carries none and renders as `conflict`, and that the existing refusal is deliberately left alone rather than having an established checkout `type` changed by this work. §5.4 gains a sentence that `OpenApiContractTest` asserts the declared code list. |
| 10 | NIT | Fixed with the review's code and propagation. New `refund-calculation-unavailable` in §5.4; `recordRefundRemainder` declares `@throws ApiProblemException` for it so the refusal travels as a `409` from `discount` instead of becoming a `500`; §6.4 says why it is not folded into `refund-unavailable` (that code is defined for a payment-side cause) and why it is not one of §3.3's ten rules (the rules are facts checked before anything is computed; this is the calculation reporting that it cannot proceed); §6.9 gains the row with `ERROR` and the order number. |
| 11 | NIT | Fixed. §6.1 gives `reverse` its signature with `@Transactional(propagation = Propagation.MANDATORY)` and the reason, contrasting it with `release`'s plain `@Transactional` so the inconsistency is a decision rather than an accident. |
| 12 | NIT | Fixed with the review's split. §7.3's other-attributes row keeps `balance_transaction_id`, `payout_id`, `available_at` and `refunded_at` against [R1], [R2], [R3], and `transfer_link` moves to its own row sourced to [R2], [R4], [R8] with a note that it is absent from the refund-resource page. |
| 13 | NIT | Fixed, taking the review's rule. §6.7 now opens by naming the existing post-verification check (`event.eventId() != null && sessionId.equals(event.sessionId())`) and what it is for, then states the refund form: a non-null `eventId` plus the body's `refundPaymentId` or `refundId` agreeing with whichever identifier the candidate lookup used, with anything else acknowledged and ignored as today. `PayMongoEventTest` and `RefundWebhookIT` cover both agreements and both disagreements. |

### 13.4 Review 2 — `CHANGES_REQUESTED` (2 HIGH, 6 MEDIUM, 7 NIT) against commit `2dc44f9`

All 15 findings are fixed. None is backlogged and none is disputed. The review re-checked its own 21 earlier
findings and closed 20 of them; the one it reopened (prior finding 3, as finding 1 below) was closed only for
`c = 0`, and it was right. Every code claim it made that I re-read was accurate, including the three places where
its own suggested fix needed adjusting — noted in the rows.

| # | Severity | Response |
|---|---|---|
| 1 | HIGH | Fixed, taking the review's fix. The classification is now frozen: `BestEligibleDiscountSelector` gains `classification(SelectionFacts)` and `candidates(SelectionFacts, StatutoryClaimType, Classification)`, the refund path computes the classification **once** from the `c = 0` facts the self-check already builds, and every scaled evaluation reuses it, so a fully refunded line keeps its classification while contributing zero gross. D44 is rewritten around that, and §6.4 carries the review's counter-example in full with both outcomes (143 with a frozen classification, 153 and a `−10` merchant component without it) and states the rule in one sentence. D45 adds the second assertion the review asked for: every refund component `>= 0` and `<=` the previous snapshot's, before any write. `RefundCalculatorTest` gets the line-by-line case both ways round and the bound as a property over every fixture; `RefundCalculationPersistenceIT` gets the persisted version. One adjustment to the suggested signature: `candidates` takes `SelectionFacts` and a nullable `StatutoryClaimType` rather than a `SelectionInput`, because finding 7 shows a no-claim order cannot be expressed as a `SelectionInput` at all — the same change answers both findings. |
| 2 | HIGH | Fixed, taking the review's schema. `StaffOrderItem` is `allOf: [PublicOrderItem]` plus `orderItemId` and `refundableQuantity`, `StaffOrderDetail.items` points at it, `cancelledQuantity` stays on `PublicOrderItem` where the diner and the cook both need it, and D49 records the decision and the rejected alternative (addressing lines by `position`). §5.2 carries the YAML, §5.3 the table row and the `KITCHEN` rule, §9.1 the stepper driven by `StaffOrderItem.orderItemId`, and the Zod paragraph now names `orderItemId` explicitly with the reason a missing one is invisible. `OpenApiContractTest` asserts `PublicOrder.items` carries neither field and `StaffOrderDetail.items` carries both; `admin-schemas.test.ts` asserts the id survives parsing. |
| 3 | MEDIUM | Fixed. §6.7's allowlist is `pending|processing|succeeded|failed`, with a sentence on why `processing` is the one that matters (it is where a QR Ph refund lives for three days, so dropping it turns the most common QR Ph event into a `FAILED` inbox row), and it states that `RefundSettlement` maps both waiting values to `REFUND_STILL_PENDING`. `PayMongoEventTest` gets a case per documented value plus one for an undocumented fifth. |
| 4 | MEDIUM | Fixed, taking the review's first option. The constraint is now `order_refunds_lease_only_while_unsettled check (status in ('REQUESTED', 'PENDING') or lease_expires_at is null)`, with a comment naming both leasing paths, and §6.8 step 1 says why a `PENDING` row may carry one and what clears it. `RefundReconciliationIT` asserts a stale `PENDING` row is leased and committed, and that no terminal row keeps a lease. §6.6's lease argument is unchanged. |
| 5 | MEDIUM | Fixed by taking the review's second option and settling the question it left open. New D47: a cancel has two legs, the fulfilment gates refuse the whole call, and every money gate instead drops the money leg, leaving the order cancelled and the amount **owed and visible**. §3.3 now classifies all ten eligibility rules into fulfilment and money gates in a table and says which two can realistically bite; §6.3 gives the transaction-A variant that writes everything except the money; §6.9 gets two rows; §6.13 adds the `quickdish.refund.owed` gauge; §9.1 and §9.3 give the notice and its two sentences; §12 records that QuickDish does not finish an owed leg automatically, with the reason. Who creates the remaining refund is answered: an `ADMIN`, with one tap, as a named action — not the reconciliation pass, which is deliberately a settler and which would otherwise collide with D13's and D26's rule that a failed refund is retried by a human. No new column: "owed" is `refundableCentavos > 0` on a `CANCELLED` order. |
| 6 | MEDIUM | Fixed, taking the review's first option. `OrderAmendment` gains `recordAction(TenantId, UUID, StaffActionRecord)` and `actionCounts(TenantId, UUID, Instant)`, both `MANDATORY`, and §6.1 states that `RefundService` and `PaymentExpiryService` call only those and never name `OrderStaffAction` or its repository. The table stays in `ordering` and §6.1 says why (it is a trail of acts on an order, read by the order views, keyed to the order and the staff user). The false claim is gone: §6.1 now explains the type-level rule, and §10.2 asserts `ModuleBoundaryTest` green with the new classes rather than asserting it needs no change. §6.3's unpaid-cancel step 3 names the port. |
| 7 | MEDIUM | Fixed, both halves. §6.4 states that a no-claim order is scaled the same way and priced by `candidates(scaledFacts, null, charged).merchant()`, shows that this is the same arithmetic `createRegularSnapshot` used at checkout (`input(null, priced, merchant)` plus `withMerchantDiscount`), and says `SelectionInput` is built only for a claimed order. That is why `candidates` takes `SelectionFacts` plus a nullable claim type: it makes the no-claim path expressible instead of requiring a non-null `claimStatus` the Javadoc forbids. `recordRefundRemainder` has the review's signature and Javadoc, with `RefundRemainder` as the return value, and §6.4 adds what the review's version left implicit: `remaining` is keyed by `order_items.id`, `RefundService` supplies it and the chain head, and `selectionFacts(...)` is widened to read `order_items.id` and `quantity` so ids can be matched to line positions. `CalculationSnapshot` gains a second factory because the existing one reads the version constants instead of copying them. |
| 8 | MEDIUM | Fixed, taking the review's first option. New D48: the `ATTRIBUTED` filter widens to `r.state in ('REDEEMED', 'REVERSED')`, analytics keeps answering "what did this campaign sell", and netting refunds belongs to the sales report. §6.5 and §12 are corrected to say that rather than the opposite. One thing the review did not ask for and the fix needs: `settle(...)` rewrites `settled_at` on every state move, and the CTE filters its date window on that column, so a reversal built on `settle(...)` would have moved a sale into another month even with the widened filter. `reverse` therefore writes `state`, `release_reason` and `updated_at` only; §4.1 statement 8 and D48 state it, and `PromotionRefundReversalIT` asserts a closed window's report is unchanged. |
| 9 | NIT | Fixed with the review's clamp. §6.4 states that a line's scaled adjustments are clamped so their sum never exceeds the scaled line total, surplus off the largest first with ties by `applicationId`, bounded at `k / 2` centavos and an internal error above it, and keeps the review's 201-against-200 example as the reason. `RefundCalculatorTest` gets the case, including order-independence. |
| 10 | NIT | Fixed. §7.7 and the `RefundPolicyTest` line both say "the product's business time zone, `BusinessZone.ID` (`Asia/Manila`), the only zone the product has", and name `OpeningHours.TIME_ZONE` and `RestaurantSettingsViews` so nobody goes looking for a column. |
| 11 | NIT | Fixed with the review's `allOf`, with one correction to its premise: this contract is `openapi: 3.1.0`, where `$ref` siblings are legal and the file already uses them for `description`. The reason to use `allOf` is therefore not that the sibling is ignored but that a *narrowing numeric bound* beside a `$ref` is read inconsistently across this chain, and `allOf` is what the file already does for one (`averagePaidOrderCentavos`). §5.2 carries the YAML with both bounds and the description. |
| 12 | NIT | Fixed with the review's integer form, generalised. §6.4 gives `allocate(x, n, d) = (2 × x × n + d) / (2 × d)` as real code with `Math.multiplyExact`, bounds every operand against the order's own limits, and uses the one helper for both the line mode (`allocate(A, c, q)`) and the amount mode (`share(x) = allocate(x, a, prev.payable)`), which removes `f` as a rational entirely. §1 now reads "`BigDecimal` only inside `StatutoryDiscountCalculator`; the refund proration is exact `long` arithmetic". `AllocateTest` compares it against `BigDecimal` in the test only. |
| 13 | NIT | Fixed, with a second correction the review's wording would have introduced. §5.3 states that each field a `KITCHEN` caller does not receive is **absent from `required`** and nullable, and `OpenApiContractTest` asserts the `required` lists of `StaffOrderSummary` and `StaffOrderDetail`. But `nullable: true` is 3.0 syntax and appears nowhere in this file: the 3.1 form is `type: [integer, 'null']`, which is what §5.3 now says and what the rest of the contract uses. `StaffOrderRefundAccessIT` asserts absence as a missing JSON key. |
| 14 | NIT | Fixed, with the helper written to compile. §8 now shows both additions and says it is two, not one; the helper needs `java.util.HexFormat` and `java.security.NoSuchAlgorithmException` as new imports and a `try`, because `MessageDigest.getInstance` throws a checked exception — the review's snippet would not have compiled as a one-liner. §4.1 statement 8 drops the no-op `settled_with_state` and `lease_only_while_reserved` churn and says in a sentence why both already admit `REVERSED` unchanged. |
| 15 | NIT | Fixed. §6.5 states what `reverse` writes, step by step: `heldBy(...)` order, `lockCounters`, a conditional move to `REVERSED` with reason `REFUNDED` that leaves `settled_at` alone (finding 8), and counters moved by `(0, 0, -redemptions, -discountCentavos, +redemptions, +discountCentavos)`. `moveCapacity` takes two more deltas and every existing call passes `0, 0`. §6.1 lists the signature change, including the `REVERSED` value on the private `State` enum, and §6.5 says why the counters must move in the same transaction (V27's trigger proves all six at commit). |

### 13.5 Review 1 — `CHANGES_REQUESTED` (5 HIGH, 8 MEDIUM, 8 NIT) against commit `6912eec`

All 21 findings were addressed; review 2 confirmed 20 closed and reopened one. Two rows below are superseded by
§13.3: row 3 (the `candidates(...)` signature and the claim that reusing the selector was enough) is now finding 1,
and row 11's "`nullable: true`" is now finding 13's `required`-plus-union-type rule.

| # | Severity | Response |
|---|---|---|
| 1 | HIGH | Fixed, taking the review's preferred option. The capacity rule is unchanged everywhere: `reserved + redeemed < maximum` in the reconciliation trigger, `PromotionQueryService.java:245-247` and `PromotionUsage.exhausted`, with `reversed_*` as a reporting counter only. D19 now states that the disjoint `REDEEMED` filter frees the slot by itself and that subtracting `reversed_*` would free it twice; §4.1 statement 8 says the four existing filters are untouched; §6.5 says the same in its own words. `PromotionRefundReversalIT` gains the `maximum_redemptions = 1` case, asserted through both the query path and the reserve path. |
| 2 | HIGH | Fixed. §6.4 now carries a column-by-column table for a `REFUND_REMAINDER` row covering **every** `calculation_snapshots` column in both modes, with `eligible_gross` and `eligible_base` prorated by `f` with `round_half_up`, `non_eligible` derived last as `(gross - merchant) - eligible_gross` (never prorated, because the constraint compares it to a generated column), `eligible_gross` clamped down rather than `non_eligible`, `provisional = false`, and the claim and version columns copied. §4.1 statement 7 says a remainder row is an ordinary row of that table. `RefundCalculationPersistenceIT` gains the amount-mode case on a promoted, statutory-claimed order. |
| 3 | HIGH | **Superseded by §13.4 finding 1**, which closes the `c > 0` half this row missed; the signature is now `candidates(SelectionFacts, StatutoryClaimType, Classification)` with the classification frozen. The rest of this response still stands, and is kept for the history. Fixed, taking the review's first option, and with a second line of defence. D44 adds a pure `candidates(SelectionInput)` method to `BestEligibleDiscountSelector` and the refund path reuses it, so `classify`'s exclusions (retained campaigns, `PROMOTION_REWARD` lines, `bundle_instance_id`) and `dropped`'s kept-versus-superseded split exist once. §6.4 gives the scaling table for `SelectionInput` including `bundleLine`, and the remainder is the candidate named by the stored `selected_option`, never a fresh decision. D45 then makes the property a runtime invariant: the calculator computes `remainder(c = 0)` first and refuses to proceed unless it equals the charged snapshot component for component. `RefundCalculatorTest` gets the review's property test over five order shapes, plus a corrupted-row case. |
| 4 | HIGH | Fixed. §3.3 has a new subsection stating that a `FAILED` refund leaves the money chain: the previous remainder is the latest `REQUESTED`/`PENDING`/`SUCCEEDED` refund's snapshot, and `c(line)` counts non-`FAILED` refunds only. It also states why `cancelledQuantity` deliberately keeps counting failed refunds and names `refundableQuantity` as the second number, which §5.3 adds to the contract and §9.1 shows in the UI. D13 carries the reasoning. §6.4 repeats the rule where the chain is defined. `OrderRefundIT` gains the failed-then-retry case asserting a second non-zero refund reaches the gateway. |
| 5 | HIGH | Fixed. §8 now opens with the `TestPaymentCompletionService` change, writing `provider_payment_id = "pay_fake_" + fingerprint(sessionId)` (conforming to `payments_provider_payment_id_format`), explains why the new unique index is satisfied by construction, and §4.2 seeds such a row in `MigrationOnPopulatedDataIT`. §10.4 notes that four of its steps depend on it. The fake refund id prefix moved from `rf_fake_` to `ref_fake_` to match what PayMongo actually issues (§7.3). |
| 6 | MEDIUM | Fixed by removing the `503` rather than making it expressible. D38 chooses the review's second option, `202 Accepted` with the `OrderRefund` in `REQUESTED`: it needs no change to `ApiProblemException`, `ApiProblemHandler` or `ServiceUnavailableException`, and it is the only shape that can carry the refund the console must display. §5.1 lists the three success codes and what each means, §5.4 records that `refund-provider-unavailable` no longer exists, and §6.9 answers `202` for both the retryable failure and a transaction B that cannot commit. D39 settles the related question the review did not ask: a provider *rejection* on a cancel answers `200` with the cancelled order, because the cancel succeeded. |
| 7 | MEDIUM | Fixed. §6.3 step 3 now re-locks the payment and then the order, re-asserts the status is one of the five cancellable ones and that `version` is still `expectedVersion`, and rolls back with `409 order-changed` or `409 order-not-cancellable` having changed nothing — with the note that the already-expired session makes this safe and idempotent. `OrderCancellationIT` gains the race. |
| 8 | MEDIUM | Fixed, taking the review's suggested signature. §6.3 gives `expireUnpaidCheckout(TenantId, UUID, Closure, StaffCancel)` with the `StaffCancel` record, keeps the existing two-argument method as a delegate so no current caller changes, states that `PaymentExpiryService` owns all three steps, and the contradictory "the refund path does the inspect and the write" reading is gone. §6.1 lists the file. |
| 9 | MEDIUM | Fixed with the review's constraint, verbatim in substance. §4.1 statement 3 now reads `(CANCEL_UNPAID and refund_id is null) or (action in (REFUND_FULL, REFUND_AMOUNT, REFUND_LINES) and refund_id is not null) or (action = CANCEL_PAID)`, with a comment that the last case is for an order with no payment row and that `RefundService` owns the rest of the rule. §6.11 is corrected to say so. |
| 10 | MEDIUM | Fixed. D9 states that `FULL` is always allowed, establishes no mode and conflicts with neither, and why the cancel-paid flow needs that. §3.3 rule 8 says the same. §6.3 defines the lines a `FULL` refund writes — `quantity = q - c(line)`, `gross = (L/q) × quantity`, `amount` allocated by the same cumulative rule so the line amounts sum exactly to the refund — and notes that the definition works after `AMOUNT` refunds too because `c` is then zero, and says which number the staff screen shows. |
| 11 | MEDIUM | **The contract wording here is superseded by §13.4 finding 13**: the omitted fields leave `required` and are typed `type: [..., 'null']`, not `nullable: true`. The rule itself is unchanged. Fixed as the review suggested, as a server rule. §5.3 states that for a `KITCHEN` caller `refunds` is empty and `refundState`, `refundedCentavos`, `refundableCentavos`, `refundPendingCentavos` and `lastAction` are omitted, while `cancelledAt`, `cancelledQuantity` and `refundableQuantity` stay; the fields are `nullable: true` in the contract and `.nullish()` in Zod so one schema serves both roles. `StaffOrderRefundAccessIT` asserts it field by field with a kitchen token, and §10.4 item 7 asserts it against the API as well as the UI. |
| 12 | MEDIUM | Fixed. §6.7 writes `reconciliation_code = 'EXTERNAL_REFUND', reconciled_at = now` together, states the precedence (it overwrites an earlier note because a dashboard refund is more actionable) and the reason nothing is lost (a `PAID` payment is not a candidate for the stale or abandoned passes). `RefundWebhookIT` asserts both columns, including over an existing `STALE_UNPAID`. |
| 13 | MEDIUM | Fixed by retrieving the documentation. §7 is rewritten as nine sourced subsections with nine URLs and a retrieval date, covering the endpoint, request, refund object, listing, idempotency, webhooks, the per-method table, every error code and the QR Ph flow. No waiver is needed. Three of the design's own defaults were wrong and are corrected (GCash and QR Ph both allow partial refunds, cards are capped at 60 days not 90), and five facts the earlier draft did not know produced new decisions: D6 (four provider statuses), D40 (refunds are serialised per payment), D41 (the 100-centavo minimum), D42 (QR Ph claim links) and D43 (`notes` and `metadata`). §11 is reduced from discovery to verification and names the three things the documentation itself leaves open. |
| 14 | NIT | Fixed. §6.1 names the three refusals that become `public` on `OrderRules` (`orderChanged`, `orderCancelled`, `orderNotCancellable`) and adds a package-private `payment/RefundRules.java` for every `refund-*` code. |
| 15 | NIT | Fixed. D21 names `release(tenant, orderId, reason, now)` and explains that `releaseApplications(...)` is the superseded case. §6.3 uses the same name. |
| 16 | NIT | Fixed. §3.3 gains the `— -> SUCCEEDED` row for the zero-amount void, with `settled_at` set, no provider id and no provider call. |
| 17 | NIT | Fixed. §6.1 and §6.12 name the one-line addition: a `TooManyRequestsException` constructor taking and forwarding a `problemCode`. |
| 18 | NIT | Fixed by accepting and documenting the overshoot, which is the review's first option. §6.12 states that the order lock serialises the per-order cap but not the per-restaurant one, bounds the overshoot by the `staff` category budget, and records the rejected advisory-lock alternative and why. |
| 19 | NIT | Fixed. §5.2 states the three joins (`order_staff_actions.note` by `refund_id`, `staff_users` by `actor_id`, `order_items.product_name` by `order_item_id`) and that `payment` hands over an already-masked `providerRefundId`, so `ProviderIds.mask` stays package-private; §6.1 repeats it on the `StaffOrderViews` row. |
| 20 | NIT | Fixed. Worked example 4 is now a four-row table showing 14 286 + 14 286 + 3 571 = 32 143, and a fifth worked example covers the zero-amount void and the below-minimum refusal. |
| 21 | NIT | Fixed. D46 and §9.1 name all four `COMPLETED` comparisons in `KitchenBoard.tsx` (lines 183, 257, 271, 283) in a table, replace them with one `leavesBoard(status)` predicate, note that the predicate is identical to the old comparison for any status other than `CANCELLED`, and decide the pending-completion case: a `CANCELLED` hint calls `settleScheduledCompletion`, which drops the queued completion without restoring the ticket, with `undo` and letting it fire both recorded as rejected. `KitchenBoard` tests cover each of the four sites plus the unchanged two-tap sequence. |

Two of the review's observations were not findings but are worth answering. It noted that
`payments.amount_centavos = frozen snapshot payable_centavos` was verified only indirectly; §10.2 now asserts it
in `RefundCalculationPersistenceIT`. It also noted that the suite was not run on this branch; this document still
changes no code, so §10.5 remains the gate and the implementing commit records the counts.

One change in this revision was not prompted by a finding. §7.7 revealed that PayMongo's method table has ten rows
while `payments_method_valid` stores four, and that `payments.payment_method` is nullable by design, so §7.7 now
separates the published table from the four-key policy, decides that an unknown method is refunded under the
tightest window rather than refused (with the reason), and §12 records the six unreachable methods as out of scope
instead of shipping dead configuration.
