# Statutory Discounts Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add verified Philippine Senior Citizen and PWD discounts to chair-based QR checkout with separate VAT exemption, immutable calculation snapshots, and auditable staff decisions.

**Architecture:** Keep catalog pricing as the trusted gross-price source and add a separate `discount` module that classifies item tax treatment, calculates statutory benefits, stores encrypted claims and immutable snapshots, and gates payment until an ADMIN verifies or rejects a claim. Regular checkout still creates a PayMongo session immediately; claimed checkout returns a pending state and starts payment only through a later token-protected request.

**Tech Stack:** Java 21, Spring Boot 4.2, Spring Data JPA, PostgreSQL/Flyway, BigDecimal, Spring Security, OpenAPI-generated TypeScript, Next.js 16/React 19, Zod, Vitest/Testing Library, Testcontainers, Playwright.

**Spec:** `docs/superpowers/specs/2026-11-30-statutory-discounts-design.md`

## Global Constraints

- Implement only Senior Citizen and PWD claims for existing chair QR checkout; defer shared food, split bills, promotions, vouchers, refunds, voids, reports, and abuse detection.
- Statutory policy version is `PH_STATUTORY_DISCOUNT_1.0`: VAT 12%, discount 20%, Senior and PWD mutually exclusive.
- Store and transfer money as whole PHP centavos; use `BigDecimal` internally and `RoundingMode.HALF_UP` at the aggregate component boundaries defined by the spec.
- Keep eligibility, tax treatment, and discount as separate concepts.
- The browser may send claim evidence but never prices, totals, VAT, or discount values.
- Require ADMIN verification or rejection before payment starts for a claimed order.
- Encrypt full customer name and ID reference at rest; return only the customer name to authorized ADMIN staff and a masked ID reference to every UI; never log evidence.
- Preserve checkout and payment idempotency and tenant isolation.
- Existing products migrate to `VATABLE` and statutory-eligible; production rollout requires restaurant classification review and Philippine accounting/legal approval of formulas and rounding.
- Follow the existing QuickDish visual system, `.qd-title-accent`, WCAG 2.2 AA, 44px touch targets, semantic forms, and responsive behavior.

## Review Focus

- A checkout idempotency key reused with different claim evidence must return 409, not leak or overwrite the first claim; covered in Task 4 integration tests.
- A staff decision racing payment start must produce one frozen result and never let payment use an unverified or stale snapshot; covered in Task 6 concurrency tests.
- A VAT-exempt or zero-rated eligible item must receive the 20% benefit without a second VAT exemption; covered in Task 2 calculator tests.
- Product or policy changes after checkout must not alter the stored customer/staff calculation; covered in Tasks 3 and 9 persistence tests.
- Unauthenticated, KITCHEN, and cross-tenant staff access to claim evidence or decisions must fail without disclosing existence; covered in Task 5 security tests.

---

## File map

### Database and catalog classification

- Create `services/api/src/main/resources/db/migration/V14__product_tax_classification.sql`: product classification columns and order-item snapshot columns.
- Create `services/api/src/main/java/ph/quickdish/api/catalog/TaxTreatment.java`: `VATABLE`, `VAT_EXEMPT`, `ZERO_RATED` enum shared with pricing snapshots.
- Modify catalog product entity, requests, views, services, OpenAPI schemas, generated client, staff schemas, and `ProductForm` to maintain classification.

### Discount domain and persistence

- Create `services/api/src/main/java/ph/quickdish/api/discount/StatutoryPolicy.java`: fixed policy/version constants.
- Create `StatutoryClaimType.java`, `StatutoryClaimStatus.java`, `StatutoryCalculationInput.java`, `StatutoryCalculation.java`, and `StatutoryDiscountCalculator.java`: pure calculation boundary.
- Create `services/api/src/main/resources/db/migration/V15__statutory_discount_claims.sql`: claims, calculation snapshots, order snapshot pointer, and pre-payment total update constraints.
- Create `StatutoryClaim.java`, `CalculationSnapshot.java`, repositories, `ClaimEvidenceCipher.java`, and `StatutoryDiscountService.java`: tenant-scoped persistence, encryption, decisions, and snapshots.

### Checkout, payment, and APIs

- Modify checkout records/services so request fingerprints include normalized claims and pending claims do not create payment sessions.
- Create public payment-start and staff claim-review controllers/services.
- Extend public/staff order views and OpenAPI schemas with masked claim and calculation data.
- Modify payable-order loading and payment creation to bind the final snapshot and use one aggregate provider line for discounted orders.

### Frontends

- Modify customer checkout request/BFF/client/state/UI for claim entry, pending review, and explicit payment start.
- Create staff `discounts` route, BFF proxy, schemas, client workspace, review panel, tests, styles, navigation icon, and route access entry.

---

### Task 1: Add product tax and statutory-eligibility classification

**Files:**
- Create: `services/api/src/main/resources/db/migration/V14__product_tax_classification.sql`
- Create: `services/api/src/main/java/ph/quickdish/api/catalog/TaxTreatment.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/catalog/Product.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/catalog/OrderableProduct.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/catalog/CatalogRequests.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/catalog/CatalogViews.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/catalog/CatalogService.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/catalog/CatalogPricingService.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/PricedOrder.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/OrderPricingService.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/OrderItem.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/CheckoutService.java`
- Modify: `contracts/openapi/quickdish.yaml`
- Modify: `packages/api-client/src/generated/schema.d.ts` via generator
- Modify: `apps/staff-web/src/features/shared/admin-schemas.ts`
- Modify: `apps/staff-web/src/features/catalog/ProductForm.tsx`
- Modify tests beside the affected backend and frontend files

**Interfaces:**
- Produces: `enum TaxTreatment { VATABLE, VAT_EXEMPT, ZERO_RATED }`.
- Produces: `OrderableProduct(..., TaxTreatment taxTreatment, boolean statutoryDiscountEligible, ...)`.
- Produces: `PricedLine(..., TaxTreatment taxTreatment, boolean statutoryDiscountEligible, long lineTotalCentavos)`.
- Produces: immutable `order_items.tax_treatment` and `order_items.statutory_discount_eligible` snapshots.

- [ ] **Step 1: Write failing migration and catalog integration tests**

Add assertions that existing products receive `VATABLE/true`, create/update/read preserve both fields, another tenant cannot alter them, and order-item snapshots retain old values after a product edit.

- [ ] **Step 2: Run the focused backend tests and confirm failure**

Run: `.\mvnw.cmd -f services/api/pom.xml -Dtest=CatalogIT,CheckoutIT test`

Expected: FAIL because tax classification fields and columns do not exist.

- [ ] **Step 3: Add migration and backend classification propagation**

`V14` adds non-null product columns with migration-safe defaults, copies them into order-item snapshot columns, and adds enum/check constraints. Thread the fields through records, catalog mapping, trusted pricing, and snapshot persistence without accepting tax data in customer checkout.

- [ ] **Step 4: Extend the staff product contract and form tests**

Add `taxTreatment` and `statutoryDiscountEligible` to Product/ProductRequest OpenAPI schemas and to `ProductForm.test.tsx`. Use plain labels and helper text that explain classification affects statutory calculations.

- [ ] **Step 5: Implement staff classification controls and regenerate types**

Use a labeled select for tax treatment and a checkbox for statutory eligibility. Preserve existing values when editing and use `VATABLE/true` defaults only for a newly created product.

Run: `pnpm generate:api`

- [ ] **Step 6: Verify the task**

Run: `.\mvnw.cmd -f services/api/pom.xml -Dtest=CatalogIT,OrderPricingTest,CheckoutIT test`

Run: `pnpm --filter @quickdish/staff-web test -- ProductForm.test.tsx`

Run: `pnpm check:api`

Expected: all PASS.

- [ ] **Step 7: Commit**

```bash
git add services/api contracts packages/api-client apps/staff-web
git commit -m "feat(discounts): classify products for statutory pricing"
```

### Task 2: Implement the pure statutory calculation engine

**Files:**
- Create: `services/api/src/main/java/ph/quickdish/api/discount/StatutoryPolicy.java`
- Create: `services/api/src/main/java/ph/quickdish/api/discount/StatutoryClaimType.java`
- Create: `services/api/src/main/java/ph/quickdish/api/discount/StatutoryCalculationInput.java`
- Create: `services/api/src/main/java/ph/quickdish/api/discount/StatutoryCalculation.java`
- Create: `services/api/src/main/java/ph/quickdish/api/discount/StatutoryDiscountCalculator.java`
- Create: `services/api/src/test/java/ph/quickdish/api/discount/StatutoryDiscountCalculatorTest.java`

**Interfaces:**
- Produces: `StatutoryCalculation calculate(StatutoryCalculationInput input)`.
- `StatutoryCalculationInput` contains `StatutoryClaimType claimType` and `List<Line>`; each `Line` contains gross centavos, `TaxTreatment`, and statutory eligibility.
- `StatutoryCalculation` exposes `grossCentavos`, `eligibleGrossCentavos`, `eligibleBaseCentavos`, `vatExemptCentavos`, `discountCentavos`, `nonEligibleCentavos`, and `payableCentavos`.

- [ ] **Step 1: Write calculator tests for the statutory examples and failure modes**

Cover regular/no claim, ₱1,120 VAT-inclusive → ₱800 payable, PWD parity, mixed eligible/non-eligible lines, already exempt and zero-rated lines, modifiers included in gross, zero-price lines, aggregate rounding, Senior/PWD mutual exclusion by type design, overflow, and the exact snapshot identity.

- [ ] **Step 2: Run the calculator test and confirm failure**

Run: `.\mvnw.cmd -f services/api/pom.xml -Dtest=StatutoryDiscountCalculatorTest test`

Expected: FAIL because the discount domain does not exist.

- [ ] **Step 3: Implement the minimal pure calculator**

Use `BigDecimal` only inside the calculator. Keep policy constants in `StatutoryPolicy`; do not inject restaurant configuration or persistence. Reject negative inputs and arithmetic outside `long` centavos.

- [ ] **Step 4: Verify calculator behavior**

Run: `.\mvnw.cmd -f services/api/pom.xml -Dtest=StatutoryDiscountCalculatorTest test`

Expected: PASS, including the ₱1,120 example and VAT-exempt/zero-rated review-focus case.

- [ ] **Step 5: Commit**

```bash
git add services/api/src/main/java/ph/quickdish/api/discount services/api/src/test/java/ph/quickdish/api/discount
git commit -m "feat(discounts): calculate statutory VAT and benefit"
```

### Task 3: Persist encrypted claims and immutable calculation snapshots

**Files:**
- Create: `services/api/src/main/resources/db/migration/V15__statutory_discount_claims.sql`
- Create: `services/api/src/main/java/ph/quickdish/api/discount/StatutoryClaimStatus.java`
- Create: `services/api/src/main/java/ph/quickdish/api/discount/StatutoryClaim.java`
- Create: `services/api/src/main/java/ph/quickdish/api/discount/StatutoryClaimRepository.java`
- Create: `services/api/src/main/java/ph/quickdish/api/discount/CalculationSnapshot.java`
- Create: `services/api/src/main/java/ph/quickdish/api/discount/CalculationSnapshotRepository.java`
- Create: `services/api/src/main/java/ph/quickdish/api/discount/ClaimEvidenceCipher.java`
- Create: `services/api/src/main/java/ph/quickdish/api/discount/StatutoryDiscountService.java`
- Create: `services/api/src/test/java/ph/quickdish/api/discount/StatutoryDiscountPersistenceIT.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/Order.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/OrderRepository.java`

**Interfaces:**
- Produces: `PendingClaim createPending(TenantId tenant, UUID orderId, ClaimEvidence evidence, PricedOrder priced)`.
- Produces: `CalculationSnapshot createRegularSnapshot(TenantId tenant, UUID orderId, PricedOrder priced)`.
- Produces: `Optional<ClaimView> findForOrder(TenantId tenant, UUID orderId)` with decrypted name only for authorized service callers and masked ID.
- Reuses: `CredentialCipher.encrypt/decrypt(String, AssociatedData)` with purpose `statutory-claim-evidence` and claim-specific associated data.

- [ ] **Step 1: Write persistence tests**

Test tenant-prefixed foreign keys, one claim per order, encrypted-at-rest evidence, correct associated-data failure, masked ID output, append-only snapshots, database arithmetic checks, product/policy changes not altering snapshots, and constrained claim transitions.

- [ ] **Step 2: Run and confirm failure**

Run: `.\mvnw.cmd -f services/api/pom.xml -Dtest=StatutoryDiscountPersistenceIT test`

Expected: FAIL because V15 and persistence classes do not exist.

- [ ] **Step 3: Implement V15 and persistence services**

Add claim versioning, encrypted envelope columns for name and ID reference, safe ID type, masked suffix, decision metadata, snapshot amounts/version fields, `orders.current_calculation_snapshot_id`, and a nullable freeze marker/snapshot binding used by Task 6. Add triggers/checks so snapshots cannot update/delete and paid/frozen orders cannot switch snapshots.

- [ ] **Step 4: Verify persistence and migration compatibility**

Run: `.\mvnw.cmd -f services/api/pom.xml -Dtest=StatutoryDiscountPersistenceIT,Flyway*Test test`

Expected: PASS with no plaintext evidence in persisted rows or exception text.

- [ ] **Step 5: Commit**

```bash
git add services/api
git commit -m "feat(discounts): persist claims and calculation snapshots"
```

### Task 4: Accept idempotent claims during checkout and return a pending state

**Files:**
- Modify: `contracts/openapi/quickdish.yaml`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/CheckoutRequest.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/StartCheckoutCommand.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/CheckoutService.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/PendingCheckout.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/payment/CheckoutStart.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/payment/PaymentCheckoutService.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/PublicCheckoutController.java`
- Modify: `services/api/src/test/java/ph/quickdish/api/ordering/CheckoutRequestTest.java`
- Modify: `services/api/src/test/java/ph/quickdish/api/ordering/CheckoutIT.java`
- Modify: `services/api/src/test/java/ph/quickdish/api/payment/PaymentCheckoutIT.java`
- Regenerate: `packages/api-client/src/generated/schema.d.ts`

**Interfaces:**
- Consumes: Task 3 snapshot/claim creation interfaces.
- Produces request: optional `statutoryClaim { type, customerName, idType, idReference }` with strict limits.
- Produces response union: `READY_FOR_PAYMENT` with URL/final calculation, or `AWAITING_VERIFICATION` with order credentials/preview calculation and no URL.
- Produces: checkout fingerprint version `quickdish-checkout-v3`, including normalized claim type and evidence.

- [ ] **Step 1: Write request, idempotency, and integration tests**

Assert strict claim validation; one type only; no client amounts; regular checkout still redirects; claimed checkout stores one order/claim/preview and makes zero gateway calls; exact retries return the same order/token/snapshot; changed evidence with the same key returns 409; logs and responses contain no full ID.

- [ ] **Step 2: Run and confirm failure**

Run: `.\mvnw.cmd -f services/api/pom.xml -Dtest=CheckoutRequestTest,CheckoutIT,PaymentCheckoutIT test`

Expected: FAIL because the claim contract and pending outcome do not exist.

- [ ] **Step 3: Implement strict request mapping and fingerprinting**

Normalize surrounding whitespace without changing meaningful ID content, validate names/ID references using explicit maximums and control-character rejection, and include the normalized claim in the fingerprint.

- [ ] **Step 4: Integrate snapshots into checkout transaction**

Regular orders receive a final regular snapshot. Claimed orders receive one pending claim and preview snapshot. Preserve item, order, event, claim, and snapshot atomicity.

- [ ] **Step 5: Change payment checkout outcome without weakening regular checkout**

Return `AWAITING_VERIFICATION` before any `PaymentStore.claim` or gateway call. Keep existing regular checkout status codes and replay behavior.

- [ ] **Step 6: Regenerate and verify contract**

Run: `pnpm generate:api`

Run: `pnpm check:api`

Run: `.\mvnw.cmd -f services/api/pom.xml -Dtest=CheckoutRequestTest,CheckoutIT,PaymentCheckoutIT test`

Expected: all PASS.

- [ ] **Step 7: Commit**

```bash
git add contracts packages/api-client services/api
git commit -m "feat(discounts): submit statutory claims at checkout"
```

### Task 5: Add ADMIN claim review and decision APIs

**Files:**
- Create: `services/api/src/main/java/ph/quickdish/api/discount/StaffDiscountClaimController.java`
- Create: `services/api/src/main/java/ph/quickdish/api/discount/StaffDiscountClaimService.java`
- Create: `services/api/src/main/java/ph/quickdish/api/discount/DiscountClaimRequests.java`
- Create: `services/api/src/main/java/ph/quickdish/api/discount/DiscountClaimViews.java`
- Create: `services/api/src/test/java/ph/quickdish/api/discount/StaffDiscountClaimIT.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/discount/StatutoryDiscountService.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/common/security/SecurityConfiguration.java`
- Modify: `contracts/openapi/quickdish.yaml`
- Regenerate: `packages/api-client/src/generated/schema.d.ts`

**Interfaces:**
- Produces: `GET /api/staff/v1/discount-claims?status=PENDING&page=0&size=20`.
- Produces: `GET /api/staff/v1/discount-claims/{claimId}`.
- Produces: `POST /api/staff/v1/discount-claims/{claimId}/verify` with `{ expectedVersion }`.
- Produces: `POST /api/staff/v1/discount-claims/{claimId}/reject` with `{ expectedVersion, reason }`.
- Decisions return the terminal claim view and final calculation snapshot.

- [ ] **Step 1: Write API, security, and concurrency tests**

Cover ADMIN success, KITCHEN/anonymous denial, cross-tenant 404, decrypted customer name only in authorized detail, masked ID, mandatory rejection reason, stale version 409, repeated same decision idempotency, opposite second decision 409, and deterministic newest-first paging.

- [ ] **Step 2: Run and confirm failure**

Run: `.\mvnw.cmd -f services/api/pom.xml -Dtest=StaffDiscountClaimIT test`

Expected: FAIL because review endpoints do not exist.

- [ ] **Step 3: Implement tenant-scoped review queries and transitions**

Use `CurrentStaff.current()` for actor ID, `@PreAuthorize("hasRole('ADMIN')")` on controller and service, row locking during decisions, and the calculator from Task 2. Verification creates/finalizes the statutory snapshot; rejection creates a regular snapshot. Return ProblemDetail-compatible 400/404/409 responses through existing error conventions.

- [ ] **Step 4: Update security allowlist and OpenAPI**

Add the route to the ADMIN matcher, operation IDs, paging schemas, detail/calculation schemas, expected-version requests, and safe descriptions.

- [ ] **Step 5: Verify task**

Run: `pnpm generate:api && pnpm check:api`

Run: `.\mvnw.cmd -f services/api/pom.xml -Dtest=StaffDiscountClaimIT,Security*Test test`

Expected: PASS, including review-focus access cases.

- [ ] **Step 6: Commit**

```bash
git add services/api contracts packages/api-client
git commit -m "feat(discounts): review statutory claims"
```

### Task 6: Freeze the final snapshot and start payment safely

**Files:**
- Create: `services/api/src/main/java/ph/quickdish/api/payment/PublicPaymentStartController.java`
- Create: `services/api/src/test/java/ph/quickdish/api/payment/VerifiedDiscountPaymentIT.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/payment/PaymentCheckoutService.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/payment/PaymentStore.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/PayableOrder.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/PayableOrderService.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/Order.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/common/security/SecurityConfiguration.java`
- Modify: `contracts/openapi/quickdish.yaml`
- Regenerate: `packages/api-client/src/generated/schema.d.ts`

**Interfaces:**
- Produces: token-protected `POST /api/public/v1/orders/{publicId}/payment`.
- Produces: `PaymentCheckoutService.startExisting(TenantId tenant, UUID orderId) -> CheckoutStart`.
- `PayableOrder` adds `UUID calculationSnapshotId` and a final amount whose provider line sum is exact.

- [ ] **Step 1: Write payment-gate and race tests**

Test pending claim refusal, verified discounted amount, rejected regular amount, exact payment/snapshot binding, repeated start returning one provider session, paid/frozen decision refusal, and concurrent verify-vs-payment behavior. Assert no provider line contains zero/negative value and the line total equals payable amount.

- [ ] **Step 2: Run and confirm failure**

Run: `.\mvnw.cmd -f services/api/pom.xml -Dtest=VerifiedDiscountPaymentIT test`

Expected: FAIL because existing-order payment start and snapshot freezing do not exist.

- [ ] **Step 3: Implement token-authenticated payment start**

Reuse the order-token validation used by public order status. Lock/read the order and terminal claim, atomically bind the current snapshot before reserving payment, and refuse pending or changed calculations.

- [ ] **Step 4: Make provider line items reconcile**

For statutory orders, send one positive aggregate line named with the order number and quantity `1`, amount equal to snapshot payable centavos. Preserve detailed QuickDish item and calculation snapshots for customer/staff views; do not attempt negative PayMongo lines.

- [ ] **Step 5: Verify payment and webhook regression**

Run: `.\mvnw.cmd -f services/api/pom.xml -Dtest=VerifiedDiscountPaymentIT,PaymentCheckoutIT,PayMongoWebhookIT,FakePaymentCheckoutIT test`

Run: `pnpm generate:api && pnpm check:api`

Expected: all PASS.

- [ ] **Step 6: Commit**

```bash
git add services/api contracts packages/api-client
git commit -m "feat(discounts): gate payment on verified calculations"
```

### Task 7: Expose safe claim and calculation status to customers

**Files:**
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/PublicOrderView.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/PublicOrderService.java`
- Modify: `services/api/src/test/java/ph/quickdish/api/ordering/CheckoutIT.java`
- Modify: `contracts/openapi/quickdish.yaml`
- Modify: `apps/customer-web/src/features/order/order-schema.ts`
- Modify: `apps/customer-web/src/features/order/order-model.ts`
- Modify: `apps/customer-web/src/features/order/OrderStatus.tsx`
- Modify: `apps/customer-web/src/features/order/OrderStatus.test.tsx`
- Regenerate: `packages/api-client/src/generated/schema.d.ts`

**Interfaces:**
- Public order adds optional `statutoryClaim { type, status, maskedIdReference, rejectionReason }`.
- Public order adds `calculation { version, grossCentavos, eligibleBaseCentavos, vatExemptCentavos, statutoryDiscountCentavos, payableCentavos, provisional }`.
- Full customer name and full ID reference never appear in this contract.

- [ ] **Step 1: Write backend and UI tests for public status**

Cover pending, verified, rejected, regular order without claim, masked ID only, separate VAT/discount rows, provisional labeling, and historical snapshot stability.

- [ ] **Step 2: Run and confirm failure**

Run: `.\mvnw.cmd -f services/api/pom.xml -Dtest=CheckoutIT test`

Run: `pnpm --filter @quickdish/customer-web test -- OrderStatus.test.tsx`

Expected: FAIL because claim/calculation views are absent.

- [ ] **Step 3: Implement public view mapping and contract**

Load stored snapshot values only. Never recalculate from current products or policy. Use no-store caching and existing order-token authorization.

- [ ] **Step 4: Implement status presentation**

Add accessible pending/verified/rejected messages and a definition-list style money breakdown. Preserve the kitchen timeline and existing paid-order behavior.

- [ ] **Step 5: Verify task**

Run: `pnpm generate:api && pnpm check:api`

Run: `.\mvnw.cmd -f services/api/pom.xml -Dtest=CheckoutIT test`

Run: `pnpm --filter @quickdish/customer-web test -- OrderStatus.test.tsx`

Expected: all PASS.

- [ ] **Step 6: Commit**

```bash
git add services/api contracts packages/api-client apps/customer-web
git commit -m "feat(discounts): show statutory calculation status"
```

### Task 8: Add the customer claim, waiting, and payment-start flow

**Files:**
- Modify: `apps/customer-web/src/features/checkout/checkout-request.ts`
- Modify: `apps/customer-web/src/features/checkout/checkout-request.test.ts`
- Modify: `apps/customer-web/src/features/checkout/checkout-client.ts`
- Modify: `apps/customer-web/src/features/checkout/use-checkout-start.ts`
- Modify: `apps/customer-web/src/features/checkout/CheckoutSummary.tsx`
- Modify: `apps/customer-web/src/features/checkout/CheckoutSummary.test.tsx`
- Create: `apps/customer-web/src/features/checkout/StatutoryClaimForm.tsx`
- Create: `apps/customer-web/src/features/checkout/StatutoryClaimForm.test.tsx`
- Create: `apps/customer-web/src/features/checkout/CalculationBreakdown.tsx`
- Create: `apps/customer-web/src/app/api/orders/[orderId]/payment/route.ts`
- Create: `apps/customer-web/src/app/api/orders/[orderId]/payment/route.test.ts`
- Modify: `apps/customer-web/src/app/api/checkout/[scene]/route.ts`
- Modify: `apps/customer-web/src/app/api/checkout/[scene]/route.test.ts`
- Modify: `apps/customer-web/src/styles/checkout.css`

**Interfaces:**
- Consumes: checkout response union from Task 4, public status from Task 7, and payment-start endpoint from Task 6.
- Produces phases: `idle`, `starting`, `confirm-total`, `awaiting-verification`, `claim-rejected`, `ready-for-payment`, `starting-payment`, `redirecting`, `failed`.

- [ ] **Step 1: Write form, state-machine, BFF, and accessibility tests**

Test None/Senior/PWD single selection; conditional required fields; whitespace/control validation; no amounts in request; token stays HttpOnly; pending response has no URL; status polling transitions; rejection messaging; explicit payment click; unsafe URL refusal; keyboard labels/focus; no automatic redirect after approval.

- [ ] **Step 2: Run and confirm failure**

Run: `pnpm --filter @quickdish/customer-web test -- checkout-request.test.ts CheckoutSummary.test.tsx StatutoryClaimForm.test.tsx route.test.ts`

Expected: FAIL because the claim flow is absent.

- [ ] **Step 3: Implement strict request and BFF handling**

Store the order token cookie for both response variants. Return only safe browser fields. Proxy payment start with the HttpOnly token and repeat approved-host validation before returning a URL.

- [ ] **Step 4: Implement customer components and state machine**

Keep the regular no-claim path visually and behaviorally stable. For claims, show privacy guidance, preview breakdown, waiting state, terminal decision, and explicit payment action. Announce async state changes with restrained `role=status`/`role=alert` use.

- [ ] **Step 5: Verify responsive and accessible UI**

Run: `pnpm --filter @quickdish/customer-web test`

Run: `pnpm --filter @quickdish/customer-web typecheck`

Expected: PASS with no client console warnings.

- [ ] **Step 6: Commit**

```bash
git add apps/customer-web
git commit -m "feat(customer): claim statutory discounts before payment"
```

### Task 9: Add the ADMIN discount-claim workspace

**Files:**
- Modify: `apps/staff-web/src/lib/staff-access.ts`
- Modify: `apps/staff-web/src/components/StaffMarks.tsx`
- Modify: `apps/staff-web/src/components/PrimaryNav.tsx`
- Modify: `apps/staff-web/src/components/AppShell.test.tsx`
- Create: `apps/staff-web/src/app/(protected)/discounts/page.tsx`
- Create: `apps/staff-web/src/app/api/discount-claims/[...path]/route.ts`
- Create: `apps/staff-web/src/app/api/discount-claims/[...path]/route.test.ts`
- Modify: `apps/staff-web/src/lib/backend-proxy.ts`
- Modify: `apps/staff-web/src/lib/backend-proxy.test.ts`
- Modify: `apps/staff-web/src/features/shared/admin-schemas.ts`
- Create: `apps/staff-web/src/features/discounts/DiscountClaimWorkspace.tsx`
- Create: `apps/staff-web/src/features/discounts/DiscountClaimWorkspace.test.tsx`
- Create: `apps/staff-web/src/features/discounts/DiscountClaimList.tsx`
- Create: `apps/staff-web/src/features/discounts/DiscountClaimReviewPanel.tsx`
- Create: `apps/staff-web/src/features/discounts/RejectClaimDialog.tsx`
- Create: `apps/staff-web/src/features/discounts/discount-view.ts`
- Create: `apps/staff-web/src/features/discounts/discount-view.test.ts`
- Create: `apps/staff-web/src/styles/discounts.css`
- Modify: `apps/staff-web/src/app/globals.css`

**Interfaces:**
- Consumes: Task 5 list/detail/verify/reject operations.
- Produces: ADMIN route ID `discounts`, label `Discount claims`, href `/discounts`; KITCHEN receives no route.

- [ ] **Step 1: Write route, proxy, view-model, and workspace tests**

Cover ADMIN navigation, KITCHEN denial, pending-first list, loading/empty/error states, masked ID, calculation rows, verify confirmation, rejection reason requirement, stale-version refresh, double-submit prevention, narrow-screen panel behavior, and focus restoration.

- [ ] **Step 2: Run and confirm failure**

Run: `pnpm --filter @quickdish/staff-web test -- AppShell.test.tsx backend-proxy.test.ts DiscountClaimWorkspace.test.tsx discount-view.test.ts`

Expected: FAIL because route and components do not exist.

- [ ] **Step 3: Implement BFF operations and schemas**

Allow only the four exact generated operation IDs and expected methods. Keep bearer tokens server-side through `backendProxy`; validate every backend response with Zod.

- [ ] **Step 4: Implement the staff workspace**

Use `.qd-title-accent`, compact scannable rows, a selected review panel, explicit status text/icons, a primary Verify action, and secondary destructive Reject action with a mandatory-reason dialog. On mobile, navigate list → detail with a clear Back control rather than squeezing both columns.

- [ ] **Step 5: Verify staff UI**

Run: `pnpm --filter @quickdish/staff-web test`

Run: `pnpm --filter @quickdish/staff-web typecheck`

Expected: PASS, including protected-route and keyboard tests.

- [ ] **Step 6: Commit**

```bash
git add apps/staff-web
git commit -m "feat(staff): review statutory discount claims"
```

### Task 10: Prove the complete flow and document launch controls

**Files:**
- Create: `e2e/statutory-discounts.spec.ts`
- Modify: `services/api/src/test/java/ph/quickdish/api/ordering/CheckoutIT.java`
- Modify: `services/api/src/test/java/ph/quickdish/api/payment/LocalE2ePaymentIT.java`
- Modify: `docs/` operational documentation chosen by existing repository convention
- Modify: `.env.example` only if claim-evidence encryption needs a separate configured purpose/key (prefer the existing credential cipher key ring)

**Interfaces:**
- Validates the complete public → staff → public → payment flow; introduces no new product API.

- [ ] **Step 1: Add end-to-end fixtures and tests**

Cover regular checkout regression, Senior approval, PWD rejection then regular payment, separate VAT/discount display, one payment session on retries, changed product classification after checkout, and ADMIN tenant isolation. Use fake payment only; never send real evidence or call live PayMongo.

- [ ] **Step 2: Add operational documentation**

Document product-classification review, encrypted evidence handling, ADMIN verification steps, no-ID-image policy, calculation/policy versions, rollback behavior, pending-claim support procedure, and the mandatory accounting/legal launch sign-off.

- [ ] **Step 3: Run backend verification**

Run: `.\mvnw.cmd -f services/api/pom.xml test`

Expected: BUILD SUCCESS with unit and Testcontainers integration tests passing.

- [ ] **Step 4: Run workspace verification**

Run: `pnpm lint`

Run: `pnpm typecheck`

Run: `pnpm test`

Run: `pnpm build`

Run: `pnpm check:api`

Expected: all commands exit 0.

- [ ] **Step 5: Run browser verification**

Run the repository’s documented local E2E stack, then:

Run: `pnpm exec playwright test e2e/statutory-discounts.spec.ts`

Expected: regular, Senior-approved, and PWD-rejected flows PASS at desktop and mobile projects with no accessibility violations.

- [ ] **Step 6: Review migration and financial evidence manually**

Confirm V14/V15 upgrade an existing database, no claim plaintext appears in database/log output, one paid order references one frozen calculation snapshot, and persisted component amounts satisfy `gross - VAT exemption - statutory discount = payable`.

- [ ] **Step 7: Commit**

```bash
git add e2e docs .env.example services/api
git commit -m "test(discounts): verify statutory checkout flow"
```

## Self-review results

- **Spec coverage:** The plan covers the selected statutory-foundation release. Shared allocations, promotions, split bills, refunds, voids, reports, and abuse detection are intentionally deferred and named in the design.
- **Step scan:** Each task has a failing test, focused implementation, verification, and commit. Exact bodies are left to the implementer while public interfaces and financial rules are fixed.
- **Type consistency:** `TaxTreatment`, `StatutoryClaimType`, claim statuses, calculation amount names, response states, and snapshot IDs are consistent across backend, OpenAPI, and frontend tasks.
- **Review focus:** Every listed risk has an owning test task.
- **Proportion:** The plan is longer than the short design because the change crosses database, financial calculation, payment gating, two web applications, security, and E2E verification; implementation details that do not decide behavior remain omitted.
