# Discount Compliance Best-Eligible Selection Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Stop QuickDish stacking merchant promotions on top of the statutory Senior Citizen and PWD benefit, replace the stack with a recorded choice of the single most favourable lawful outcome, and then let the diner see and make that choice before checkout.

**Architecture:** Snapshot-level best-eligible selection on a new calculation version (design Approach A), in two independently shippable releases. Checkout still prices the catalog, stores immutable lines with their merchant allocation, records applications and adjustments, and holds capacity. A new pure `BestEligibleDiscountSelector` then derives two candidate calculations from those stored rows, selects the lower payable, and the writer persists one snapshot for the winner plus one insert-only `order_discount_selections` row carrying both candidates and the reason. A statutory win releases the superseded applications' reservations with a new `SUPERSEDED` reason instead of redeeming them. Release 2 adds the customer preference, the pre-checkout quote comparison through a documented adapter, and the choice control.

**Tech Stack:** Java 21, Spring Boot 4.2, Spring Data JPA + Spring `JdbcClient`, PostgreSQL with Flyway, `long` centavo arithmetic with `Math.addExact`/`subtractExact`, OpenAPI 3.1 + `openapi-typescript` 7, Next.js 16 / React 19 / Zod 4 in a pnpm 12.21.0 workspace, JUnit + Testcontainers PostgreSQL, Vitest + Testing Library, Playwright + axe. No new runtime dependency, no new service, no new datastore.

**Spec:** `docs/superpowers/specs/2026-12-05-discount-compliance-selection-design.md` (Revision 9)

**Governing requirements:** `docs/discounts-conplience.md`

**Approving review:** `.agents/tasks/discount-compliance-selection-design-review.md` — `APPROVED`, 0 HIGH, 0 MEDIUM, 2 NIT. Both NITs are incorporated: NIT 1 as the named fixture list in Task 9, NIT 2 as the deploy order in Task 17.

**Repository state at planning:** branch `main`, HEAD `bbe202e`, working tree clean. Latest migration on disk is `V22__promotion_analytics_indexes.sql`, so `V23` and `V24` are the next free versions.

---

## Execution model

This plan deliberately does **not** use per-task red-green cycles or per-task test/review loops. That is the standing QuickDish execution preference and it changes how each task is verified:

- **Phase 1 (Tasks 1–13, release 1; Tasks 18–23, release 2)** implements production code, schema, contract, generated client and UI in dependency order. Each task's verification is a build-level check that actually runs — compile, test-compile, context start, `pnpm typecheck`, `pnpm lint`, `pnpm check:api`, `pnpm build` — plus any existing suite the task is not expected to disturb.
- **Phase 2 (Tasks 14–16, release 1; Task 24, release 2)** is the single consolidated verification phase: unit, integration, contract, component, E2E, accessibility, migration, privacy and release-gate checks together. Tests are **deferred, not omitted.** Every defect the phase finds is fixed before the release ships.
- Where a Phase 1 task knowingly breaks an existing assertion, the task carries an **Expected red** line naming the test and the Phase 2 task that repairs it. A task with no such line must leave every existing suite green.
- **Fixtures are the exception to deferral.** Review NIT 1 requires the existing front-end response fixtures to gain `selection` in the same commit as the schema that makes it required, because the breakage is a `safeParse` failure at run time rather than a typecheck error. Task 9 therefore carries those edits. They are fixture repairs, not new coverage.
- Every task ends in one commit and leaves the repository buildable.
- **Release 1 ships on its own.** Tasks 18–23 must not start before release 1 has passed Task 16 and cleared Task 17.

---

## Global Constraints

Copied from the design; every task's requirements implicitly include this section.

- **Statutory arithmetic is untouched.** `StatutoryDiscountCalculator`, `StatutoryCalculation`, `StatutoryCalculationInput`, `StatutoryPolicy`, `MerchantAdjustment` and `ClaimEvidenceCipher` are not modified in either release. `PH_STATUTORY_DISCOUNT_1.0` does not move.
- **Version strings.** `CalculationSnapshot.CALCULATION_VERSION` becomes `QUICKDISH_CALCULATION_3.0` for every new snapshot including the no-claim path; new `QUICKDISH_DISCOUNT_SELECTION_1.0` for the selection rule; `PromotionPolicy.VERSION` stays `QUICKDISH_PROMOTION_1.0`.
- **Money is whole PHP centavos in `long`,** with `Math.addExact`/`subtractExact`. No floating point. Rounding stays HALF_UP at the calculator's existing aggregate boundary; this plan adds no new rounding point.
- **Everything new is insert-only.** No order line, promotion application, promotion adjustment, calculation snapshot or selection row is ever mutated. No historical `QUICKDISH_CALCULATION_2.0` snapshot is recomputed or restated. No backfill.
- **The browser never sends an amount, a candidate total, a discount or a selected payable.** The server recomputes every figure from stored rows; contract schemas stay `additionalProperties: false`.
- **Both candidates come from stored rows on every persisting path** (design 7.7). The release-2 quote adapter is the single sanctioned second input path, is advisory, persists nothing, and is re-validated at checkout.
- **The no-claim merchant path is unchanged in behaviour and in every amount.** Only `calculation_version` moves.
- **The rejected-claim path is unchanged in every amount:** rejection grants the merchant promotion the order was sold with, in full, with no diner action and no capacity release.
- **Repositories use `Repository`, never `JpaRepository`,** declare every query explicitly, and every method name contains `RestaurantId` or `InCurrentTenant` (`save`/`saveAndFlush` exempt). Enforced by `ModuleBoundaryTest`.
- **Cross-feature imports are DTOs only** — no other feature's `@Entity` or `Repository` type.
- **Nullable response fields stay in `required`** and express absence as `oneOf: [$ref, type: 'null']`, matching `CheckoutStart.checkoutUrl`. This generates `T | null`, not `T?`.
- **No new personal data.** `order_discount_selections` holds amounts, enum codes, counts and foreign keys only. No new log line may carry a claimant name, an ID reference, an order access token or a campaign identifier.
- Authorization is unchanged: claim queue and decisions stay `ADMIN`-only; public surfaces stay scene-token and order-token scoped; every new query is tenant-scoped by `restaurant_id` in its predicate.
- Follow the existing QuickDish visual system, WCAG 2.2 AA, 44px touch targets and semantic forms. Copy wording is a content requirement to settle against the IDS/UX writing rules; the meaning of each row in design 11.1 is not negotiable.
- **U1–U6 (design 16) are deployment blockers, not code blockers.** No task in this plan waits on them; Task 17 does.

---

## Review Focus

Five failure modes the spec implies that no implementation task's own build check exercises, most likely to bite first. Each has a test pinned to the task that owns the code.

1. **A response that omits `selection` reaching a strict customer schema.** Deploy skew or an API-only rollback makes `startCheckout` and `fetchPublicOrder` return `unavailable`, and both BFF routes answer `502`. A reasonable deployer expects an additive field to be safe in either order; here it is not. Test added in Task 15: schema-level cases asserting `checkoutCalculationSchema` and `publicOrderSchema` reject a calculation body with no `selection` key. Operational rule in Task 17.
2. **A claimed order answered by `replay` or `resume`** — an ordinary network retry, a double submit, or a payment start after verification. If `findCurrentCalculation` does not read the stored selection row, `PaymentSummary`'s no-claim gate fires and shows the pre-change rows ("VAT exemption −₱0.00") on the surface U4's release-1 mitigation depends on. Test added in Task 15 (replayed `awaiting-verification` case) and Task 16 (V22 end to end).
3. **A historical `QUICKDISH_CALCULATION_2.0` claimed order on the order page.** Its selection is null forever. Generalising the checkout gate into the component would erase a benefit the diner was actually charged for. Test added in Task 15: an `OrderStatus` fixture with a `VERIFIED` claim, `version: "QUICKDISH_CALCULATION_2.0"` and `selection: null` renders the Eligible amount, VAT exemption and `{benefit}` discount rows with their stored amounts and no comparison sentence.
4. **A statutory win that supersedes the only comparable application, so `M_K = 0`** (design E2, the headline outcome of this workstream). The old render gate `merchantDiscountCentavos(order) > 0` is false, so the deal the breakdown names as "Deal not applied" appears nowhere in the promotion list. Test added in Task 15: an E2-shaped `OrderStatus` fixture whose `calculation.merchantDiscountCentavos` is `0` and whose `promotions` carries one `granted: false` entry.
5. **`kept_merchant_discount_centavos` written as the snapshot's merchant discount instead of `M_K`.** Nothing catches it: the only check constraint is `>= 0`, the agreement trigger does not read it, and V21's SQL reads the snapshot column instead. The two differ on the ordinary merchant-wins order. Tests added in Task 14: V4 asserts `0` on E1 (merchant wins) and V8 asserts `5000` on E3 (statutory wins).

---

## File map

### Migrations
- Create `services/api/src/main/resources/db/migration/V23__discount_selection.sql`: `order_discount_selections`, its two triggers and two functions, its order index, and the `promotion_reservations_reason_valid` relaxation. Release 1.
- Create `services/api/src/main/resources/db/migration/V24__discount_preference.sql`: `statutory_claims.customer_preference` plus its check. Release 2.

### Backend — `ph.quickdish.api.discount`, new (all release 1)
- `BestEligibleDiscountSelector.java`: the pure `@Component` decision procedure.
- `SelectionInput.java` with `SelectionLine`, `SelectionApplication`, `SelectionAdjustment`, and the release-2 `fromEvaluation` adapter.
- `DiscountSelection.java`: the selector's internal result. Never a response component.
- `RecordedDiscountSelection.java`: the one selection shape that leaves the package on a response path.
- `DiscountSelectionOption.java`, `DiscountSelectionReason.java`, `DiscountPreference.java`, `UnlawfulDiscountPreferenceException.java`.
- `OrderDiscountSelection.java`, `OrderDiscountSelectionRepository.java`.

### Backend — modified, release 1
- `discount/StatutoryDiscountService.java`: the two `JdbcClient` readers, the injected selector and `EntityManager`, the single three-argument `createPending`, the rewritten `decide`, the selection component on `PendingClaim` / `ClaimView` / `CurrentCalculation`, and the reads in `toView` and `findCurrentCalculation`.
- `discount/CalculationSnapshot.java`: the `3.0` constant and its replaced Javadoc.
- `discount/DiscountClaimViews.java`, `discount/StaffDiscountClaimService.java`: the staff claim detail carries the selection.
- `promotion/PromotionReservationService.java`: `ReleaseReason.SUPERSEDED`, the two added `heldBy` columns and `Held` components, the `redeem` skip, `releaseApplications`, and `release` delegating to it.
- `promotion/PromotionApplicationService.java`: `findForOrder` as a `JdbcClient` projection with the `granted` flag, and the injected `JdbcClient`.
- `ordering/PendingCheckout.java`, `ordering/CheckoutService.java`, `payment/CheckoutStart.java`, `payment/PaymentCheckoutService.java`: the checkout-response hop.
- `ordering/PublicOrderService.java`, `ordering/PublicOrderView.java`: the public order calculation and promotion flags.

### Backend — modified, release 2
- `discount/StatutoryClaim.java`, `discount/StatutoryDiscountService.java` (`ClaimEvidence`), `discount/DiscountClaimViews.java`, `discount/StaffDiscountClaimService.java`, `ordering/CheckoutRequest.java`, `ordering/StartCheckoutCommand.java`, `ordering/CheckoutService.java` (fingerprint `v6`, the `422` catch), `promotion/PromotionQuoteRequests.java`, `promotion/PromotionQuoteViews.java`, `promotion/PromotionQueryService.java`, `promotion/PublicPromotionController.java`.

### Backend — unmodified on purpose, both releases
`discount/StatutoryDiscountCalculator.java`, `StatutoryCalculation.java`, `StatutoryCalculationInput.java`, `StatutoryPolicy.java`, `MerchantAdjustment.java`, `ClaimEvidenceCipher.java`, `promotion/PromotionEngine.java`, `promotion/PromotionAnalyticsService.java`, `ordering/PayableOrderService.java`, `ordering/OrderPricingService.java`. `discount/StatutoryClaim.java` is unmodified in release 1 only.

### Contract and generated client
- `contracts/openapi/quickdish.yaml`, `packages/api-client/src/generated/schema.d.ts` (regenerated, never hand-edited).

### Customer web
- `features/checkout/CalculationBreakdown.tsx` (the single breakdown for both surfaces), `PaymentSummary.tsx`, `CheckoutSummary.tsx`, `checkout-client.ts`, `lib/customer-api.ts`, `features/order/OrderStatus.tsx`, `order-schema.ts`, `order-model.ts`. Release 2 also `features/checkout/DiscountChoice.tsx` (new), `StatutoryClaimForm.tsx`, `checkout-request.ts`, `features/promotions/use-cart-quote.ts`, `promotion-schema.ts`, and the advisory block of `features/checkout/PaymentSummary.tsx`. No route handler changes in either release: all three forward the whole object they received.

**Recorded deviation (release 2, as built).** This map first named `features/promotions/PromotionQuote.tsx` as the release-2 surface for the advisory comparison. That file does not exist in the tree. The advisory cart-quote rows live in `features/checkout/PaymentSummary.tsx`, the single consumer of `use-cart-quote`'s `QuoteState`, so the comparison, the recommendation and the reward/bundle split were surfaced there and no second quote component was created.

### Staff web
- `features/discounts/DiscountClaimReviewPanel.tsx`, `VerifyClaimDialog.tsx`, `RejectClaimDialog.tsx`, `discount-view.ts`, `features/shared/admin-schemas.ts`.

### Docs
- `docs/runbooks/statutory-discounts.md`, `docs/runbooks/merchant-promotions.md`.

---

# Release 1 — Stop the stacking

## Phase 1: implementation

### Task 1: Migration `V23__discount_selection.sql`

**Files:**
- Create: `services/api/src/main/resources/db/migration/V23__discount_selection.sql`

**Interfaces:**
- Produces: table `order_discount_selections` with the eighteen columns, five check constraints, three composite foreign keys and two unique keys of design 8.2; functions `refuse_discount_selection_change()` and `enforce_discount_selection_agreement()`; triggers `order_discount_selections_immutable` and `order_discount_selections_agrees_with_snapshot`; index `order_discount_selections_order_idx`; relaxed `promotion_reservations_reason_valid`.

- [ ] **Step 1: Write the table, constraints and index exactly as design 8.2 specifies.** Copy the DDL verbatim — the column list, `order_discount_selections_restaurant_id_id_key`, `order_discount_selections_snapshot_key`, the three `(restaurant_id, …)` foreign keys to `orders`, `calculation_snapshots` and `statutory_claims`, and the five checks `_option_valid`, `_reason_valid`, `_preference_valid`, `_amounts_non_negative`, `_reason_matches_option`, `_lower_payable_reasons`. The three parent composite unique keys already exist: `orders_restaurant_id_id_key` (`V5`), `statutory_claims_restaurant_id_id_key` and `calculation_snapshots_restaurant_id_id_key` (`V15`).

- [ ] **Step 2: Add `refuse_discount_selection_change()` and its `before update or delete` row trigger,** raising `integrity_constraint_violation`, in the style of `calculation_snapshots_immutable` in `V15`.

- [ ] **Step 3: Add `enforce_discount_selection_agreement()` and its deferred `after insert` constraint trigger.** One function, one predicate list, all five predicates of design 8.2: the selected option's candidate payable equals `s.payable_centavos`; `s.claim_id = new.claim_id`; `s.order_id = new.order_id`; `c.order_id = new.order_id`; `s.provisional = new.provisional`. Both parent reads are tenant-scoped on `restaurant_id`. Deferred, like `V18`'s reconciliation triggers.

- [ ] **Step 4: Relax the reservation release reason.** Drop `promotion_reservations_reason_valid` and re-add it admitting `'EXPIRED'` and `'SUPERSEDED'`. Leave `V19`'s `(state = 'RELEASED') = (release_reason is not null)` alone.

- [ ] **Step 5: Verify the migration applies and changes nothing else**

Run: `.\services\api\mvnw.cmd -f services/api/pom.xml -Dtest=StatutoryDiscountPersistenceIT,PromotionReservationIT test`
Expected: BUILD SUCCESS. Flyway applies `V23` against the Testcontainers database; both suites pass unchanged, because nothing reads the new table yet.

- [ ] **Step 6: Commit**

```bash
git add services/api/src/main/resources/db/migration/V23__discount_selection.sql
git commit -m "feat(discount): add order_discount_selections and the SUPERSEDED release reason"
```

---

### Task 2: The pure selector and its types

**Files:**
- Create: `services/api/src/main/java/ph/quickdish/api/discount/DiscountSelectionOption.java`
- Create: `.../discount/DiscountSelectionReason.java`
- Create: `.../discount/DiscountPreference.java`
- Create: `.../discount/UnlawfulDiscountPreferenceException.java`
- Create: `.../discount/SelectionInput.java`
- Create: `.../discount/DiscountSelection.java`
- Create: `.../discount/BestEligibleDiscountSelector.java`

**Interfaces:**
- Consumes: `StatutoryClaimType`, `StatutoryClaimStatus`, `StatutoryCalculation`, `StatutoryCalculationInput`, `StatutoryDiscountCalculator`, and `ph.quickdish.api.promotion.PromotionDefinition.PromotionType` (the nested enum; there is no top-level `PromotionType`).
- Produces: `DiscountSelection select(SelectionInput input)` on `BestEligibleDiscountSelector`; the records and enums below, by the names and component orders of design 8.1.

- [ ] **Step 1: Create the three enums with exactly the design's values.** `DiscountSelectionOption { MERCHANT, STATUTORY }`. `DiscountSelectionReason { MERCHANT_LOWER_PAYABLE, STATUTORY_LOWER_PAYABLE, EQUAL_PAYABLE_STATUTORY_PREFERRED, NO_STATUTORY_BENEFIT, CLAIM_REJECTED, CUSTOMER_SELECTED_STATUTORY, CUSTOMER_SELECTED_MERCHANT }`. `DiscountPreference { BEST, STATUTORY, MERCHANT }`. There is deliberately no `CLAIM_CANCELLED`. All three are release-1 types even though the last two reasons and the non-`BEST` preferences fire only in release 2.

- [ ] **Step 2: Create `UnlawfulDiscountPreferenceException`,** `final`, extending `RuntimeException`, carrying `private final long merchantPayableCentavos` and `private final long statutoryPayableCentavos` with accessors. Javadoc states it is a lawful refusal of a client request, declared in release 1 and thrown only from release 2.

- [ ] **Step 3: Create `SelectionInput` with its three nested records,** component for component as design 8.1 declares them: `SelectionLine(int position, long lineTotalCentavos, long merchantDiscountCentavos, TaxTreatment taxTreatment, boolean statutoryDiscountEligible, boolean promotionRewardLine, boolean bundleLine)`; `SelectionAdjustment(UUID applicationId, int linePosition, long discountCentavos)`; `SelectionApplication(UUID applicationId, PromotionDefinition.PromotionType promotionType, long discountCentavos)`; `SelectionInput(StatutoryClaimType claimType, StatutoryClaimStatus claimStatus, DiscountPreference preference, List<SelectionLine> lines, List<SelectionApplication> applications, List<SelectionAdjustment> adjustments)`. `promotionPolicyVersion` is deliberately **not** a component — the decision is not a function of it.

- [ ] **Step 4: Create `DiscountSelection`** with the ten components of design 8.1 — `selectedOption`, `reason`, `merchantCandidate`, `statutoryCandidate`, `supersededApplicationIds`, `merchantDiscountForgoneCentavos`, `statutoryBenefitForgoneCentavos`, `excludedRewardLineCount`, `keptMerchantDiscountCentavos` — plus `StatutoryCalculation selected()`. Javadoc states it is internal, is never a response component, and that `RecordedDiscountSelection` is the response-side shape.

- [ ] **Step 5: Create `BestEligibleDiscountSelector`** as `@Component public final class`, holding `private final StatutoryDiscountCalculator calculator = new StatutoryDiscountCalculator();`. It is always constructor-injected and never `new`-ed in production code; a `@SpringBootTest` would fail with `NoSuchBeanDefinitionException` without the annotation. Implement, in this order:
  - the `CANCELLED` precondition, throwing `IllegalArgumentException("a cancelled claim has no selection")`;
  - classification steps 1–8 of design 9.2, in that order, including `eligibleFootprint(a)` measured over the candidate eligible set `E` and **not** over the raw `statutory_discount_eligible` flag (design E7 prices the difference, and the two readings can select different options);
  - the merchant candidate of 9.3 — the calculator with `claimType = null`, each line at `g_i − m_i`, lifted with `withMerchantDiscount(Σ m_i)`;
  - the statutory candidate of 9.4 — each line at `g_i − r_i − k_i`, `statutoryDiscountEligible = true` exactly for `E`, lifted with `withMerchantDiscount(M_K)` where `M_K = Σ (r_i + k_i)`;
  - the eight ordered decision rules of 9.5, first match wins, with rule 5 throwing `UnlawfulDiscountPreferenceException`;
  - `merchantDiscountForgoneCentavos = Σ over D of application discount` when STATUTORY is selected and `0` otherwise; `statutoryBenefitForgoneCentavos = statutoryBenefit` when MERCHANT is selected and `0` otherwise; `keptMerchantDiscountCentavos = M_K` **unconditionally** — it is not the granted merchant amount and must not be read off the snapshot.
  - All sums use `Math.addExact` / `Math.subtractExact`.

- [ ] **Step 6: Verify it compiles and the architecture rules still hold**

Run: `.\services\api\mvnw.cmd -f services/api/pom.xml -Dtest=ModuleBoundaryTest test`
Expected: BUILD SUCCESS. The only cross-feature import is `PromotionDefinition.PromotionType`, a nested enum on a DTO, which `featuresDoNotUseEachOthersEntitiesOrRepositories` permits.

- [ ] **Step 7: Commit**

```bash
git add services/api/src/main/java/ph/quickdish/api/discount
git commit -m "feat(discount): add the pure best-eligible discount selector"
```

---

### Task 3: Selection persistence, the response-side record, and the calculation version

**Files:**
- Create: `services/api/src/main/java/ph/quickdish/api/discount/OrderDiscountSelection.java`
- Create: `.../discount/OrderDiscountSelectionRepository.java`
- Create: `.../discount/RecordedDiscountSelection.java`
- Modify: `.../discount/CalculationSnapshot.java`

**Interfaces:**
- Consumes: Task 1's table; Task 2's enums.
- Produces: `RecordedDiscountSelection(String selectionVersion, DiscountSelectionOption selectedOption, DiscountSelectionReason reason, long merchantPayableCentavos, long statutoryPayableCentavos, long merchantDiscountForgoneCentavos, long statutoryBenefitForgoneCentavos, int excludedRewardLineCount, boolean provisional, DiscountPreference customerPreference)` — ten components, matching the contract's `DiscountSelection` schema one for one. `OrderDiscountSelectionRepository.saveAndFlush`, `findByRestaurantIdAndSnapshotId(UUID, UUID)`, `findFirstByRestaurantIdAndOrderIdOrderByCreatedAtDesc(UUID, UUID)`. The constant `QUICKDISH_DISCOUNT_SELECTION_1.0`.

- [ ] **Step 1: Create `OrderDiscountSelection`,** a JPA entity over `order_discount_selections`, implementing `TenantScoped`, every `@Column` `updatable = false`, enums `@Enumerated(EnumType.STRING)`, modelled on `CalculationSnapshot`.

- [ ] **Step 2: Create `OrderDiscountSelectionRepository`,** package-private, `extends Repository<OrderDiscountSelection, UUID>`, with exactly the three methods in the Interfaces block and **no `delete` method**. `JpaRepository` fails `ModuleBoundaryTest.repositoriesDoNotInheritUnscopedCrudMethods`.

- [ ] **Step 3: Create `RecordedDiscountSelection`** with the ten components above. Its `customerPreference` is always `null` in release 1 and exists from release 1 so the record shape never moves between releases. Javadoc states that it is the only selection shape that leaves the package on a response path and that `keptMerchantDiscountCentavos` is deliberately absent.

- [ ] **Step 4: Move the calculation version and declare the selection version.** In `CalculationSnapshot`, set `CALCULATION_VERSION` to `"QUICKDISH_CALCULATION_3.0"` and replace its Javadoc with "Version 3.0 makes the merchant and statutory benefits alternatives on the same eligible amount, selected by `BestEligibleDiscountSelector`" — word for word the same sentence the contract description gets in Task 9, so the two copies cannot drift. Add `SELECTION_VERSION = "QUICKDISH_DISCOUNT_SELECTION_1.0"` beside `StatutoryPolicy.VERSION`'s declaration site in `StatutoryPolicy`.

- [ ] **Step 5: Verify**

Run: `.\services\api\mvnw.cmd -f services/api/pom.xml -Dtest=ModuleBoundaryTest,QuickDishApplicationTest test`
Expected: BUILD SUCCESS — the repository shape passes both architecture rules and the Spring context starts with the new entity mapped.

Expected red until Task 14: version-string assertions on `QUICKDISH_CALCULATION_2.0` in `StatutoryDiscountPersistenceIT`, `PromotionCheckoutIT`, `VerifiedDiscountPaymentIT` and `StaffDiscountClaimIT`. The amounts those suites assert do not move; only the version literal does.

- [ ] **Step 6: Commit**

```bash
git add services/api/src/main/java/ph/quickdish/api/discount
git commit -m "feat(discount): persist discount selections and move snapshots to calculation 3.0"
```

---

### Task 4: Reservation release and redemption for superseded campaigns

**Files:**
- Modify: `services/api/src/main/java/ph/quickdish/api/promotion/PromotionReservationService.java`

**Interfaces:**
- Produces: `ReleaseReason.SUPERSEDED`; `public int releaseApplications(TenantId tenant, UUID orderId, Collection<UUID> applicationIds, ReleaseReason reason, Instant now)`; `private record Held(UUID id, UUID promotionId, UUID applicationId, State state, boolean holdsCapacity, long redemptions, long discountCentavos, ReleaseReason releaseReason)`.

- [ ] **Step 1: Add `SUPERSEDED` to `ReleaseReason`** (`:59`) with the Javadoc "the statutory benefit was selected instead, so this campaign's discount was never granted".

- [ ] **Step 2: Grow the `heldBy` projection by two columns.** Add `application_id` and `release_reason` to the select list at `:374` and to the `Held` record at `:408`. Read `release_reason` through the existing nullable pattern — `row.getString(...)`, then `ReleaseReason.valueOf` only when non-null. Leave `order by promotion_id` alone: it is the lock order every caller depends on.

- [ ] **Step 3: Add `releaseApplications`,** filtering `heldBy`'s result to the named application ids and reusing `lockCounters`, `settle` and `moveCapacity` unchanged. Return how many holds it released. Javadoc as design 10.6.

- [ ] **Step 4: Make `release(...)` (`:183`) a thin call to `releaseApplications` with a null filter meaning "all holds",** so there is one implementation of settle-and-return-capacity.

- [ ] **Step 5: Make `redeem` skip superseded holds.** In `redeem` (`:153`), skip any hold whose state is `RELEASED` with reason `SUPERSEDED`, logging at DEBUG. Leave the existing `EXPIRED` revival path and its WARN at `:169-170` untouched — that capacity really was used. No database change: `V19` already permits `RELEASED → REDEEMED`. `ZeroPayOrderRelease.confirm` inherits this through the same `redeem`.

- [ ] **Step 6: Verify**

Run: `.\services\api\mvnw.cmd -f services/api/pom.xml -Dtest=PromotionReservationIT,PromotionAnalyticsIT,PromotionPersistenceIT test`
Expected: BUILD SUCCESS, all three suites green. No existing path produces a `SUPERSEDED` hold yet, so behaviour is unchanged.

- [ ] **Step 7: Commit**

```bash
git add services/api/src/main/java/ph/quickdish/api/promotion/PromotionReservationService.java
git commit -m "feat(promotion): release superseded holds without redeeming them"
```

---

### Task 5: `StatutoryDiscountService` runs the selector

**Files:**
- Modify: `services/api/src/main/java/ph/quickdish/api/discount/StatutoryDiscountService.java`
- Modify: `services/api/src/test/java/ph/quickdish/api/discount/StatutoryDiscountPersistenceIT.java` (call-site arity only — a compile requirement, not new coverage)

**Interfaces:**
- Consumes: Task 2's selector, Task 3's repository and `RecordedDiscountSelection`, Task 4's `releaseApplications` and `ReleaseReason.SUPERSEDED`.
- Produces: `@Transactional public PendingClaim createPending(TenantId tenant, UUID orderId, ClaimEvidence evidence)` — the single remaining overload. `PendingClaim`, `ClaimView` and `CurrentCalculation` each gain a trailing nullable `RecordedDiscountSelection selection` component. `decide`'s private signature is unchanged.

- [ ] **Step 1: Inject the three new dependencies** — `BestEligibleDiscountSelector`, `OrderDiscountSelectionRepository` and `EntityManager` — by constructor. The `EntityManager` is for `flush()` and nothing else: the rows still needing a flush are written through the `promotion` and `ordering` features' own repositories, which `ModuleBoundaryTest` forbids this feature from touching, so the shared persistence context is the only common ground.

- [ ] **Step 2: Add the two tenant-scoped `JdbcClient` readers** of design 9.1, verbatim: the ordered `order_items` projection, and the per-application per-line adjustment-footprint projection grouped by `a.id, a.promotion_type, a.discount_centavos, i.position`. Map `a.promotion_type` with `PromotionDefinition.PromotionType.valueOf(row.getString("promotion_type"))`. Both are bounded by the existing per-order limits of 50 lines and 10 bundles, so no new index is needed. Build one `SelectionInput` from them.

- [ ] **Step 3: Replace both `createPending` overloads (`:44`, `:49`) with the single three-argument form.** It calls `entityManager.flush()` first, reads the facts, runs the selector with `DiscountPreference.BEST`, writes **one provisional snapshot** for `selection.selected()` (`provisional = true`, `claim_status = PENDING`) and **one provisional selection row** (`provisional = true`, `customer_preference = null`). Drop `PricedOrder` and `MerchantAdjustment`: both would be a second, unchecked source of facts the stored rows already carry. Supply `promotion_policy_version` as `PromotionPolicy.VERSION` when `!input.applications().isEmpty()` and `null` otherwise — `V18`'s `calculation_snapshots_merchant_discount_names_its_policy` refuses a positive merchant discount with a null version, and a statutory candidate with a positive `M_K` is the E3, E6 and E7 shape. **No capacity moves here**: a dropped application stays `RESERVED` while the claim is pending, because a rejection must still be able to fall back to it.

- [ ] **Step 4: Rewrite `decide` (`:166`) around the selector,** keeping its row lock, optimistic version check and terminal-status guard: read the facts with the same reader, run the selector with the target status (`VERIFIED` or `REJECTED`) and `DiscountPreference.BEST`, write the final snapshot (`provisional = false`) and final selection row, `pointOrderAt(...)` as today, and then — only when the final selection is `STATUTORY` with a non-empty `supersededApplicationIds` — call `reservations.releaseApplications(tenant, orderId, ids, ReleaseReason.SUPERSEDED, now)` in the same transaction. Take `promotion_policy_version` from the order's current snapshot through `orders.current_calculation_snapshot_id`, the way `storedMerchantAdjustment` reads it today, so a `PromotionPolicy.VERSION` bump between checkout and review cannot retroactively relabel the order. Delete `storedMerchantAdjustment` and `storedInput`, and replace the "a decision only grants or removes the statutory benefit" comment with one stating that a decision selects between two candidates and may supersede a merchant application. Add **no** `catch` here: by the stability invariant of design 9.7 a refusal at a decision is a defect, and `500` is the right answer.

- [ ] **Step 5: Carry the selection onto the three records and their four construction sites.** Add the trailing nullable `RecordedDiscountSelection selection` component to `PendingClaim` (`:336`), `CurrentCalculation` (`:340`) and `ClaimView` (`:344`). The two write paths map it from the selector's result plus the two values the writer owns — `selectionVersion` is `QUICKDISH_DISCOUNT_SELECTION_1.0` and `provisional` is the path's own flag — using the same mapping that builds the entity, so the response and the row cannot disagree. `toView` (`:205`) and `findCurrentCalculation` (`:222`, constructing at `:228`) each read it with `findByRestaurantIdAndSnapshotId(tenant.value(), snapshot.getId())`, an empty `Optional` being the null component. `createRegularCalculation` (`:87`, constructing at `:90`) passes a literal `null`. **The `findCurrentCalculation` read is not optional:** it is what carries the selection onto `CheckoutService.replay` and `resume`, and omitting it strands the repeated-checkout and payment-start responses on the no-claim gate.

- [ ] **Step 6: Move the six `StatutoryDiscountPersistenceIT` call sites** at `:74`, `:112`, `:114`, `:118`, `:126` and `:146` to the three-argument form, each persisting its order's lines before the call so the test exercises the real reader. Update `CheckoutService.start`'s single call at `:179` to drop its two trailing arguments; the `MerchantAdjustment merchant` local stays, because the regular branch still uses it.

- [ ] **Step 7: Verify**

Run: `.\services\api\mvnw.cmd -f services/api/pom.xml -DskipTests test-compile` then `.\services\api\mvnw.cmd -f services/api/pom.xml -Dtest=QuickDishApplicationTest test`
Expected: both BUILD SUCCESS — main and test sources compile against the new arity, and the context starts with the selector, the repository and the `EntityManager` injected.

Expected red until Task 14: `PromotionCheckoutIT.theStatutoryCalculationRunsOnTheStoredPostPromotionLineAmounts` (it asserts the stacking this task removes), the `e2e/merchant-promotions.spec.ts` stacking case, and Task 3's version-string assertions.

- [ ] **Step 8: Commit**

```bash
git add services/api/src/main/java/ph/quickdish/api/discount/StatutoryDiscountService.java services/api/src/main/java/ph/quickdish/api/ordering/CheckoutService.java services/api/src/test/java/ph/quickdish/api/discount/StatutoryDiscountPersistenceIT.java
git commit -m "feat(discount): select the best eligible benefit at checkout and at the claim decision"
```

---

### Task 6: The `granted` flag on the order's promotion list

**Files:**
- Modify: `services/api/src/main/java/ph/quickdish/api/promotion/PromotionApplicationService.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/PublicOrderView.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/PublicOrderService.java`

**Interfaces:**
- Consumes: Task 4's `release_reason` values.
- Produces: `OrderPromotionView` (`PromotionApplicationService:283`) gains `boolean granted`; `PublicOrderView.Promotion` (`:59`) gains `boolean granted`.

- [ ] **Step 1: Convert `findForOrder` (`:161`) to a tenant-scoped `JdbcClient` projection** over `order_promotion_applications` **left** joined to `promotion_reservations` on `(restaurant_id, order_id, application_id)`, ordered by `position`, and inject `JdbcClient` alongside the existing five fields. Left join, not inner: a missing reservation row yields `granted = true`, the conservative reading, since only an explicit `SUPERSEDED` release proves a discount was not granted.

- [ ] **Step 2: Set `granted` false exactly when the reservation is `RELEASED` with reason `SUPERSEDED`,** and carry the flag through `PublicOrderView.Promotion` and `PublicOrderService`'s mapping. `PublicOrderService` is the only consumer of `findForOrder` and no staff surface lists order promotions, so this is the whole surface.

- [ ] **Step 3: Verify**

Run: `.\services\api\mvnw.cmd -f services/api/pom.xml -Dtest=PromotionPersistenceIT,ModuleBoundaryTest test`
Expected: BUILD SUCCESS. Every application is still returned, in `position` order, and every one is `granted` because no path produces a `SUPERSEDED` hold outside a statutory win.

- [ ] **Step 4: Commit**

```bash
git add services/api/src/main/java/ph/quickdish/api/promotion/PromotionApplicationService.java services/api/src/main/java/ph/quickdish/api/ordering/PublicOrderView.java services/api/src/main/java/ph/quickdish/api/ordering/PublicOrderService.java
git commit -m "feat(promotion): mark superseded applications as not granted on the order"
```

---

### Task 7: The selection reaches the checkout response

**Files:**
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/PendingCheckout.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/CheckoutService.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/payment/CheckoutStart.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/payment/PaymentCheckoutService.java`

**Interfaces:**
- Consumes: Task 5's `PendingClaim.selection()` and `CurrentCalculation.selection()`.
- Produces: `PendingCheckout` gains a nullable `RecordedDiscountSelection selection` beside its `StatutoryCalculation calculation`. `CheckoutStart.Calculation` gains the same component beside its nine amounts; `Calculation.from(StatutoryCalculation value, RecordedDiscountSelection selection)`; `ready`, `awaitingVerification` and `confirmed` each gain a trailing `RecordedDiscountSelection selection` parameter.

- [ ] **Step 1: Add the component to `PendingCheckout`** and pass it at all three `new PendingCheckout(` sites — `CheckoutService:191` (`currentCalculation.selection()`), `:206` and `:226` (`current.selection()`). Those are the only three in the main tree. Leave `toString()` alone: it already omits the calculation.

- [ ] **Step 2: Carry `claim.selection()` into the claimed branch's `CurrentCalculation`** at `CheckoutService:182`, and pass a literal `null` from `legacyCalculation` (`:211`, constructing at `:213`). `replay` and `resume` need no edit of their own: both take their `CurrentCalculation` from `findCurrentCalculation`, which Task 5 made read the stored row.

- [ ] **Step 3: Put the selection on the wire.** Add the nullable component to `CheckoutStart.Calculation`, widen `Calculation.from` to two parameters, add the trailing parameter to all three public factories, and have them forward it. This record — not `PendingCheckout` — is the serialized checkout body on both routes, which each return `ResponseEntity<CheckoutStart>`. `CheckoutStart.toString()` is unchanged.

- [ ] **Step 4: Pass `pending.selection()` at the three `PaymentCheckoutService` call sites** — `:92` `awaitingVerification` (the claimed first checkout and every claimed replay), `:122` `confirmed`, `:134-135` `ready` (reached through `startExisting` at `:104`, which is the post-verification payment start).

- [ ] **Step 5: Verify**

Run: `.\services\api\mvnw.cmd -f services/api/pom.xml -Dtest=PaymentWiringTest,CheckoutIT,PaymentCheckoutIT test`
Expected: BUILD SUCCESS. A no-claim checkout serializes `"selection": null`; a claimed checkout serializes the object.

- [ ] **Step 6: Commit**

```bash
git add services/api/src/main/java/ph/quickdish/api/ordering/PendingCheckout.java services/api/src/main/java/ph/quickdish/api/ordering/CheckoutService.java services/api/src/main/java/ph/quickdish/api/payment
git commit -m "feat(payment): carry the discount selection into the checkout response"
```

---

### Task 8: The selection reaches the public order and the staff claim detail

**Files:**
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/PublicOrderView.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/PublicOrderService.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/discount/DiscountClaimViews.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/discount/StaffDiscountClaimService.java`

**Interfaces:**
- Consumes: Task 5's `ClaimView.selection()`.
- Produces: `PublicOrderView.Calculation` (`:70`) and `DiscountClaimViews.CalculationView` (`:59`) each gain a nullable `RecordedDiscountSelection selection`.

- [ ] **Step 1: Add one `left join` to `PublicOrderService.pricing`** — `left join order_discount_selections d on d.restaurant_id = cs.restaurant_id and d.snapshot_id = cs.id` — and map the ten columns into the component. It returns at most one row because of `order_discount_selections_snapshot_key`, so the existing `.single()` still holds; a null `d.selection_version` is the null component, the same test the method already applies to `calculation_version`.

- [ ] **Step 2: Attach the selection to the staff claim detail** in the private helper `detail(TenantId, StatutoryDiscountService.ClaimView)` inside `StaffDiscountClaimService`, reading it from `ClaimView.selection()`. The public method `get(UUID claimId)` is unchanged.

- [ ] **Step 3: Verify**

Run: `.\services\api\mvnw.cmd -f services/api/pom.xml -Dtest=StaffDiscountClaimIT,OrderStatusTest test`
Expected: BUILD SUCCESS. A no-claim order's calculation carries `"selection": null`; the staff detail of a claimed order carries the object.

- [ ] **Step 4: Commit**

```bash
git add services/api/src/main/java/ph/quickdish/api/ordering services/api/src/main/java/ph/quickdish/api/discount
git commit -m "feat(discount): expose the selection on the public order and the staff claim detail"
```

---

### Task 9: Contract, generated client, all four hand-written schemas, and the six existing response fixtures

This is one task on purpose. The contract edit makes `selection` required-nullable, which stops `publicOrderSchema` and `discountClaimDetailSchema` compiling and makes every existing untyped response mock fail `safeParse`. Splitting it would leave the repository unbuildable and the suite red for a reason unrelated to any case under test. This is where review NIT 1 lands.

**Files:**
- Modify: `contracts/openapi/quickdish.yaml`
- Modify: `packages/api-client/src/generated/schema.d.ts` (regenerated by `pnpm generate:api`, never hand-edited)
- Modify: `apps/customer-web/src/lib/customer-api.ts`
- Modify: `apps/customer-web/src/features/checkout/checkout-client.ts`
- Modify: `apps/customer-web/src/features/order/order-schema.ts`
- Modify: `apps/staff-web/src/features/shared/admin-schemas.ts`
- Modify: `apps/customer-web/src/features/checkout/checkout.fixture.ts`
- Modify: `apps/customer-web/src/features/checkout/CheckoutSummary.test.tsx`
- Modify: `apps/customer-web/src/features/order/OrderStatus.test.tsx`
- Modify: `apps/staff-web/src/features/discounts/DiscountClaimWorkspace.test.tsx`

**Interfaces:**
- Consumes: Tasks 6, 7 and 8's Java components.
- Produces: contract schemas `DiscountSelectionOption`, `DiscountSelectionReason`, `DiscountPreference`, `DiscountSelection`; a `selection` property on `DiscountCalculation`, `CheckoutCalculation` and `PublicOrderCalculation`; `granted` on `PublicOrderPromotion`. The generated types every later front-end task consumes.

- [ ] **Step 1: Add the four new schemas to `contracts/openapi/quickdish.yaml`** exactly as design 12.1 specifies: the three enums with their two, seven and three values, and `DiscountSelection` as `additionalProperties: false` with all ten properties in `required`, `excludedRewardLineCount` as `type: integer, minimum: 0` carrying the description that states what it counts and that a client must not word its explanation by campaign type, and `customerPreference` as `oneOf: [$ref DiscountPreference, type: 'null']`. **`customerPreference` and the `DiscountPreference` enum are declared in release 1 even though nothing fills them until release 2** — `RecordedDiscountSelection` carries the component from release 1, Jackson's serialization inclusion is left at the default `ALWAYS` (`application.yml:20-23` configures only `deserialization.fail-on-unknown-properties`), so a release-1 response really does carry `"customerPreference": null` and the schema must admit it. `@JsonInclude(NON_NULL)` was rejected. `keptMerchantDiscountCentavos` is **not** published.

- [ ] **Step 2: Add `selection` to `DiscountCalculation` (`:4126`), `CheckoutCalculation` (`:4401`) and `PublicOrderCalculation` (`:4550`),** in the house nullable spelling — kept in `required`, with `oneOf: [$ref DiscountSelection, type: 'null']` and the description "The recorded choice between the merchant and statutory options, or null for an order with no statutory claim and for a historical QUICKDISH_CALCULATION_2.0 snapshot." Add `granted: boolean` (required, always sent) to `PublicOrderPromotion` (`:4540`) with the description of design 12.1.

- [ ] **Step 3: Replace the four stale descriptions.** `CheckoutCalculation` and `PublicOrderCalculation` lose the "merchant promotions reduce the gross first, then the statutory rules work from `postPromotionGrossCentavos`" sentence for: the two benefits are alternatives on the same eligible amount, `merchantDiscountCentavos` is what the **selected** option granted, and `payable = gross − merchantDiscount − vatExempt − discount` still holds. `PromotionQuote` (`:3047`) states that a quote prices the merchant option only and that a claimed order's final amount is the better of the two. `PublicOrderItem.netLineTotalCentavos` states that it is the line amount **as sold**, and the amount the statutory rules worked from only when the merchant option was selected. The `/api/staff/v1/discount-claims/{claimId}/reject` summary gains that rejecting restores the merchant promotion in full.

- [ ] **Step 4: Regenerate and check the client**

Run: `pnpm generate:api` then `pnpm check:api`
Expected: `packages/api-client/src/generated/schema.d.ts` carries `selection: components["schemas"]["DiscountSelection"] | null` on all three calculations and `granted: boolean` on `PublicOrderPromotion`; `check:api` reports no drift.

- [ ] **Step 5: Add the same nullable `selection` sub-schema to all four hand-written zod schemas,** with `selectedOption` and `reason` as `z.enum` over the published values and `customerPreference` as a nullable `z.enum(["BEST", "STATUTORY", "MERCHANT"])` — all ten fields, in all four, from release 1:
  - `apps/customer-web/src/lib/customer-api.ts:153` `checkoutCalculationSchema`. **This one first.** It is the BFF hop between `CheckoutStart` and the browser: zod strips unknown keys and the schema has no `z.ZodType` annotation, so without this edit the field is discarded one hop before `checkout-client.ts` ever sees it, and nothing fails at build time to say so. The two route handlers need no edit — `app/api/checkout/[scene]/route.ts:81-82` and `app/api/orders/[orderId]/payment/route.ts:29-31` already forward `calculation: checkout.calculation` whole.
  - `apps/customer-web/src/features/checkout/checkout-client.ts:4` `calculationSchema`, folded into `startedSchema`, which `requestCheckout` and `requestExistingOrderPayment` parse. Dropping `customerPreference` here would give the shared `CalculationBreakdown` two different `selection` shapes at its two call sites.
  - `apps/customer-web/src/features/order/order-schema.ts:10` `publicOrderSchema`, plus the `granted` flag on its promotion entry. Its `z.ZodType<PublicOrder>` annotation makes an omission a `pnpm typecheck` failure. One edit covers both ends: `customer-api.ts:322` and the browser parse with the same schema, and `app/api/orders/[orderId]/route.ts:24` forwards `result.order` whole.
  - `apps/staff-web/src/features/shared/admin-schemas.ts:29` `discountCalculationSchema`, nested inside `discountClaimDetailSchema` (`:30`), whose `z.ZodType<components["schemas"]["DiscountClaimDetail"]>` annotation makes an omission a `pnpm typecheck` failure.

- [ ] **Step 6: Repair the six existing response fixtures (review NIT 1).** These mocks are untyped object literals, so the breakage is a `safeParse` failure at test run time, not a typecheck error, and it turns roughly two dozen passing cases red for reasons unrelated to the case under test. All six, by name:
  1. `apps/customer-web/src/features/checkout/checkout.fixture.ts` — `calculationFixture()` (`:54-66`) gains `selection: null`. It feeds **both** `checkoutStart()` (`:40-51`, the API-shaped body `checkoutStartSchema` parses) and `bffStarted()` (`:124-134`, the BFF-shaped body `startedSchema` parses); `bffStarted()` alone is used sixteen times in `CheckoutSummary.test.tsx` and four times in `OrderStatus.test.tsx`.
  2. The same file's `publicOrder()` `calculation` object (`:108-118`) gains `selection: null`.
  3. `apps/customer-web/src/features/checkout/CheckoutSummary.test.tsx:93`, the inline calculation literal, gains `selection: null`.
  4. `apps/customer-web/src/features/order/OrderStatus.test.tsx:315`, the shared `const calculation` literal re-spread at `:347`, `:375` and `:390`, gains `selection: null`.
  5. `apps/staff-web/src/features/discounts/DiscountClaimWorkspace.test.tsx:14`, the inline claim-detail `calculation` re-spread for the verify response at `:50`, gains `selection: null`.
  6. `apps/customer-web/src/features/checkout/PaymentSummary.test.tsx:144` and `:159` render `PaymentSummary` with `authoritativeCalculation` but no `claimType` or `selection`. Those props do not exist yet, so this site is repaired in **Task 10**, in the commit that adds them, by passing `claimType={null}` and `selection={null}`.

  No fixture in the tree builds a `PublicOrderPromotion` entry today (`publicOrder()` has `promotions: []`), so no existing fixture needs `granted: true`; Task 15's E2-shaped fixture introduces the first one.

- [ ] **Step 7: Verify**

Run: `pnpm check:api`, then `pnpm typecheck`, then `pnpm test`
Expected: all three green. `check:api` reports no drift; `typecheck` passes with the two annotated schemas satisfied; `pnpm test` passes with every existing customer-web and staff-web case unchanged in substance, because the strict new field is present in every fixture body.

- [ ] **Step 8: Commit**

```bash
git add contracts/openapi/quickdish.yaml packages/api-client/src/generated/schema.d.ts apps/customer-web/src apps/staff-web/src
git commit -m "feat(contract): publish the discount selection and the granted promotion flag"
```

---

### Task 10: `CalculationBreakdown` becomes the one explanation, mounted on checkout

**Files:**
- Modify: `apps/customer-web/src/features/checkout/CalculationBreakdown.tsx`
- Modify: `apps/customer-web/src/features/checkout/PaymentSummary.tsx`
- Modify: `apps/customer-web/src/features/checkout/CheckoutSummary.tsx`
- Modify: `apps/customer-web/src/features/checkout/PaymentSummary.test.tsx` (the two prop sites from Task 9 Step 6, item 6)

**Interfaces:**
- Consumes: Task 9's `StartedCheckout` type, which now carries `calculation.selection`.
- Produces: `CalculationBreakdown({ calculation, claimType, selection, provisional })` where `calculation: CalculationBreakdownValue`, `claimType: StatutoryClaimType | null`, `selection: DiscountSelection | null`, `provisional?: boolean`. `PaymentSummary` gains required `claimType` and `selection` props beside its existing five.

- [ ] **Step 1: Rewrite `CalculationBreakdown`'s prop contract and rows.** `claimType` **replaces** `label: string` rather than joining it — two props for one fact would let a caller label a PWD claim "Senior Citizen"; derive the label with the same `statutoryClaimLabel(...)` helper `OrderStatus` uses. Keep `CalculationBreakdownValue` as the single shape it validates against; the `statutoryDiscountCentavos` → `discountCentavos` mapping is done at the call site, never in the component. Drop the heading from `<h2>` to `<h3>`: both mount points are cards whose own title is already an `<h2>`.

- [ ] **Step 2: Implement rules R1 to R4 of design 11.1,** checked before any copy is chosen:
  - **R1** — show every granted amount and only granted amounts. The "Merchant savings" row renders whenever `calculation.merchantDiscountCentavos > 0`, on **either** selection; on a `STATUTORY` selection that is the kept footprint `M_K`, which is the ordinary case (E3 keeps ₱50.00, E7 keeps ₱150.00), not an edge case. On a `MERCHANT` selection the VAT exemption and `{benefit}` discount rows are omitted. The rendered rows always satisfy `gross − merchant savings − VAT exemption − {benefit} discount = amount due`.
  - **R2** — suppress any "not applied" row whose amount is zero.
  - **R3** — show the comparison sentence only for `MERCHANT_LOWER_PAYABLE`, `STATUTORY_LOWER_PAYABLE`, `EQUAL_PAYABLE_STATUTORY_PREFERRED`, `CUSTOMER_SELECTED_STATUTORY` and `CUSTOMER_SELECTED_MERCHANT`. For the others there was no second lawful option to weigh.
  - **R4** — render the "Eligible amount" row only when a statutory benefit was granted. On a `MERCHANT` selection `eligibleBaseCentavos` is `0` by construction, and "Eligible amount ₱0.00" under a card titled "`{benefit}` discount verified" tells a diner whose claim was accepted that nothing qualified.

- [ ] **Step 3: Implement the reason-to-copy table and the reward/bundle split sentence.** Seven reason rows exactly as design 11.1 tabulates them, amounts through the existing `Money` component with no new currency formatting. Then exactly one of four split sentences: the "items priced by a deal keep that deal" form whenever `excludedRewardLineCount > 0` and a benefit was granted; the `NO_STATUTORY_BENEFIT`-with-`excludedRewardLineCount > 0` form; the `NO_STATUTORY_BENEFIT`-with-`excludedRewardLineCount = 0` form ("No items on this order qualify…", with no split to explain); and, release 2 only and taking precedence over the third, the `customerPreference === "STATUTORY"` form. **The copy is type-neutral by design:** the count includes a reward line, a line inside a bundle, and an ordinary purchased line a `BUY_X_GET_Y` campaign discounted on its own units, and the selection row records no promotion type, so the UI cannot truthfully choose between "free", "bundle" and "Buy-one-get-one" wording.

- [ ] **Step 4: Mount it in `PaymentSummary`, with all three decisions of design 11.1.** Add the `claimType` and `selection` props. Once an authoritative calculation exists — the `confirm-total`, `awaiting-verification` and `order-confirmed` phases — **and `selection` is non-null**, render `CalculationBreakdown` in place of the **whole `<dl>`**: Subtotal, "Restaurant discounts", both statutory rows and Total all go, because the component supplies every one. Keep the card chrome (`<section>` and `<h2>Payment summary</h2>`), the savings line, the provisional caption, and the retry and status blocks; pass `provisional` through, so the heading reads "Estimated amount" while the claim is pending and "Amount due" once decided. When `selection` is null — every order with no claim — render exactly today's rows; goal 5 keeps that panel unchanged. The pre-answer advisory rows are unchanged on both paths.

- [ ] **Step 5: Wire `CheckoutSummary`.** Pass `selection={authoritativeCalculation?.selection ?? null}` and `claimType={statutoryClaim?.type ?? null}`. The claim type must come from `CheckoutSummary`'s own claim-form state: `StartedCheckout` is a discriminated union over `orderId`, `amountCentavos`, `currency`, `calculation`, `state` and `checkoutUrl` and carries no claim. On the three phases that mount the breakdown, `statutoryClaim` is non-null exactly when a claim exists — `restoredPending` is reachable only while `phase.kind === "idle"`, where there is no authoritative calculation and nothing mounts.

- [ ] **Step 6: Repair `PaymentSummary.test.tsx:144` and `:159`** by passing the new required `claimType={null}` and `selection={null}` (review NIT 1, item 6). Both cases keep asserting today's rows, which is the correct expectation for a null selection.

- [ ] **Step 7: Verify**

Run: `pnpm typecheck`, then `pnpm lint`, then `pnpm --filter @quickdish/customer-web test`, then `pnpm build`
Expected: all four green. Every existing `PaymentSummary` and `CheckoutSummary` case passes unchanged, because every existing fixture carries `selection: null` and therefore takes the unchanged no-claim path.

- [ ] **Step 8: Commit**

```bash
git add apps/customer-web/src/features/checkout
git commit -m "feat(checkout): explain which discount applied on the payment summary"
```

---

### Task 11: The order page uses the same breakdown and lists superseded deals

**Files:**
- Modify: `apps/customer-web/src/features/order/OrderStatus.tsx`
- Modify: `apps/customer-web/src/features/order/order-model.ts`

**Interfaces:**
- Consumes: Task 10's `CalculationBreakdown` contract; Task 9's `granted` flag on `order.promotions`.

- [ ] **Step 1: Replace `StatutoryDiscountStatus`'s inline definition list with `CalculationBreakdown`,** called with the prop contract of Task 10 and the `statutoryDiscountCentavos` → `discountCentavos` mapping applied at this call site, passing `provisional` from the calculation. `StatutoryDiscountStatus` keeps only the claim card around it: the card `<section>`, the `<h2 id="cm-discount-title">` status title, the explanation and the masked reference. Left as it is, a merchant-wins verified claim — E1's shape, the most common outcome this workstream creates — would show "VAT exemption −₱0.00" and "Senior Citizen discount −₱0.00" with no explanation on the page the diner reads after verification.

- [ ] **Step 2: Drop the duplicate region and heading.** The `cm-order__calculation` wrapper keeps its class for layout and **loses its `role="region"` and `aria-label`** (`:216`), and the `<h3 className="cm-order__calc-title">` (`:217`) goes with the inline rows it titled. `CalculationBreakdown` emits its own `<section aria-label=…>` with the same accessible name and its own heading; mounting one inside the other would give the page nested labelled regions with one name and two headings for one breakdown. The provisional-versus-final distinction is carried by the component's own `aria-label` and heading text.

- [ ] **Step 3: Keep this call site's null-selection behaviour, and do not copy the checkout gate.** `StatutoryDiscountStatus` early-returns on `!claim || !calculation` (`:192`) and on nothing else, so the one shape that mounts with `selection === null` and `claimType !== null` is a **historical order** — one placed before release 1 that carried a claim, on a `QUICKDISH_CALCULATION_2.0` snapshot with no selection row to attach. The rule: a null selection here means a historical snapshot, so render every stored amount and say nothing about a comparison that was never made. R1's and R4's omissions are both conditioned on a `MERCHANT` selection, so those rows render with their stored amounts; R3 shows no sentence. Gating any statutory row on `selection !== null` would erase a granted benefit from the order history of every pre-release-1 claim.

- [ ] **Step 4: Move the `MerchantSavings` render gate.** Render it when `order.promotions.length > 0 || merchantDiscountCentavos(order) > 0`, and keep the `else` branch's plain "Total" line for an order with neither. On E2's shape — one comparable application superseded by the statutory benefit — `M_K` is `0`, so the old gate is false and the deal the breakdown names as "Deal not applied" appears nowhere. Render a non-granted deal struck through with a "Not applied" tag rather than as a negative amount, so the listed granted amounts sum to the stated total.

- [ ] **Step 5: Make `order-model.ts`'s `merchantDiscountCentavos` fallback sum only granted promotions.** The fallback runs for a historical order with no stored calculation, and every pre-release-1 application is granted, so historical behaviour is unchanged.

- [ ] **Step 6: Verify**

Run: `pnpm typecheck`, then `pnpm lint`, then `pnpm --filter @quickdish/customer-web test`
Expected: typecheck and lint green. The `OrderStatus` cases that assert the inline rows by their old labels and heading are expected red and are repaired in Task 15, together with the new coverage; update no assertion here beyond what compilation requires.

Expected red until Task 15: `OrderStatus.test.tsx` cases asserting the `cm-order__calc-title` heading, the old `role="region"` name, or the inline row labels.

- [ ] **Step 7: Commit**

```bash
git add apps/customer-web/src/features/order
git commit -m "feat(order): show the selected benefit and list superseded deals"
```

---

### Task 12: The staff claim review panel shows the comparison

**Files:**
- Modify: `apps/staff-web/src/features/discounts/DiscountClaimReviewPanel.tsx`
- Modify: `apps/staff-web/src/features/discounts/VerifyClaimDialog.tsx`
- Modify: `apps/staff-web/src/features/discounts/RejectClaimDialog.tsx`
- Modify: `apps/staff-web/src/features/discounts/discount-view.ts`

**Interfaces:**
- Consumes: Task 9's `DiscountClaimDetail` with `calculation.selection`.

- [ ] **Step 1: Add the missing merchant savings row** to the review panel's calculation block. The API already returns it; the panel omits it today.

- [ ] **Step 2: Add both candidate payables, the selected option, its reason and the excluded-line count,** so an ADMIN can see what verifying will grant **before** they verify. Render `customerPreference === null` as "Not recorded" rather than inventing a default; the field is published from release 1 and always null there, so this state is reachable now and needs no contract change in release 2.

- [ ] **Step 3: State the outcome in both dialogs.** `VerifyClaimDialog` states the amount the decision will produce; `RejectClaimDialog` states that rejecting restores the merchant promotion in full.

- [ ] **Step 4: Verify**

Run: `pnpm typecheck`, then `pnpm lint`, then `pnpm --filter @quickdish/staff-web test`, then `pnpm build`
Expected: all four green. `DiscountClaimWorkspace.test.tsx`'s fixture carries `selection: null` from Task 9, so the panel renders its "Not recorded" and no-comparison states.

- [ ] **Step 5: Commit**

```bash
git add apps/staff-web/src/features/discounts
git commit -m "feat(staff): show both discount candidates on the claim under review"
```

---

### Task 13: Runbooks

**Files:**
- Modify: `docs/runbooks/statutory-discounts.md`
- Modify: `docs/runbooks/merchant-promotions.md`

- [ ] **Step 1: Remove the "merchant promotion → statutory calculation" pipeline sentence from both runbooks** and replace it with the selection rule: the two benefits are alternatives on the same eligible amount, the lower payable is selected, ties go to statutory, and both candidates plus the reason are recorded.

- [ ] **Step 2: Add the four operational facts.** The superseded-capacity behaviour (released with `SUPERSEDED`, never redeemed, excluded from campaign analytics). The reward and bundle split of design 6.5, including that a claimant whose eligible lines are all deal-priced receives no statutory benefit in release 1. The 30-minute review window of design 10.4 — a promoted, claimed order not reviewed inside its hold is cancelled; pre-existing, not introduced here, and a named follow-on. The authoritative-reader table of design 11.4: the frozen snapshot plus its selection row for amounts, `order_promotion_applications` joined to non-`SUPERSEDED` reservations for which campaign was granted, and `order_items` plus the provisional snapshot for what the diner agreed to.

- [ ] **Step 3: Record the deploy order and the rollback restriction** from Task 17, so the operator reads it where they work.

- [ ] **Step 4: Verify**

Run: `pnpm scan:secrets`
Expected: BUILD SUCCESS, no credential-shaped strings in the new prose.

- [ ] **Step 5: Commit**

```bash
git add docs/runbooks/statutory-discounts.md docs/runbooks/merchant-promotions.md
git commit -m "docs: record the discount selection rule and its operational consequences"
```

---

## Phase 2: consolidated verification (Release 1)

One phase, three tasks by layer. Every defect it finds is fixed before release 1 ships.

### Task 14: Backend unit, integration, migration and SQL verification

**Files:**
- Create: `services/api/src/test/java/ph/quickdish/api/discount/BestEligibleDiscountSelectorTest.java`
- Create: `services/api/src/test/java/ph/quickdish/api/discount/DiscountSelectionPersistenceIT.java`
- Modify: `services/api/src/test/java/ph/quickdish/api/promotion/PromotionCheckoutIT.java`
- Modify: `services/api/src/test/java/ph/quickdish/api/discount/StatutoryDiscountPersistenceIT.java`
- Modify: `services/api/src/test/java/ph/quickdish/api/promotion/PromotionReservationIT.java`
- Modify: `services/api/src/test/java/ph/quickdish/api/payment/VerifiedDiscountPaymentIT.java`
- Modify: `services/api/src/test/java/ph/quickdish/api/discount/StaffDiscountClaimIT.java`

- [ ] **Step 1: Write `BestEligibleDiscountSelectorTest` as table-driven unit tests, constructing the selector with `new BestEligibleDiscountSelector()`** — no Spring context, which is the point of keeping it pure. Cover: the eight decision rules of 9.5 and the `CANCELLED` precondition; **the two exception types asserted by type**, `UnlawfulDiscountPreferenceException` from rule 5 and `IllegalArgumentException` from the precondition, since the whole point of the split is that a caller can tell them apart; the seven worked examples E1–E7 with their exact amounts; classification of comparable, retained and mixed applications and of promotion-locked lines; **the footprint predicate of 9.2 step 5 — E7's case, a comparable application on a bundle-locked eligible line is kept and its discount appears in `M_K`** (statutory payable `106429`, not `111429`), which is the one classification error that would silently overcharge; rounding at the aggregate boundary; and overflow.

- [ ] **Step 2: Repair the version-string assertions** Task 3 turned red, in all four suites, moving the literal to `QUICKDISH_CALCULATION_3.0`. No amount changes. (Covers V2.)

- [ ] **Step 3: Replace `PromotionCheckoutIT.theStatutoryCalculationRunsOnTheStoredPostPromotionLineAmounts`** with exclusivity and selection assertions, and add the new cases:
  - **V3** — no stacking: a verified claim plus a merchant promotion grants exactly one benefit on the eligible amount.
  - **V4** — E1: `payable_centavos = 70000`, selection `MERCHANT`/`MERCHANT_LOWER_PAYABLE`, candidates `70000` and `71429`, and **`kept_merchant_discount_centavos = 0`, not the snapshot's `30000`** (Review Focus 5).
  - **V5** — E2: `payable_centavos = 71429`, the reservation `RELEASED` with `SUPERSEDED`, the order absent from campaign analytics.
  - **V6** — the tie rule: deterministic `STATUTORY`/`EQUAL_PAYABLE_STATUTORY_PREFERRED`.
  - **V8** — E3: `payable_centavos = 116429`, `merchant_discount_centavos = 5000`, **`kept_merchant_discount_centavos = 5000`** — the converse half of V4's rule, where `M_K` and the snapshot's merchant discount do coincide — and nothing released.
  - **V9** — E4 selects `STATUTORY` with `excluded_reward_line_count = 1` and no release; E5 selects `MERCHANT` with `NO_STATUTORY_BENEFIT`.
  - **V26** — on an E3-shaped promoted claimed order both the provisional and the final snapshot carry `promotion_policy_version = 'QUICKDISH_PROMOTION_1.0'` and both insert; on a claimed order with no application at all both carry `null` with `merchant_discount_centavos = 0`.

- [ ] **Step 4: Extend `StatutoryDiscountPersistenceIT`** with **V7** (a rejected claim restores the merchant promotion in full, final snapshot non-provisional, zero statutory benefit, every hold still `RESERVED`, selection `CLAIM_REJECTED`), **V11** (the provisional and final selections carry the same option, reason and candidate payables whenever the claim is verified), and **V13** (a second claim on the same order is refused by `statutory_claims_order_key`).

- [ ] **Step 5: Write `DiscountSelectionPersistenceIT` for V14 and V21.** Assert that each of these raises `integrity_constraint_violation`: an update; a delete; a second selection for one snapshot; a reason/option mismatch; a selection whose candidate payable disagrees with its snapshot's payable; a selection whose `order_id` disagrees with its snapshot's or its claim's; a final selection against a provisional snapshot. Separately: expiring a promoted, claimed order writes no selection row, and `select count(*) from order_discount_selections d join statutory_claims c on c.restaurant_id = d.restaurant_id and c.id = d.claim_id where c.status = 'CANCELLED' and not d.provisional` is `0`. Add design 17's V21 query as an assertion in this IT, expecting `0`.

- [ ] **Step 6: Extend `PromotionReservationIT` and `VerifiedDiscountPaymentIT`** with **V10** (a `SUPERSEDED` hold stays `RELEASED`/`SUPERSEDED` and `redeemed_redemptions` does not move even when a payment arrives) and **V12** (`payments.calculation_snapshot_id = orders.frozen_calculation_snapshot_id`, and no session exists while the claim is `PENDING`).

- [ ] **Step 7: Run the whole backend suite (V1, V15)**

Run: `.\services\api\mvnw.cmd -f services/api/pom.xml test`
Expected: BUILD SUCCESS, whole suite green, including `StatutoryDiscountCalculatorTest` unmodified (₱1,120 eligible → base ₱1,000, VAT ₱120, discount ₱200, payable ₱800), every immutability and reconciliation trigger, and `ModuleBoundaryTest`.

- [ ] **Step 8: Commit**

```bash
git add services/api/src/test
git commit -m "test(discount): verify best-eligible selection, candidates and persistence invariants"
```

---

### Task 15: Front-end component verification

**Files:**
- Create: `apps/customer-web/src/features/checkout/CalculationBreakdown.test.tsx`
- Modify: `apps/customer-web/src/features/checkout/checkout.fixture.ts` (add selection and E2-shaped promotion fixtures)
- Modify: `apps/customer-web/src/features/checkout/CheckoutSummary.test.tsx`
- Modify: `apps/customer-web/src/features/order/OrderStatus.test.tsx`
- Modify: `apps/staff-web/src/features/discounts/DiscountClaimWorkspace.test.tsx`

- [ ] **Step 1: Repair the `OrderStatus` assertions** Task 11 turned red — the heading, the region name and the row labels moved to `CalculationBreakdown`'s. Amounts are unchanged.

- [ ] **Step 2: Cover V17 through both call sites.** One case per `DiscountSelectionReason` value asserting the rows and the sentence of design 11.1's table, asserted through **both** of the component's mounts — `PaymentSummary` as `CheckoutSummary` renders it once the server has answered, and the claim card in `OrderStatus` — because 11.1 makes it the single implementation for both. Plus: R2 (a `STATUTORY` selection with `merchantDiscountForgoneCentavos = 0` renders no "Deal not applied" row); R3 (`CLAIM_REJECTED` and `NO_STATUTORY_BENEFIT` render no comparison sentence); R1 and R4 on the order page (a `MERCHANT` selection with `eligibleBaseCentavos = 0` renders **no** "VAT exemption", no "{benefit} discount" and no "Eligible amount" row); an **R1 reconciliation case on an E3-shaped fixture** (a `STATUTORY` selection with `merchantDiscountCentavos = 5000` renders "Merchant savings" and the rendered rows satisfy `150000 − 5000 − 10714 − 17857 = 116429`); and the three `NO_STATUTORY_BENEFIT` split sentences keyed to `excludedRewardLineCount > 0` and `= 0`. `CheckoutSummary` asserts the provisional amount is labelled conditional on verification.

- [ ] **Step 3: Cover the two null-selection shapes, which expect opposite things (Review Focus 3).** A **no-claim checkout case**: a `confirm-total` fixture with `calculation.selection === null` renders no "Eligible amount", no "VAT exemption", no statutory discount row, and **exactly one** total row. Its complement on the claimed side: a `confirm-total` fixture with a non-null selection renders exactly one Subtotal row, one merchant savings row and one total row, proving the breakdown replaced `PaymentSummary`'s whole `<dl>` rather than being added beside it. And a **historical-snapshot order-page case**: an `OrderStatus` fixture with a `VERIFIED` claim, `calculation.version === "QUICKDISH_CALCULATION_2.0"` and `selection === null` renders the Eligible amount, VAT exemption and `{benefit}` discount rows with their stored amounts and no comparison sentence.

- [ ] **Step 4: Cover the replayed response (Review Focus 2).** An `awaiting-verification` fixture built from a repeated checkout POST — the `CheckoutService.replay` shape, which is also the `resume` shape a payment start is answered with — renders the full `CalculationBreakdown` with its reason-coded rows and its comparison sentence, **not** today's "Restaurant discounts / VAT exemption / Senior / PWD discount" rows. A merchant-wins fixture on that path renders no "VAT exemption −₱0.00" row at all.

- [ ] **Step 5: Cover the E2-shaped promotion list (Review Focus 4).** An `OrderStatus` fixture whose `calculation.merchantDiscountCentavos` is `0` and whose `promotions` carries one `granted: false` entry asserts that the list still renders, that the superseded campaign is listed as not applied, and that it is excluded from the "Merchant savings" total, so the listed granted amounts sum to the stated total. This is the fixture that proves the gate of design 11.4 moved; the previous gate returned the plain "Total" line.

- [ ] **Step 6: Pin the required-nullable spelling (Review Focus 1).** Assert that `checkoutCalculationSchema` and `publicOrderSchema` both **reject** a calculation body with no `selection` key, so the deploy-order rule of Task 17 rests on an asserted property rather than on a reading of the code.

- [ ] **Step 7: Cover V18 on the staff side.** `DiscountClaimWorkspace` and `DiscountClaimReviewPanel` assert the merchant savings row, both candidate payables and the selection reason, plus the "Not recorded" preference state.

- [ ] **Step 8: Verify**

Run: `pnpm test`
Expected: BUILD SUCCESS. Every customer-web and staff-web case green, including the secret-scanner test `pnpm test` runs first.

- [ ] **Step 9: Commit**

```bash
git add apps/customer-web/src apps/staff-web/src
git commit -m "test(web): verify the discount explanation on both customer surfaces and the staff panel"
```

---

### Task 16: Contract, SQL, browser, accessibility, privacy and the release gate

**Files:**
- Modify: `e2e/statutory-discounts.spec.ts`
- Modify: `e2e/merchant-promotions.spec.ts`

- [ ] **Step 1: V16 — contract and client agree.** Run `pnpm check:api` then `pnpm typecheck`. Expected: no drift; `schema.d.ts` carries the selection fields.

- [ ] **Step 2: V19 and V20 — arithmetic identity and untouched history.** Against the deployed database, run `select count(*) from calculation_snapshots where payable_centavos <> gross_centavos - merchant_discount_centavos - vat_exempt_centavos - discount_centavos` (expected `0`), and `select count(*) from calculation_snapshots s join order_discount_selections d on d.snapshot_id = s.id where s.calculation_version = 'QUICKDISH_CALCULATION_2.0'` (expected `0`). Capture the `QUICKDISH_CALCULATION_2.0` rows before and after the deployment and confirm they are identical.

- [ ] **Step 3: V22 — extend `e2e/statutory-discounts.spec.ts`** with a promotion-plus-claim case whose `AWAITING_VERIFICATION` panel shows the comparison sentence and the "Deal not applied" row rather than today's rows. This is the layer that catches a selection stranded on `PendingCheckout` and never forwarded into `CheckoutStart`, which Task 15 cannot see because it supplies the selection as a fixture prop.

Run: `pnpm exec playwright test e2e/statutory-discounts.spec.ts --project=chromium`
Expected: pass.

- [ ] **Step 4: V23 — rewrite `e2e/merchant-promotions.spec.ts`'s "a merchant promotion runs before a verified statutory claim"** as a selection case, and confirm promotions are unaffected for diners without a claim.

Run: `pnpm exec playwright test e2e/merchant-promotions.spec.ts --project=chromium`
Expected: pass.

- [ ] **Step 5: V24 — accessibility.** Run `pnpm e2e`. Expected: no critical axe violations, and the page order is a deliberate `h2` then `h3` on both customer surfaces.

- [ ] **Step 6: V25 — privacy.** Run `pnpm scan:secrets` and the statutory runbook's evidence check. Expected: no plaintext claimant name, full ID reference, order access token or campaign identifier in any new row, log line or API response. New log lines carry only the selected option, the reason, both candidate payables, the forgone amounts and the excluded-line count.

- [ ] **Step 7: V27 — the release gate, in this order**

Run: `cd services/api && ./mvnw verify`, then `pnpm lint`, `pnpm typecheck`, `pnpm check:api`, `pnpm test`, `pnpm build`, `pnpm scan:secrets`, `pnpm e2e`
Expected: all green.

- [ ] **Step 8: Commit**

```bash
git add e2e
git commit -m "test(e2e): verify discount selection end to end and rewrite the stacking case"
```

---

### Task 17: Release 1 deployment gate — no code

A checklist, not an implementation task. None of it blocks any task above; all of it blocks production enablement.

- [ ] **Step 1: Deploy order (review NIT 2).** The generated client tolerates the new fields in either direction, but the three hand-written customer schemas of design 12.1 declare `selection` **required-nullable**, so they cannot parse a response that omits the key: **deploy `services/api` before `apps/customer-web`.** A missing `selection` makes `startCheckout` and `fetchPublicOrder` answer `unavailable`, which `app/api/checkout/[scene]/route.ts:65` and `app/api/orders/[orderId]/route.ts:31` render as a `502`. This matches how `merchantDiscountCentavos` and `netLineTotalCentavos` were added to `PublicOrderItem`, which `order-schema.ts:28-29` requires the same way.

- [ ] **Step 2: Rollback restriction.** `V23` is forward-only at the schema level, as every QuickDish migration is. **Do not roll `services/api` back on its own once the web app carries the strict schemas** — that reproduces Step 1's failure in reverse. A full code rollback leaves the selection table populated and unread, and new snapshots revert to the stacked identity, which is why Task 16's gate must be green before enablement.

- [ ] **Step 3: U6 sign-off — the hard production gate.** Legal and accounting sign-off on the formula, the selection rule, the rounding, the receipt wording, the accepted-ID policy and the retention period. Production enablement of this workstream must not precede it.

- [ ] **Step 4: U4 — escalate, before enablement.** Under the release-1 carve-out, a claimant whose eligible lines are all priced by a BOGO, free-item or bundle campaign receives no statutory benefit (design E5) and may pay more than the statutory benefit would have cost. Legal, urgently; the design calls it the most consequential open question. The release-1 mitigations are in place — the outcome is recorded as `NO_STATUTORY_BENEFIT` with `excludedRewardLineCount`, and the UI states it plainly before any payment session exists — and the named follow-on closes it.

- [ ] **Step 5: U5 — onboarding prerequisite.** Confirm the 12% VAT-inclusive, VAT-registered assumption for every merchant to be enabled. Non-VAT-registered merchants must not be onboarded until the TAX-01 follow-on lands. Not a code gate.

- [ ] **Step 6: Record U1, U2 and U3 as open, and do not answer them in code.** U1 (VAT-exempt booking when the merchant option wins) is derivable later from the recorded candidates and forgone benefit; it blocks the invoice and reporting follow-ons, not this release. U2 (per-line versus per-order "same purchase", including the promotion-locked boundary) is implemented as approved — per eligible line, competition measured over `E` — and a different determination is a selector change plus a new `selection_version`, with no schema change and no restatement. U3 (forgoing the non-eligible part of a mixed application) behaves as design E6 and the comparison prices the loss.

- [ ] **Step 7: Confirm the release-1 exit criteria** of design 20: V1–V27 green, both runbooks updated, U6 sign-off obtained.

---

# Release 2 — Comparison, recommendation and customer selection

Do not start before release 1 has passed Task 16 and cleared Task 17.

## Phase 1: implementation

### Task 18: Migration `V24` and the persisted preference

**Files:**
- Create: `services/api/src/main/resources/db/migration/V24__discount_preference.sql`
- Modify: `services/api/src/main/java/ph/quickdish/api/discount/StatutoryClaim.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/discount/StatutoryDiscountService.java`

**Interfaces:**
- Produces: `statutory_claims.customer_preference varchar(20) not null default 'BEST'` with `statutory_claims_preference_valid`; `StatutoryClaim.pending(TenantId, UUID, UUID, StatutoryClaimType, DiscountPreference, String, String, ClaimEvidenceCipher.SealedEvidence, Instant)`; `StatutoryDiscountService.ClaimEvidence` gains a `DiscountPreference preference` component.

- [ ] **Step 1: Write `V24`** — the column with its `not null default 'BEST'` and the check over `BEST`, `STATUTORY`, `MERCHANT`. Additive, no backfill. The default exists only so the migration runs against existing rows; after release 2 every insert supplies the value.

- [ ] **Step 2: Add the field to `StatutoryClaim`** as `@Column(name = "customer_preference", nullable = false, updatable = false) @Enumerated(EnumType.STRING)`, and add the parameter to `pending(...)` beside the other claimant-supplied values. The `not null default` plus `updatable = false` make "written once at checkout, never changed" true at both layers; `enforce_statutory_claim_transition` already forbids changing a terminal claim.

- [ ] **Step 3: Add the `preference` component to `ClaimEvidence`,** so the preference travels with the claim it belongs to and `createPending`'s signature does not change again. `createPending` passes it to the selector and copies it onto the selection row's `customer_preference`; `decide` reads it from the claim row it has already locked — never a parameter, because the stored claim is the only authoritative source.

- [ ] **Step 4: Verify**

Run: `.\services\api\mvnw.cmd -f services/api/pom.xml -Dtest=StatutoryDiscountPersistenceIT,StaffDiscountClaimIT test`
Expected: BUILD SUCCESS. `V24` applies and every existing claim path writes `BEST`.

- [ ] **Step 5: Commit**

```bash
git add services/api/src/main/resources/db/migration/V24__discount_preference.sql services/api/src/main/java/ph/quickdish/api/discount
git commit -m "feat(discount): persist the claimant's discount preference"
```

---

### Task 19: The preference on the checkout request, and the `422`

**Files:**
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/CheckoutRequest.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/StartCheckoutCommand.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/CheckoutService.java`

**Interfaces:**
- Consumes: Task 18's `ClaimEvidence.preference`.
- Produces: `CheckoutRequest.StatutoryClaimRequest` and `StartCheckoutCommand.StatutoryClaim` carry `DiscountPreference preference`; `FINGERPRINT_VERSION_CLAIM = "quickdish-checkout-v6"`.

- [ ] **Step 1: Carry the preference through both records,** absent or null meaning `BEST`.

- [ ] **Step 2: Bump the claim fingerprint to `v6` and write the preference into it,** so the same `clientRequestId` with a different preference is a different request and answers `409`, as every other content change does.

- [ ] **Step 3: Catch exactly `UnlawfulDiscountPreferenceException` around `discounts.createPending(...)` in `CheckoutService.start`,** and rethrow `new ApiProblemException(HttpStatus.UNPROCESSABLE_ENTITY, ...)` with a detail naming the statutory payable the exception carries. **Catch that type and nothing wider.** A wider catch would also swallow `requireOrder`, `required(...)` and the `CANCELLED` precondition, turning a defect into a `422` naming an amount that was never computed. Everything else propagates, the transaction rolls back and the global handler answers `500`. Add no catch in `decide`.

- [ ] **Step 4: Verify**

Run: `.\services\api\mvnw.cmd -f services/api/pom.xml -Dtest=CheckoutRequestTest,CheckoutIT,QuickDishApplicationTest test`
Expected: BUILD SUCCESS. A request with no preference still succeeds and fingerprints as `BEST`.

- [ ] **Step 5: Commit**

```bash
git add services/api/src/main/java/ph/quickdish/api/ordering
git commit -m "feat(ordering): accept a lawful discount preference at checkout"
```

---

### Task 20: The quote adapter and the advisory comparison

**Files:**
- Modify: `services/api/src/main/java/ph/quickdish/api/discount/SelectionInput.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/promotion/PromotionQueryService.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/promotion/PromotionQuoteRequests.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/promotion/PromotionQuoteViews.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/promotion/PublicPromotionController.java`

**Interfaces:**
- Produces: `public static SelectionInput fromEvaluation(PromotionContext context, PromotionEvaluation evaluation, StatutoryClaimType intent)`; a read-only comparison method on `PromotionQueryService`; `PromotionQuoteRequests.QuoteRequest` gains the intent and `PromotionQuoteViews.QuoteView` the comparison.

- [ ] **Step 1: Write `SelectionInput.fromEvaluation`** as a `public static` factory on `SelectionInput`, exactly as design 9.8 specifies. The two parameters are the argument and the result of **one** `PromotionEngine.evaluate(context, candidates)` call, which makes the single-evaluation rule structural rather than a convention. Emit one `SelectionLine` per entry of the combined list, in two consecutive ranges with no gap: positions `0 … context.lines().size() - 1` from `PricedLine`, and `context.lines().size() … + evaluation.rewardLines().size() - 1` from `RewardLine`, using `RewardLine.linePosition()` rather than recomputing it. Map each range per design 9.8's two-column table — notably `bundleLine` as `context.bundles().stream().anyMatch(b -> b.linePositions().contains(position))` on the first range and `false` on the whole second range. Fold `discountByLine` once from `evaluation.componentAdjustments()`, summing `discountCentavos()` per `linePosition()`. Key each `SelectionApplication` by a synthetic `UUID.randomUUID()` held in a `Map<UUID, UUID>` from promotion id to synthetic application id, and join each `SelectionAdjustment` by **`ComponentAdjustment.promotionId()`** — `ComponentAdjustment` carries no application id, so that is the only correct join. Pass `claimStatus = PENDING` and `preference = BEST`. A reward product missing from `context.rewardProducts()` raises the same `IllegalStateException` `PromotionApplicationService.rewardLines(...)` raises. Javadoc states that the ids are synthetic, that nothing is stored, and that it is never used on a path that writes a selection row.

- [ ] **Step 2: Put the comparison on `PromotionQueryService`, not `PromotionApplicationService`,** and inject `BestEligibleDiscountSelector` there as it already injects `PromotionEngine`. The direction is not a style choice: `PromotionApplicationService`'s constructor already injects `PromotionQueryService`, Boot's `spring.main.allow-circular-references` default has been false since 2.6 and nothing under `services/api/src/main/resources` sets it, so the other direction is a context-startup failure that would fail every `@SpringBootTest`. `quote` (`:153`) already performs exactly one evaluation and holds both inputs, which satisfies Step 1's rule for free.

- [ ] **Step 3: Build `statutoryComparison` from the selector's result** — `merchantPayableCentavos`, `statutoryPayableCentavos`, `recommendedOption`, `merchantSelectable` and `excludedRewardLineCount` — reading only `selectedOption`, `excludedRewardLineCount` and the two candidates' `payableCentavos()`. Persist nothing. Carry `statutoryClaimIntent` on `QuoteRequest` (claim **type** only: no name, no ID type, no ID reference, no claim created, nothing stored) and the comparison on `QuoteView`, through `PublicPromotionController`.

- [ ] **Step 4: Degrade, never fail.** Any failure inside the comparison leaves the quote as the merchant-only answer it returns today, logged at WARN. A quote is advisory and must never fail a cart.

- [ ] **Step 5: Verify**

Run: `.\services\api\mvnw.cmd -f services/api/pom.xml -Dtest=QuickDishApplicationTest,PublicPromotionIT,ModuleBoundaryTest test`
Expected: BUILD SUCCESS — no bean cycle, the quote still answers without an intent, and the widened cross-package imports (`PromotionContext` with `BundleInstance`, `PromotionEvaluation` with `AppliedPromotion`, `ComponentAdjustment`, `RewardLine`, and `catalog.OrderableProduct`) all pass the architecture rule, being plain DTO records.

- [ ] **Step 6: Commit**

```bash
git add services/api/src/main/java/ph/quickdish/api/discount/SelectionInput.java services/api/src/main/java/ph/quickdish/api/promotion
git commit -m "feat(promotion): compare both discount options on the pre-checkout quote"
```

---

### Task 21: Release-2 contract and generated client

**Files:**
- Modify: `contracts/openapi/quickdish.yaml`
- Modify: `packages/api-client/src/generated/schema.d.ts` (regenerated)

- [ ] **Step 1: Add the three request and response fields.** `StatutoryClaimRequest` (`:4281`) gains `preference`: optional, reusing the release-1 `DiscountPreference` enum, default `BEST`; it sits inside the claim object, so a preference without a claim is structurally impossible. `PromotionQuoteRequest` (`:2993`) gains `statutoryClaimIntent`: optional, `SENIOR_CITIZEN | PWD` or null. `PromotionQuote` (`:3047`) gains `statutoryComparison`: nullable object with the five properties of Task 20 Step 3. Declare no second `DiscountPreference` enum.

- [ ] **Step 2: Document the `422`** for a `MERCHANT` preference that pays more, on `startCheckout`, through the existing `CheckoutUnprocessable` response.

- [ ] **Step 3: Edit one description, and nothing else, on `DiscountSelection.customerPreference`** — drop "Always null in release 1" for a statement of what the value now means. No shape change, no record change: the field, the enum and `RecordedDiscountSelection.customerPreference` all exist from release 1, so a release-1 client keeps working because the field it already parses simply stops being null.

- [ ] **Step 4: Verify**

Run: `pnpm generate:api`, then `pnpm check:api`
Expected: both green; the preference and the comparison appear in `schema.d.ts`.

**Recorded deviation (as built).** This step first also expected `pnpm typecheck` green at this commit, which is unsatisfiable: the regenerated required-nullable `statutoryComparison` and the defaulted `preference` are only satisfied once Task 22 edits `promotion-schema.ts` and `checkout-request.ts`. `pnpm typecheck` was therefore recorded green at Tasks 22 and 23 and on the final tree.

- [ ] **Step 5: Commit**

```bash
git add contracts/openapi/quickdish.yaml packages/api-client/src/generated/schema.d.ts
git commit -m "feat(contract): publish the discount preference and the quote comparison"
```

---

### Task 22: The customer chooses, before checkout

**Files:**
- Create: `apps/customer-web/src/features/checkout/DiscountChoice.tsx`
- Modify: `apps/customer-web/src/features/checkout/StatutoryClaimForm.tsx`
- Modify: `apps/customer-web/src/features/checkout/checkout-request.ts`
- Modify: `apps/customer-web/src/features/promotions/use-cart-quote.ts`
- Modify: `apps/customer-web/src/features/checkout/PaymentSummary.tsx` (as built; this step first named `features/promotions/PromotionQuote.tsx`, which does not exist - see the file map's recorded deviation)
- Modify: `apps/customer-web/src/features/promotions/promotion-schema.ts`

**Interfaces:**
- Consumes: Task 21's generated types.
- Produces: `DiscountChoice` rendering the two lawful options; `buildCheckoutRequest` carries the preference.

- [ ] **Step 1: Add the nullable `statutoryComparison` object to `promotionQuoteSchema` (`promotion-schema.ts:55`).** Its `z.ZodType<PromotionQuote>` annotation makes an omission a `pnpm typecheck` failure, and the same schema serves the BFF at `customer-api.ts:285` and the browser at `use-cart-quote.ts:74`, so one edit covers both ends of the quote path. The quote BFF route forwards `result.quote` whole, so no route handler changes.

- [ ] **Step 2: Write `DiscountChoice.tsx`** as a labelled `radiogroup` showing both options with their amounts, marking the recommended one and defaulting to `BEST`. The statutory option is always selectable. The merchant option is **disabled, with a visible reason,** when it pays more than the statutory option, so the component never sends an option the server would refuse.

- [ ] **Step 3: Pass the claim intent from `StatutoryClaimForm.tsx` into the quote** through `use-cart-quote.ts`, and surface the comparison, the recommendation and the reward/bundle split in the advisory block of `PaymentSummary.tsx` (as built, in place of the non-existent `PromotionQuote.tsx`), so all three are visible **before** checkout rather than after it.

- [ ] **Step 4: Carry the preference from `StatutoryClaimForm.tsx` into `buildCheckoutRequest`** in `checkout-request.ts`, and into the claim fingerprint.

- [ ] **Step 5: Verify**

Run: `pnpm typecheck`, then `pnpm lint`, then `pnpm --filter @quickdish/customer-web test`, then `pnpm build`
Expected: all four green; a cart with no claim intent gets no comparison and the quote renders exactly as it does today.

- [ ] **Step 6: Commit**

```bash
git add apps/customer-web/src/features
git commit -m "feat(checkout): let an eligible diner choose their lawful discount"
```

---

### Task 23: The staff panel shows whose choice it was

**Files:**
- Modify: `services/api/src/main/java/ph/quickdish/api/discount/DiscountClaimViews.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/discount/StaffDiscountClaimService.java`
- Modify: `apps/staff-web/src/features/discounts/DiscountClaimReviewPanel.tsx`

- [ ] **Step 1: Populate `customerPreference`.** Both write paths copy the value the claim already carries; both read paths carry the stored `order_discount_selections.customer_preference` column, so no reader joins `statutory_claims`. Surface it through `DiscountClaimViews.CalculationView` and `StaffDiscountClaimService.get`.

- [ ] **Step 2: Render the preference beside the recommendation,** so staff can tell a default outcome from a diner's choice. A null still renders "Not recorded" — that is any release-1 order — and the panel already handles that state from Task 12.

- [ ] **Step 3: Verify**

Run: `.\services\api\mvnw.cmd -f services/api/pom.xml -Dtest=StaffDiscountClaimIT test`, then `pnpm typecheck`, then `pnpm --filter @quickdish/staff-web test`
Expected: all three green.

- [ ] **Step 4: Commit**

```bash
git add services/api/src/main/java/ph/quickdish/api/discount apps/staff-web/src/features/discounts
git commit -m "feat(staff): show whether the diner chose their discount or took the default"
```

---

## Phase 2: consolidated verification (Release 2)

### Task 24: Release-2 verification and gate

**Files:**
- Modify: `services/api/src/test/java/ph/quickdish/api/promotion/PublicPromotionIT.java`
- Modify: `services/api/src/test/java/ph/quickdish/api/ordering/CheckoutIT.java`
- Modify: `services/api/src/test/java/ph/quickdish/api/discount/StatutoryDiscountPersistenceIT.java`
- Modify: `services/api/src/test/java/ph/quickdish/api/discount/BestEligibleDiscountSelectorTest.java`
- Modify: `e2e/statutory-discounts.spec.ts`

- [ ] **Step 1: Quote-and-checkout agreement.** An integration test asserting that the adapter of design 9.8 and the checkout selection agree for the same cart. A disagreement is a stale-cart condition, not a record inconsistency — no selection row is written and the checkout answer wins — so assert agreement on a cart that did not change.

- [ ] **Step 2: The `422`,** asserting the detail names the statutory payable of the diner's own order.

- [ ] **Step 3: The status-discrimination test.** A `MERCHANT` preference that pays more answers `422`; a `CANCELLED` claim status reaching the selector answers `500` and writes nothing. This is what proves `CheckoutService.start` catches `UnlawfulDiscountPreferenceException` and **not** `IllegalArgumentException`, and that the two selector failures do not collapse onto one HTTP code.

  **Recorded substitution (as built).** The `CANCELLED` half is not an HTTP `500` case, because the status is structurally unreachable through both writing paths: `createPending` builds its input from a claim it has just saved as `PENDING`, and `decide` refuses a non-`PENDING` status with `409` before the selector runs. Asserted instead: the selector's `IllegalArgumentException` on a `CANCELLED` input plus design 17's V14 cancelled-claim query at `0` (`StatutoryDiscountPersistenceIT`), and a different `IllegalArgumentException` from the same `createPending` call site escaping uncaught as a `500` with nothing stored (`CheckoutIT`). No production code was changed and no test-only seam was added to make the status reachable. The same substitution is recorded against the design 17 release-2 row.

- [ ] **Step 4: Preference honoured on both paths** — checkout and the claim decision — including the release-2 `NO_STATUTORY_BENEFIT`-with-`STATUTORY`-preference copy of design 11.1, asserted as a component case.

- [ ] **Step 5: Browser case.** A diner chooses the statutory option over a cheaper-looking deal.

Run: `pnpm exec playwright test e2e/statutory-discounts.spec.ts --project=chromium`
Expected: pass.

- [ ] **Step 6: Accessibility.** Run `pnpm e2e`. Expected: no critical axe violations, and the choice is a labelled `radiogroup`.

- [ ] **Step 7: The release gate**

Run: `cd services/api && ./mvnw verify`, then `pnpm lint`, `pnpm typecheck`, `pnpm check:api`, `pnpm test`, `pnpm build`, `pnpm scan:secrets`, `pnpm e2e`
Expected: all green.

- [ ] **Step 8: Deployment gate.** The deploy order and rollback restriction of Task 17 apply unchanged: `services/api` before `apps/customer-web`, no backend-only rollback. `V24` is additive and forward-only. U1–U6 remain as recorded; U6 sign-off still gates enablement and U4's follow-on still owns the carve-out.

- [ ] **Step 9: Commit**

```bash
git add services/api/src/test e2e
git commit -m "test(discount): verify the customer discount choice end to end"
```

---

## Out of scope — follow-on compliance projects

Named so no task in this plan drifts into them. Each needs its own design against the records this workstream creates, and no amount of work here makes QuickDish compliant with the whole governing document.

Shared dining, participants and allocation (GR-06 to GR-08, SC-04, SC-06, SC-07, QD-06) · BIR invoices and receipts (TAX-08, ON-07), whose contract is design 11.4 · refunds, voids and post-payment recalculation (QD-10) · statutory and promotional reporting (QD-12) · VAT-registration configuration (TAX-01) · claim appeal and re-review (ON-10) · claim abuse detection · additional ordering channels (SC-10, PWD-10, ON-01) · cart-time resolution of reward and bundle campaigns against a claim (the residue of SC-08, PWD-07, PR-12 under design 6.5; see U4) · per-customer promotion limits (PR-10) · service charges and delivery fees, which do not exist anywhere in the codebase.

---

## Self-review

**1. Spec coverage.** Walked design sections 6 through 21. Approved rules 6.1–6.7 → Tasks 2, 5, 10, 11 and the Global Constraints. Persistence 8.2–8.5 → Tasks 1, 3, 18. Selector 8.1, 9.1–9.7 → Tasks 2, 5. Quote adapter 9.8 → Task 20. Lifecycle 10.1–10.8 → Tasks 4, 5, 7. UX 11.1–11.4 → Tasks 10, 11, 12, 22, 23. Contract 12.1–12.4 → Tasks 9, 19, 21. Invariants 13 → Tasks 1, 2, 14. Migration and compatibility 14 → Tasks 1, 9, 13, 17, 18. Verification 17 (all 27 rows) → Tasks 14, 15, 16, 24. Rollout 20 → the two release headings and Task 17's exit criteria. Unresolved questions 16 (U1–U6) → Task 17 only, none answered in code. Follow-ons 15 → the out-of-scope section. No gap found.

**2. Step scan.** Every step names a file, a signature, a constraint name, a command or an exact amount. Code blocks are confined to the two enum value lists, three `git` blocks per task and one SQL predicate, because those are values the spec pins rather than bodies the signature determines. No "handle edge cases", no "add validation", no type or method referenced that no task defines.

**3. Type consistency.** `RecordedDiscountSelection` is the response-side type in Tasks 3, 5, 7, 8 and the Interfaces blocks; `DiscountSelection` is the selector's internal result in Task 2 and the contract **schema** name in Task 9 — the two names differ on purpose and the plan says so at both sites. `createPending` is three-argument in Tasks 5, 18 and 19. `releaseApplications`'s five-parameter signature is identical in Tasks 4 and 5. `claimType` replaces `label` in Task 10 and is used by that name in Tasks 10, 11 and 15. `granted` is the same flag name in Tasks 6, 9, 11 and 15. `excludedRewardLineCount`, `keptMerchantDiscountCentavos` and `customerPreference` keep one spelling throughout.

**4. Review Focus.** All five lines have a test in an owning task: 1 → Task 15 Step 6 plus Task 17 Step 1; 2 → Task 15 Step 4 and Task 16 Step 3; 3 → Task 15 Step 3; 4 → Task 15 Step 5; 5 → Task 14 Step 3 (V4 and V8). A sixth candidate — the expiry sweep cancelling a promoted claimed order, and `CANCELLED` reaching the selector — is covered by Task 14 Step 5 and Task 24 Step 3, and is excluded from the five only because it is already an explicit design verification row.

**5. Proportion.** The design is 1476 lines; this plan is 978 and carries no function body. It is shorter than the spec but longer than the repository's existing plans (`2026-11-30-statutory-discounts.md` at 624 lines, `2026-11-30-merchant-promotions-v1.md` at 763), which is the honest reading: this workstream touches 24 release-1 and release-2 files across five layers, and every long step is long because the design pins an exact amount, an exact constraint name, a line reference or a copy rule the implementer cannot derive. The checked trim was for transcript: no step carries a function body, and the only code blocks are two enum value lists, one SQL predicate and the per-task `git` commands.

**Deviation from the writing-plans default, recorded deliberately:** the skill's step template is a per-task red-green cycle. The standing QuickDish execution preference overrides it, so Phase 1 tasks verify by build, typecheck, lint, context start and undisturbed suites, and Phase 2 carries every test. The "Expected red until Task N" lines are what keep that honest.
