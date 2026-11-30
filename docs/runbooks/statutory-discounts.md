# Philippine Statutory Discounts

| Field | Value |
|---|---|
| Application | QuickDish |
| Scope | Chair-based Senior Citizen and PWD checkout |
| Policy version | `PH_STATUTORY_DISCOUNT_1.0` |
| Calculation version | `QUICKDISH_CALCULATION_1.0` |
| Status | Implemented; production launch requires accounting and legal sign-off |

> Never put customer identification details, passwords, tokens, or encryption keys in this document, tickets, screenshots, or logs.

## Overview

QuickDish separates statutory eligibility, the 20% benefit, and VAT treatment. A customer submits a Senior Citizen or PWD claim during chair checkout. An ADMIN verifies or rejects it before payment starts. The final calculation is frozen and bound to the payment.

## Purpose

- **Problem it solves:** Apply Philippine Senior Citizen and PWD benefits without discounting an entire table or treating VAT exemption as an ordinary percentage.
- **Who should use this:** Restaurant administrators, support staff, accountants, and release operators.
- **Expected result:** One audited claim, one immutable final calculation, and one payment per order.

## Prerequisites

- [ ] Confirm the restaurant uses Philippine statutory discount rules.
- [ ] Review every menu product's tax treatment and statutory eligibility.
- [ ] Give claim-review access only to staff with the `ADMIN` role.
- [ ] Configure the existing QuickDish credential master-key ring.
- [ ] Obtain written accounting and legal approval for the formula, rounding, accepted IDs, receipt wording, and retention period.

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
4. Do not photograph or upload the ID.
5. Select **Verify claim** when the evidence is accepted.
6. Select **Reject claim** and enter a specific reason when it cannot be accepted.

The customer must explicitly continue to payment after the decision. QuickDish does not redirect automatically.

### 3. Handle a pending-claim support request

1. Confirm the order appears under **Discount claims**.
2. Confirm the claim status is `PENDING`.
3. Ask an ADMIN to review it. Do not bypass verification by editing database rows.
4. Ask the customer to keep the order-status page open or refresh it.
5. Confirm payment becomes available only after `VERIFIED` or `REJECTED`.

### 4. Roll back safely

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
- Promotions, vouchers, BOGO, loyalty, employee, manager, and complimentary adjustments are not included.
- Refund and void reversal workflows are not included.
- QuickDish does not validate IDs against a government registry.
- The production retention period for encrypted claim evidence requires legal approval.

## References

- `.data/discounts-requirements.md`
- `docs/superpowers/specs/2026-11-30-statutory-discounts-design.md`
- `docs/superpowers/plans/2026-11-30-statutory-discounts.md`
- `services/api/src/main/resources/db/migration/V14__product_tax_classification.sql`
- `services/api/src/main/resources/db/migration/V15__statutory_discount_claims.sql`
- `services/api/src/main/resources/db/migration/V16__payment_calculation_snapshot.sql`

## Change History

| Date | Version | Author | Changes |
|---|---|---|---|
| 2026-11-30 | 1.0 | QuickDish team | Initial statutory-discount launch runbook |
