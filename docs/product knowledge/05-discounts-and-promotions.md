# 05 Discounts and promotions

QuickDish has two separate discount systems that never stack.

| | Merchant promotions | Senior Citizen / PWD benefit |
|---|---|---|
| Owner | The restaurant | Philippine law, applied by QuickDish |
| Configured in | `/promotions` | Product tax and eligibility fields; claims reviewed in `/discounts` |
| Policy version | `QUICKDISH_PROMOTION_1.0` | `PH_STATUTORY_DISCOUNT_1.0` |
| Calculation version | `QUICKDISH_CALCULATION_3.0` (shared) | same |

## Price pipeline

```text
menu price -> merchant promotion -> stored net line -> Senior/PWD calculation -> VAT -> amount due
```

Menu prices are VAT-inclusive. Amounts are whole centavos. No fractional centavo is stored.

## Merchant promotions

### Types

| Type | Example |
|---|---|
| `PERCENTAGE` | 20% off (stored as basis points, half-up rounding) |
| `FIXED_AMOUNT` | PHP 50 off |
| `BUY_X_GET_Y` | Buy two, get one |
| `FREE_ITEM` | Free dessert over a minimum spend |
| `BUNDLE` | Fixed-price set of chosen items |

Also: one promo code, schedules, same-day recurring windows (happy hour), minimum spend, redemption limits and budgets, product and category targeting.

### Settings

| Setting | Values |
|---|---|
| Lifecycle | `DRAFT`, `PUBLISHED`, `PAUSED`, `ARCHIVED` |
| Dashboard status | Draft, Scheduled, Active, Paused, Ended, Limit reached (derived, never stored) |
| Activation | `AUTOMATIC` or `PROMO_CODE` (at most one entered code per order) |
| Stacking | `EXCLUSIVE` (evaluated alone) or `COMPATIBLE` (applied by priority 0 to 1000000, then id) |
| Time zone | Asia/Manila; start inclusive, end exclusive |
| Channel | `DINE_IN_QR` only |
| Recurring windows | Same-day only; split an overnight window in two |

### Life of a campaign

1. Create a draft. Drafts are invisible to diners and price nothing.
2. **Publish** creates an immutable revision and activates the code.
3. **Edit** a live campaign creates a new draft revision. Diners stay on the last published revision until **Publish changes** succeeds. The dashboard marks the row Unpublished.
4. **Pause** takes effect immediately, including the code. **Resume** is refused when the limit is already used.
5. **Archive** ends it for good and keeps history.
6. **Results** shows paid-only analytics.

### What diners see

- Live automatic deals appear on the menu with badges on covered items. A code campaign is never advertised.
- A promo code failure shows one message for every cause (unknown, expired, paused, exhausted, ineligible), to avoid leaking information.
- A valid code that saves less than the automatic deals changes nothing and never costs the diner more.
- The quote endpoint previews price and creates nothing. A client can never send an amount.

### Limits are never oversold

Checkout holds one redemption and any budget for 30 minutes. Two diners racing for the last redemption: exactly one wins, the other is refused or simply not promoted. Capacity is redeemed on payment and released when the hold lapses.

### Results

Only paid orders count. A live hold, an unpaid checkout, an expired hold and a superseded order are invisible.

## Senior Citizen and PWD benefit

### Rules in the product

- 20% discount on eligible items and VAT exemption on the eligible portion, applied per claimant (chair), not to the whole table.
- Claim types `SENIOR_CITIZEN` and `PWD` are mutually exclusive on one order. A person qualifying for both gets one benefit.
- No ID photo is collected. Name and ID reference are stored encrypted (AES-GCM with claim-bound context).
- Products carry a tax treatment and an eligibility flag.
- An `ADMIN` verifies or rejects the claim before payment starts. The review shows both candidate amounts, the selected option and its reason. The admin never edits database rows to bypass this.
- After the decision the diner must explicitly continue to payment.
- The final calculation is frozen and bound to the payment.

### Customer preference on a claim

| Value | Meaning |
|---|---|
| Best available | Diner made no choice; lower payable is selected |
| Statutory benefit | Diner asked for the Senior/PWD benefit |
| Restaurant deal | Diner asked to keep the deal; accepted only if it costs no more than the benefit |
| Not recorded | Order predates this feature |

## How the two interact

A merchant promotion and the statutory benefit are alternatives on the same eligible amount, never layers.

1. QuickDish computes both candidates from the order's stored lines.
2. It selects the one with the lower payable. A tie goes to the statutory benefit.
3. It records both candidates and the reason (`selected_option` is `MERCHANT` or `STATUTORY`).
4. The selected amounts are charged. The other grants nothing.

Consequences:

- **No claim:** nothing is compared. The promotion applies as before.
- **Statutory wins:** the outbid promotions' holds are released with reason `SUPERSEDED`. The redemption is not counted and the order is excluded from that campaign's results. The diner still sees the deal struck through and tagged "Not applied".
- **Reward and bundle campaigns are never superseded.** Buy X Get Y, free item and bundle lines keep their price and their capacity redeems. Those lines are excluded from the statutory base. A claimant whose eligible lines are all deal-priced gets no statutory benefit in release 1 (`NO_STATUTORY_BENEFIT`), and both customer surfaces say so before payment.
- **Rejecting a claim** restores the restaurant promotion in full.
- **Review window:** a promoted, claimed order must be reviewed within its 30-minute hold or the order becomes `PAYMENT_FAILED` and the claim is cancelled.

## Reading the numbers

| Question | Authoritative source |
|---|---|
| Amount payable, receipts, financial reports | The frozen calculation snapshot and its selection record |
| Which campaign was actually granted | Promotion applications whose reservation was not released as `SUPERSEDED` |
| What the diner agreed to at checkout | Order lines and the provisional snapshot |

On a statutory-wins order the stored line discount shows what was sold, not what was granted.

## Compliance position

- The statutory feature is implemented, and production launch needs written accounting and legal sign-off on the formula, rounding, accepted IDs, receipt wording and retention period.
- QuickDish stores promotion permit metadata and makes no legal determination for a restaurant's campaigns.
- The carve-out for deal-priced claimants is pending legal escalation.

Business rule reference: `docs/discounts-conpliance.md`.
