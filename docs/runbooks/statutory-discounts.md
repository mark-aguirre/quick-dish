# Philippine Statutory Discounts

| Field | Value |
|---|---|
| Application | QuickDish |
| Scope | Chair-based Senior Citizen and PWD checkout |
| Policy version | `PH_STATUTORY_DISCOUNT_1.0` |
| Calculation version | `QUICKDISH_CALCULATION_3.0` |
| Selection version | `QUICKDISH_DISCOUNT_SELECTION_1.0` |
| Status | Implemented; production launch requires accounting and legal sign-off |

> Never put customer identification details, passwords, tokens, or encryption keys in this document, tickets, screenshots, or logs.

## Overview

QuickDish separates statutory eligibility, the 20% benefit, and VAT treatment. A customer submits a Senior Citizen or PWD claim during chair checkout. An ADMIN verifies or rejects it before payment starts. The final calculation is frozen and bound to the payment.

### The selection rule

A merchant promotion and the statutory benefit are **alternatives on the same eligible amount, never layers.** QuickDish derives two candidate calculations from the order's stored rows, selects the one that leaves the **lower payable**, and records both candidates with the reason. A tie goes to the statutory benefit. The selected option's amounts are the ones the order is charged; the other option grants nothing.

| Recorded value | What it is |
|---|---|
| `selected_option` | `MERCHANT` or `STATUTORY` |
| `selection_reason` | Which rule decided it, including `NO_STATUTORY_BENEFIT` and `CLAIM_REJECTED` |
| `merchant_payable_centavos`, `statutory_payable_centavos` | Both candidate amounts, always both |
| `merchant_discount_forgone_centavos`, `statutory_benefit_forgone_centavos` | What the option that lost would have granted |
| `excluded_reward_line_count` | Eligible lines a deal priced, so the statutory option could not reach them |

The selection rule has its own version, `QUICKDISH_DISCOUNT_SELECTION_1.0`, and new snapshots are written at calculation version `QUICKDISH_CALCULATION_3.0`. No historical `QUICKDISH_CALCULATION_2.0` order is recomputed or restated.

### Operational consequences

- **Superseded capacity is released, never redeemed.** When the statutory benefit wins, the promotions it outbid have their reservations released with reason `SUPERSEDED`. That capacity goes back to the campaign, the redemption is never counted, and the order is excluded from that campaign's analytics. A payment that lands afterwards does not revive a `SUPERSEDED` hold.
- **Reward and bundle campaigns are never superseded.** A `BUY_X_GET_Y`, `FREE_ITEM` or `BUNDLE` campaign keeps its promotion, its reward and bundle lines keep their price, and its capacity redeems normally. The lines that campaign priced are excluded from the statutory eligible set, and the statutory benefit still applies to the order's other eligible purchased lines. **A claimant whose eligible lines are all deal-priced therefore receives no statutory benefit in release 1**; the outcome is recorded as `NO_STATUTORY_BENEFIT` with the excluded-line count, and both customer surfaces state it before any payment exists. Closing that carve-out is a named follow-on and is pending legal escalation.
- **A promoted, claimed order must be reviewed inside its 30-minute hold.** When the hold lapses, the expiry sweep closes the checkout: the order becomes `PAYMENT_FAILED` and the pending claim is `CANCELLED`, so the order is unpayable and the diner starts again. This is pre-existing behaviour, not introduced by the selection rule. Lengthening the hold or decoupling claim review from it is a named follow-on.
- **Read the right table for the right question.** On a statutory-wins order, `order_items.merchant_discount_centavos` and `net_line_total_centavos` record what the order was **sold** with, not what was **granted**.

| Question | Authoritative source |
|---|---|
| Amount payable, receipts, any future invoice, any financial report | the frozen `calculation_snapshots` row, plus its `order_discount_selections` row for the reason |
| Which campaign was granted | `order_promotion_applications` joined to `promotion_reservations` where the state is not `RELEASED` with reason `SUPERSEDED` |
| What the diner agreed to at checkout | `order_items` and the provisional snapshot |

## Purpose

- **Problem it solves:** Apply Philippine Senior Citizen and PWD benefits without discounting an entire table or treating VAT exemption as an ordinary percentage.
- **Who should use this:** Restaurant administrators, support staff, accountants, and release operators.
- **Expected result:** One audited claim, one immutable final calculation, and one payment per order.

## Prerequisites

- [ ] Confirm the restaurant uses Philippine statutory discount rules.
- [ ] Review every menu product's tax treatment and statutory eligibility.
- [ ] Give claim-review access only to staff with the `ADMIN` role.
- [ ] Configure the existing QuickDish credential master-key ring.
- [ ] Obtain written accounting and legal approval for the formula, rounding, accepted IDs, and receipt wording.
- [ ] Complete the retention and privacy sign-off in [the Data Privacy Act program runbook](data-privacy-program.md): the claim evidence period, its floor, the published notice and the DPO contact.

## Configuration

| Setting | Value | Description |
|---|---|---|
| VAT rate | 12% | System-managed policy constant |
| Statutory discount | 20% | Applied to the eligible VAT-exclusive base |
| Claim types | `SENIOR_CITIZEN`, `PWD` | Mutually exclusive for one order |
| Product tax treatment | `VATABLE`, `VAT_EXEMPT`, `ZERO_RATED` | Copied into the order snapshot |
| Product eligibility | Boolean | Whether the product contributes to a statutory benefit |
| Evidence storage | AES-GCM envelope | Customer name and ID reference are encrypted with claim-bound authenticated context |
| ID images | Not collected | Store the reference only |

## Expected Flow

```text
Chair QR → Review order → Submit Senior/PWD claim
    → Pending ADMIN review
    → Verify → Final statutory calculation ┐
    → Reject → Final regular calculation   ├→ Freeze snapshot → One payment
                                             ┘
```

## Steps

### 1. Review product classifications

1. Sign in as an administrator.
2. Open **Menu**.
3. Edit each product.
4. Confirm **Tax treatment**.
5. Confirm **Eligible for Senior/PWD discount**.
6. Save the product.

Do not use product classification to change the statutory rate or permit Senior/PWD stacking.

### 2. Review a pending claim

1. Open **Discount claims**.
2. Select the pending customer.
3. Compare the customer name, masked reference, order items, and calculation with the presented accepted ID.
4. Read the **Discount comparison** block: both candidate amounts, the selected option, its reason, and the deal-priced eligible line count. That is what verifying will grant. **Customer preference** is what the diner asked for at checkout, stored once on the claim and never changed:

   | Customer preference | What the diner did |
   |---|---|
   | `Best available` | Made no explicit choice, so the lower payable is selected. This is also what a cart no restaurant deal applies to records, because there is no second option to offer. |
   | `Statutory benefit` | Asked for the Senior/PWD benefit, which is selected even where the restaurant deal leaves less to pay |
   | `Restaurant deal` | Asked to keep the deal, which checkout accepts only where it does not cost more than the benefit |
   | `Not recorded` | The order was created before this release stored preferences |

5. Do not photograph or upload the ID.
6. Select **Verify claim** when the evidence is accepted. The dialog states the amount the decision produces.
7. Select **Reject claim** and enter a specific reason when it cannot be accepted. **Rejecting restores the restaurant promotion in full**, with no diner action and no capacity release; every amount on that path is unchanged.

The customer must explicitly continue to payment after the decision. QuickDish does not redirect automatically.

### 3. Handle a pending-claim support request

1. Confirm the order appears under **Discount claims**.
2. Confirm the claim status is `PENDING`.
3. Ask an ADMIN to review it. Do not bypass verification by editing database rows.
4. Ask the customer to keep the order-status page open or refresh it.
5. Confirm payment becomes available only after `VERIFIED` or `REJECTED`.

### 4. Deploy the selection release in order

1. **Deploy `services/api` before `apps/customer-web`.** The three hand-written customer schemas declare `selection` required-nullable, so they cannot parse a response that omits the key. A missing `selection` makes `startCheckout` and `fetchPublicOrder` answer unavailable, which the BFF routes render as a `502`.
2. Deploy `apps/customer-web` and `apps/staff-web` once the API is serving the field.
3. **Do not roll `services/api` back on its own once the web app carries the strict schemas.** That reproduces step 1's failure in reverse. A rollback has to take the API and the web app together.
4. `V23` is forward-only, as every QuickDish migration is. A full code rollback leaves `order_discount_selections` populated and unread, and new snapshots revert to the stacked identity, so the release gate must be green before enablement.

### 5. Roll back safely

1. Stop rollout before accepting new claimed orders.
2. Leave V14, V15, and V16 database objects in place. Do not delete claim, snapshot, or payment history.
3. Finish or reject every pending claim using the deployed compatible application version.
4. Roll back application containers only to a release that tolerates the new nullable columns.
5. Restore forward to the discount-capable release before processing stored claimed orders.

Database down-migrations are not supported because they would destroy financial and audit history.

## Validation

| Check | Expected result |
|---|---|
| Regular checkout | Creates a final regular snapshot and starts one payment |
| ₱1,120 eligible VAT-inclusive sale | ₱1,000 base, ₱120 VAT exemption, ₱200 discount, ₱800 due |
| Pending claim | No payment row or hosted session exists |
| Verified claim | Final snapshot is non-provisional and payment uses its payable amount |
| Rejected claim | Final snapshot has zero statutory adjustment and payment uses the regular amount |
| Retry | Same order, snapshot, token, payment, and hosted session |
| Evidence | Database and logs contain no plaintext customer name or full ID reference |
| Payment binding | `payments.calculation_snapshot_id = orders.frozen_calculation_snapshot_id` |
| Historical display | Product or policy edits do not change the stored transaction |
| Tenant isolation | Another restaurant receives 404 for the claim |

### Verification commands

1. Run static and unit checks:
   ```powershell
   pnpm lint
   pnpm typecheck
   pnpm test
   pnpm check:api
   ```
2. Run the authoritative PostgreSQL integration suite:
   ```powershell
   .\services\api\mvnw.cmd -f services/api/pom.xml test
   ```
3. Run the local fake-payment browser flow:
   ```powershell
   pnpm exec playwright test e2e/statutory-discounts.spec.ts --project=chromium
   ```

The PostgreSQL and browser tests are authoritative. Static checks are necessary but do not prove transaction behavior.

## Troubleshooting

### Claim remains pending

**Symptoms:** The customer cannot start payment.

1. Confirm an ADMIN can open **Discount claims**.
2. Confirm the claim belongs to the same restaurant and remains `PENDING`.
3. Complete verification or rejection.
4. Refresh the customer order-status page.

### Decision returns a conflict

**Symptoms:** The staff portal says the claim changed.

1. Refresh the queue.
2. Reopen the claim.
3. Check whether another administrator already decided it or payment froze the calculation.
4. Do not retry using an old version number.

### Payment does not match the decision

1. Stop processing the affected order.
2. Compare the current, frozen, and payment calculation snapshot IDs.
3. Confirm the persisted arithmetic identity: `gross - VAT exemption - discount = payable`.
4. Preserve the rows and logs for investigation. Do not edit financial history.

## Known Issues / Limitations

- Shared platters, table-level allocations, and split bills are not included.
- Merchant promotions are compared against the statutory benefit and the lower payable is selected; they are never stacked on it. Vouchers, loyalty, employee, manager, and complimentary adjustments are not included.
- A claimant whose eligible lines are all priced by a Buy X Get Y, free-item or bundle campaign receives no statutory benefit in release 1. See the reward and bundle split above; closing it is a named follow-on pending legal escalation.
- The diner is offered the choice between the two options only when a restaurant deal applies to their cart. On a deal-free cart no choice is shown and `customer_preference` is recorded as `BEST`, which selects the statutory outcome anyway, so no amount differs. The choice is also bounded: a diner cannot keep a deal that costs them more than the statutory benefit, and the preference cannot be changed once checkout stores it. An order created before this release has no preference at all and reads `Not recorded`.
- On a claim the restaurant deal wins, the staff claim-review calculation block still lists Eligible amount, VAT exemption and the benefit discount as `₱0.00`, because the three statutory values are zero by construction when the merchant option is selected. The customer breakdown omits those rows; applying the same suppression to the reviewer's screen is an accepted follow-on, not a defect in the stored amounts. Read the Discount comparison block below them for what verifying will grant.
- Refund and void reversal workflows are not included.
- QuickDish does not validate IDs against a government registry.
- Claim evidence now has a default retention period of five years, a floor of 1216 days the settings screen cannot go below, and a sweep that destroys the name and the identification number in place while keeping the benefit kind, the masked reference, the decision and every amount for ever. What remains is the named accounting and legal signature on that period; see [the Data Privacy Act program runbook](data-privacy-program.md).
- A reviewer reading a claim whose evidence has already been destroyed sees **Name deleted** in place of the claimant's name. The benefit kind, the masked reference, the decision and the amounts are unchanged, because they are the BIR register.

## References

- `.data/discounts-requirements.md`
- `docs/superpowers/specs/2026-11-30-statutory-discounts-design.md`
- `docs/superpowers/plans/2026-11-30-statutory-discounts.md`
- `services/api/src/main/resources/db/migration/V14__product_tax_classification.sql`
- `services/api/src/main/resources/db/migration/V15__statutory_discount_claims.sql`
- `services/api/src/main/resources/db/migration/V16__payment_calculation_snapshot.sql`
- `docs/superpowers/specs/2026-12-05-discount-compliance-selection-design.md`
- `docs/superpowers/plans/2026-12-05-discount-compliance-selection.md`
- `services/api/src/main/resources/db/migration/V23__discount_selection.sql`
- Merchant interaction: [the merchant promotions runbook](merchant-promotions.md)
- Privacy notice, consent, retention and data-subject requests: [the Data Privacy Act program runbook](data-privacy-program.md)
- A breach of claim evidence: [the data breach response runbook](data-breach-response.md)

## Change History

| Date | Version | Author | Changes |
|---|---|---|---|
| 2026-11-30 | 1.0 | QuickDish team | Initial statutory-discount launch runbook |
| 2026-12-05 | 2.0 | QuickDish team | The selection rule replaces promotion-then-statutory stacking: both candidates recorded, superseded capacity, the reward and bundle split, the 30-minute review window, the authoritative-reader table, and the API-before-frontend deploy order |
| 2026-12-06 | 2.1 | QuickDish team | The diner's discount preference ships with the same release: what each **Customer preference** value means for the reviewer, and what the choice is bounded by |
| 2026-12-12 | 2.2 | QuickDish team | Claim evidence retention has a default, a floor and a sweep; the open retention item moves to the Data Privacy Act program runbook, and a purged claim reads **Name deleted** in review |
