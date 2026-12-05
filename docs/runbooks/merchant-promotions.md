# Merchant Promotions

| Field | Value |
|---|---|
| Application | QuickDish |
| Scope | Restaurant-controlled commercial promotions for chair-based QR ordering |
| Promotion policy version | `QUICKDISH_PROMOTION_1.0` |
| Calculation version | `QUICKDISH_CALCULATION_3.0` |
| Selection version | `QUICKDISH_DISCOUNT_SELECTION_1.0` |
| Migrations | `V17`–`V23`, applied on top of the `V16` baseline |
| Status | Implemented; production enablement requires the rollout gates below |

> Never put a promo code a restaurant handed to selected diners, a permit document, customer identification details, a password, a token, or an encryption key in this document, in a ticket, in a screenshot, or in a log.

## Overview

A restaurant creates its own promotions: percentage and fixed discounts, Buy X Get Y, free items, bundles, one promo code, schedules, happy hours, and minimum-spend offers. They are separate from the Senior Citizen and PWD rules, which QuickDish owns.

### A promotion and the statutory benefit are alternatives

On an order carrying a Senior Citizen or PWD claim, a merchant promotion and the statutory benefit are **alternatives on the same eligible amount, never layers.** QuickDish derives two candidate calculations from the order's stored rows, selects the one that leaves the **lower payable**, and records both candidates with the reason. A tie goes to the statutory benefit. The selected option's amounts are charged; the other grants nothing. Payment then freezes that calculation.

```text
Menu price → Merchant promotion ┐
                                ├→ Compare both candidates → Select the lower payable → Amount due
Eligible amount → Senior/PWD    ┘
```

On an order with no claim nothing is compared and nothing changes: the promotion applies exactly as before, and only the calculation version moves.

### What that means for a campaign

- **Superseded capacity comes back, and is never counted.** When the statutory benefit wins, the promotions it outbid have their reservations released with reason `SUPERSEDED`. That capacity returns to the campaign's limit and budget, the redemption is never counted, and the order is excluded from that campaign's results. A payment arriving after the release does not revive a `SUPERSEDED` hold. A diner still sees the deal listed on the order page, struck through and tagged `Not applied`, so a recognised campaign never looks ignored.
- **Reward and bundle campaigns are never superseded.** A `BUY_X_GET_Y`, `FREE_ITEM` or `BUNDLE` campaign keeps its promotion, its reward and bundle lines keep their price, and its capacity redeems normally. The lines that campaign priced are excluded from the statutory eligible set, and the statutory benefit still applies to the order's other eligible purchased lines. **A claimant whose eligible lines are all deal-priced therefore receives no statutory benefit in release 1**, recorded as `NO_STATUTORY_BENEFIT` with the excluded-line count. Closing that carve-out is a named follow-on and is pending legal escalation.
- **A promoted, claimed order must be reviewed inside its 30-minute hold.** When the hold lapses the expiry sweep closes the checkout: the order becomes `PAYMENT_FAILED` and the pending claim is `CANCELLED`. This is pre-existing behaviour, not introduced by the selection rule, and lengthening the hold is a named follow-on.
- **Read the right table for the right question.** On a statutory-wins order, `order_items.merchant_discount_centavos` and `net_line_total_centavos` record what the order was **sold** with, not what was **granted**.

| Question | Authoritative source |
|---|---|
| Amount payable, receipts, any future invoice, any financial report | the frozen `calculation_snapshots` row, plus its `order_discount_selections` row for the reason |
| Which campaign was granted | `order_promotion_applications` joined to `promotion_reservations` where the state is not `RELEASED` with reason `SUPERSEDED` |
| What the diner agreed to at checkout | `order_items` and the provisional snapshot |

## Purpose

- **Problem it solves:** Restaurants run their own discounts, bundles, freebies and vouchers. Without a promotion engine, each campaign would be a code change, and a statutory discount would be treated as just another coupon.
- **Who should use this:** Restaurant administrators, support staff, and release operators.
- **Expected result:** One published campaign, one immutable record per promoted order, one redemption per paid order, and attributable results the merchant can read.

## Prerequisites

- [ ] The restaurant is on migration `V22` or later.
- [ ] Give promotion management only to staff with the `ADMIN` role; `KITCHEN` has no access.
- [ ] Decide the campaign's own compliance position. QuickDish stores permit metadata; it makes no legal determination.
- [ ] Confirm every reward product is orderable and has no required choice, otherwise it cannot be given away.
- [ ] For a limited campaign, agree the redemption count and the budget in whole centavos before publishing.

## Configuration

| Setting | Value | Description |
|---|---|---|
| Lifecycle | `DRAFT`, `PUBLISHED`, `PAUSED`, `ARCHIVED` | What the campaign is, as stored |
| Dashboard status | `Draft`, `Scheduled`, `Active`, `Paused`, `Ended`, `Limit reached` | Derived from lifecycle, time and usage; never stored |
| Types | `PERCENTAGE`, `FIXED_AMOUNT`, `BUY_X_GET_Y`, `FREE_ITEM`, `BUNDLE` | V1 types |
| Activation | `AUTOMATIC`, `PROMO_CODE` | At most one entered code per order |
| Stacking | `EXCLUSIVE`, `COMPATIBLE` | An exclusive campaign is evaluated alone |
| Priority | `0`–`1000000` | Compatible campaigns apply by ascending priority, then promotion UUID |
| Percentage rewards | Basis points `1`–`10000`, `HALF_UP` | `2000` is 20% |
| Amounts | Whole PHP centavos | No fractional centavo is ever stored |
| Timezone | `Asia/Manila` | Overall start inclusive, end exclusive; the same for a recurring window |
| Recurring windows | Same-day only | An overnight window is refused; split it into two |
| Reservation hold | 30 minutes | `PromotionReservationService.HOLD` |
| Expiry sweep | 1 minute, 50 orders, 5-minute lease | `quickdish.promotion.reservation.sweep-interval` |
| Channel | `DINE_IN_QR` | The only channel in V1 |

## Steps

1. **Create the campaign.** `/promotions` → `Create promotion`. Fill Offer → Conditions → Menu & tables → Schedule → Limits → Combination → Compliance → Review.
2. **Save the draft.** A draft is invisible to diners and prices nothing.
3. **Publish it.** `Publish` creates an immutable revision and activates the code, if there is one.
4. **Edit a live campaign.** An edit creates a new draft revision. The last published revision keeps serving diners until `Publish changes` succeeds; the dashboard marks the row `Unpublished` until then.
5. **Pause or resume.** `Pause` deactivates the campaign and its code immediately. `Resume` is refused with `409` when the configured limit is already used up.
6. **Archive it.** `Archive` ends the campaign for good and keeps every historical revision for reporting.
7. **Read the results.** `Results` on any row that has a published revision.

## Expected Flow

| Step | What happens | Where it is stored |
|---|---|---|
| Publish | A new immutable revision; the active code is switched atomically | `promotion_revisions`, `promotion_codes` |
| Menu | Only `PUBLISHED`, in-window, non-exhausted automatic campaigns, plus badges on the items they cover | Read only; the menu ETag covers the live promotion state |
| Quote | `POST /api/public/v1/tables/{scene}/quote` prices the cart; advisory only | Nothing: no order, payment, reservation, usage count or analytics event |
| Checkout | Catalog pricing, one evaluation, then the order, its line net amounts, its applications, its holds and its calculation in one transaction | `order_items`, `order_promotion_applications`, `order_promotion_adjustments`, `promotion_reservations`, `calculation_snapshots` |
| Payment | A paid webhook releases the order and redeems the hold in the same transaction | `payments`, `promotion_reservations` |
| Zero pay | A promotion that covers the whole order releases it with no payment row and no provider call | `order_status_events`, `promotion_reservations` |
| Expiry | A lapsed hold is leased, the provider is asked to expire the session, and only a confirmed close releases the capacity | `promotion_reservations`, `payments`, `orders` |

A promoted order is sent to the payment provider as one positive aggregate line as soon as payable and gross differ, so the provider total always matches what the diner owes.

## Validation

| Check | Command or screen | Expected |
|---|---|---|
| Campaign is live | Public menu of a table | The deal appears with its offer text, and the covered items carry badges |
| Pricing is the server's | `POST .../quote` with a `grossCentavos` field | `400`; a client may never name an amount |
| Order reconciles | `select payable_centavos = gross_centavos - merchant_discount_centavos - vat_exempt_centavos - discount_centavos from calculation_snapshots where order_id = ?` | `true` |
| Allocation reconciles | `select sum(discount_centavos) from order_promotion_adjustments where order_id = ?` against the order's applications | Equal |
| Counters reconcile | `promotion_usage_counters` against `promotion_reservations` for the same campaign | Equal; two deferred constraint triggers enforce it at commit |
| Limit is honoured | Two concurrent checkouts for the final redemption | Exactly one order receives it; the other is refused or simply not promoted |
| Results are paid-only | `GET /api/staff/v1/promotions/{id}/analytics` | A live hold, an unpaid checkout and an expired hold are invisible |
| Tenant isolation | Another restaurant's `ADMIN` reads the campaign | The same `404` as an unknown campaign |

## Troubleshooting

| Symptom | Likely cause | What to do |
|---|---|---|
| A published deal is not on the menu | It is a code campaign, outside its window, paused, or its limit is used up | Check the dashboard status; a code campaign is deliberately never advertised |
| A diner's code says it cannot be used | Unknown, foreign, expired, paused, exhausted or ineligible; the message is deliberately the same for all of them | Check the campaign's status and window for the restaurant |
| A code is accepted but changes nothing | Today's automatic deals already save at least as much; the outcome is `BETTER_AUTOMATIC_DEAL` | Nothing to do; the diner never pays more for entering it |
| A checkout is refused with "a deal on this order has just run out" | Two orders raced for the last redemption or the last budget centavo | Review the order and try again; the loser's whole checkout rolled back |
| A free item is not added | The reward product is unavailable, deleted, or has gained a required choice since publishing | Fix the product, or publish a revision naming another one |
| A bundle selection is refused with `409` | Unknown, foreign, newly revised, paused, out of hours, out of budget, or the wrong table | Reload the menu and fill the bundle again |
| An abandoned promoted order is `PAYMENT_FAILED` | The expiry pass confirmed the session can never be paid and gave the capacity back | Expected; the diner starts a new order |
| `Resume` is refused | The configured limit is already used up | Raise the limit in a new revision, or leave the campaign paused |
| Results show nothing after a payment | The order's redemption has not settled | Confirm the webhook was processed; only a `REDEEMED` reservation is attributable |

## Known Issues / Limitations

- **No branches, no customer identity.** V1 has one location and anonymous diners, so there is no branch targeting and no enforceable per-customer limit, first-order, loyalty or birthday rule.
- **One channel.** `DINE_IN_QR` only. Takeout, delivery and web ordering are out of scope.
- **Permit metadata only.** QuickDish stores what the merchant typed and shows the reminder: "Depending on the structure and scope of this promotion, regulatory requirements may apply. Verify applicable DTI/DOH requirements before publishing." It uploads no document and makes no legal determination.
- **Attributable, not causal.** Results are labelled `Sales from promoted orders`. There is no redemption rate against impressions, no new-versus-returning diner figure, and no uplift.
- **Two campaigns on one order both count that order's totals.** The per-campaign share is reported separately, so adding two campaigns' `Sales from promoted orders` double counts.
- **No refund path.** QuickDish has no refund workflow, so a reversal does not yet give budget back or correct a reported figure.
- **The PayMongo expire contract is unverified in TEST.** The path, the idempotency header and the session status values were taken from the documented endpoint, not from a TEST-mode response. The fake gateway always answers `EXPIRED`, which hides any difference locally. Confirm against PayMongo TEST before trusting this path in production.
- **Query plans are measured, but not against real traffic.** `EXPLAIN (ANALYZE, BUFFERS)` was run on all four results queries over 84,013 redeemed reservations, and `V22`'s partial index is kept on that evidence: every query reaches the reservations through it and falls back to a sequential scan without it. That history was grown from the stack's own rows rather than produced by a year of paid promotions, so re-measure once a restaurant has real volume.
- **A payment that lands after its hold was released can finish one redemption over the limit.** The expiry pass gives capacity back when the provider confirms a session can never be paid; if a payment arrives anyway, QuickDish honours it and redeems the hold without re-checking the maximum, because the diner has paid. A limited campaign can therefore show one redemption, or a few centavos of budget, past its published maximum, and the limit display on `/promotions` simply shows that higher use. The server logs `A released promotion hold was redeemed because the order was paid after all` for each case.
- **English only.** Offer text, deal copy and metric labels are generated server side in English; there is no localisation path yet.
- **A reward item is only ever added when it is free.** A Buy X Get Y whose reward item the diner's cart does not contain is added at no charge or not at all: QuickDish never puts a dish on an order and charges part of it, because that would make the diner pay more than the no-promotion price. A reward discount below 100% therefore applies only to a qualifying unit the diner chose, and a campaign that pairs a partial reward discount with a reward item outside its own item targets earns nothing. Publish such a campaign at 100%, or name the reward item inside the campaign's targets so the diner's own unit can be discounted.
- **A 99-unit ceiling applies silently.** A repeated reward is capped at 99 units per line, and nothing tells the merchant or the diner that the cap applied.
- **A bundle's price ceiling is checked only at publication.** A later price rise or a deleted product can make a published bundle a worse deal than buying its items; nothing re-checks a live revision.

## Deploy order

1. **Deploy `services/api` before `apps/customer-web`.** The three hand-written customer schemas declare `selection` required-nullable, so they cannot parse a response that omits the key. A missing `selection` makes `startCheckout` and `fetchPublicOrder` answer unavailable, which the BFF routes render as a `502`.
2. Deploy `apps/customer-web` and `apps/staff-web` once the API is serving the field.
3. **Do not roll `services/api` back on its own once the web app carries the strict schemas.** That reproduces step 1's failure in reverse. A rollback has to take the API and the web app together.

## Rollback

1. **Stop new campaigns first.** Pause every active campaign from `/promotions`. A pause takes effect immediately for the menu, the quote and checkout, and it deactivates the code.
2. **Let the holds settle.** Wait out one reservation hold (30 minutes) plus one expiry sweep so no checkout is holding capacity.
3. **Leave placed orders alone.** Every promoted order is immutable. Do not edit, delete or recalculate one; its applications, adjustments and calculation are the record of what was sold.
4. **If the code must be reverted,** deploy the previous application version, API and web app together. `V17`–`V23` are additive: new tables, new nullable or defaulted columns, and generated columns. A rolled-back application reads `order_items` and `calculation_snapshots` through its own mapped columns, and the promotion and selection tables are simply unused. New snapshots then revert to the stacked identity, so the release gate must be green before enablement.
5. **Do not drop a migration.** Dropping `V18`'s columns would destroy the stored net line amounts and the merchant layer of historical calculations. A reverted release keeps them.
6. **Record what you did** in the release ticket, including the campaigns paused and the orders in flight at the time.

## References

- Implementation plan: `docs/superpowers/plans/2026-11-30-merchant-promotions-v1.md`
- Source requirement: `.data/promos.md`
- Statutory interaction: [the statutory discounts runbook](statutory-discounts.md)
- Payment behaviour: [the PayMongo webhook runbook](paymongo-webhooks.md)
- DTI sales-promotion permits: <https://fairtrade.dti.gov.ph/services/sales-promotion-permits/>
- DTI sales-promotion application (IRegIS): <https://www.dti.gov.ph/dti-consumer-space/dti-newly-accredited-licensed-business/dti-sales-promotion-application>
- PayMongo expire checkout session: <https://docs.paymongo.com/reference/create_checkout_sessions_id_expire>

## Change History

| Date | Change |
|---|---|
| 2026-12-02 | First version: V1 promotion engine, lifecycle, quote, checkout application, limits, item rewards, bundles, and attributable analytics. |
| 2026-12-05 | A promotion and the statutory benefit are alternatives, not layers: the selection rule, superseded capacity, the reward and bundle split, the 30-minute review window, the authoritative-reader table, and the API-before-frontend deploy order. |
