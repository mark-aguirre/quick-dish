# QuickDish Statutory Discounts Design

**Date:** 2026-11-30  
**Source requirements:** `.data/discounts-raw.md`, `.data/discounts-requirements.md`  
**First release:** Philippine Senior Citizen and PWD discounts for chair-based QR checkout

## Intent

Give a qualified diner the statutory Senior Citizen or PWD benefit on eligible chair-owned consumption, show VAT exemption separately from the 20% discount, require staff verification before payment, and preserve an auditable calculation that cannot change after payment starts.

The release establishes the financial and audit foundation on which restaurant promotions can be added later. It does not attempt to deliver every commercial promotion and post-payment workflow in the source requirements.

## Current-system constraints

- A scene token identifies one restaurant, table, and chair.
- One checkout creates one chair-bound order and immediately creates a PayMongo session.
- Catalog prices, modifiers, order items, and totals are stored in whole PHP centavos.
- Order item snapshots are immutable, but the order stores only one total and no tax or discount breakdown.
- There is no customer participant, shared-item allocation, split-bill, refund, receipt, tax-classification, or discount-policy model.
- Staff authorization currently has only `ADMIN` and `KITCHEN`; financial administration belongs to `ADMIN`.

## Goals

- Support one `SENIOR_CITIZEN` or `PWD` statutory claim per chair-bound order.
- Prevent Senior and PWD benefits from applying together to the same order.
- Capture customer name, accepted ID type, and ID reference without requiring an ID image or signature.
- Require an `ADMIN` staff member to verify or reject the claim before payment starts.
- Separate item eligibility, tax treatment, VAT exemption, and discount calculation.
- Use exact decimal calculations and persist final amounts as centavos.
- Preserve immutable, versioned calculation snapshots and staff decision audit data.
- Keep checkout retries idempotent and prevent a verification/payment race.
- Show the calculation clearly in customer and staff views.
- Keep regular checkout behavior unchanged when no statutory claim is requested.

## Non-goals for this release

- Shared platters or allocations across chairs.
- Table-level orders, merged checks, or split bills.
- Percentage/fixed promotions, vouchers, BOGO, bundles, loyalty, or employee discounts.
- Manager/manual discounts and complimentary items.
- Refunds, partial refunds, voids, or statutory reports.
- Automated government-registry validation, ID-image storage, fraud scoring, or accusations.
- New staff roles or fine-grained discount permissions.
- Takeaway, delivery, and online ordering flows that do not originate from the existing chair QR scene.

These remain in the broader requirements and should be implemented as later projects against the calculation snapshot model created here.

## Anti-goals

- Do not add a mutable `discountPercentage` field to `orders`.
- Do not calculate Senior/PWD as 20% of the VAT-inclusive amount.
- Do not let the browser submit prices, totals, VAT amounts, or discount amounts.
- Do not create a PayMongo session while a statutory claim is pending.
- Do not log or expose unmasked identification references.
- Do not dynamically recalculate historical paid orders when rules change.

## Approaches considered

### 1. Add discount fields inside the existing order pricer

Extend `OrderPricingService` with a claim type and subtract a percentage before persisting `orders.total_centavos`.

This is the smallest change, but it mixes catalog pricing, eligibility, VAT, verification, and audit concerns. It cannot explain the result, safely support future promotions, or preserve versioned calculations. Rejected.

### 2. Add a statutory-discount module and a pre-payment verification gate

Keep catalog pricing responsible for gross line prices. A separate module consumes priced lines plus item tax metadata and produces a versioned calculation snapshot. A claim is verified or rejected by staff before a payment session can be created.

This approach fits the current chair QR architecture, preserves regular checkout, and establishes boundaries needed by later promotion work. Selected.

### 3. Redesign ordering around table participants, shared allocations, and bills first

Introduce table sessions, participants, shared-item allocations, mutable checks, splits, and payment allocations before implementing any discount.

This best matches the full requirements but would replace the current order lifecycle before delivering a usable statutory benefit. Deferred until the table/shared-bill project.

## Domain boundaries

### Catalog pricing

`OrderPricingService` continues to establish trusted gross prices from the live catalog. Each product also supplies:

- `taxTreatment`: `VATABLE`, `VAT_EXEMPT`, or `ZERO_RATED`
- `statutoryDiscountEligible`: boolean

The product snapshot copies both values into `order_items`, so later catalog changes cannot alter an order.

Restaurant administrators may maintain product classification because it describes the product, not the statutory percentage or stacking rule. New and existing products default to `VATABLE` and statutory-eligible for migration compatibility. Before production rollout, the restaurant must review classifications with its accountant or legal adviser.

### Statutory policy

The application owns a versioned Philippine policy constant:

- Policy version: `PH_STATUTORY_DISCOUNT_1.0`
- VAT rate: 12%
- Statutory discount rate: 20%
- Claim types: `SENIOR_CITIZEN`, `PWD`
- Senior/PWD stacking: prohibited

Restaurant users cannot edit these values.

### Claim

A `StatutoryClaim` belongs to one order and records:

- claim type
- customer name
- ID type and ID reference
- status: `PENDING`, `VERIFIED`, `REJECTED`, or `CANCELLED`
- submitted, decided, and decision metadata
- rejection reason when rejected

The name and full ID reference are encrypted at rest with authenticated context binding the value to the restaurant, order, and claim. A masked reference is returned to UIs. Plain values never enter logs, metrics, URLs, or audit messages.

### Calculation snapshot

An immutable `CalculationSnapshot` belongs to one order and records:

- calculation version and policy version
- gross amount
- eligible gross amount
- VAT-exclusive eligible base
- VAT-exempt amount
- statutory discount amount
- non-eligible amount
- payable amount
- claim type and claim status used
- creation time

The order points to its current snapshot. A pending claim initially produces a preview snapshot. Verification makes the statutory snapshot final. Rejection creates a regular-price snapshot with zero VAT exemption and discount. Payment creation freezes the current snapshot by binding the payment amount and snapshot ID.

## Calculation rules

All inputs and persisted outputs use whole centavos. The calculator uses `BigDecimal` internally.

For each order item, including selected modifier deltas:

1. If the item is not statutory-eligible, add its gross amount to `nonEligibleAmount`.
2. If eligible and `VATABLE`, calculate its VAT-exclusive base using gross divided by `1.12`.
3. If eligible and already `VAT_EXEMPT` or `ZERO_RATED`, its eligible base is its gross amount and its VAT exemption is zero.
4. Sum unrounded eligible bases using at least six decimal places.
5. Round aggregate VAT-exclusive eligible base to centavos using `RoundingMode.HALF_UP`.
6. VAT exemption is eligible VAT-able gross minus its rounded VAT-exclusive base.
7. Statutory discount is 20% of the rounded eligible base, rounded to centavos with `HALF_UP`.
8. Payable amount is gross minus VAT exemption minus statutory discount.

The snapshot must satisfy that identity exactly in centavos. Automated examples include the required ₱1,120 → ₱1,000 base → ₱120 VAT exemption → ₱200 discount → ₱800 payable case.

This rounding policy is a product implementation decision based on the source requirements. Production launch requires Philippine accounting/legal confirmation; changing it later requires a new policy and calculation version, never mutation of old snapshots.

## Checkout and verification flow

### No statutory claim

The existing flow remains: create the order and regular snapshot, create/reuse one PayMongo session, then redirect.

### Senior/PWD claim

1. Customer selects Senior Citizen or PWD on the review screen.
2. Customer enters name, ID type, and ID reference and submits checkout.
3. The API prices and snapshots items, stores the pending claim and preview calculation, but does not create a payment session.
4. The customer receives the order public ID/token and sees a waiting-for-verification screen with the preview breakdown.
5. An `ADMIN` reviews the pending claim in the staff portal and verifies or rejects it with a mandatory reason for rejection.
6. Verification finalizes the statutory calculation. Rejection finalizes the regular calculation.
7. The customer status poll sees the decision and final payable breakdown.
8. The customer explicitly starts payment. The API atomically checks the terminal claim, freezes the snapshot, and creates/reuses one PayMongo session.

A decision cannot change after payment reservation starts. Concurrent decision and payment requests lock the order and claim; exactly one valid transition wins.

## API shape

The public checkout request gains an optional `statutoryClaim` containing only claim type, customer name, ID type, and ID reference. The server continues to reject prices and calculated amounts.

Checkout becomes a discriminated response:

- `READY_FOR_PAYMENT`: includes checkout URL and final calculation.
- `AWAITING_VERIFICATION`: includes order credentials and preview calculation, but no checkout URL.

A token-protected public endpoint starts payment for an existing verified or rejected order. Public order status includes masked claim status and the current calculation breakdown.

Staff endpoints allow `ADMIN` users to list pending claims, read one review view, verify, or reject it. Every query and mutation is tenant-scoped. Decision requests use expected claim/order versions for optimistic concurrency.

## User experience

### Customer checkout

The existing review page adds a compact “Statutory discount” section with `None`, `Senior Citizen`, and `PWD`. Selecting a benefit reveals labeled name, ID type, and ID reference fields plus a short privacy note. Senior and PWD cannot both be selected.

After submission, the screen shows:

- pending verification status
- masked ID reference
- gross, estimated VAT exemption, estimated discount, and estimated amount due
- an explanation that payment starts after restaurant verification

After verification or rejection, the screen announces the decision and final amount. Payment requires a fresh button action; it never redirects automatically after staff approval.

### Staff portal

Add an `ADMIN`-only “Discount claims” navigation area. The default view prioritizes pending claims and shows order number, table/chair, claim type, customer name, masked ID, submitted time, and preview amount. The detail panel shows eligible lines and calculation breakdown with Verify and Reject actions. Rejection requires a reason and destructive confirmation.

Use the existing QuickDish cream/green/yellow system, `.qd-title-accent`, 44px touch targets, visible focus, semantic forms, and responsive list/detail behavior. Pending, verified, and rejected states use text and icons in addition to color.

## Data integrity and security

- Every new table includes `restaurant_id` and tenant-prefixed keys/foreign keys.
- Claim and snapshot rows are append-only except for the constrained claim status transition and order’s current snapshot pointer.
- Database checks enforce non-negative amounts, allowed enums, one claim per order, and snapshot arithmetic.
- Checkout idempotency fingerprints include normalized claim input so a key cannot be replayed with different evidence.
- Staff decisions record actor ID, timestamp, reason, and expected version.
- Payment creation uses the final snapshot payable amount and snapshot ID.
- Public responses expose only masked ID references.
- Customer input receives strict length, character, and enum validation.

## Testing and acceptance

The release is complete when automated tests prove:

- regular checkout remains unchanged
- Senior and PWD each produce the required VAT and 20% breakdown
- one order cannot claim both benefits
- only eligible items receive the benefit
- VAT-exempt/zero-rated eligible items do not receive a second VAT exemption
- pending claims cannot create payments
- verified claims create payment for the discounted payable amount
- rejected claims create payment for the regular amount
- retries return the same order, claim, snapshot, token, and payment session
- staff cannot cross tenant boundaries or decide another restaurant’s claim
- KITCHEN users cannot read or decide claims
- a decision/payment race cannot change a frozen calculation
- historical views use stored snapshots after catalog or policy changes
- customer and staff interfaces handle loading, pending, rejection, stale-decision, errors, keyboard use, and narrow screens

## Later projects

1. Commercial percentage/fixed/item/category promotions and statutory comparison.
2. Vouchers, limits, schedules, BOGO, and bundles.
3. Table participants, shared items, merged checks, and split bills.
4. Manager adjustments, complimentary items, and finer permissions.
5. Refund/void reversals and discount reports.
6. Abuse-review signals and privacy-retention controls.
