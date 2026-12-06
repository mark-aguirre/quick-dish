# QuickDish Discount Compliance: Best-Eligible Selection Design

**Date:** 2026-12-05
**Status:** Revision 9, revised against nine rounds of independent builder review
**Reviews:** `.agents/tasks/discount-compliance-selection-design-review.md`, plus `.agents/tasks/discount-compliance-selection-design-review-supplement.md` for the two round-3 findings a concurrent reviewer raised. Round 1: `CHANGES_REQUESTED`, 1 HIGH, 6 MEDIUM, 10 NIT — all seventeen answered and confirmed closed by round 2. Round 2: `CHANGES_REQUESTED`, 0 HIGH, 3 MEDIUM, 8 NIT — all eleven answered and confirmed closed by round 3. Round 3: `CHANGES_REQUESTED`, 0 HIGH, 6 MEDIUM, 5 NIT in the primary review plus 1 MEDIUM and 1 NIT in the supplement — all thirteen answered and confirmed closed by round 4. Round 4: `CHANGES_REQUESTED`, 0 HIGH, 3 MEDIUM, 2 NIT — all five answered and confirmed closed by round 5. Round 5: `CHANGES_REQUESTED`, 0 HIGH, 1 MEDIUM, 2 NIT — all three answered and confirmed closed by round 6. Round 6: `CHANGES_REQUESTED`, 0 HIGH, 2 MEDIUM, 0 NIT — both answered and confirmed closed by round 7. Round 7: `CHANGES_REQUESTED`, 0 HIGH, 2 MEDIUM, 1 NIT — all three answered and confirmed closed by round 8. Round 8: `CHANGES_REQUESTED`, 0 HIGH, 2 MEDIUM, 1 NIT — all three answered and confirmed closed by round 9. Round 9: `CHANGES_REQUESTED`, 0 HIGH, 1 MEDIUM, 2 NIT — all three answered. All nine rounds are recorded in section 22, newest first.
**Governing requirements:** `docs/discounts-conplience.md`
**Reconnaissance:** `.agents/tasks/discounts-compliance-assessment.md`
**Prior designs:** `docs/superpowers/specs/2026-11-30-statutory-discounts-design.md`, `docs/superpowers/plans/2026-11-30-merchant-promotions-v1.md`
**Repository state at authoring:** branch `main`, HEAD `a80ec80`
**Approach:** A — snapshot-level best-eligible selection on a new calculation version, in two releases
**Technology stack (locked on approval):** Java 21 on Spring Boot 4.2 (`services/api`), PostgreSQL with Flyway migrations, JPA entities plus Spring `JdbcClient` for projections; `BigDecimal` and `long` centavo arithmetic, no floating point; OpenAPI 3.1 contract at `contracts/openapi/quickdish.yaml` with `openapi-typescript` 7 generating `packages/api-client/src/generated/schema.d.ts`; Next.js 16 and React 19 TypeScript front ends (`apps/customer-web`, `apps/staff-web`) in a pnpm workspace; JUnit with Testcontainers PostgreSQL for integration tests, Vitest for component tests, Playwright for browser tests. No new runtime dependency, no new service, no new datastore.

---

## 1. Intent

Stop QuickDish from stacking merchant promotions on top of the statutory Senior Citizen and PWD benefit, and replace the stack with a recorded choice of the single most favourable lawful outcome for the diner.

Today `CheckoutService.start` prices the catalog, lets merchant promotions reduce each line, and then runs the statutory VAT exemption and 20% discount from the resulting net amounts. That is the one behaviour in the governing document that QuickDish does the opposite of, rather than merely lacking: it contradicts SC-08, SC-09, PWD-07, PWD-08, PR-13, TAX-04, TAX-07, QD-02, QD-03, QD-04 and QD-09, and three of the document's section-4 scenarios. This design makes the merchant benefit and the statutory benefit alternatives on the same eligible amount, selects the lower payable, and writes an insert-only record of both candidates, the selected one and the reason.

It does not attempt the rest of the document. Group dining and shared-item allocation, BIR invoices, refunds, statutory and promotional reporting, VAT-registration configuration, claim appeal, abuse detection and new ordering channels are each separate compliance projects, bounded in section 15.

---

## 2. Goals

1. On a statutory-eligible line, the merchant discount and the statutory benefit are mutually exclusive. Never both.
2. For an order carrying a Senior Citizen or PWD claim, compute two candidate outcomes from the same immutable stored lines and select the one with the lower amount payable.
3. Record the selection permanently: both candidate payables, the selected option, a reason code, what was forgone, and how many lines were excluded from the comparison.
4. Keep the statutory arithmetic itself untouched. `StatutoryDiscountCalculator` is not modified; only the amounts and eligibility flags fed to it change.
5. Keep the no-claim merchant path unchanged in behaviour and amounts. Eighteen of the twenty PR rules depend on it.
6. A rejected claim falls back automatically to the merchant promotion the order was sold with, with no further diner action.
7. A merchant campaign that loses the comparison is released, never redeemed: it consumes no redemption, no budget and no reported result.
8. Tell the diner and the reviewing staff member which benefit applied, what the alternative was worth, and why.
9. Preserve every existing financial invariant: immutable order lines, insert-only promotion applications and adjustments, immutable calculation snapshots, the frozen snapshot bound to payment, encrypted claim evidence, and the audited ADMIN decision gate.
10. Deliver in two independently shippable releases: first stop the stacking, then add the pre-checkout comparison, the recommendation and the customer's choice.

## 3. Non-goals

These are deliberately not in either release of this workstream. Each is named again with its rule coverage in section 15.

- Shared dining, per-diner participants, shared-item allocation and merged or split bills (GR-06, GR-07, GR-08, SC-04, SC-06, SC-07, QD-06).
- BIR-shaped invoices and receipts (TAX-08, ON-07).
- Refunds, partial refunds, voids and post-payment recalculation (QD-10).
- Statutory and promotional reporting packs (QD-12 beyond the existing per-campaign analytics).
- Merchant VAT-registration and rate configuration (TAX-01).
- Claim appeal or re-review on the same order (ON-10).
- Abuse and fraud detection on claims.
- Takeout, delivery and non-`DINE_IN_QR` channels (SC-10, PWD-10, ON-01).
- Service charges and delivery fees, which do not exist anywhere in the codebase.
- Per-customer promotion limits (PR-10), which need a durable customer identity QuickDish does not have.
- Cart-time resolution of a BOGO, free-item or bundle campaign against a statutory claim. Release 1 carves those campaigns out of the comparison (section 6.5) and a named follow-on closes the gap.

## 4. Anti-goals

- Do not mutate an order line, a promotion application, a promotion adjustment or a calculation snapshot. Every record in this design is insert-only.
- Do not recompute or restate a historical `QUICKDISH_CALCULATION_2.0` snapshot. History is what was charged.
- Do not let the browser send an amount, a candidate total, a discount or a selected payable. The server recomputes everything from stored rows.
- Do not charge a diner more than the amount they were shown **within one claim outcome**: for a given claim status, a selection can only lower the payable relative to the candidate the diner saw, or leave it equal. Across claim outcomes this does not hold and cannot: a provisional statutory payable of 71429 becomes a merchant payable of 90000 when the claim is rejected (E2's shape). That is today's behaviour, it is what rule 6.6 requires, and section 11.1 therefore obliges every provisional amount to be labelled as conditional on verification.
- Do not redeem a campaign whose discount was not granted.
- Do not invent a legal or accounting rule. Open questions are recorded in section 16, not guessed.
- Do not log or expose a claimant's name or full ID reference on any new surface.

---

## 5. Constraints the design must respect

These come from the migrations and the existing code, and they bound the design space more tightly than any rule table.

| # | Constraint | Where it is enforced |
|---|---|---|
| C1 | Order lines are immutable after checkout. `merchant_discount_centavos` is written once and `net_line_total_centavos` is a stored generated column over it. | `order_items_immutable` trigger (`V5`), generated column (`V18`) |
| C2 | A claim is decided after checkout, so the winner of a comparison is unknown when the lines are frozen. | `statutory_claims` lifecycle, `StaffDiscountClaimService` |
| C3 | Promotion applications and adjustments are insert-only and must reconcile at two boundaries: an application's discount equals the sum of its adjustments, and a line's merchant discount equals the sum of adjustments on it. | `order_promotion_applications_immutable`, `order_promotion_adjustments_immutable`, `check_order_promotion_reconciliation` deferred constraint triggers (`V18`) |
| C4 | An application cannot be partially superseded. Its discount is all-or-nothing, and its reservation holds one indivisible redemption and one fixed budget amount. | `order_promotion_applications_discount_positive`, `promotion_reservations` immutability guard (`V19`) |
| C5 | Calculation snapshots are immutable and must satisfy `payable = gross − merchant_discount − vat_exempt − discount`, `non_eligible = post_promotion_gross − eligible_gross` and `eligible_gross ≤ post_promotion_gross`. | `calculation_snapshots_immutable`, check constraints (`V15`, `V18`) |
| C6 | Once an order's calculation is frozen it cannot change, and a payment is bound to that snapshot. | `protect_frozen_order_calculation`, `orders_frozen_calculation_consistent` (`V15`), `PayableOrderService.freezeForPayment` |
| C7 | No PayMongo session exists while a claim is `PENDING`. | `PayableOrderService.freezeForPayment` refuses a provisional or `PENDING` snapshot |
| C8 | Promotion capacity is held for 30 minutes at checkout, redeemed only by a paid order (or a confirmed zero-pay release), and released only after the payment side confirms the checkout can never be paid. | `PromotionReservationService.HOLD`, `redeem`, `release`, `PromotionReservationExpiryJob` |
| C9 | A reward line is a real order line at catalog gross with a 100% adjustment. Superseding such a campaign after checkout would make an already-ordered free item payable. | `PromotionEngine.addRewardLine`, `order_items_reward_provenance_matches_source` (`V20`) |
| C10 | A bundle's chosen items are ordinary lines whose discount is the difference to the published bundle price. Same consequence as C9. | `V21`, `PromotionEngine.applyBundle` |
| C11 | One claim per order, one claim type, and a terminal claim cannot change. | `statutory_claims_order_key`, `enforce_statutory_claim_transition` (`V15`) |
| C12 | Statutory rates and the VAT multiplier are compile-time constants no merchant can configure. | `StatutoryPolicy` |

C1, C3, C4, C9 and C10 together are what force a snapshot-level selection rather than a recomputation of the order, and what force the reward/bundle carve-out in release 1.

---

## 6. Approved rules

The product owner approved the following. They are the specification; the rest of this document implements them.

### 6.1 Exclusivity is per eligible line

"No double discount" is read per statutory-eligible line, not per order. A merchant promotion whose discount lands only on lines that are **not** statutory-eligible survives alongside a statutory benefit granted on the eligible lines. A merchant promotion whose discount touches an eligible line competes with the statutory benefit and is forgone when the statutory option is selected.

Because an application cannot be partially superseded (C4), a **mixed** application — one whose adjustments land on both eligible and non-eligible lines — is forgone **whole** when the statutory option is selected, including the part that landed on non-eligible lines. The resulting loss is priced into the statutory candidate, so the lowest-payable rule still protects the diner.

### 6.2 Default to the lowest payable

With no customer preference expressed, the selected option is the one with the lower amount payable.

### 6.3 Equal totals select statutory

When both candidates produce the same payable, the statutory benefit is selected. The diner's entitlement is what is recorded, and the merchant's campaign budget is not consumed.

### 6.4 Who may select what

The statutory option may always be selected. The merchant option may be selected only when its payable is equal to or lower than the statutory payable. A request for the merchant option when it pays more is refused, not silently downgraded.

### 6.5 Reward and bundle campaigns are outside the first comparison release

A `BUY_X_GET_Y`, `FREE_ITEM` or `BUNDLE` campaign is never superseded. Its promotion remains valid, its reward and bundle lines keep their price, and its capacity redeems normally. The lines that campaign priced are excluded from the statutory eligible set, and the statutory benefit still applies to the order's other eligible purchased lines. The UI must explain the split. Section 16 records the consumer-protection tension this creates and the follow-on that closes it.

### 6.6 A rejected claim falls back automatically

When an ADMIN rejects a claim, the merchant promotion the order was sold with is granted in full, with no action by the diner. This is also today's behaviour and it is what makes Approach A safe.

### 6.7 Preserved invariants

Immutable order lines, insert-only promotion records, immutable calculation snapshots, the frozen snapshot bound to payment, encrypted claim evidence, and the no-claim merchant path are all preserved exactly.

---

## 7. Chosen approach, and what was rejected

### 7.1 Chosen: snapshot-level selection on a new calculation version

Checkout keeps doing what it does. The lines are written once with the merchant allocation, the applications and adjustments are recorded, and capacity is held. The comparison is then expressed at the **snapshot** level: two candidate calculations are derived from the same immutable stored rows, one is selected, one snapshot is written for the winner, and one insert-only selection row records both candidates and the reason. When the statutory option wins, the superseded applications' reservations are released rather than redeemed.

This is chosen because every invariant in section 5 survives untouched, the migration is additive, the rejected-claim path keeps working as it does today, and the diner can never be charged more than the amount they saw. Its cost is one documented wart: on a statutory-wins order, `order_items.merchant_discount_centavos` still records the discount the order was *sold* with, which is not the discount that was *granted*. Section 11.4 makes the snapshot and the selection row authoritative and states who must read which.

### 7.2 Rejected: decide at cart time and carry the choice into checkout (report Approach B)

Make the choice an input, evaluate promotions only when the merchant option is chosen, and write lines that carry only the layer actually granted.

This produces the cleanest records and handles reward and bundle campaigns uniformly, because nothing is ever superseded after the fact. It was rejected because it needs a rule for the rejected-claim fallback that the governing document does not authorise: if the diner chose statutory and the ADMIN rejects the claim, the immutable lines carry no merchant discount and one cannot be granted afterwards (C1), so the diner either pays full menu price on an order they would have had a deal on, or must place a new order. Both are new user-visible harms. It also moves a correctness-critical decision into a pre-checkout request, widening what the server must re-validate.

### 7.3 Rejected: exclusion guard only, no comparison (report Approach C)

Suppress merchant promotions on eligible lines whenever the order carries a claim, and let the diner decide by claiming or not claiming.

This is the smallest change and it does remove the unlawful stacking, but it leaves SC-08, PWD-07, PR-13, TAX-07, QD-02, QD-03 and QD-04 unsatisfied and leaves the diner silently worse off whenever the merchant deal would have been better — the exact harm the "more favourable" rule exists to prevent. Its suppression mechanic is, however, the substance of release 1 here, which is why release 1 is shippable on its own.

### 7.4 Rejected: per-eligible-line mixing

Let each eligible line independently take whichever of its merchant discount or statutory treatment is cheaper.

Strictly more favourable to the diner, and rejected on three grounds. It requires superseding part of an application, which has no record shape and would leave a reservation partially redeemed, both forbidden by C3 and C4. It changes the statutory base line by line, so the aggregate-then-round base and the VAT-exempt sale would be assembled from a price-optimised subset of eligible purchases, which is much harder to defend on a BIR return. And it multiplies the number of lawful outcomes the diner would have to be shown, against QD-05's transparency aim. The unit of exclusivity is therefore the order's eligible amount as a whole, with non-eligible lines carved out per 6.1.

### 7.5 Rejected: recompute or restate the order after the decision

Write the granted discount back onto the lines so the line rows always agree with the snapshot. Forbidden by C1, and it would destroy the record of what the diner actually agreed to at checkout.

### 7.6 Rejected: one mutable selection row per order

Keep a single `order_discount_selections` row per order and update it as the claim is decided. Rejected for consistency with the house insert-only discipline: the selection is keyed by snapshot, so the provisional selection and the final selection are two rows and the history reads like the snapshot history beside it.

### 7.7 Rejected: feed the selector from the in-memory evaluation at checkout

At checkout the priced order and the promotion evaluation are already in memory, so the candidates could be computed without reading anything back. Rejected because it creates two input paths into one decision and therefore a way for the provisional selection to disagree with the final one. The selector is fed from the stored rows on both paths, which makes "the provisional and final selections are identical unless the claim status changed" a provable property rather than a hope. The cost is one explicit `EntityManager.flush()` before the read-back inside the checkout transaction (section 9.1).

**Scope of this rule.** It binds the two paths that *persist* a selection — checkout (10.2) and the claim decision (10.3). It does not bind the release-2 quote comparison, which persists nothing, is explicitly advisory, has no order rows to read because no order exists yet, and is re-validated against the stored rows at checkout by rule 5 of section 9.5. The quote therefore feeds the same selector through the documented adapter of section 9.8. A quote that disagrees with the eventual checkout selection is a stale-cart condition, not a record inconsistency: no selection row is written and the checkout answer wins.

---

## 8. Domain and persistence design

### 8.1 New pure selector

`services/api/src/main/java/ph/quickdish/api/discount/BestEligibleDiscountSelector.java` — a pure class. It takes facts about one order and returns both candidates and the decision. It performs no I/O, holds no state and uses `long` plus `Math.addExact`/`subtractExact` throughout; the statutory arithmetic itself is delegated to the unmodified `StatutoryDiscountCalculator`, which the selector holds as `private final StatutoryDiscountCalculator calculator = new StatutoryDiscountCalculator();` — the same way `StatutoryDiscountService` holds it today (`StatutoryDiscountService:37`), so nothing about the calculator's own wiring changes.

**The selector is annotated `@Component` and is always constructor-injected, never `new`-ed.** The house has two shapes for a pure, stateless class and the design has to name one, because "pure" alone does not say whether a bean definition exists. `StatutoryDiscountCalculator` is the `new`-ed shape: `public final class` with no stereotype, no `@Bean` method anywhere in `services/api/src/main/java`, and exactly one instantiation, inside `StatutoryDiscountService`'s constructor. `PromotionEngine` is the injected shape: `@Component public final class`, constructor-injected by both `PromotionApplicationService` and `PromotionQueryService`. The selector follows `PromotionEngine`, because like the engine it is used by more than one service in more than one package — `StatutoryDiscountService` injects it in release 1 and `PromotionQueryService` in release 2 (12.3, 21) — so the declaration is:

```java
@Component
public final class BestEligibleDiscountSelector { ... }
```

It is a bean *only* so that it can be injected. It holds no mutable state and performs no I/O, so one shared instance is safe, and `@Component` adds nothing to its testability: every unit test of 17.1 constructs it directly with `new BestEligibleDiscountSelector()`, which is what makes the decision procedure testable without a Spring context.

The `new`-ed alternative — no annotation, and `private final BestEligibleDiscountSelector selector = new BestEligibleDiscountSelector();` in each of the two services — would behave identically at runtime and is recorded only so a reader knows it was weighed. It was not chosen, and it is **not** a second permitted reading: implementing it would require deleting the word "injected" from 12.3 and from 21's release-2 list. Leaving both readings open is a context-startup failure rather than a style question, because constructor-injecting a type with no bean definition raises `NoSuchBeanDefinitionException`, which fails every `@SpringBootTest` in the suite and with them V15 and the V27 release gate on the first commit that wires it.

It has exactly one dependency on another feature package: `ph.quickdish.api.promotion.PromotionDefinition.PromotionType`, the nested enum `OrderPromotionApplication` and `PromotionApplicationService.OrderPromotionView` already import. (Its `@Component` annotation is a Spring import, not a feature dependency, and `ModuleBoundaryTest` says nothing about it.) There is **no top-level `PromotionType`**, so every reference in this design means that nested type. The dependency is permitted by `ModuleBoundaryTest.featuresDoNotUseEachOthersEntitiesOrRepositories`, which bars only another feature's `@Entity` and `Repository` types, and `PromotionDefinition` is neither.

That count is about the selector class itself. The release-2 quote adapter of 9.8 is a static factory on `SelectionInput`, not on the selector, and it does import more promotion and catalog DTOs; 9.8 lists them and states why the same rule permits each one.

Supporting records, all new in the same package:

```java
/** One immutable stored line, as the selector needs it. */
public record SelectionLine(
        int position,
        long lineTotalCentavos,          // order_items.line_total_centavos (catalog gross)
        long merchantDiscountCentavos,   // order_items.merchant_discount_centavos (as sold)
        TaxTreatment taxTreatment,
        boolean statutoryDiscountEligible,
        boolean promotionRewardLine,     // source = 'PROMOTION_REWARD'
        boolean bundleLine) {            // bundle_instance_id is not null
}

/** What one application took off one line. */
public record SelectionAdjustment(UUID applicationId, int linePosition, long discountCentavos) {
}

/** One application of the order, with the type that decides whether it may be superseded. */
public record SelectionApplication(UUID applicationId,
        ph.quickdish.api.promotion.PromotionDefinition.PromotionType promotionType,
        long discountCentavos) {
}

/** Everything the decision is a function of. */
public record SelectionInput(
        StatutoryClaimType claimType,        // null only on the no-claim path, which never reaches the selector
        StatutoryClaimStatus claimStatus,    // PENDING, VERIFIED, REJECTED or CANCELLED
        DiscountPreference preference,       // BEST in release 1; the claim's recorded preference in release 2
        List<SelectionLine> lines,
        List<SelectionApplication> applications,
        List<SelectionAdjustment> adjustments) {
}

/** The decision and the evidence for it. */
public record DiscountSelection(
        DiscountSelectionOption selectedOption,          // MERCHANT or STATUTORY
        DiscountSelectionReason reason,
        StatutoryCalculation merchantCandidate,
        StatutoryCalculation statutoryCandidate,
        Set<UUID> supersededApplicationIds,              // empty unless STATUTORY was selected
        long merchantDiscountForgoneCentavos,
        long statutoryBenefitForgoneCentavos,
        int excludedRewardLineCount,
        long keptMerchantDiscountCentavos) {

    /** The calculation to persist. */
    public StatutoryCalculation selected() { ... }
}
```

**`DiscountSelection` never leaves this package on a response path, and a second record carries a selection to the responses.** The one place it is consumed outside the package is the release-2 quote comparison of 12.3 — a read-only method on `PromotionQueryService`, in `ph.quickdish.api.promotion`, that builds its `SelectionInput` through the adapter of 9.8, runs the selector, reads `selectedOption`, `excludedRewardLineCount` and the two candidates' `payableCentavos()` to build `PromotionQuote.statutoryComparison` (12.2), and persists nothing. The record is declared `public` for that reason; it is still not a component of any response body, and no response carries a `StatutoryCalculation` candidate or a superseded application id. The two are not interchangeable and the design needs both, because the selector's result and the stored row are different shapes with different lifetimes. `DiscountSelection` holds two whole `StatutoryCalculation` objects and the superseded application ids, which are internal working values: 8.2 persists two payables rather than two calculations, persists no superseded application ids at all, and section 19 limits the published selection view to "amounts and reason codes only". It also cannot carry three values the responses publish — `selectionVersion` and `provisional` are properties of the *writing path* rather than of the comparison (8.2), and `customerPreference` is deliberately absent for the drift reason 8.2 gives. And it cannot be rebuilt on a read: `PublicOrderService.pricing` (`PublicOrderService:110-140`) is a `JdbcClient` projection over the snapshot columns and `StatutoryDiscountService.toView(TenantId, StatutoryClaim, CalculationSnapshot)` (`:205-208`) builds `ClaimView` from the entities, and neither has run the selector. So the response-side type is declared here, beside the selector's own result:

```java
/**
 * One stored row of order_discount_selections, as every response carries it. This is the only selection
 * shape that leaves this package on a response path: the selector's own DiscountSelection holds two
 * candidate calculations and the superseded application ids, which are internal and are not persisted in
 * that shape. The release-2 quote comparison reads DiscountSelection in the promotion package, but puts
 * none of it on a response; it publishes only the derived statutoryComparison amounts of section 12.2.
 */
public record RecordedDiscountSelection(
        String selectionVersion,
        DiscountSelectionOption selectedOption,
        DiscountSelectionReason reason,
        long merchantPayableCentavos,
        long statutoryPayableCentavos,
        long merchantDiscountForgoneCentavos,
        long statutoryBenefitForgoneCentavos,
        int excludedRewardLineCount,
        boolean provisional,
        DiscountPreference customerPreference) {   // always null in release 1 (8.2)
}
```

Its component names and types are the contract's release-1 `DiscountSelection` schema of 12.1 one for one, all ten of them including `customerPreference`. `customerPreference` is declared in release 1 so the record shape does not move between releases, and it is populated only from release 2, when `statutory_claims.customer_preference` exists (8.4); release 1 always passes `null`, which is what makes the staff panel's "Not recorded" (11.3) and the contract description (12.1) true. **The contract schema must therefore declare the field from release 1 as well, and 12.1 does.** The schema is `additionalProperties: false` and this record is serialized straight into three response bodies with Jackson's inclusion left at the default `ALWAYS` (`application.yml:20-23` sets only `deserialization.fail-on-unknown-properties`), so a release-1 response carries `"customerPreference": null` whether or not the contract admits it; declaring it is what keeps that response conformant. 12.1 states the reasoning and why `@JsonInclude(NON_NULL)` was rejected as the alternative. `keptMerchantDiscountCentavos` is deliberately not a component, for the reason 12.1 gives. 12.3 states where each component comes from on each of the write and read paths, and 21 lists the file.

One new exception type, in the same package, because the selector has two failure modes that need opposite HTTP outcomes and must not share a Java type:

```java
/**
 * A customer preference the selection rules forbid: MERCHANT when the merchant option pays more
 * (rule 5 of section 9.5). A lawful refusal of a client's request, not a defect — the client
 * resubmits with BEST or STATUTORY. Declared in release 1 and thrown only from release 2, since
 * release 1 always passes BEST and never reaches rule 5.
 */
public final class UnlawfulDiscountPreferenceException extends RuntimeException {
    private final long merchantPayableCentavos;
    private final long statutoryPayableCentavos;
}
```

Everything else the selector can throw is a programming error and must stay a `500`: the `CANCELLED` precondition below throws `IllegalArgumentException`, and so do `StatutoryDiscountService.requireOrder` and `required(...)`, which already run inside the same method. The caller therefore catches `UnlawfulDiscountPreferenceException` **only** — never `IllegalArgumentException`, which would turn a defect into a `422` naming an amount that was never computed. Sections 10.2, 12.4 and 18 state the translation and its log level.

**`promotionPolicyVersion` is deliberately not a `SelectionInput` component.** The decision is not a function of it: no rule in 9.5 reads it, and both candidates are built by the unmodified `StatutoryDiscountCalculator`, which does not take it either. It is a property of the *snapshot row*, not of the comparison, so it is supplied by the snapshot writer rather than carried through the selector. Section 9.1 states the source per path, and the writers are named there.

Enums, also new:

```java
public enum DiscountSelectionOption { MERCHANT, STATUTORY }

public enum DiscountSelectionReason {
    MERCHANT_LOWER_PAYABLE,
    STATUTORY_LOWER_PAYABLE,
    EQUAL_PAYABLE_STATUTORY_PREFERRED,
    NO_STATUTORY_BENEFIT,
    CLAIM_REJECTED,
    CUSTOMER_SELECTED_STATUTORY,   // release 2 only
    CUSTOMER_SELECTED_MERCHANT     // release 2 only
}

/**
 * Created in release 1, because SelectionInput carries it, RecordedDiscountSelection publishes it and the
 * selector's rules 3 to 5 are written against it from the start. The matching OpenAPI DiscountPreference
 * enum schema is published in release 1 too (12.1). Release 1 always passes BEST and never reaches those
 * rules. Release 2 adds the persisted column, the request field and the two CUSTOMER_SELECTED_* outcomes.
 */
public enum DiscountPreference { BEST, STATUTORY, MERCHANT }
```

There is deliberately **no `CLAIM_CANCELLED` reason**. No path writes a snapshot for a cancelled claim: `cancelPendingClaim` writes none today (10.4), and `decide` is only ever called with `VERIFIED` or `REJECTED`. A reason code that cannot occur would have to be carried forever in a check constraint and an OpenAPI enum, so instead the selector treats `CANCELLED` as a programming error and throws `IllegalArgumentException("a cancelled claim has no selection")`. Verification V14 asserts that no production path produces one. If the claim-appeal follow-on (section 15) ever writes a snapshot on cancellation, it adds the reason then, under a new `selection_version`.

### 8.2 New table: `order_discount_selections`

One row per calculation snapshot of a claimed order, insert-only, in `V23__discount_selection.sql`.

```sql
create table order_discount_selections (
    id                                 uuid primary key,
    restaurant_id                      uuid        not null references restaurants (id),
    order_id                           uuid        not null,
    snapshot_id                        uuid        not null,
    claim_id                           uuid        not null,
    selection_version                  varchar(50) not null,
    selected_option                    varchar(20) not null,
    selection_reason                   varchar(40) not null,
    customer_preference                varchar(20),
    merchant_payable_centavos          bigint      not null,
    statutory_payable_centavos         bigint      not null,
    merchant_discount_forgone_centavos bigint      not null,
    statutory_benefit_forgone_centavos bigint      not null,
    kept_merchant_discount_centavos    bigint      not null,
    excluded_reward_line_count         integer     not null,
    provisional                        boolean     not null,
    created_at                         timestamptz not null,
    constraint order_discount_selections_restaurant_id_id_key unique (restaurant_id, id),
    constraint order_discount_selections_snapshot_key unique (restaurant_id, snapshot_id),
    constraint order_discount_selections_order_fk foreign key (restaurant_id, order_id)
        references orders (restaurant_id, id),
    constraint order_discount_selections_snapshot_fk foreign key (restaurant_id, snapshot_id)
        references calculation_snapshots (restaurant_id, id),
    constraint order_discount_selections_claim_fk foreign key (restaurant_id, claim_id)
        references statutory_claims (restaurant_id, id),
    constraint order_discount_selections_option_valid check (selected_option in ('MERCHANT', 'STATUTORY')),
    constraint order_discount_selections_reason_valid check (selection_reason in (
        'MERCHANT_LOWER_PAYABLE', 'STATUTORY_LOWER_PAYABLE', 'EQUAL_PAYABLE_STATUTORY_PREFERRED',
        'NO_STATUTORY_BENEFIT', 'CLAIM_REJECTED',
        'CUSTOMER_SELECTED_STATUTORY', 'CUSTOMER_SELECTED_MERCHANT')),
    constraint order_discount_selections_preference_valid check (
        customer_preference is null or customer_preference in ('BEST', 'STATUTORY', 'MERCHANT')),
    constraint order_discount_selections_amounts_non_negative check (
        merchant_payable_centavos >= 0 and statutory_payable_centavos >= 0
        and merchant_discount_forgone_centavos >= 0 and statutory_benefit_forgone_centavos >= 0
        and kept_merchant_discount_centavos >= 0 and excluded_reward_line_count >= 0),
    -- The reason must agree with the option it explains.
    constraint order_discount_selections_reason_matches_option check (
        (selection_reason in ('MERCHANT_LOWER_PAYABLE', 'NO_STATUTORY_BENEFIT', 'CLAIM_REJECTED',
                              'CUSTOMER_SELECTED_MERCHANT')
         and selected_option = 'MERCHANT')
        or (selection_reason in ('STATUTORY_LOWER_PAYABLE', 'EQUAL_PAYABLE_STATUTORY_PREFERRED',
                                 'CUSTOMER_SELECTED_STATUTORY')
            and selected_option = 'STATUTORY')),
    -- The approved comparison rules, as arithmetic the database can check.
    constraint order_discount_selections_lower_payable_reasons check (
        (selection_reason <> 'MERCHANT_LOWER_PAYABLE'
            or merchant_payable_centavos < statutory_payable_centavos)
        and (selection_reason <> 'STATUTORY_LOWER_PAYABLE'
            or statutory_payable_centavos < merchant_payable_centavos)
        and (selection_reason <> 'EQUAL_PAYABLE_STATUTORY_PREFERRED'
            or merchant_payable_centavos = statutory_payable_centavos)
        and (selection_reason <> 'CUSTOMER_SELECTED_MERCHANT'
            or merchant_payable_centavos <= statutory_payable_centavos))
);
create index order_discount_selections_order_idx
    on order_discount_selections (restaurant_id, order_id, created_at);
```

Two triggers, in the same migration and in the established style:

- `order_discount_selections_immutable`, a `before update or delete` row trigger raising `integrity_constraint_violation`, backed by a new `refuse_discount_selection_change()` function. A selection is a permanent record.
- `order_discount_selections_agrees_with_snapshot`, a **deferred** `after insert` constraint trigger that reads the referenced snapshot row `s` and claim row `c` (both tenant-scoped) and raises `integrity_constraint_violation` unless **all five** predicates hold. Deferred because the snapshot and the selection are written in one transaction, exactly like `V18`'s reconciliation triggers.

  | Predicate | What it prevents |
  |---|---|
  | the selected option's candidate payable equals `s.payable_centavos` (`new.selected_option = 'MERCHANT'` → `new.merchant_payable_centavos`, else `new.statutory_payable_centavos`) | a writer that stores one candidate and persists the other |
  | `s.claim_id = new.claim_id` | a selection pointing at a snapshot of a different claim |
  | `s.order_id = new.order_id` | a selection whose order disagrees with its snapshot's order |
  | `c.order_id = new.order_id` | a selection whose order disagrees with its claim's order |
  | `s.provisional = new.provisional` | a final selection filed against a provisional snapshot, or the reverse |

  All five read rows the trigger already has to fetch, so this is one predicate list in one function, `enforce_discount_selection_agreement()`.

`selection_version` carries `QUICKDISH_DISCOUNT_SELECTION_1.0`, a new constant beside `StatutoryPolicy.VERSION`, so the selection rule is versioned independently of the arithmetic.

**Who writes `customer_preference`.** It is **null for every release-1 selection**, and from release 2 it is copied from the `statutory_claims.customer_preference` value the writing path has already read — `createPending` from the claim it just inserted, `decide` from the claim row it has locked — so the selection row and the claim can never disagree. `DiscountSelection` (8.1) deliberately carries no preference component: `SelectionInput.preference` is an *input* to the decision, not the source of this column, and routing it back out through the selector's result would create a second value that could drift from the claim. Release 1 therefore writes a literal null here even though the selector was passed `BEST`, which is what makes the staff panel's "Not recorded" (11.3) and the contract description (12.2) true.

### 8.3 Reservation release reason

`V23` also relaxes one `V19` constraint:

```sql
alter table promotion_reservations
    drop constraint promotion_reservations_reason_valid,
    add constraint promotion_reservations_reason_valid check (
        release_reason is null or release_reason in ('EXPIRED', 'SUPERSEDED'));
```

`PromotionReservationService.ReleaseReason` gains `SUPERSEDED` with the Javadoc "the statutory benefit was selected instead, so this campaign's discount was never granted".

### 8.4 Release-2 table change

`V24__discount_preference.sql`:

```sql
alter table statutory_claims
    add column customer_preference varchar(20) not null default 'BEST';

alter table statutory_claims
    add constraint statutory_claims_preference_valid check (
        customer_preference in ('BEST', 'STATUTORY', 'MERCHANT'));
```

The preference belongs to the claim, not to a calculation: it is a statement by the claimant, made once at checkout, and both the checkout snapshot and the later decision read the same value. `enforce_statutory_claim_transition` already forbids changing a terminal claim, and no code path updates this column after insert.

The column is written through the entity, not around it, so **`StatutoryClaim` is modified in release 2** (and only in release 2):

```java
@Column(name = "customer_preference", nullable = false, updatable = false)
@Enumerated(EnumType.STRING)
private DiscountPreference customerPreference;
```

and the factory gains the parameter, placed beside the other claimant-supplied values:

```java
static StatutoryClaim pending(TenantId tenant, UUID id, UUID orderId, StatutoryClaimType claimType,
        DiscountPreference customerPreference, String idType, String maskedReference,
        ClaimEvidenceCipher.SealedEvidence evidence, Instant now)
```

`StatutoryDiscountService.ClaimEvidence` gains a `DiscountPreference preference` component in the same release, so the preference travels with the claim it belongs to and `createPending`'s signature (10.2) does not change again. The database default `'BEST'` exists only so the migration can run against existing rows; after release 2 every insert supplies the value explicitly. The `not null default` plus the entity's `updatable = false` together make "written once at checkout, never changed" true at both layers.

### 8.5 New entity and repository

`OrderDiscountSelection` (JPA entity over the table above, all columns `updatable = false`, implementing `TenantScoped`) and `OrderDiscountSelectionRepository`, both in `ph.quickdish.api.discount` beside `CalculationSnapshot`.

The repository takes the house shape, which is **`Repository`, never `JpaRepository`**:

```java
/** Tenant-scoped access to the insert-only discount selections. */
interface OrderDiscountSelectionRepository extends Repository<OrderDiscountSelection, UUID> {
    OrderDiscountSelection saveAndFlush(OrderDiscountSelection selection);
    Optional<OrderDiscountSelection> findByRestaurantIdAndSnapshotId(UUID restaurantId, UUID snapshotId);
    Optional<OrderDiscountSelection> findFirstByRestaurantIdAndOrderIdOrderByCreatedAtDesc(
            UUID restaurantId, UUID orderId);
}
```

Package-private like its seven neighbours in the `discount` and `promotion` packages, every query declared explicitly, and **no `delete` method**. This is not a style preference: `ModuleBoundaryTest.repositoriesDoNotInheritUnscopedCrudMethods` forbids any `Repository` assignable to `CrudRepository` or `PagingAndSortingRepository` "because inherited findById/findAll/deleteById bypass the restaurant_id filter", and `JpaRepository` is assignable to both, so a `JpaRepository` here fails that `@ArchTest` and with it V15 and the V27 release gate. `CalculationSnapshotRepository` is the closest model — same base interface, same `saveAndFlush`, same package. The second architecture rule is satisfied too: `repositoryQueriesAreExplicitlyTenantScoped` requires every declared method name to contain `RestaurantId` or `InCurrentTenant`, exempting only `save`, `saveAndFlush` and `RestaurantRepository`, so both finder names above pass and `saveAndFlush` is exempt by name.

### 8.6 Entity and version changes

- `CalculationSnapshot.CALCULATION_VERSION` becomes `QUICKDISH_CALCULATION_3.0`, and its Javadoc is replaced in the same edit. It reads "Version 2.0 adds the merchant promotion layer that runs before the statutory rules" today, which describes the stacked pipeline this design abolishes; it becomes "Version 3.0 makes the merchant and statutory benefits alternatives on the same eligible amount, selected by `BestEligibleDiscountSelector`", matching the contract description change in 12.1 word for word, so the two copies of that statement cannot drift. Every new snapshot carries 3.0, including the no-claim path, because the version names the deployed calculation policy rather than the shape of one order. The amounts a no-claim order produces are unchanged and the V2 regression asserts the amounts; only version-string assertions in fixtures move.
- `StatutoryCalculation`, `StatutoryCalculationInput`, `StatutoryDiscountCalculator`, `MerchantAdjustment`, `ClaimEvidenceCipher` and `StatutoryPolicy` are **not** modified, in either release. The statutory arithmetic that is already correct, tested and documented stays exactly as it is.
- `StatutoryClaim` is **not** modified in release 1. It **is** modified in release 2, for the preference field and factory parameter of 8.4 only; nothing about its lifecycle, its evidence or its transition guard changes.

---

## 9. Calculation and candidate identities

### 9.1 Facts the candidates are derived from

Both candidates are a pure function of immutable rows. `StatutoryDiscountService` reads them with two tenant-scoped `JdbcClient` queries. On the checkout path these rows were written moments earlier in the same transaction through JPA, so `StatutoryDiscountService` is given an injected `EntityManager` and calls `flush()` before the first read; `PromotionApplicationService.record` already flushes the applications, and the explicit flush covers the lines and the adjustments.

`EntityManager` is injected into `StatutoryDiscountService` for this flush and nothing else. It is the **first use of `EntityManager` in `services/api/src/main/java`**, which is deliberate rather than accidental: the house idiom is a repository-declared `saveAndFlush`, and it cannot serve here because the rows that still need flushing are written through other features' repositories — `PromotionApplicationService.record` calls `adjustments.save(...)` and `CheckoutService.storeSnapshots` calls `items.save(...)`, and `ModuleBoundaryTest` forbids the `discount` feature from touching either repository. The shared persistence context is the only thing both sides have in common, so it is what the flush has to go through. Section 21 lists the new constructor dependency.

Lines:

```sql
select i.position,
       i.line_total_centavos,
       i.merchant_discount_centavos,
       i.tax_treatment,
       i.statutory_discount_eligible,
       i.source,
       i.bundle_instance_id
  from order_items i
 where i.restaurant_id = :tenant and i.order_id = :orderId
 order by i.position
```

Per-application, per-line adjustment footprints:

```sql
select a.id              as application_id,
       a.promotion_type  as promotion_type,
       a.discount_centavos as application_discount_centavos,
       i.position        as line_position,
       sum(d.discount_centavos) as discount_centavos
  from order_promotion_adjustments d
  join order_promotion_applications a
    on a.restaurant_id = d.restaurant_id and a.order_id = d.order_id and a.id = d.application_id
  join order_items i
    on i.restaurant_id = d.restaurant_id and i.order_id = d.order_id and i.id = d.order_item_id
 where d.restaurant_id = :tenant and d.order_id = :orderId
 group by a.id, a.promotion_type, a.discount_centavos, i.position
 order by a.id, i.position
```

Both queries are bounded by the per-order limits of 50 lines and 10 bundles, so no pagination or index work beyond the existing `order_promotion_adjustments_order_idx` is needed.

`a.promotion_type` comes back as text, so the reader maps it with `PromotionType.valueOf(row.getString("promotion_type"))` — the nested `PromotionDefinition.PromotionType` named in 8.1 — before building each `SelectionApplication`. `V18`, `V20` and `V21` leave `order_promotion_applications_type_valid` admitting exactly the five enum names, so the conversion cannot fail on a stored row.

**The promotion policy version is supplied per path, by the snapshot writer, not by the selector.** `V18`'s `calculation_snapshots_merchant_discount_names_its_policy check (merchant_discount_centavos = 0 or promotion_policy_version is not null)` and `MerchantAdjustment`'s own compact constructor both refuse a positive merchant discount with a null policy version, so every snapshot this design writes with a non-zero merchant discount — including every statutory candidate with a positive `M_K`, which is the E3, E6 and E7 shape — must name one. There are exactly two writers and they read it from different places, because at checkout the order has no snapshot yet:

| Writer | Source of `promotion_policy_version` |
|---|---|
| `createPending` at checkout (10.2) | `PromotionPolicy.VERSION`, that is `QUICKDISH_PROMOTION_1.0`, when the order has at least one `order_promotion_applications` row, and null when it has none. This is the same string `applied.policyVersion()` carries today; it is read from the constant because 10.2 removes the `MerchantAdjustment` parameter that used to carry it, and because `order_promotion_applications` has no policy-version column of its own. The "has at least one application" test needs no extra query: it is `!input.applications().isEmpty()` on the `SelectionInput` the writer already built, and that list is non-empty exactly when the order has an application, because `order_promotion_applications_discount_positive` plus the reconciliation trigger of C3 guarantee every application has at least one adjustment row for the footprint query above to return. |
| `decide` at a claim decision (10.3) | the order's current snapshot, `calculation_snapshots.promotion_policy_version` joined through `orders.current_calculation_snapshot_id`, which is how `storedMerchantAdjustment` reads it today. The replacement for that method keeps this single read and drops its merchant-amount column, because the amount is now derived. |

Reading it from the provisional snapshot at the decision rather than from the constant again is deliberate: the version frozen at checkout is then the version the final snapshot names, so a deployment that bumped `PromotionPolicy.VERSION` between a diner's checkout and an ADMIN's review cannot retroactively relabel which promotion rules priced the order. Verification V26 asserts both halves of this on one order.

### 9.2 Classification

Let line `i` have catalog gross `g_i` and stored merchant discount `m_i`, and let `adj(a, i)` be what application `a` took off line `i`.

Classification runs in this order, because each step depends on the one before it.

1. An application is **comparable** when its `promotion_type` is `PERCENTAGE` or `FIXED_AMOUNT`, and **retained** when it is `BUY_X_GET_Y`, `FREE_ITEM` or `BUNDLE`. A retained application is never superseded (C9, C10, rule 6.5).
2. `r_i = Σ over retained applications of adj(a, i)`.
3. A line is **promotion-locked** when `r_i > 0`, or its source is `PROMOTION_REWARD`, or it belongs to a bundle instance. Note that promotion-locked is a property of *retained* discounts only; a comparable application landing on a line never locks it.
4. The **candidate eligible set** `E` is the lines where `statutoryDiscountEligible(i) AND NOT promotionLocked(i)`. This is exactly the set of lines the statutory candidate can grant a benefit on, and exactly the predicate 9.4 feeds to the calculator.
5. **`eligibleFootprint(a) = Σ over the lines i in E of adj(a, i)`** — over the candidate eligible set, not over the raw `statutory_discount_eligible` flag. A comparable application whose adjustments land only on non-eligible lines, only on promotion-locked lines, or on any mix of the two therefore has a footprint of zero and is **kept** in the statutory candidate, because it competes with nothing the statutory benefit would grant.
6. The **dropped** set `D` is the comparable applications with `eligibleFootprint(a) > 0`. Every other application is **kept**.
7. `k_i = Σ over kept comparable applications of adj(a, i)`. By construction `k_i = 0` for every line `i` in `E` — which is the only property the candidate identity in 9.4 depends on. `k_i` **may be positive** on a line that carries the `statutory_discount_eligible` flag but is promotion-locked, and that is intended.
8. `excluded_reward_line_count` counts the promotion-locked lines that carry the `statutory_discount_eligible` flag — that is, the eligible lines the statutory candidate cannot reach because a retained campaign priced them. Despite the name it is **not** limited to added reward lines: it also counts a line inside a bundle instance (E7) and an ordinary purchased line that a `BUY_X_GET_Y` campaign discounted on its own units (E5, reachable because `applyBuyXGetY` calls `discountCartUnits` when the cart already holds the reward product). No promotion type is recorded per locked line, which is why the customer copy in 11.1 is type-neutral.

**Why over `E` and not over the raw flag.** The distinction is reachable, not theoretical: `PromotionEngine.bundleBlocked` returns `false` when a bundle's campaign and another campaign are both `COMPATIBLE`, and `componentEligible` excludes only reward-generated components, so a `PERCENTAGE` or `FIXED_AMOUNT` campaign can legitimately put adjustments on a bundle line — a line step 3 classifies as promotion-locked. Reading the footprint over the raw flag would drop that application even though the statutory candidate grants nothing on the line it touched, so the diner would forfeit a discount that cost them no statutory benefit, and both the payable and the permanent `statutory_payable_centavos` record would be worse for no compliance gain. Worked example E7 prices the difference. The per-eligible-line exclusivity of rule 6.1 is a rule about *competition*, and a discount on a line the statutory benefit cannot reach does not compete.

### 9.3 The merchant candidate

Fed to `StatutoryDiscountCalculator` with `claimType = null` and each line at `g_i − m_i`, then lifted with `withMerchantDiscount(Σ m_i)`. This is byte-for-byte the calculation a rejected claim or a no-claim order produces today:

```
gross               = Σ g_i
merchantDiscount    = Σ m_i                      (every application kept)
postPromotionGross  = gross − merchantDiscount
eligibleGross = eligibleBase = vatExempt = discount = 0
nonEligible         = postPromotionGross
payable             = gross − merchantDiscount
```

### 9.4 The statutory candidate

Fed to `StatutoryDiscountCalculator` with the claim's type and, for each line:

| Line property | Value in the statutory candidate |
|---|---|
| amount | `g_i − r_i − k_i` (keeps retained and kept discounts, forgoes dropped ones) |
| `taxTreatment` | unchanged |
| `statutoryDiscountEligible` | `true` exactly for the lines in the candidate eligible set `E` of 9.2 |

then lifted with `withMerchantDiscount(M_K)` where `M_K = Σ (r_i + k_i)`. Because a line in `E` has `r_i = 0` (it is not promotion-locked) and `k_i = 0` (step 7 of 9.2), its amount is its full catalog gross — which is exactly TAX-04: the 20% is taken from the VAT-exclusive base of the undiscounted eligible amount. Every centavo of `M_K` therefore sits on a line outside `E`.

```
gross               = Σ g_i
merchantDiscount    = M_K
postPromotionGross  = gross − M_K
eligibleGross       = Σ g_i over the lines in E
eligibleBase        = aggregate-then-round VAT-exclusive base of those lines
vatExempt           = eligible VATABLE gross − its base
discount            = 20% of eligibleBase
nonEligible         = postPromotionGross − eligibleGross
payable             = gross − M_K − vatExempt − discount
```

Every `V15`/`V18` check constraint holds by construction: `M_K ≤ Σ m_i ≤ gross`; `eligibleGross ≤ postPromotionGross` because every centavo of `M_K` sits on a line outside `E` while the lines in `E` contribute their full gross to both sides, so `postPromotionGross − eligibleGross = Σ over lines outside E of (g_i − r_i − k_i) ≥ 0`; `nonEligible` is defined as that difference; and the payable identity is the calculator's own. The snapshot carries a `promotion_policy_version` whenever the order has any application at all, so the policy that produced the candidates is named even when `M_K` is zero; the value comes from the snapshot writer of its path, as the table in 9.1 states, and not from the selector.

### 9.5 The decision procedure

Evaluated in order; the first matching rule decides. `statutoryBenefit = statutoryCandidate.vatExemptCentavos + statutoryCandidate.discountCentavos`.

A precondition precedes all of them: a `CANCELLED` claim status is a programming error and throws `IllegalArgumentException("a cancelled claim has no selection")`, which no caller catches, so it surfaces as a `500` (8.1, N3 rationale). This is why rule 5's refusal has its own type: it is the one selector failure that is a lawful answer to a client rather than a defect, and it is the only one translated to a `422`.  The selector is only ever called with `PENDING`, `VERIFIED` or `REJECTED`.

| # | Condition | Selected | Reason |
|---|---|---|---|
| 1 | claim status is `REJECTED` | MERCHANT | `CLAIM_REJECTED` |
| 2 | `statutoryBenefit = 0` | MERCHANT | `NO_STATUTORY_BENEFIT` |
| 3 | preference is `STATUTORY` | STATUTORY | `CUSTOMER_SELECTED_STATUTORY` |
| 4 | preference is `MERCHANT` and `merchantPayable ≤ statutoryPayable` | MERCHANT | `CUSTOMER_SELECTED_MERCHANT` |
| 5 | preference is `MERCHANT` and `merchantPayable > statutoryPayable` | — | refused: `UnlawfulDiscountPreferenceException` from the selector, surfaced as `422` by the caller (8.1, 10.2, 12.4) |
| 6 | `merchantPayable < statutoryPayable` | MERCHANT | `MERCHANT_LOWER_PAYABLE` |
| 7 | `statutoryPayable < merchantPayable` | STATUTORY | `STATUTORY_LOWER_PAYABLE` |
| 8 | equal | STATUTORY | `EQUAL_PAYABLE_STATUTORY_PREFERRED` |

Rules 3–5 never fire in release 1, which always passes `BEST`. Rule 2 precedes the comparison deliberately: when the statutory option would grant nothing (no eligible line, or every eligible line promotion-locked), selecting it would record a statutory outcome that gave the diner nothing while forgoing a real merchant discount. `NO_STATUTORY_BENEFIT` is the truthful record and it keeps the campaign's capacity intact.

`merchantDiscountForgoneCentavos` is `Σ over D of application discount` when STATUTORY is selected, else 0. `statutoryBenefitForgoneCentavos` is `statutoryBenefit` when MERCHANT is selected, else 0. `keptMerchantDiscountCentavos` is `M_K`.

### 9.6 Worked examples

All amounts in centavos; `₱1,000.00` is `100000`. The VAT multiplier is 1.12 and the rate 20%, computed at intermediate scale 6, aggregated, then rounded HALF_UP to whole centavos, exactly as today.

**E1 — merchant wins.** One eligible VATABLE line `g = 100000`, a 30% automatic campaign, `m = 30000`, verified senior claim.

| | merchant candidate | statutory candidate |
|---|---:|---:|
| gross | 100000 | 100000 |
| merchant discount | 30000 | 0 |
| VAT exemption | 0 | 10714 |
| statutory discount | 0 | 17857 |
| **payable** | **70000** | **71429** |

Selected MERCHANT, `MERCHANT_LOWER_PAYABLE`, `statutoryBenefitForgone = 28571`. Nothing is released; the campaign redeems on payment. Today's code charges 50000 for this order, which is the non-compliance this design removes.

**E2 — statutory wins.** Same line, a 10% campaign, `m = 10000`. Merchant payable 90000, statutory payable 71429. Selected STATUTORY, `STATUTORY_LOWER_PAYABLE`, `merchantDiscountForgone = 10000`; the application's reservation is released with `SUPERSEDED` when the claim is verified.

**E3 — per-line exclusivity.** Eligible VATABLE food line `g = 100000`; non-eligible VATABLE line `g = 50000` carrying a `FIXED_AMOUNT` campaign whose whole 5000 lands on it. That application's eligible footprint is 0, so it is kept in both candidates. Merchant payable 145000; statutory payable `150000 − 5000 − 10714 − 17857 = 116429`. Selected STATUTORY: the diner keeps the non-eligible-line deal *and* receives the statutory benefit on the food. Nothing is released.

**E4 — free-item carve-out, statutory still applies.** Eligible purchased line `g = 100000`; a `FREE_ITEM` campaign adds an eligible reward line `g = 20000` with a 20000 adjustment. The reward line is promotion-locked, so it is excluded from the eligible set and contributes 0. Merchant payable 100000; statutory payable `120000 − 20000 − 10714 − 17857 = 71429`. Selected STATUTORY, `excludedRewardLineCount = 1`, nothing superseded: the free item stays free and its capacity redeems.

**E5 — partial reward leaves no eligible amount.** One eligible VATABLE line `g = 100000` carrying a `BUY_X_GET_Y` adjustment of 25000 on its own units. The line is promotion-locked, so the eligible set is empty and `statutoryBenefit = 0`. Rule 2 fires: MERCHANT, `NO_STATUTORY_BENEFIT`, payable 75000, `excludedRewardLineCount = 1`. The diner keeps the BOGO and receives no statutory benefit, which is the approved release-1 carve-out and the tension recorded as U4 in section 16. The UI must say so plainly (section 11.1).

**E6 — mixed application forgone whole.** One `PERCENTAGE` campaign discounts both an eligible line (4000) and a non-eligible line (1000). Its eligible footprint is positive, so it is dropped whole in the statutory candidate: the statutory candidate's `M_K` excludes the 1000 as well. The comparison therefore prices the whole loss, and the lowest-payable rule still protects the diner.

**E7 — a comparable application on a promotion-locked eligible line is kept.** This is the case the footprint predicate of 9.2 step 5 decides, and it is reachable in the current engine (see the rationale in 9.2). Two statutory-eligible VATABLE lines: line A `g = 100000` with no adjustment, and line B `g = 50000` inside a bundle instance, carrying a `BUNDLE` adjustment of 10000 plus a `COMPATIBLE` `PERCENTAGE` application P contributing 5000 on B only.

B is promotion-locked by the bundle, so `E = {A}`. P's footprint over `E` is zero, so P is **kept**: `M_K = r_B + k_B = 10000 + 5000 = 15000`.

| | merchant candidate | statutory candidate |
|---|---:|---:|
| gross | 150000 | 150000 |
| merchant discount | 15000 | 15000 (`M_K`) |
| eligible gross | 0 | 100000 (line A) |
| eligible base | 0 | 89286 |
| VAT exemption | 0 | 10714 |
| statutory discount | 0 | 17857 |
| **payable** | **135000** | **106429** |

Selected STATUTORY, `STATUTORY_LOWER_PAYABLE`, `merchantDiscountForgone = 0`, `excludedRewardLineCount = 1`, nothing released. Had the footprint been read over the raw `statutory_discount_eligible` flag instead, P would have been dropped, `M_K` would be 10000 and the statutory payable 111429 — ₱50 more for the diner, permanently recorded, in exchange for no compliance gain, because the statutory benefit never touched line B. In configurations where the benefit on the unlocked lines is small and the locked-line discount is large, the two readings select *different options*, not merely different amounts, which is why the predicate is stated rather than left to the implementer.

### 9.7 Stability invariant

The candidates are a pure function of immutable rows plus the claim type. Between checkout and the ADMIN decision, the only input that can change is the claim status. Therefore the provisional selection written at checkout and the final selection written at the decision are identical whenever the claim is verified, and differ only by rule 1 when it is not. This is what makes it safe to validate a release-2 customer preference once, at checkout, and never have to refuse it later.

### 9.8 The quote adapter (release 2)

A quote has no order, so it has no `order_items`, no `order_promotion_applications` and no adjustment rows — yet the release-2 comparison must use the same selector, or the recommendation shown before checkout could differ from the selection made at checkout. The adapter is therefore the **only** sanctioned second way to build a `SelectionInput`, it is explicitly advisory, and it persists nothing (7.7 scope paragraph).

```java
/**
 * Builds the selector's input from the promotion engine's in-memory output, for an advisory pre-checkout
 * comparison. The application ids are synthetic and live only for this call: nothing is stored, so no
 * identifier escapes the request. Never used on a path that writes a selection row.
 */
public static SelectionInput fromEvaluation(PromotionContext context, PromotionEvaluation evaluation,
        StatutoryClaimType intent)
```

A static factory on `SelectionInput`, in the same package, so the mapping lives beside the record it builds. It is `public` because its only caller, `PromotionQueryService`, is in `ph.quickdish.api.promotion` while `SelectionInput` is in `ph.quickdish.api.discount`; package-private would not compile. `SelectionInput` itself is already `public` (8.1) and both parameter types are public records, so `public` on the method publishes nothing that is not public already. The two stored-row paths of 9.1, `createPending` and `decide` on `StatutoryDiscountService`, build their `SelectionInput` from inside the `discount` package and would not have needed it. **The two promotion inputs are the argument and the result of one `PromotionEngine.evaluate(context, candidates)` call**, which is both the only pair the quote path actually holds and what makes the single-evaluation rule below structural rather than a convention a caller has to remember.

**Why not `OrderBundles` and `OrderPromotions`.** Those two records are produced by `PromotionApplicationService.bundleCart(...)` and its `evaluate(...)`, and `PromotionQueryService.quote` calls neither. It does its own assembly (`PromotionQueryService:153-166`): it builds a package-private `PromotionQueryService.BundleLines`, prices a `CheckoutItems` into a `PricedOrder`, constructs a `PromotionContext` from `priced.lines()` and `bundles.instances()`, and calls `engine.evaluate(context, candidates)`. So the three things it holds are a `PricedOrder`, a `BundleLines` and a `PromotionEvaluation`. Synthesising an `OrderPromotions` there would mean duplicating `PromotionApplicationService`'s `private static lineDiscounts(int, PromotionEvaluation)` sizing fold, which is the second input path 7.7 exists to forbid; re-routing `quote` through `PromotionApplicationService` instead would close a bean cycle Spring Boot refuses to start (12.3). The adapter therefore takes what `quote` has.

**What each input supplies**, component by component, and why no one of them stands in for another:

- `context.lines()` is the `List<PricedLine>` of the priced cart: the diner's own lines followed by the lines their bundles add, in stored-position order. In `PromotionQueryService.quote` this list **is** `priced.lines()`, the `PricedOrder` the context was built from, so no separate `PricedOrder` parameter is needed and there is no second cart that could disagree with the one the evaluation ran against.
- `context.bundles()` is the `List<BundleInstance>` the diner filled, each naming the positions in `context.lines()` it owns. `PromotionContext` is the only input that carries them: `OrderPromotions` has ten components and no `bundles` accessor, and `PromotionEvaluation` carries no bundle instances either, so a bundle source always has to come from somewhere else.
- `context.rewardProducts()` is the `Map<UUID, OrderableProduct>` the candidate campaigns' reward products were read from. It is the only source of a reward line's `taxTreatment` and `statutoryDiscountEligible` on this path, because the quote never builds a `PricedLine` for a reward line — see the boundary below.
- `evaluation` supplies `appliedPromotions()`, `componentAdjustments()` and `rewardLines()`. Nothing else is read from it.

This widens the `discount` package's cross-package imports beyond the single enum of 8.1, to `PromotionContext` with its nested `BundleInstance`, `PromotionEvaluation` with its nested `AppliedPromotion`, `ComponentAdjustment` and `RewardLine`, and `ph.quickdish.api.catalog.OrderableProduct`. All are plain DTO records: none is annotated `@Entity` and none is assignable to `Repository`, so `featuresDoNotUseEachOthersEntitiesOrRepositories` permits every one of them for exactly the reason 8.1 gives for `PromotionDefinition.PromotionType`.

**The line boundary, stated once.** The combined list the selector sees has `context.lines().size() + evaluation.rewardLines().size()` entries — the same count `PromotionApplicationService` sizes `lineDiscountCentavos` to at checkout — and the adapter emits one `SelectionLine` per entry, in two consecutive ranges with no gap between them:

| Positions | Lines | Source |
|---|---|---|
| `0` to `context.lines().size() - 1` | the diner's own lines and the lines their bundles added | `context.lines()`, each a `PricedLine` |
| `context.lines().size()` to `context.lines().size() + evaluation.rewardLines().size() - 1` | the lines an item reward added | `evaluation.rewardLines()`, each a `RewardLine`, read together with `context.rewardProducts().get(reward.productId())` |

`PromotionEngine` assigns a reward line `linePosition = cartLineCount + rewardLines.size()` as it appends it, where `cartLineCount` is `context.lines().size()`, so `RewardLine.linePosition()` already equals the position the adapter would otherwise compute. The adapter uses that field rather than recomputing it, which is what makes the boundary and the positions agree by construction instead of by arithmetic that could drift.

**The two ranges carry different record types, so the per-line mapping is stated per range.**

| Selector field | First range, from a `PricedLine` | Second range, from a `RewardLine` |
|---|---|---|
| `SelectionLine.position` | the index in `context.lines()` | `reward.linePosition()` |
| `lineTotalCentavos` | the `PricedLine`'s `lineTotalCentavos()` | `reward.grossCentavos()`, that is `unitPriceCentavos` times `quantity` — the same catalog gross `PromotionApplicationService.rewardLines(...)` puts on the `PricedLine` it builds for this line at checkout |
| `merchantDiscountCentavos` | `discountByLine.getOrDefault(position, 0L)` | the same lookup; a fully free reward line's own adjustment is in that fold |
| `taxTreatment`, `statutoryDiscountEligible` | the `PricedLine`'s own values, which `OrderPricingService` already resolved per product | the reward product's own values, which is where `PromotionApplicationService.rewardLines(...)` reads them from at checkout |
| `promotionRewardLine` | `false` | `true` — the same provenance `source = 'PROMOTION_REWARD'` records at checkout |
| `bundleLine` | `context.bundles().stream().anyMatch(b -> b.linePositions().contains(position))`, which is the body of the existing `OrderBundles.bundleOf(int)` | `false`. A reward line is never inside a bundle, so this is false for the whole second range by construction |

`discountByLine` is one `Map<Integer, Long>` the adapter folds from `evaluation.componentAdjustments()`, summing `discountCentavos()` per `linePosition()`. That is the same fold `PromotionApplicationService.lineDiscounts(...)` performs at checkout and the same one `PromotionQueryService.view(...)` already performs for the quote's own line views, so the adapter introduces no new arithmetic, only a third caller of one existing shape. A reward product missing from `context.rewardProducts()` cannot occur, because `PromotionEngine` only appends a reward line for a product it resolved from that same map; were it ever absent, it is the same programming error `PromotionApplicationService.rewardLines(...)` raises, and the adapter raises the identical `IllegalStateException`.

The remaining components do not depend on the range:

| Selector field | Built from |
|---|---|
| `SelectionApplication` | one per `evaluation.appliedPromotions()` entry, carrying that `AppliedPromotion`'s `type()` and `discountCentavos()`, keyed by a synthetic `UUID.randomUUID()` generated inside this call and held in a `Map<UUID, UUID>` from promotion id to synthetic application id |
| `SelectionAdjustment` | one per `evaluation.componentAdjustments()` entry, that is per `ComponentAdjustment`, with `linePosition()` and `discountCentavos()` as they stand, and the application id looked up by **`ComponentAdjustment.promotionId()`** in that map |
| `claimStatus` | `PENDING` — a quote can only ever model an unverified claim |
| `preference` | `BEST`; the quote shows what each option is worth, it does not pre-commit a choice |

**Where the comparison is wired in.** The `/quote` response is assembled by `PromotionQueryService.quote`, which holds both the `PromotionContext` and the `PromotionEvaluation` the adapter takes, so the read-only comparison method of 12.3 is a method on **`PromotionQueryService` itself** — not on `PromotionApplicationService`, which injects `PromotionQueryService` and therefore cannot be called back from it without closing a bean cycle Spring Boot refuses to start. 12.3 states that reason and names the dependency `PromotionQueryService` gains. One rule binds the wiring: the context and the evaluation handed to the adapter must come from **one** `engine.evaluate` call, because a comparison assembled from two evaluations could recommend an option the cart no longer supports. The two-parameter signature makes that rule hard to break, since the only pair a caller naturally holds is the one it just passed in and got back — and `quote` performs exactly one evaluation.

**`promotionId` is the adjustment-to-application link, on both paths.** `ComponentAdjustment` carries no application id — applications do not exist until checkout stores them — so the only field that joins an adjustment to the promotion that produced it is `ComponentAdjustment.promotionId()`, matched against `AppliedPromotion.promotionId()`. That is precisely the `Map<UUID, UUID>` keyed by promotion id that `PromotionApplicationService.record` already builds at checkout, where the value is the stored `order_promotion_applications.id` instead of a synthetic one. One `AppliedPromotion` per promotion per evaluation, so the map is injective and an adjustment whose promotion id is absent is the same programming error `record` already raises.

Three properties the implementer may rely on. First, the adapter cannot produce a different *classification* from the checkout reader, because both derive `promotionRewardLine` and `bundleLine` from the same engine output — at checkout through the `source` and `bundle_instance_id` columns that output wrote, here from the cart-line boundary and the bundle instances directly. Second, the line list and the reward test agree by construction, because `RewardLine.linePosition()` is the position the engine itself assigned and the boundary is stated against the same two counts, so there is no second derivation that could disagree with the list it indexes; that is what makes the parity property above testable rather than aspirational. Third, nothing the adapter builds reaches the database: rule 5 of 9.5 re-validates a `MERCHANT` preference against the stored rows at checkout, so a stale or manipulated quote cannot make an unlawful selection storable.

---

## 10. Lifecycle and reservation behaviour

### 10.1 Checkout, no claim

Unchanged. `CheckoutService.start` prices, evaluates, stores lines, applications, adjustments and reservations, and calls `discounts.createRegularCalculation(...)`, which runs the calculator with a null claim type. No candidate is computed, no selection row is written, no capacity moves. The only difference on disk is `calculation_version = 'QUICKDISH_CALCULATION_3.0'`.

### 10.2 Checkout with a claim

1. Everything up to and including `promotions.record(...)` is unchanged, so capacity is still reserved before any payment provider is reachable and an exhausted campaign still refuses the whole checkout with `409`.
2. `discounts.createPending(...)` flushes, reads the facts of section 9.1, runs the selector with the claim's preference (`BEST` in release 1), and writes **one provisional snapshot** for the selected candidate — `provisional = true`, `claim_status = PENDING` — plus **one provisional selection row** with `provisional = true`.
3. **No capacity moves.** A dropped application stays `RESERVED` while the claim is pending, because a rejection must be able to fall back to it (rule 6.6).
4. `PendingCheckout` is returned as today. `CheckoutState` is `AWAITING_VERIFICATION`, no PayMongo session is created (C7), and the customer sees the provisional breakdown with the selection explained.

**Signatures.** `StatutoryDiscountService` has two `createPending` overloads today: a four-argument one (`tenant, orderId, evidence, priced`) with six call sites in `StatutoryDiscountPersistenceIT`, and a five-argument one that adds `MerchantAdjustment merchant`, called once from `CheckoutService.start`. **Both are removed** and replaced by a single method:

```java
/**
 * The provisional calculation and selection of a claimed order, derived entirely from the rows checkout has
 * just written. Flushes first, so the lines, applications and adjustments of this transaction are visible to
 * the projections of 9.1.
 */
@Transactional
public PendingClaim createPending(TenantId tenant, UUID orderId, ClaimEvidence evidence)
```

`PricedOrder` is dropped from the claim path: under 7.7 every candidate comes from stored rows, so a passed-in priced order would be a second, unchecked source of the same facts. `MerchantAdjustment` is dropped for the same reason — the merchant layer is now derived, and `M_K` is not expressible as the single pre-deducted total that record carries. The one thing that record also carried, the promotion policy version, is replaced by the per-path source of 9.1: at checkout `createPending` names `PromotionPolicy.VERSION` when the order has any application and null when it has none. The **regular** path keeps `PricedOrder`: `createRegularCalculation(tenant, orderId, priced, merchant)` and `createRegularSnapshot(...)` are unchanged in signature and behaviour, because a no-claim order computes no candidates (10.1, goal 5).

The six `StatutoryDiscountPersistenceIT` call sites move to the new three-argument form. Each of them currently supplies a `PricedOrder` to drive the arithmetic, so each must instead have its order's lines already persisted before calling — which is what the production path does and what makes those tests exercise the real reader. `CheckoutService.start`'s single call loses its two trailing arguments; the `MerchantAdjustment merchant` local it builds for the claim branch is still needed by the regular branch and stays.

`decide`'s private signature is unchanged — `private ClaimView decide(TenantId tenant, UUID claimId, long expectedVersion, UUID actor, StatutoryClaimStatus target, String reason)`. The preference is **not** a parameter: it is read from the claim row the method has already locked, which is the only value that can be authoritative (8.4). In release 1 there is no column to read and the selector is passed `DiscountPreference.BEST`.

**Where the refusal is translated (release 2).** `CheckoutService.start` wraps its `discounts.createPending(...)` call in `catch (UnlawfulDiscountPreferenceException e)` and rethrows `new ApiProblemException(HttpStatus.UNPROCESSABLE_ENTITY, ...)` with a detail naming the statutory payable the exception carries. It catches that type and nothing wider: every other exception from the selector or the readers propagates, the checkout transaction rolls back, and the global handler answers `500`. `decide` needs no such catch at all — by the stability invariant of 9.7 a preference that passed validation at checkout still passes at the decision, since the only input that changed is the claim status, and rules 1 and 2 both precede rule 5. A refusal at a decision would therefore be a defect, and a `500` is the right answer to it.

### 10.3 Claim decision

`StatutoryDiscountService.decide` keeps its shape — row lock, optimistic version check, terminal-status guard — and changes what it computes:

1. Read the facts of section 9.1 (the same reader as checkout).
2. Run the selector with the target claim status (`VERIFIED` or `REJECTED`) and the claim's recorded preference.
3. Write the final snapshot (`provisional = false`) for the selected candidate and the final selection row.
4. `pointOrderAt(...)` as today, which refuses if the order is already frozen.
5. If and only if the final selection is `STATUTORY` and `supersededApplicationIds` is non-empty, call the new `reservations.releaseApplications(tenant, orderId, supersededApplicationIds, ReleaseReason.SUPERSEDED, now)` in the same transaction.

Capacity moves only on a **final** selection. A provisional statutory selection releases nothing, so a later rejection can still grant the merchant promotion in full.

`storedMerchantAdjustment` and `storedInput` are replaced by the two readers plus the selector. The comment that today reads "a decision only grants or removes the statutory benefit" is replaced by one stating that a decision selects between two candidates and may supersede a merchant application.

### 10.4 Claim cancelled by the expiry sweep

Unchanged, and worth stating because it bounds the design. When a promoted, claimed order's 30-minute hold lapses, `PromotionReservationExpiryJob` leases it and `PaymentExpiryService.expireUnpaidCheckout` finds no payment row (none can exist while the claim is `PENDING`), so it closes the checkout: the payment is `EXPIRED` where one exists, the order becomes `PAYMENT_FAILED`, and the pending claim is `CANCELLED`. All live holds are then released with `EXPIRED`. No new snapshot is written on this path today and none is written now, so the provisional selection row remains the only record of the comparison and the order is unpayable.

**Known limitation, pre-existing and not introduced here:** a promoted order carrying a claim must be reviewed within the 30-minute hold or it is cancelled. Release 1 does not change that; the runbook must state it, and lengthening the hold or decoupling claim review from the hold belongs to a follow-on.

### 10.5 Redemption must skip superseded holds

`PromotionReservationService.redeem` currently revives a `RELEASED` hold when a payment arrives after a release, logging a warning, because the capacity was really used. That is correct for an `EXPIRED` release and wrong for a `SUPERSEDED` one: a superseded campaign's discount was never granted, so counting it would overstate redemptions, consume budget and pollute campaign analytics.

`redeem` therefore reads `release_reason` with the hold and skips any hold whose state is `RELEASED` with reason `SUPERSEDED`, logging at DEBUG. The existing `EXPIRED` revival path and its WARN are untouched. The `V19` state guard already permits `RELEASED → REDEEMED`, so nothing in the database changes; the restriction is in the service, where the reason is known.

**The projection must grow two columns.** `heldBy` selects `id, promotion_id, state, holds_capacity, redemptions, discount_centavos` and the private `Held` record carries exactly those, so neither the `SUPERSEDED` skip nor the per-application filter of 10.6 can be written against it as it stands. Both the query's select list and the record gain `application_id` and `release_reason`:

```java
private record Held(UUID id, UUID promotionId, UUID applicationId, State state, boolean holdsCapacity,
        long redemptions, long discountCentavos, ReleaseReason releaseReason) {
}
```

`release_reason` is nullable, so it is read through the existing `nullableLong`-style null handling (`row.getString` then `ReleaseReason.valueOf` only when non-null). The `order by promotion_id` clause is unchanged, which is what keeps the lock order identical for every caller.

`ZeroPayOrderRelease.confirm` calls the same `redeem`, so it inherits the fix. Its guard still requires `merchant_discount_centavos > 0` on the frozen snapshot, and that remains the only route to a zero payable: the statutory benefit can reduce an eligible amount by at most `1 − 0.8/1.12 ≈ 28.6%`, so a statutory-wins order can never be payable zero unless its eligible amount is zero — in which case rule 2 already selected MERCHANT.

### 10.6 New reservation method

```java
/**
 * Gives back the capacity of the named applications only, leaving every other hold of the order alone. This is
 * what a statutory selection does to a merchant campaign it superseded: the discount was never granted, so the
 * campaign must not be counted, charged against its budget or reported.
 *
 * @return how many holds this call released
 */
@Transactional
public int releaseApplications(TenantId tenant, UUID orderId, Collection<UUID> applicationIds,
        ReleaseReason reason, Instant now)
```

`heldBy(...)` returns holds in promotion-id order, which is the lock order every other path uses, and with the two added columns of 10.5 it now carries the `application_id` this method filters on. Everything else — `lockCounters`, `settle`, `moveCapacity` — is reused unchanged. The existing `release(...)` becomes a thin call to it with a null filter meaning "all holds", so there is one implementation of the settle-and-return-capacity logic.

### 10.7 Payment and freeze

Unchanged. `freezeForPayment` still refuses a provisional snapshot or a `PENDING` claim, still binds `frozen_calculation_snapshot_id`, and the frozen snapshot is still the only amount a payment may be created for. `PayableOrderService.payable` already sends the provider one aggregate line whenever a claim exists or the payable differs from gross, which covers every selection outcome.

### 10.8 Analytics

No change needed, and that is a design property rather than an accident. `PromotionAnalyticsService` attributes only `REDEEMED` reservations and reads amounts from the order's frozen snapshot. A superseded campaign is never redeemed, so it never appears. A kept non-eligible-only campaign in a statutory-wins order is redeemed and its application's discount equals its whole footprint, which equals what the snapshot's `merchant_discount_centavos` attributes to it. A merchant-wins order with a verified claim reports zero statutory discount, which is what happened.

---

## 11. Customer and staff UX behaviour

### 11.1 Customer, release 1

`apps/customer-web/src/features/checkout/CalculationBreakdown.tsx` takes the `selection` and explains the outcome rather than listing both layers as if both applied. It is the single implementation of that explanation for both customer surfaces (see the end of this section), so its prop contract is stated here rather than left to each call site:

```ts
export function CalculationBreakdown({ calculation, claimType, selection, provisional = false }: Readonly<{
  calculation: CalculationBreakdownValue;   // grossCentavos, merchantDiscountCentavos, eligibleBaseCentavos,
                                            // vatExemptCentavos, discountCentavos, payableCentavos
  claimType: StatutoryClaimType | null;     // replaces today's `label`; the component derives
                                            // "Senior Citizen" or "PWD" from it
  selection: DiscountSelection | null;      // null for an order with no claim or a historical 2.0 snapshot
  provisional?: boolean;
}>)
```

`claimType` **replaces** the existing `label: string` prop rather than joining it: two props for one fact would let a caller label a PWD claim "Senior Citizen". The component derives the label with the same `statutoryClaimLabel(claim.type)` helper `OrderStatus` uses today.

`CalculationBreakdownValue` is unchanged, and the two calculation shapes that must flow into it are **not** field-for-field identical. `CheckoutCalculation` names the statutory discount `discountCentavos`, which is what the interface declares; `PublicOrderCalculation` names it `statutoryDiscountCentavos` and additionally carries `version` and `provisional`, which `CheckoutCalculation` does not. The mapping is done **at the call site, not in the component**: `OrderStatus` passes `{ ...calculation, discountCentavos: calculation.statutoryDiscountCentavos }` and passes `provisional` as its own prop, so the component never has to know two field names and `CalculationBreakdownValue` stays the one shape it validates against.

Four rules govern the whole component, and they are checked before any copy is chosen:

- **R1 — every granted amount is shown, and only granted amounts.** The "Merchant savings" row shows `calculation.merchantDiscountCentavos` whenever it is positive, on **either** selection: on a `MERCHANT` selection that is the whole merchant discount, and on a `STATUTORY` selection it is the kept footprint `M_K` of the deals that did not compete (9.4, E3, E7). When the selection is `MERCHANT`, the "VAT exemption" and "`{benefit}` discount" rows are omitted. The rows shown always satisfy `gross − merchant savings − VAT exemption − {benefit} discount = amount due`. A `STATUTORY` selection with a positive `M_K` is the ordinary case, not an edge case — E3 keeps ₱50.00 and E7 keeps ₱150.00 — and hiding that row would leave the diner a breakdown that does not add up to the amount they are being charged.
- **R2 — suppress any "not applied" row whose amount is zero.** A diner who never had a deal must not read "Deal not applied ₱0.00", and a claim that was refused must not be priced as if it had been outbid.
- **R3 — show the comparison sentence only when a comparison actually decided the outcome**, that is only for `MERCHANT_LOWER_PAYABLE`, `STATUTORY_LOWER_PAYABLE`, `EQUAL_PAYABLE_STATUTORY_PREFERRED`, `CUSTOMER_SELECTED_STATUTORY` and `CUSTOMER_SELECTED_MERCHANT`. For the other reasons there was no second lawful option to weigh, and a sentence implying there was would be false.
- **R4 — the "Eligible amount" row appears only when a statutory benefit was granted.** The component renders that row unconditionally today, from `eligibleBaseCentavos`. On a `MERCHANT` selection that value is `0` by construction — `StatutoryDiscountCalculator` with a null claim type returns zero for every statutory field, which is exactly what 9.3 feeds the merchant candidate — so the row would read "Eligible amount ₱0.00" underneath a card titled "`{benefit}` discount verified", telling a diner whose claim was accepted that nothing they ordered qualified. The row is therefore omitted on a `MERCHANT` selection, together with the VAT exemption and `{benefit}` discount rows of R1.

Copy is then selected by reason code. `{benefit}` is "Senior Citizen" or "PWD" from the claim type; amounts render through the existing `Money` component, with no new currency formatting. Wording is a content requirement to be finalised against the IDS/UX writing rules; the *meaning* of each row is not negotiable.

The "Discount rows shown" column below is the output of R1 and R4 for that reason, not a second rule: a `MERCHANT` selection shows the merchant savings row alone, and a `STATUTORY` selection shows the statutory rows plus the merchant savings row whenever the kept footprint `M_K` is positive. Every row of the column omits the "Eligible amount" row on a `MERCHANT` selection, per R4.

| Reason | Discount rows shown | "Not applied" row | Comparison sentence |
|---|---|---|---|
| `MERCHANT_LOWER_PAYABLE` | merchant savings only; no Eligible amount, VAT exemption or `{benefit} discount` row | `{benefit} benefit not applied`, `statutoryBenefitForgoneCentavos` (always > 0 here) | *"Today's deal gave you more than the {benefit} benefit on this order (₱700.00 instead of ₱714.29)."* |
| `STATUTORY_LOWER_PAYABLE` | VAT exemption + `{benefit} discount`, plus merchant savings when `merchantDiscountCentavos > 0` (E3, E7) | `Deal not applied`, `merchantDiscountForgoneCentavos`, suppressed by R2 when zero (E7's shape) | *"The {benefit} benefit gave you more than today's deal on this order (₱714.29 instead of ₱900.00)."* |
| `EQUAL_PAYABLE_STATUTORY_PREFERRED` | VAT exemption + `{benefit} discount`, plus merchant savings when `merchantDiscountCentavos > 0` | `Deal not applied`, `merchantDiscountForgoneCentavos` | *"Today's deal and the {benefit} benefit came to the same amount, so your {benefit} benefit was applied."* |
| `NO_STATUTORY_BENEFIT` | merchant savings, suppressed by R2 when zero; no Eligible amount, VAT exemption or `{benefit} discount` row | none — nothing was forgone | none. The explanation is one of the three `NO_STATUTORY_BENEFIT` sentences below, which cover a deal-locked order, an order with no eligible line at all, and a release-2 diner who explicitly asked for the statutory option |
| `CLAIM_REJECTED` | merchant savings, suppressed by R2 when zero; no Eligible amount, VAT exemption or `{benefit} discount` row | none | none. The existing rejection surface — the mandatory reviewer reason already rendered by the statutory claim card — carries the explanation, unchanged. The breakdown states only what was charged |
| `CUSTOMER_SELECTED_STATUTORY` (release 2) | VAT exemption + `{benefit} discount`, plus merchant savings when `merchantDiscountCentavos > 0` | `Deal not applied`, `merchantDiscountForgoneCentavos` | *"You chose the {benefit} benefit (₱714.29) instead of today's deal (₱700.00)."* |
| `CUSTOMER_SELECTED_MERCHANT` (release 2) | merchant savings only; no Eligible amount, VAT exemption or `{benefit} discount` row | `{benefit} benefit not applied`, `statutoryBenefitForgoneCentavos` | *"You chose today's deal (₱700.00) instead of the {benefit} benefit (₱714.29)."* |

**The reward and bundle split** is an additional sentence. The first form is shown whenever `excludedRewardLineCount > 0` and a benefit was granted, independent of the reason; the remaining three forms cover the `NO_STATUTORY_BENEFIT` cases, where the count and, in release 2, the recorded preference decide which one applies. Exactly one of the four is ever shown. **The copy is deliberately type-neutral**, because the count is not a count of reward lines alone: step 8 of 9.2 counts every promotion-locked line that carries the eligibility flag, which includes a free-item or BOGO reward line, a line inside a bundle instance (E7), and an ordinary purchased line that a `BUY_X_GET_Y` campaign discounted on its own units (E5). The selection row records no promotion type for those lines, so the UI cannot truthfully choose between "free", "bundle" and "Buy-one-get-one" wording:

- When a statutory benefit *was* granted on other lines: *"Items priced by a deal keep that deal. The {benefit} discount applies to your other eligible items."*
- When reason is `NO_STATUTORY_BENEFIT` and `excludedRewardLineCount > 0`, so a deal is the reason no benefit was granted, the sentence must not imply one was: *"Items priced by a deal keep that deal. The {benefit} discount cannot also be applied to them, so no {benefit} discount applies to this order."*
- When reason is `NO_STATUTORY_BENEFIT` and `excludedRewardLineCount = 0`, so the order simply has no statutory-eligible line at all: *"No items on this order qualify for the {benefit} benefit."* This case has no split to explain and the split sentence must not be shown.
- Release 2 only, and taking precedence over the line above: when `customerPreference` is `STATUTORY` and the reason is `NO_STATUTORY_BENEFIT`, the diner asked for a benefit that could not be granted, and silence would read as the choice being ignored. Show *"No items on this order qualify for the {benefit} benefit, so today's deal was applied instead."*

Naming the per-type wording would require the selector and the selection row to carry the locking promotion types (a `Set<PromotionType>` on the record, an array on the contract schema). That was rejected: it publishes campaign-shape information on an anonymous customer surface for no gain the diner can act on, and type-neutral copy is accurate for every shape the count can take. The field keeps the name `excludedRewardLineCount` so that the record, the column, the contract and the existing verification rows stay one name, and its contract description (12.1) states exactly what it counts.

**Provisional amounts are labelled.** While the claim is `PENDING` the breakdown renders the provisional snapshot, and every amount in it is conditional on verification — a rejection changes the outcome to `CLAIM_REJECTED` and the payable with it (anti-goal note in section 4). The `AWAITING_VERIFICATION` panel therefore states that plainly: *"This is the amount if your {benefit} ID is accepted. If it is not, today's deal applies instead and you will pay ₱900.00."* The merchant payable is already in hand as `merchantPayableCentavos`, so this needs no extra call.

Verification V17 asserts one case per reason code through both of the component's call sites, plus R1 (including a reconciliation case on an E3-shaped fixture), R2, R3 and R4 as their own cases, one case per `NO_STATUTORY_BENEFIT` split sentence, and the two null-selection cases — the no-claim checkout panel and the historical claimed order — specified later in this section.

**Where the checkout surface renders it, and what has to change for the selection to reach it.** `CheckoutSummary.tsx` keeps today's claim flow: the footer total shows the quote's merchant subtotal until the server answers, and the button reads "Submit for verification". Two facts about the current code decide the rest, and both were checked in source:

- `CalculationBreakdown` is **rendered by nothing today**. `CheckoutSummary` renders `PaymentSummary.tsx`, passing `authoritativeCalculation={phase.started.calculation}` and `provisional={phase.kind === "awaiting-verification" || restoredPending !== undefined}`; `PaymentSummary` imports `CalculationBreakdownValue` as a **type only** and composes its own "Restaurant discounts", "VAT exemption", "Senior / PWD discount" and total rows. So release 1 mounts the component in `PaymentSummary`, and because `CalculationBreakdown` is a whole summary rather than a pair of statutory rows, the mount takes three decisions rather than one. They are stated here because the shorter instruction "instead of its own statutory rows" is wrong on all three counts. Replacing only the `vatExemptCentavos > 0` and `statutoryDiscountCentavos > 0` blocks would show a claimed order its Subtotal, its merchant savings and its total twice over, which R1's reconciliation rule cannot adjudicate because a duplicated row set still satisfies it. And since `authoritativeCalculation` is also set on the two **no-claim** phases, an ungated mount would put "Eligible amount ₱0.00", "VAT exemption −₱0.00" and an unlabelled zero benefit row on every order without a claim — the defect class R1 and R4 exist to remove, on the path goal 5 requires to stay unchanged.

  **First, the two props and where they come from.** `PaymentSummary` gains `claimType: StatutoryClaimType | null` and `selection: DiscountSelection | null` alongside its existing `quoteState`, `fallbackSubtotalCentavos`, `authoritativeCalculation?`, `provisional?` and `onRetry`. `CheckoutSummary` passes `selection={authoritativeCalculation?.selection ?? null}` and `claimType={statutoryClaim?.type ?? null}`. The claim type has to come from `CheckoutSummary`'s own claim-form state, not from the response: `StartedCheckout` is a discriminated union over `orderId`, `amountCentavos`, `currency`, `calculation`, `state` and `checkoutUrl` and carries no claim at all. `statutoryClaim` is the `StatutoryClaimInput | null` this same component submitted, so on the three phases below it is non-null exactly when a claim exists — the one state that could hold a selection without a claim form, `restoredPending`, is reachable only while `phase.kind === "idle"`, where there is no `authoritativeCalculation` and nothing mounts.

  **Second, what the breakdown replaces when it renders.** Once an authoritative calculation exists — the `confirm-total`, `awaiting-verification` and `order-confirmed` phases, which are exactly the phases that carry one — **and `selection` is non-null**, `PaymentSummary` renders `CalculationBreakdown` in place of its **whole `<dl>`**: the Subtotal row, the "Restaurant discounts" row, both statutory rows and the Total row all go, because the component supplies every one of them. What `PaymentSummary` keeps is its card chrome (the `<section>` and the `<h2>Payment summary</h2>`), the savings line, the provisional caption and the retry and status blocks. It passes its own `provisional` through, so the breakdown's heading reads "Estimated amount" while the claim is pending and "Amount due" once it is decided. The provisional caption is kept rather than dropped because `CalculationBreakdown` has no caption of its own — only that heading and its `aria-label` — so there is nothing to duplicate, and 11.1 requires the conditional-amount sentence specified above on the `AWAITING_VERIFICATION` panel. So no row is rendered twice and the breakdown's own "Amount due" is the single stated total.

  **Third, the no-claim gate.** When `selection` is null, which is every order with no statutory claim, `PaymentSummary` renders exactly the rows it renders today. Goal 5 keeps the no-claim panel unchanged, and a breakdown with no selection to explain has nothing to add. The pre-answer advisory rows, which price the quote before any claim exists, are unchanged on both paths.

  **That gate is safe only because a claimed order never reaches it, on any of the three ways the checkout surface can be answered.** A first `startCheckout` is answered by `CheckoutService.start`, whose claimed branch carries `claim.selection()`; a repeated POST with the same `clientRequestId` and fingerprint is answered by `CheckoutService.replay`, and a payment start after verification by `CheckoutService.resume` through `PaymentCheckoutService.startExisting` — and both of those read their `CurrentCalculation` from `StatutoryDiscountService.findCurrentCalculation`, which 12.3 requires to read the stored selection row. If that read were omitted, this gate would show a diner who merely retried a submit, or who returned to pay after their ID was accepted, the pre-change rows: "VAT exemption −₱0.00" on a merchant-wins order, no "Deal not applied" row and no comparison sentence, on exactly the surface U4's release-1 mitigation requires the split to be stated plainly before payment begins. The gate's condition is "no claim", not "no selection carried through", and 12.3's enumeration of every `CurrentCalculation` construction site is what makes the two the same thing.

  **And all three of those answers reach the browser as a `CheckoutStart`, so the selection has to be forwarded one hop further than `PendingCheckout`.** `authoritativeCalculation` is `phase.started.calculation`, which is the `calculation` object of the checkout response body, and that body is `CheckoutStart` with its nested `Calculation` on both routes — `PublicCheckoutController:45` and `PublicPaymentStartController:32-36` each return `ResponseEntity<CheckoutStart>`. Today all three of `CheckoutStart.ready`, `CheckoutStart.awaitingVerification` and `CheckoutStart.confirmed` take a `StatutoryCalculation` and nothing else, and `PaymentCheckoutService` passes `pending.calculation()` to each. A selection added to `PendingCheckout` alone would therefore never be serialized, this gate would fire on **every** claimed checkout rather than only a replayed one, and nothing would fail at build time to say so, because the field is nullable by design and the zod schema below strips what is absent. 12.3's last table row and section 21 state the three factory signatures and the three call sites that close that hop. V17 asserts the replayed `awaiting-verification` case at component level, which is the one answered by `CheckoutStart.awaitingVerification`, and V22 asserts it end to end against the real response, since V17 supplies the selection as a fixture prop and so cannot see a selection that never left the server.

  **That gate belongs to `PaymentSummary` alone, and the order page must not copy it.** The two surfaces reach a null selection for different reasons, so they must treat it differently, and an implementer who generalises the checkout gate into the component would blank out amounts a diner was actually charged. `StatutoryDiscountStatus` early-returns on `!claim || !calculation` (`OrderStatus.tsx:192`) and on nothing else, so the one shape that mounts `CalculationBreakdown` with `selection === null` and `claimType !== null` is a **historical order**: one placed before release 1 that carried a claim, whose snapshot is `QUICKDISH_CALCULATION_2.0` and therefore has no `order_discount_selections` row to attach (8.1, 12.1, 12.3). **The rule for that shape: a null selection on the order page means a historical snapshot, so render every stored amount and say nothing about a comparison that was never made.** The four rules already produce exactly that — R1's and R4's omissions are both conditioned on a `MERCHANT` selection, so the Eligible amount, VAT exemption and `{benefit} discount` rows all render with their stored amounts, which is correct because those are the amounts the diner was charged under the old stacking behaviour; and R3 shows no comparison sentence, because there is no reason code to show one for. Gating any statutory row on `selection !== null` would instead erase a granted benefit from the order history of every pre-release-1 claim. V17 asserts this case.

  This keeps R1 to R4 and the reason table implemented exactly once for both customer surfaces, which is the decision this section already took.
- The checkout response does **not** reach the front end through the generated contract type. `apps/customer-web/src/features/checkout/checkout-client.ts` declares its own `const calculationSchema = z.object({...})`, folds it into `startedSchema`, parses the response with `startedSchema.safeParse(...)` and exports `StartedCheckout = z.infer<typeof startedSchema>`. Zod strips unknown keys, so a field added only to the OpenAPI contract is absent from the parsed object at runtime **and** from the type at compile time. `calculationSchema` therefore gains `selection`, parsed as a nullable object carrying the `selectionVersion`, `selectedOption`, `reason`, both candidate payables, both forgone amounts, `excludedRewardLineCount`, `provisional` and the nullable `customerPreference` fields of 12.1 — all ten, with `selectedOption` and `reason` as zod enums over the two and seven published values and `customerPreference` as a nullable zod enum over `BEST | STATUTORY | MERCHANT`, which 12.1 requires both front-end schemas to parse from release 1 even though it is always null there. Dropping `customerPreference` here would give the shared `CalculationBreakdown` two different `selection` prop shapes at its two call sites and make this section's own release-2 `NO_STATUTORY_BENEFIT`-with-`STATUTORY`-preference sentence unbuildable on the checkout panel. Without that edit, release 1 ships a checkout panel with no selection and no explanation — goal 8 and QD-05 failing on the first surface the diner sees — and nothing would fail at build time to say so. `checkout-client.ts` is in the release-1 file list of section 21 for this.
- **The BFF strips it first, so `checkout-client.ts` alone is not enough.** `requestCheckout` fetches `/api/checkout/{scene}`, a Next.js route in the same app, and that route handler answers from `lib/customer-api.ts`'s `checkoutStartSchema`; that schema's nested `checkoutCalculationSchema` (`:153`) lists the nine amounts and nothing else, and zod drops the rest, so the selection is discarded one hop before the browser schema above ever sees it. So `checkoutCalculationSchema` gains the identical nullable `selection` object, with all ten fields of 12.1. Both the checkout route (`:81-82`) and the payment-start route (`:29-31`) already forward `calculation: checkout.calculation` whole, so neither route handler changes. Without this edit the browser schema parses a body that has no `selection` key: declared required-nullable, as the house style of 12.1 requires, `startedSchema.safeParse` fails and every checkout — claimed or not — answers `unavailable`; declared optional, it is null on every claimed order and this section's no-claim gate fires on all of them, which is the same release-1 failure of goal 8, QD-05 and U4's mitigation that the `CheckoutStart` hop above was closed to prevent. Nothing fails at build time either way, because neither BFF schema carries a `z.ZodType<components[...]>` annotation (12.1); V22 is the backstop, and it is a backstop rather than a specification, which is why this edit is listed in section 21 in its own right.

The `confirm-total` guard does **not** apply to a claimed order: `use-checkout-start.ts` resolves `AWAITING_VERIFICATION` and returns before the displayed-total comparison that raises `confirm-total`, so that guard only ever fires on the `READY_FOR_PAYMENT` path. The diner's protection here is the one that actually holds: no payment exists while the claim is pending, so a diner who dislikes the split or the provisional amount can decline and let the order lapse through the existing sweep (10.4).

**The post-decision surface uses the same component, and release 1 must make that true.** `apps/customer-web/src/features/order/OrderStatus.tsx` does not render `CalculationBreakdown` today: it has its own inline `StatutoryDiscountStatus` with a hand-written definition list that duplicates the breakdown and always emits a "VAT exemption" row and a "{label} discount" row. Left as it is, a merchant-wins verified claim — E1's shape, the most common outcome this workstream creates — would show "VAT exemption −₱0.00" and "Senior Citizen discount −₱0.00" with no explanation on the page the diner reads *after* verification, which defeats goal 8 and QD-05 on the surface that matters most.

So: `StatutoryDiscountStatus`'s inline breakdown is **replaced by `CalculationBreakdown`**, called with the prop contract given at the top of this section and with the `statutoryDiscountCentavos` to `discountCentavos` mapping applied at that call site. R1, R2, R3, R4 and the reason-to-copy table are therefore implemented exactly once and apply to both the pending checkout view and the post-decision order view. `StatutoryDiscountStatus` keeps only the claim card around it: the card `<section>`, the `<h2 id="cm-discount-title">` status title, the explanation and the masked reference.

**What it drops, so the page does not carry two of anything.** `StatutoryDiscountStatus` today wraps its inline breakdown in `<div className="cm-order__calculation" role="region" aria-label={calculationLabel}>` with an `<h3 className="cm-order__calc-title">{calculationLabel}</h3>` inside it, where `calculationLabel` is "Estimated price calculation" or "Final price calculation". `CalculationBreakdown` emits its own `<section aria-label={provisional ? "Estimated price calculation" : "Final price calculation"}>`, which is the same accessible name, and its own heading. Mounting one inside the other would give the order page nested labelled regions with one name and two headings for one breakdown. So the wrapper keeps its `cm-order__calculation` class for layout and **drops its `role="region"` and `aria-label`**, and the `<h3>` calculation title goes with the inline rows it titled. The provisional-versus-final distinction is not lost: it is carried by the component's own `aria-label` and by its heading text, which is "Estimated amount" while the claim is `PENDING` and "Amount due" once it is decided.

**`CalculationBreakdown`'s heading is an `<h3>`**, changed from today's `<h2>`, because both of its mount points are cards whose own title is already an `<h2>`: `PaymentSummary`'s "Payment summary" on checkout and `StatutoryDiscountStatus`'s status title on the order page. The page order is therefore a deliberate `h2` then `h3` on both surfaces rather than an `h3` followed by an `h2` on one and two sibling `h2`s on the other. V24's axe run covers the outcome.

Duplicating the seven reason rows into a second component was rejected for the obvious reason — two copies of a legal explanation will diverge, and the divergence would be invisible until a diner complained.

### 11.2 Customer, release 2

- A new `apps/customer-web/src/features/checkout/DiscountChoice.tsx` renders the two lawful options as a `radiogroup` with their amounts, marks the recommended one, and defaults to `BEST`. The statutory option is always selectable. The merchant option is disabled, with a visible reason, when it pays more than the statutory option; the component never sends an option the server would refuse.
- `apps/customer-web/src/features/promotions/use-cart-quote.ts` and `PromotionQuote.tsx` pass the claim intent from `StatutoryClaimForm.tsx` into the quote and surface `statutoryComparison`, so the comparison, the recommendation and the reward/bundle split are visible **before** checkout rather than after it.
- `StatutoryClaimForm.tsx` gains the preference, carried into `buildCheckoutRequest` in `checkout-request.ts`, and into the claim fingerprint.

### 11.3 Staff

Release 1, `apps/staff-web/src/features/discounts/DiscountClaimReviewPanel.tsx`: the calculation block gains the merchant savings row it omits today even though the API already returns it, plus both candidate payables, the selected option and its reason, and the excluded-line count. An ADMIN must be able to see what verifying will grant before they verify. `VerifyClaimDialog.tsx` states the amount the decision will produce; `RejectClaimDialog.tsx` states that rejecting restores the merchant promotion in full.

Release 2 adds the customer's recorded preference beside the recommendation, so staff can see whether the outcome was the diner's choice or the default. The panel reads it from the `customerPreference` field of the contract's `DiscountSelection` schema, which exists from release 1 and is populated from release 2 (12.1, 12.2), and which the backend fills from `RecordedDiscountSelection.customerPreference` (8.1, 12.3) — ultimately the stored claim column of 8.4, surfaced through `DiscountClaimViews.CalculationView`. A null means the selection predates the preference, that is any release-1 order, and the panel renders "Not recorded" rather than inventing a default. Because the field is published from release 1 and always null there, the staff panel can render that "Not recorded" state in release 1 without a contract change.

### 11.4 Who reads what

A documented consequence of Approach A: on a statutory-wins order, `order_items.merchant_discount_centavos` and `net_line_total_centavos` record what the order was **sold** with, not what was **granted**. The authoritative granted amounts are the final `calculation_snapshots` row and its `order_discount_selections` row.

| Surface | Reads |
|---|---|
| Amount payable, receipts, any future invoice, any financial report | the frozen `calculation_snapshots` row, plus its selection row for the reason |
| Which campaign was granted | `order_promotion_applications` joined to `promotion_reservations` where the state is not `RELEASED` with reason `SUPERSEDED` |
| What the diner agreed to at checkout | `order_items` and the provisional snapshot |

The `PublicOrderItem.netLineTotalCentavos` field stays, for compatibility, with its description corrected: it is the line amount as sold, and it is the amount the statutory rules worked from only when the merchant option was selected. The follow-on invoice project must take this table as its contract.

**The order's promotion list must apply that second row, and release 1 must change it.** `PromotionApplicationService.findForOrder` returns every application unfiltered; `PublicOrderService` maps the result to `PublicOrder.promotions`; `OrderStatus.tsx`'s `MerchantSavings` lists each one with its discount under a "Merchant savings" total that `order-model.ts` takes from `calculation.merchantDiscountCentavos`. On a mixed order — one kept non-eligible-line campaign and one superseded campaign, the E3 and E6 shape — the listed amounts would sum to `Σ m_i` beneath a total of `M_K`, beside a breakdown that says the superseded deal was not applied. `PublicOrderService` is the only consumer of `findForOrder`, so there is exactly one surface to fix and no staff surface lists order promotions today.

Two fixes are available: filter the superseded applications out of `findForOrder`, or keep them and mark them. **Chosen: keep them and mark them.** `OrderPromotionView` gains `boolean granted`, false exactly when the application's reservation is `RELEASED` with reason `SUPERSEDED`.

`findForOrder` is implemented today over the JPA repository (`applications.findByRestaurantIdAndOrderIdOrderByPositionAsc`), there is no `PromotionReservation` entity to join to, and `PromotionApplicationService` holds no `JdbcClient` — so the flag needs a stated mechanism. **`findForOrder` becomes a tenant-scoped `JdbcClient` projection** over `order_promotion_applications` left-joined to `promotion_reservations` on `(restaurant_id, order_id, application_id)`, and `PromotionApplicationService` gains an injected `JdbcClient` alongside its five existing fields. The join is a left join rather than an inner join so that the method keeps returning every application even if a reservation row were ever missing, in which case `granted` is true — the conservative reading, since only an explicit `SUPERSEDED` release proves a discount was not granted. Ordering stays `order by position`, which is what the single consumer renders. A repository projection was the alternative; it was rejected because the predicate spans two tables with no entity relationship between them, and adding a `PromotionReservation` entity purely to express a read-only flag would put a mutable-looking mapping over a table whose state moves are owned by `PromotionReservationService`. Filtering was rejected because 11.1's breakdown deliberately names the forgone deal and its amount, so a list that silently omits that same deal contradicts the row right above it, and because the diner has a legitimate interest in seeing that the campaign was recognised and then bettered rather than ignored. `PublicOrderView.Promotion` and the `PublicOrderPromotion` schema carry the flag through (12.1), and `MerchantSavings` renders a non-granted deal struck through with a "Not applied" tag rather than as a negative amount, so the listed granted amounts sum to the stated total.

**The render gate must move, or the marked row is unreachable.** `OrderStatus.tsx` renders `MerchantSavings` only when `merchantDiscountCentavos(order) > 0`, and `order-model.ts`'s `merchantDiscountCentavos` returns `order.calculation.merchantDiscountCentavos` whenever a calculation exists — which is `M_K`. On E2's shape, one comparable application superseded by the statutory benefit, `M_K = 0`, so the gate is false, the promotion list is replaced by the plain "Total" line in the `else` branch, and the deal the breakdown names as "Deal not applied −₱100.00" appears nowhere in the list. That shape is the headline outcome of this workstream, not a corner. So `OrderStatus.tsx` renders `MerchantSavings` whenever **the order has any promotion application or a positive merchant discount** — `order.promotions.length > 0 || merchantDiscountCentavos(order) > 0` — and the `else` branch keeps serving an order with neither. The `granted` flag exists precisely so that a superseded campaign is still listed, and the gate is what makes it visible.

`order-model.ts`'s `merchantDiscountCentavos` fallback — which sums `order.promotions` for a historical order with no stored calculation — sums only granted promotions. The behaviour for historical orders is unchanged, since every pre-release-1 application is granted.

`promotion/PromotionApplicationService.java` therefore belongs in the **release-1** modified list (section 21), as do `apps/customer-web/src/features/order/order-schema.ts` and `order-model.ts`.

---

## 12. API, OpenAPI and generated-client effects

All additions are additive and nullable, so no existing consumer breaks. After every contract edit: `pnpm generate:api` then `pnpm check:api`, which regenerates and verifies `packages/api-client/src/generated/schema.d.ts`; both front ends consume the generated types and need no hand-written types.

### 12.1 Release 1 contract changes

New schemas in `contracts/openapi/quickdish.yaml`. The published object is the contract schema **`DiscountSelection`**, and the Java component that fills it is `RecordedDiscountSelection` (8.1, 12.3) — the two names differ on purpose, because the `discount` package already has a `DiscountSelection` that is the selector's internal result and never leaves it. The contract schema's name is unchanged, so no client sees the distinction.

```yaml
DiscountSelectionOption:
  type: string
  enum: [MERCHANT, STATUTORY]
DiscountSelectionReason:
  type: string
  enum: [MERCHANT_LOWER_PAYABLE, STATUTORY_LOWER_PAYABLE, EQUAL_PAYABLE_STATUTORY_PREFERRED,
         NO_STATUTORY_BENEFIT, CLAIM_REJECTED,
         CUSTOMER_SELECTED_STATUTORY, CUSTOMER_SELECTED_MERCHANT]
DiscountPreference:
  type: string
  enum: [BEST, STATUTORY, MERCHANT]
DiscountSelection:
  type: object
  additionalProperties: false
  required: [selectionVersion, selectedOption, reason, merchantPayableCentavos, statutoryPayableCentavos,
             merchantDiscountForgoneCentavos, statutoryBenefitForgoneCentavos, excludedRewardLineCount,
             provisional, customerPreference]
  properties:
    selectionVersion: { type: string }
    selectedOption: { $ref: '#/components/schemas/DiscountSelectionOption' }
    reason: { $ref: '#/components/schemas/DiscountSelectionReason' }
    merchantPayableCentavos: { $ref: '#/components/schemas/OrderCentavos' }
    statutoryPayableCentavos: { $ref: '#/components/schemas/OrderCentavos' }
    merchantDiscountForgoneCentavos: { $ref: '#/components/schemas/OrderCentavos' }
    statutoryBenefitForgoneCentavos: { $ref: '#/components/schemas/OrderCentavos' }
    excludedRewardLineCount:
      type: integer
      minimum: 0
      description: |
        How many statutory-eligible lines the statutory option could not reach because a
        Buy-one-get-one, free-item or bundle campaign priced them. Counts added reward lines,
        lines inside a bundle, and ordinary purchased lines a Buy-one-get-one campaign
        discounted on their own units. No promotion type is recorded per line, so a client
        must not word its explanation by campaign type.
    provisional: { type: boolean }
    customerPreference:
      oneOf:
        - $ref: '#/components/schemas/DiscountPreference'
        - type: 'null'
      description: |
        The preference the claimant recorded at checkout. Always null in release 1, which has no
        preference column; populated from release 2.
```

**`customerPreference` and the `DiscountPreference` enum are declared in release 1 even though nothing fills them until release 2, and the schema is the reason.** `DiscountSelection` is `additionalProperties: false`, and `RecordedDiscountSelection` (8.1) carries the component from release 1 so its shape never moves between releases. That record is serialized straight into response bodies — `DiscountClaimViews` is the staff response body and `PublicOrderView` is returned directly by `PublicOrderStatusController:34` — and `services/api/src/main/resources/application.yml:20-23` configures Jackson only for `deserialization.fail-on-unknown-properties`, leaving serialization inclusion at the default `ALWAYS`. So a release-1 response would carry `"customerPreference": null` inside an object whose published schema forbids a tenth property, on all three schemas this section attaches `selection` to, and nothing in the pipeline would catch it: `OpenApiContractTest` reads the YAML and never a response body, `pnpm check:api` only regenerates `schema.d.ts`, and both front-end zod schemas strip unknown keys. Declaring the field and the enum here, and moving only the *population* to release 2 (12.2), is what keeps the release-1 response conformant. The alternative — annotating the component `@JsonInclude(JsonInclude.Include.NON_NULL)` — was rejected: it would make `customerPreference` the one response field in the API whose *absence* rather than null means "not recorded", against the nullable-field convention stated immediately below and against 11.3's "Not recorded" rendering, which reads a null.

`DiscountCalculation` (staff claim detail), `CheckoutCalculation` (checkout start) and `PublicOrderCalculation` (public order) each gain a `selection` field, null for an order with no claim and for a historical `2.0` snapshot.

**Nullable spelling.** The field follows the contract's house style for a nullable value, which is to keep it in `required` and express the absence in the schema — the way `CheckoutStart.checkoutUrl` already does it:

```yaml
    selection:
      oneOf:
        - $ref: '#/components/schemas/DiscountSelection'
        - type: 'null'
      description: |
        The recorded choice between the merchant and statutory options, or null for an order with no
        statutory claim and for a historical QUICKDISH_CALCULATION_2.0 snapshot.
```

This generates `selection: DiscountSelection | null` rather than `selection?: DiscountSelection | null`, so both front ends must handle the null explicitly and cannot reach the field by forgetting it exists. The alternative spelling (`selection` outside `required`) was rejected only for consistency: a codebase with one convention for nullable response fields is easier to read than one with two.

**Three hand-written front-end schemas parse this same shape on the customer side, and one of them sits in the BFF upstream of the others.** `apps/customer-web/src/lib/customer-api.ts:153` declares `checkoutCalculationSchema`, an unannotated `z.object` over the nine `CheckoutCalculation` amounts, folds it into `checkoutStartSchema` (`:164`) whose exported type is `z.infer<typeof checkoutStartSchema>` (`:173`) rather than the generated `CheckoutStart`, and `startCheckout` (`:200`) and `startExistingOrderPayment` (`:211`) parse the API body through it; both BFF routes then answer the browser with `calculation: checkout.calculation`, the already-parsed object (`app/api/checkout/[scene]/route.ts:81-82`, `app/api/orders/[orderId]/payment/route.ts:29-31`). Zod strips unknown keys and neither schema carries a `z.ZodType<components[...]>` annotation, so an unlisted field is dropped at the BFF with nothing failing at build time — `pnpm typecheck` (V16) cannot see it and `pnpm check:api` only regenerates `schema.d.ts`. **`checkoutCalculationSchema` must therefore gain the same nullable `selection` sub-schema, and it must gain it before or with `checkout-client.ts`'s**, because `checkout-client.ts` parses the BFF response, not the API response: with the field stripped upstream and the browser schema declaring it required-nullable as the house style above requires, `startedSchema.safeParse` fails and every checkout answers `unavailable`. The two BFF route handlers need no edit of their own, since both already forward the whole calculation object. `apps/customer-web/src/features/order/order-schema.ts`'s `publicOrderSchema` is the schema on the order path and it is shared: `fetchPublicOrder` (`customer-api.ts:322`) and the browser parse with the same one, and `app/api/orders/[orderId]/route.ts:24` forwards `result.order` whole, so that path needs exactly one edit.

`publicOrderSchema` is a `z.ZodType<PublicOrder>` over an explicit `z.object`, so every field the contract marks `required` must appear in it or the type annotation stops compiling; `apps/customer-web/src/features/checkout/checkout-client.ts`'s `calculationSchema` and `customer-api.ts`'s `checkoutCalculationSchema` strip unknown keys, so an unlisted field never arrives at all (11.1). All three therefore gain the **same** nullable `selection` sub-schema, with `selectedOption` and `reason` as zod enums over the two and seven published values and `customerPreference` as a nullable zod enum over `BEST | STATUTORY | MERCHANT` — parsed from release 1, because the contract declares it from release 1 and `publicOrderSchema`'s `z.ZodType<PublicOrder>` annotation stops compiling for any `required` field it omits — and `order-schema.ts` additionally gains the `granted` flag of 11.4. A fourth hand-written schema parses the staff side of this shape, `apps/staff-web/src/features/shared/admin-schemas.ts`'s `discountCalculationSchema` (`:29`), nested inside `discountClaimDetailSchema` (`:30`) whose `z.ZodType<components["schemas"]["DiscountClaimDetail"]>` annotation makes the omission a compile failure. `order-schema.ts`'s omission is caught by `pnpm typecheck` (V16), and the staff schema's is caught by the same mechanism (21); `checkout-client.ts`'s and `customer-api.ts`'s are caught by nothing, which is why 11.1 and 21 state both as required edits rather than consequences.

**`keptMerchantDiscountCentavos` is deliberately not exposed.** The selector's record and the table carry it because it is the audit trail of how `M_K` was composed. It is **not** the granted merchant amount, and the two agree only on a `STATUTORY` selection, where the snapshot's `merchantDiscountCentavos` *is* `M_K` (9.4) — E3's `5000` is that case. On a `MERCHANT` selection the snapshot carries `Σ m_i` (9.3) while this column still carries `M_K`, because 9.5 defines it as `M_K` with no condition: in E1 that is `30000` against `0`. Publishing it would therefore put two amounts that differ on the ordinary merchant-wins order — the most common outcome this workstream creates (sections 1, 11.1) — onto one customer-facing object with nothing to tell them apart, while every reader that needs the granted merchant amount already has it as the calculation's own `merchantDiscountCentavos`, which is already on every one of these three schemas.

Because nothing else checks this column — 8.2's `order_discount_selections_amounts_non_negative` only requires `kept_merchant_discount_centavos >= 0`, the deferred `order_discount_selections_agrees_with_snapshot` trigger does not read it, and V21's SQL reads the snapshot's merchant discount rather than this column — the two halves of the rule are pinned by assertion instead: V4 asserts the merchant-wins value and V8 the statutory-wins value (section 17). An implementer who writes `kept_merchant_discount_centavos = snapshot.merchantDiscountCentavos()` fails V4.

`PublicOrderPromotion` gains `granted: boolean` (required, always sent), per the decision in 11.4: false exactly when the application's reservation is `RELEASED` with reason `SUPERSEDED`. Its description states that a non-granted deal is one the order qualified for and the statutory benefit bettered, that it reduces nothing, and that the amount shown is what it would have taken off. `PublicOrderView.Promotion` and `PromotionApplicationService.OrderPromotionView` carry the same field.

Description changes, which matter as much as the fields:

- `CheckoutCalculation` and `PublicOrderCalculation` today state that merchant promotions reduce the gross first and the statutory rules then work from `postPromotionGrossCentavos`. That sentence is replaced: the two benefits are alternatives on the same eligible amount, `merchantDiscountCentavos` is the merchant discount the **selected** option granted, and the arithmetic identity `payable = gross − merchantDiscount − vatExempt − discount` still holds.
- `PromotionQuote`'s note that statutory benefits are calculated later from merchant-net amounts is replaced by a note that a quote prices the merchant option only, and that a claimed order's final amount is the better of the two options.
- `PublicOrderItem.netLineTotalCentavos` as described in 11.4.
- The `/api/staff/v1/discount-claims/{claimId}/reject` summary already says the regular-price calculation becomes final; it gains that this restores the merchant promotion in full.

### 12.2 Release 2 contract changes

- `StatutoryClaimRequest` gains `preference`: optional, `BEST | STATUTORY | MERCHANT`, default `BEST`. It sits inside the claim object, so a preference without a claim is structurally impossible.
- `PromotionQuoteRequest` gains `statutoryClaimIntent`: optional, `SENIOR_CITIZEN | PWD` or null. Intent only — no name, no ID, nothing stored, nothing created.
- `PromotionQuote` gains `statutoryComparison`: nullable object with `merchantPayableCentavos`, `statutoryPayableCentavos`, `recommendedOption`, `merchantSelectable` and `excludedRewardLineCount`.
- `startCheckout` documents `422` for a `MERCHANT` preference that pays more, through the existing `CheckoutUnprocessable` response.
- The `DiscountPreference` enum schema already exists from release 1 (12.1); `StatutoryClaimRequest` and `PromotionQuote` reuse it rather than declaring a second enum.
- Release 2 **populates** `customerPreference` on the contract's `DiscountSelection` schema, which is what makes the staff requirement in 11.3 buildable. The contract field and the enum schema already exist from release 1 (12.1), and the Java component already exists too (`RecordedDiscountSelection.customerPreference`, 8.1), so what release 2 adds is the persisted claim column, the copy onto the selection row and the population — no contract shape change, no record change and no client regeneration beyond the description edit. The value is the stored `statutory_claims.customer_preference` of 8.4, copied onto the selection row as 8.2 states and surfaced so staff can tell a default outcome from a diner's choice. The only edit to the schema is its description, which drops "Always null in release 1" for a statement of what the value now means; a release-1 client that already handles `DiscountSelection` keeps working because the field it already parses simply stops being null.

### 12.3 Backend request and view changes

Release 1: `DiscountClaimViews.CalculationView` carries the selection. The staff service's public method is `get(UUID claimId)` returning `DiscountClaimViews.ClaimDetail`; the `CalculationView` inside it is assembled by the private helper `detail(TenantId, StatutoryDiscountService.ClaimView)`, and that helper is where the selection is attached. `PublicOrderView.Calculation` and `PublicOrderService.pricing` carry it (one added `left join order_discount_selections` on the snapshot id); `PublicOrderView.Promotion` and `PromotionApplicationService.OrderPromotionView` carry `granted` per 11.4; `PendingCheckout` carries the selection, and so does the checkout response itself, which is **`CheckoutStart`** and its nested `Calculation` — not `PendingCheckout`, which is internal to `ordering` and never serialized. Both checkout routes return `ResponseEntity<CheckoutStart>` (`PublicCheckoutController:45`, `PublicPaymentStartController:32-36`), so a component added to `PendingCheckout` alone changes nothing a client can see; the table below states both hops.

**The Java type every one of those records carries is `RecordedDiscountSelection` (8.1), not the selector's `DiscountSelection`.** The published shape is the contract's `DiscountSelection` schema of 12.1 and that schema name does not change; the Java component is the response-side record, because the selector's result cannot supply `selectionVersion`, `provisional` or `customerPreference` and cannot be rebuilt from a stored row at all (8.1). Wherever this design says "the selection" on a response path, the type is `RecordedDiscountSelection`.

**The three records in between must carry it too, and that is how it reaches those views.** `StatutoryDiscountService.PendingClaim`, `StatutoryDiscountService.ClaimView` and `StatutoryDiscountService.CurrentCalculation` each gain a **nullable `RecordedDiscountSelection` component**. `CheckoutService.start` builds `PendingCheckout` out of `PendingClaim` and `CurrentCalculation`, and `StaffDiscountClaimService.detail` builds `CalculationView` out of `ClaimView`, so without these three components there is no path from the selector to any response. On the checkout path there are two further records after `PendingCheckout` — `CheckoutStart` and its nested `Calculation` — and they gain the same nullable component for the same reason; the table below is exhaustive over all five. The component is nullable because all three records are also returned for orders that have no selection, and there are exactly two such shapes: an order with no statutory claim, which is the `createRegularCalculation` and `legacyCalculation` path, and a historical `QUICKDISH_CALCULATION_2.0` order, which carried a claim but has no `order_discount_selections` row to attach. A claimed order on a `3.0` snapshot is never one of them on any path, which is the property the source table below is exhaustive in order to guarantee.

**Where each component comes from, per path.** There are exactly two sources — the selector's result on a write, the stored row on a read — and every method that builds one of the carrying records is listed below. The enumeration is exhaustive on purpose: `CurrentCalculation` alone is constructed in four places, and the three that are not the checkout write path were the gap an earlier revision left, which left the selection null on the repeated-checkout and payment-start responses; the last two rows close the remaining hop, from `PendingCheckout` into the `CheckoutStart` body a client actually receives.

| Path | Methods | Source of the `RecordedDiscountSelection` |
|---|---|---|
| Write | `StatutoryDiscountService.createPending`, `StatutoryDiscountService.decide` | Mapped from the `DiscountSelection` the selector just returned, plus the two values the writer owns and the selector never sees: `selectionVersion` is the `QUICKDISH_DISCOUNT_SELECTION_1.0` constant of 8.2 and `provisional` is the path's own flag — `true` from `createPending`, `false` from `decide`. `merchantPayableCentavos` and `statutoryPayableCentavos` are `merchantCandidate.payableCentavos()` and `statutoryCandidate.payableCentavos()`; `selectedOption`, `reason`, `merchantDiscountForgoneCentavos`, `statutoryBenefitForgoneCentavos` and `excludedRewardLineCount` are carried across unchanged. It is the same mapping that builds the `OrderDiscountSelection` row in the same method, so the response and the row cannot disagree |
| Read | `StatutoryDiscountService.toView(TenantId, StatutoryClaim, CalculationSnapshot)`, `PublicOrderService.pricing` | Mapped from the stored row, because neither method runs the selector. `toView` reads it with `OrderDiscountSelectionRepository.findByRestaurantIdAndSnapshotId(tenant.value(), snapshot.getId())`, which 8.5 declares for exactly this, and an empty `Optional` is the null component. `pricing` reads it through its added `left join order_discount_selections d on d.restaurant_id = cs.restaurant_id and d.snapshot_id = cs.id`, which returns at most one row because of `order_discount_selections_snapshot_key` (8.2), so the existing `.single()` still holds; a null `d.selection_version` in the projection is the null component, the same test the method already uses on `calculation_version` |
| Read | `StatutoryDiscountService.findCurrentCalculation` (`:222`, which builds the `CurrentCalculation` at `:228`) | The stored row, the same way `toView` reads it: `OrderDiscountSelectionRepository.findByRestaurantIdAndSnapshotId(tenant.value(), snapshot.getId())` on the `CalculationSnapshot` this method has already loaded, with an empty `Optional` as the null component. **This row is what carries the selection onto `CheckoutService.replay` (`:202`) and `CheckoutService.resume` (`:224`), and so onto the repeated-checkout response, the replayed `AWAITING_VERIFICATION` response and the post-verification payment-start response** that `PaymentCheckoutService` builds from `pending.calculation()` at `CheckoutStart.awaitingVerification` (`:92`), `CheckoutStart.confirmed` (`:122`) and `CheckoutStart.ready` (`:134-135`), the last two reached through `startExisting` (`:104`). Without it an ordinary network retry or double submit on a claimed order, and every payment start after verification, would answer with a null selection and fall into 11.1's no-claim gate, showing the pre-change rows on the surfaces goal 8, QD-05 and U4's release-1 mitigation depend on |
| Carry-through | `CheckoutService.start`'s claimed branch (`:182`) | `claim.selection()` from the `PendingClaim` that `createPending` just returned, carried into the `CurrentCalculation` this branch constructs. No second read and no second mapping: the write path above already produced the value |
| Carry-through | `CheckoutService.start` (`:191`), `replay` (`:206`) and `resume` (`:226`), each constructing a `PendingCheckout` | The `CurrentCalculation` already in scope at that line: `currentCalculation.selection()` in `start`, `current.selection()` in `replay` and in `resume`. `PendingCheckout` gains the nullable `RecordedDiscountSelection` component beside its existing `StatutoryCalculation calculation`, and each of the three constructions passes it. These are the only three `new PendingCheckout(` sites in the main tree, so the record carries a selection on every checkout the service can answer |
| Carry-through | `CheckoutStart.Calculation.from`, called by `CheckoutStart.ready` (`:23`), `CheckoutStart.awaitingVerification` (`:28`) and `CheckoutStart.confirmed` (`:34`) | The `PendingCheckout` the row above populated. `CheckoutStart.Calculation` (`:40`) gains the nullable `RecordedDiscountSelection` component beside its nine amounts, and `Calculation.from` (`:43`) becomes `from(StatutoryCalculation value, RecordedDiscountSelection selection)`. All three public factories gain a trailing `RecordedDiscountSelection selection` parameter and forward it, and their three call sites in `PaymentCheckoutService` each pass `pending.selection()`: `:92` `awaitingVerification` (the claimed first checkout **and** every claimed replay), `:122` `confirmed` and `:134-135` `ready`. **This row, not the `PendingCheckout` row above, is what makes `CheckoutCalculation.selection` of 12.1 non-null on a claimed order**, because `CheckoutStart` — not `PendingCheckout` — is the serialized checkout response body on both routes (`PublicCheckoutController:45` and `PublicPaymentStartController:32-36` each return `ResponseEntity<CheckoutStart>`), and so what makes 11.1's `authoritativeCalculation?.selection` reach `PaymentSummary`. `CheckoutStart.toString()` is unchanged: it already omits the calculation, so no selection amount can reach a log through formatting |
| Always null | `StatutoryDiscountService.createRegularCalculation` (`:87`, constructing at `:90`), `CheckoutService.legacyCalculation` (`:211`, constructing at `:213`) | A literal `null`. The first is the no-claim path of 10.1, the second is an order with no snapshot at all; neither has a claim, so neither has a selection row. These are the two shapes the null component means, and they are the two 12.1's description names |

`decide` builds its `ClaimView` through `toView`, so on that path the read mapping supplies the component: the selection row is inserted with `saveAndFlush` earlier in the same transaction, which is what makes `findByRestaurantIdAndSnapshotId` return the row this method just wrote. `toView`'s signature is unchanged, and the idempotent early return at `:174` — an already-decided claim, where no selector runs — uses the same read. `decide`'s write row above therefore describes the `OrderDiscountSelection` row and the selector mapping it performs, not a second construction of the response component.

`customerPreference` is null on both paths in release 1. From release 2 the write paths copy the value the claim already carries (8.2) and the read paths carry the stored `order_discount_selections.customer_preference` column, so no reader has to join `statutory_claims` to populate it.

Release 2: `CheckoutRequest.StatutoryClaimRequest` and `StartCheckoutCommand.StatutoryClaim` carry the preference; `StatutoryDiscountService.ClaimEvidence` and `StatutoryClaim` persist it (8.4); `DiscountClaimViews.CalculationView` and `StaffDiscountClaimService.get` surface it to the staff panel, which is the backend half of the contract field added in 12.2; `CheckoutService.fingerprint` gains `FINGERPRINT_VERSION_CLAIM = "quickdish-checkout-v6"` and writes the preference, so the same key with a different preference is a different request and answers `409` as every other content change does; `PromotionQuoteRequests.QuoteRequest` gains the intent and `PromotionQuoteViews.QuoteView` the comparison.

**The quote comparison is a read-only method on `PromotionQueryService`, not on `PromotionApplicationService`.** The method builds a `SelectionInput` through the adapter of 9.8 from the `PromotionContext` and `PromotionEvaluation` `quote` already holds, runs `BestEligibleDiscountSelector`, and stores nothing. `PromotionQueryService` gains a `BestEligibleDiscountSelector` constructor dependency, exactly as it already injects `PromotionEngine`. That injection is possible because 8.1 annotates the selector `@Component`, and it is permitted by `featuresDoNotUseEachOthersEntitiesOrRepositories` because the selector is a pure class and is neither an `@Entity` nor a `Repository`. The same bean is injected by `StatutoryDiscountService` in release 1, so no second instance and no `new` appears on either path.

The direction matters and is not a style choice. `PromotionApplicationService`'s constructor already injects `PromotionQueryService`, so putting the comparison on `PromotionApplicationService` and calling it from `PromotionQueryService.quote` closes a bean cycle. `services/api/pom.xml` inherits `spring-boot-starter-parent` 4.2.0 and no file under `services/api/src/main/resources` sets `spring.main.allow-circular-references`, whose default has been false since Boot 2.6, so that arrangement is a context-startup failure rather than a lint warning: it would fail every `@SpringBootTest` in the suite, and with them V15 and the V27 release gate, on the first release-2 commit. `PublicPromotionController` is no escape hatch either — it injects only `PromotionQueryService` and returns `promotions.quote(table, request)` directly, so it holds no priced cart and no evaluation to hand to a comparison. Putting the method where the inputs already are avoids the cycle and satisfies 9.8's one-evaluation rule for free, since `quote` performs exactly one.

### 12.4 Validation of every external input

| Input | Required | Type and limits | On failure |
|---|---|---|---|
| `statutoryClaim.preference` | optional | enum `BEST`, `STATUTORY`, `MERCHANT`; absent or null means `BEST` | `400` via the contract's `additionalProperties: false` and enum, matching every other enum in the API |
| `statutoryClaim.preference = MERCHANT` when the merchant option pays more | — | semantic rule 6.4 | `422`. The selector throws `UnlawfulDiscountPreferenceException`; `CheckoutService.start` catches that type alone and rethrows `ApiProblemException(UNPROCESSABLE_ENTITY, ...)` with a detail naming the lower statutory amount of the diner's own order; the client resubmits with `BEST` or `STATUTORY`. No other exception type is caught there, so a defect is never reported as a `422` (8.1, 10.2) |
| `quote.statutoryClaimIntent` | optional | enum `SENIOR_CITIZEN`, `PWD`; null means no comparison | `400` |
| Any amount, candidate, option payable or discount | never accepted | — | rejected by `additionalProperties: false`; the server recomputes everything from stored rows |

Existing claim-field validation (name 1–120, ID type 1–40, ID reference 1–100, no control characters) is unchanged.

---

## 13. Invariants and the layer that owns each

| Invariant | Owner | Why that layer |
|---|---|---|
| Centavo arithmetic, aggregate-then-round, HALF_UP, no floating point | `StatutoryDiscountCalculator` (unmodified) | Already certified and tested; this design must not touch it |
| Candidate construction, classification of applications, the decision procedure | `BestEligibleDiscountSelector` (pure) | It is the one legal rule in the system; being pure makes it exhaustively unit-testable without a database |
| A snapshot's internal identity (`payable`, `nonEligible`, `postPromotionGross`) | `StatutoryCalculation` compact constructor **and** `calculation_snapshots` check constraints | Defence in depth: the record refuses to exist and the database refuses to store it |
| One selection per snapshot | `order_discount_selections_snapshot_key` | Only the database can make it true under concurrency |
| The selected option's candidate payable equals the snapshot's payable, and both name the same claim | `order_discount_selections_agrees_with_snapshot` deferred constraint trigger | Cross-row, cross-table, written in one transaction; this is the backstop against a selector/writer disagreement |
| Reason agrees with option, and the comparison arithmetic the reason asserts | `order_discount_selections` check constraints | Cheap, local, and makes an impossible row unstorable |
| Selections, snapshots, lines, applications and adjustments are never mutated | immutability triggers | A trigger cannot be bypassed by a new code path |
| No eligible line is granted both a merchant discount and a statutory benefit | `BestEligibleDiscountSelector`, recorded in the snapshot and the selection row | It cannot be a line-level database constraint, because the line rows deliberately keep what the order was sold with (11.4). The selector owns it; V3, V19 and V21 in section 17 prove it |
| What "competes with the statutory benefit" means — the footprint predicate of 9.2 step 5 | `BestEligibleDiscountSelector` alone | It is the single most consequential classification in the design: the same inputs produce different payables and, in some shapes, different selected options under the other reading (E7). Keeping it in one pure method with one unit-test table is what makes it reviewable by someone who is not an engineer |
| No surface presents a superseded campaign as a granted saving | `PromotionApplicationService.findForOrder`'s `granted` flag, rendered by `MerchantSavings` | The reservation reason is the only durable record of what was superseded, and the join belongs where the applications are already read; a UI that recomputed it would drift from the snapshot |
| A superseded campaign is never counted as redeemed | `PromotionReservationService.redeem` reading `release_reason` | The reason is only meaningful in the service; the database must keep permitting `RELEASED → REDEEMED` for the `EXPIRED` payment race |
| Capacity never moves on a provisional selection | `StatutoryDiscountService.decide`, which is the only caller of `releaseApplications` with `SUPERSEDED` | The provisional/final distinction is a calculation concept |
| A frozen calculation cannot change and binds the payment | `protect_frozen_order_calculation`, `PayableOrderService` | Unchanged |

---

## 14. Migration, versioning and backward compatibility

- **Schema.** `V23__discount_selection.sql` (release 1) creates `order_discount_selections` with its two triggers and relaxes the reservation release-reason constraint. `V24__discount_preference.sql` (release 2) adds `statutory_claims.customer_preference`. Both are additive: no column is dropped, no row is rewritten, no backfill is run.
- **No data migration.** Existing orders are not revisited. Orders placed before release 1 keep `calculation_version = 'QUICKDISH_CALCULATION_2.0'` and have no selection row, which is exactly what they should look like: they were charged under the stacked rule and history is not restated. Verification V20 asserts that no `2.0` row changes across the deployment.
- **Version strings.** `QUICKDISH_CALCULATION_3.0` for every new snapshot; `PH_STATUTORY_DISCOUNT_1.0` unchanged because the arithmetic is unchanged; `PROMOTION_POLICY` version unchanged because promotion evaluation is unchanged; new `QUICKDISH_DISCOUNT_SELECTION_1.0` for the selection rule. A reader that cares which rule produced an amount reads `calculation_version` and, when present, `selection_version`.
- **API compatibility.** Every new field is optional or nullable, so the current generated client and both front ends keep compiling before they are updated. A client that ignores `selection` still gets a correct `payableCentavos`.
- **Behaviour compatibility.** The no-claim path is unchanged in every amount. The rejected-claim path is unchanged in every amount. The changed amounts are exactly the orders that today stack a merchant promotion with a verified claim, which is the non-compliance being removed.
- **Rollback.** Release 1 is forward-only at the schema level, as every QuickDish migration is. A code rollback leaves the selection table populated and unread, and new snapshots revert to the stacked identity — which is why the release gate in section 17 must be green before enablement.
- **Tests, docs and fixtures that must change.** `PromotionCheckoutIT.theStatutoryCalculationRunsOnTheStoredPostPromotionLineAmounts` is replaced by exclusivity and selection assertions; the six `StatutoryDiscountPersistenceIT` call sites of the removed four-argument `createPending` move to the three-argument form and persist their lines first (10.2); `e2e/merchant-promotions.spec.ts`'s "a merchant promotion runs before a verified statutory claim" becomes a selection case; `docs/runbooks/statutory-discounts.md` and `docs/runbooks/merchant-promotions.md` lose the "merchant promotion → statutory calculation" pipeline sentence and gain the selection rule, the superseded-capacity behaviour, the reward/bundle split and the 30-minute review window of 10.4.

---

## 15. Follow-on compliance projects, explicitly out of scope

Each needs its own design against the records this workstream creates. None is a part of either release here, and no amount of work on discount selection makes QuickDish compliant with the whole governing document.

| Project | Rules it owns | Why it is separate |
|---|---|---|
| Shared dining, participants and allocation | GR-06, GR-07, GR-08, SC-04, SC-06, SC-07, QD-06 | Needs a diner and allocation model of comparable size to the promotion engine; chair-scoped ordering covers only the case where every diner orders from their own chair |
| BIR invoices and receipts | TAX-08, ON-07 | The data is all persisted and immutable; no invoice artefact exists. Its contract is section 11.4 |
| Refunds, voids and post-payment recalculation | QD-10 | No refund path exists anywhere in the service |
| Statutory and promotional reporting | QD-12 | Per-campaign analytics exist; there is no statutory report by day, claim type or VAT-exempt sale |
| VAT-registration configuration | TAX-01 | The 12% VAT-inclusive assumption is a compile-time constant and `restaurants` carries no registration flag or TIN |
| Claim appeal and re-review | ON-10 | `statutory_claims_order_key` plus the terminal-transition trigger make a rejected claim final; an appeal needs a claim-generation schema decision |
| Claim abuse detection | — (named as a gap in the brief) | No claim-frequency, repeat-reference or anomaly check exists |
| Additional ordering channels | SC-10, PWD-10, ON-01 | `DINE_IN_QR` is the only channel in `PromotionContext.Channel` |
| Cart-time resolution of reward and bundle campaigns against a claim | the residue of SC-08, PWD-07, PR-12 under 6.5 | Needs the Approach B mechanism for item-reward campaigns specifically; see U4 |
| Per-customer promotion limits | PR-10 | Needs a durable customer identity |

---

## 16. Unresolved questions

These are not implementation ambiguities. The design is complete and buildable without them; each is a legal or accounting determination that the governing document and the codebase do not establish, and none is invented here.

| # | Question | How the design behaves meanwhile | Who must answer |
|---|---|---|---|
| U1 | When a Senior Citizen or PWD claimant elects the merchant promotion because it pays less, must the eligible purchase still be booked as a VAT-exempt sale, or as an ordinary VATable sale? | The merchant candidate records `vatExemptCentavos = 0` and `discountCentavos = 0`, and the selection row records the statutory benefit that was forgone, so either booking can be derived later without restating history. | Accounting and BIR |
| U2 | Is the per-eligible-line reading of "no double discount" (6.1) acceptable, or does "the same purchase" mean the whole order? This includes its boundary: a merchant discount sitting on a line that *is* statutory-eligible but is priced by a retained BOGO or bundle campaign is treated as not competing, and is kept (9.2 step 5, E7). | Per eligible line, and competition measured over the candidate eligible set `E`, as 9.2 defines it. Both readings of the boundary are recorded in 9.2 with the amounts they produce, so a different determination is a selector change plus a new `selection_version`, with no schema change and no restatement of history. A whole-order reading would only reduce what the diner keeps. | Legal and accounting |
| U3 | Is it acceptable to forgo the non-eligible part of a mixed-footprint merchant promotion (E6), because an application cannot be partially superseded? The alternative is to forbid a promotion from spanning eligible and non-eligible lines when it is published. | Forgone whole, priced into the comparison, so the diner is never worse off than the better of the two options. | Legal, with merchandising |
| U4 | Under the release-1 carve-out (6.5), a claimant whose eligible lines are all priced by a BOGO, free-item or bundle campaign receives no statutory benefit (E5) and may end up paying more than the statutory benefit would have cost. Is that compatible with PR-12's requirement that the statutory alternative be retained? | The scope was approved by the product owner. The mitigations in release 1 are that the outcome is recorded with `NO_STATUTORY_BENEFIT` and `excludedRewardLineCount`, and that the UI must state it plainly before payment begins (11.1) — no payment session exists while the claim is pending, so the diner can decline. The named follow-on in section 15 closes it. **This is the most consequential open question in this design.** | Legal, urgently |
| U5 | Does the 12% VAT-inclusive, VAT-registered assumption hold for every merchant to be onboarded? | Every VAT-exempt figure in both candidates depends on it. Non-VAT-registered merchants must not be onboarded until the TAX-01 project lands; this is an onboarding prerequisite, not a code gate. | Accounting |
| U6 | Sign-off on the formula, the selection rule, the rounding, the receipt wording, the accepted-ID policy and the retention period, which the statutory runbook already lists as a production prerequisite. | Unchanged and still unsatisfied. Production enablement of this workstream must not precede it. | Legal and accounting |

Two questions the reconnaissance raised are **closed** by approved decisions and are recorded here only so a reader does not reopen them: the tie rule is statutory (6.3), and a customer may not elect the worse option (6.4). Both still fall under U6's sign-off.

---

## 17. Verification matrix

Commands are the project's real ones, from `README.md` and `docs/runbooks/statutory-discounts.md`. The PostgreSQL integration suite and the browser tests are the authoritative layers; the static checks are necessary and prove nothing about transaction behaviour.

### 17.1 What is unit-testable versus integration-testable

`BestEligibleDiscountSelector` is pure, so the whole decision procedure of 9.5 and every candidate identity of 9.3 and 9.4 are table-driven unit tests with no database: the eight decision rules plus the `CANCELLED` precondition, the two distinct exception types the selector throws and which rule throws which (`UnlawfulDiscountPreferenceException` from rule 5, `IllegalArgumentException` from the precondition — asserted by type, since the whole point of the split is that a caller can tell them apart), the seven worked examples E1–E7, classification of comparable, retained and mixed applications, promotion-locked lines, the footprint predicate of 9.2 step 5 (a comparable application on a bundle-locked eligible line is kept and its discount appears in `M_K` — E7's case, which is the one classification error that would silently overcharge), rounding at the aggregate boundary, and overflow. Anything involving a trigger, a lock, a reservation state move or two transactions is an integration test on Testcontainers PostgreSQL. The UI explanation logic is a Vitest component test over fixtures. The two end-to-end paths are Playwright.

That split is the main reason the selector is pure and fed from projections rather than wired into the service: a design where the legal rule could only be tested through a database and a payment provider would be the wrong design.

| # | What it proves | Level | Command | Expected |
|---|---|---|---|---|
| V1 | Statutory arithmetic is unchanged | Unit | `.\services\api\mvnw.cmd -f services/api/pom.xml -Dtest=StatutoryDiscountCalculatorTest test` | Pass unmodified; ₱1,120 eligible → base ₱1,000, VAT ₱120, discount ₱200, payable ₱800 |
| V2 | The no-claim merchant path is unchanged in every amount | Integration | `-Dtest=PromotionCheckoutIT,PromotionEngineTest test` | Pass, including line nets, applications, adjustments and the promotion policy version; only `calculation_version` moves to `3.0` |
| V3 | No stacking: a verified claim plus a merchant promotion grants exactly one benefit on the eligible amount | Integration (new) | `-Dtest=PromotionCheckoutIT` | The final snapshot has either `merchant_discount_centavos` equal to the kept footprint with a zero statutory benefit, or a statutory benefit with no dropped-application discount in it |
| V4 | E1: merchant wins at 30%, and `kept_merchant_discount_centavos` is `M_K` rather than the snapshot's merchant discount | Integration (new) | `-Dtest=PromotionCheckoutIT` | `payable_centavos = 70000`; selection `MERCHANT`/`MERCHANT_LOWER_PAYABLE` with candidates 70000 and 71429; and the selection row's `kept_merchant_discount_centavos` is `0`, **not** the snapshot's `30000`, because `M_K` is the statutory candidate's kept footprint and this campaign was dropped from it (9.4, 9.5, 12.1) |
| V5 | E2: statutory wins at 10%, and the loser is released not redeemed | Integration (new) | `-Dtest=PromotionCheckoutIT,PromotionReservationIT` | `payable_centavos = 71429`; the reservation is `RELEASED` with `SUPERSEDED`; campaign analytics exclude the order |
| V6 | The tie rule (6.3) | Unit + Integration (new) | selector test, then `-Dtest=PromotionCheckoutIT` | Deterministic `STATUTORY`/`EQUAL_PAYABLE_STATUTORY_PREFERRED` |
| V7 | A rejected claim restores the merchant promotion in full and releases nothing | Integration | `-Dtest=PromotionCheckoutIT,StatutoryDiscountPersistenceIT test` | Final snapshot non-provisional, zero statutory benefit, full merchant layer, every hold still `RESERVED`, selection `CLAIM_REJECTED` |
| V8 | E3: per-line exclusivity keeps a non-eligible-line deal alongside the statutory benefit, and the converse half of V4's rule | Integration (new) | `-Dtest=PromotionCheckoutIT` | `payable_centavos = 116429`; `merchant_discount_centavos = 5000`; the selection row's `kept_merchant_discount_centavos` is also `5000`, which is where `M_K` and the snapshot's merchant discount do coincide because the selection is `STATUTORY` (9.4, 12.1); nothing released |
| V9 | E4 and E5: the reward and bundle carve-out | Integration (new) | `-Dtest=PromotionCheckoutIT` | E4 selects `STATUTORY` with `excluded_reward_line_count = 1` and no release; E5 selects `MERCHANT` with `NO_STATUTORY_BENEFIT` |
| V10 | A superseded hold is never redeemed, even if a payment arrives | Integration (new) | `-Dtest=PromotionReservationIT,VerifiedDiscountPaymentIT test` | The hold stays `RELEASED`/`SUPERSEDED`; `redeemed_redemptions` does not move |
| V11 | The provisional and final selections agree whenever the claim is verified (9.7) | Integration (new) | `-Dtest=StatutoryDiscountPersistenceIT test` | Both selection rows carry the same option, reason and candidate payables |
| V12 | Snapshot and payment binding hold for every selection | Integration | `-Dtest=VerifiedDiscountPaymentIT,StaffDiscountClaimIT test` | `payments.calculation_snapshot_id = orders.frozen_calculation_snapshot_id`; no session while `PENDING` |
| V13 | PWD-09: one statutory benefit for a dual-eligible customer | Integration | `-Dtest=StatutoryDiscountPersistenceIT test` | A second claim on the same order is refused by `statutory_claims_order_key` |
| V14 | The new database invariants refuse a bad row, and no path writes a cancelled-claim selection | Integration (new) | `-Dtest=DiscountSelectionPersistenceIT test` | An update or delete, a second selection for one snapshot, a reason/option mismatch, a selection disagreeing with its snapshot payable, a selection whose `order_id` disagrees with its snapshot's or its claim's, and a final selection against a provisional snapshot each raise `integrity_constraint_violation`. Separately: expiring a promoted, claimed order writes no selection row, and `select count(*) from order_discount_selections d join statutory_claims c on c.restaurant_id = d.restaurant_id and c.id = d.claim_id where c.status = 'CANCELLED' and not d.provisional` is `0` |
| V15 | Every persistence invariant survives the change | Integration | `.\services\api\mvnw.cmd -f services/api/pom.xml test` | Whole suite green, including every immutability and reconciliation trigger |
| V16 | Contract and generated client agree | Static | `pnpm check:api` then `pnpm typecheck` | No drift; `schema.d.ts` carries the selection fields |
| V17 | The customer sees which benefit applied, what the alternative was worth, and the reward/bundle split — correctly for every reason code | Component | `pnpm test` in `apps/customer-web` | One `CalculationBreakdown` case per `DiscountSelectionReason` value asserting the rows and sentence of 11.1's table, each asserted through **both** of the component's call sites — `PaymentSummary` as `CheckoutSummary` renders it once the server has answered, and the claim card in `OrderStatus` — since 11.1 makes it the single implementation for both. Plus: a case for R2 (a `STATUTORY` selection with `merchantDiscountForgoneCentavos = 0` renders no "Deal not applied" row); a case for R3 (`CLAIM_REJECTED` and `NO_STATUTORY_BENEFIT` render no comparison sentence); a case asserting a `MERCHANT` selection renders **no** "VAT exemption", no "{benefit} discount" and no "Eligible amount" row on the order page (R1 and R4 on the surface that regressed before the refactor of 11.1, with the fixture's `eligibleBaseCentavos = 0` as 9.3 produces it); an **R1 reconciliation case on an E3-shaped fixture** — a `STATUTORY` selection with `merchantDiscountCentavos = 5000` renders the "Merchant savings" row and the rendered rows satisfy `150000 − 5000 − 10714 − 17857 = 116429`, the stated amount due; and the three `NO_STATUTORY_BENEFIT` split sentences keyed to `excludedRewardLineCount > 0` and `= 0`. Plus a **no-claim checkout case**, which is the third mount decision of 11.1 and goal 5's unchanged path: a `confirm-total` fixture whose `calculation.selection` is null renders no "Eligible amount" row, no "VAT exemption" row and no statutory discount row, and **exactly one** total row — so neither a zero-amount statutory row nor a duplicated row set can reach a diner who never claimed anything. A second case on the claimed side asserts the complement: a `confirm-total` fixture with a non-null selection renders exactly one Subtotal row, one merchant savings row and one total row, proving the breakdown replaced `PaymentSummary`'s whole `<dl>` rather than being added beside it. Plus a **replayed `awaiting-verification` case**, which is what proves the read of 12.3's `findCurrentCalculation` row reached the response rather than the no-claim gate: an `awaiting-verification` fixture built from a repeated checkout POST — the `CheckoutService.replay` shape, which is also the `resume` shape `PaymentCheckoutService.startExisting` answers a payment start with — renders the full `CalculationBreakdown` with its reason-coded rows and its comparison sentence, **not** today's "Restaurant discounts / VAT exemption / Senior / PWD discount" rows. A merchant-wins fixture on that path must render no "VAT exemption −₱0.00" row at all, which is the regression the null component would reintroduce on the surface U4's release-1 mitigation depends on. Plus a **historical-snapshot order-page case**, which is the other reachable null-selection mount and the opposite expectation: an `OrderStatus` fixture with a `VERIFIED` claim whose `calculation.version` is `QUICKDISH_CALCULATION_2.0` and whose `calculation.selection` is null renders the "Eligible amount", "VAT exemption" and `{benefit}` discount rows with their stored amounts and no comparison sentence — so a null selection never suppresses a benefit a diner was actually granted, and the checkout panel's no-claim gate is proven not to have leaked into the component (11.1). `CheckoutSummary` asserts the provisional amount is labelled conditional. `OrderStatus` asserts, **on a fixture whose `calculation.merchantDiscountCentavos` is 0 and whose `promotions` list carries one `granted: false` entry — E2's shape**, that the promotion list still renders, that the superseded campaign is listed as not applied, and that it is excluded from the "Merchant savings" total, so the listed granted amounts sum to the stated total (11.4). That fixture is what proves the render gate of 11.4 moved; the previous gate returned the plain "Total" line instead |
| V18 | Staff see the comparison, the reason and the merchant savings on the claim they are deciding | Component | `pnpm test` in `apps/staff-web` | `DiscountClaimWorkspace` and `DiscountClaimReviewPanel` tests assert merchant savings, both candidates and the selection reason |
| V19 | Arithmetic identity across every stored order after the change | SQL | `select count(*) from calculation_snapshots where payable_centavos <> gross_centavos - merchant_discount_centavos - vat_exempt_centavos - discount_centavos` | `0` |
| V20 | History is untouched | SQL | compare `QUICKDISH_CALCULATION_2.0` rows before and after deployment | Identical; and `select count(*) from calculation_snapshots s join order_discount_selections d on d.snapshot_id = s.id where s.calculation_version = 'QUICKDISH_CALCULATION_2.0'` is `0` |
| V21 | No eligible line is granted both benefits: every frozen snapshot that carries a statutory benefit records exactly the merchant discount of its non-superseded applications | SQL (new) | the query below | `0` |
| V22 | End to end: claim submitted, reviewed, one option selected, one payment — and the real checkout response carries the selection, not just the fixture | Browser | `pnpm exec playwright test e2e/statutory-discounts.spec.ts --project=chromium` | Pass, extended with a promotion-plus-claim case whose `AWAITING_VERIFICATION` panel shows the comparison sentence and the "Deal not applied" row rather than today's rows. This is the layer that catches a selection stranded on `PendingCheckout` and never forwarded into `CheckoutStart` (12.3), which V17 cannot see because it supplies the selection as a fixture prop |
| V23 | End to end: promotions unaffected for diners without a claim | Browser | `pnpm exec playwright test e2e/merchant-promotions.spec.ts --project=chromium` | Pass; the former stacking case is rewritten as a selection case |
| V24 | Accessibility of the new explanation and, in release 2, the choice control | Browser | `pnpm e2e` | No critical axe violations; the choice is a labelled `radiogroup` |
| V25 | No identification data leaks through the new surfaces | Static + Integration | `pnpm scan:secrets`, plus the runbook's evidence check | No plaintext name or full reference in rows, logs or API responses |
| V26 | Both snapshot writers name the promotion policy (9.1), so `calculation_snapshots_merchant_discount_names_its_policy` cannot refuse a statutory candidate with a positive `M_K` | Integration (new) | `-Dtest=PromotionCheckoutIT,StatutoryDiscountPersistenceIT test` | On a promoted, claimed order carrying a kept non-eligible-line application (E3's shape, so `M_K > 0`): the provisional snapshot written by `createPending` and the final snapshot written by `decide` both have `promotion_policy_version = 'QUICKDISH_PROMOTION_1.0'`, and both insert successfully. On a claimed order with no application at all, both snapshots have `promotion_policy_version is null` and `merchant_discount_centavos = 0` |
| V27 | Release gate | All | `cd services/api && ./mvnw verify`, then `pnpm lint`, `pnpm typecheck`, `pnpm check:api`, `pnpm test`, `pnpm build`, `pnpm scan:secrets`, `pnpm e2e` | All green |

**V21's query.** The dropped set is not a column on the selection row, but it is fully recoverable: every application has a `promotion_reservations` row (`V19` gives one even to an unlimited campaign, as its redemption ledger), and a superseded application is exactly one whose reservation is `RELEASED` with reason `SUPERSEDED`. So the invariant becomes an equality between the snapshot's recorded merchant discount and the sum of its non-superseded applications:

```sql
select count(*)
  from calculation_snapshots s
  join orders o
    on o.restaurant_id = s.restaurant_id and o.frozen_calculation_snapshot_id = s.id
 where s.vat_exempt_centavos + s.discount_centavos > 0
   and s.merchant_discount_centavos <> (
       select coalesce(sum(a.discount_centavos), 0)
         from order_promotion_applications a
         join promotion_reservations r
           on r.restaurant_id = a.restaurant_id and r.order_id = a.order_id and r.application_id = a.id
        where a.restaurant_id = o.restaurant_id and a.order_id = o.id
          and not (r.state = 'RELEASED' and r.release_reason = 'SUPERSEDED'));
```

A non-zero result means a snapshot granted a statutory benefit while still counting a superseded campaign's discount, which is the stacking this workstream removes. Run it as a release-gate query and as an assertion inside `DiscountSelectionPersistenceIT`.

Release-2 additions: a quote-comparison integration test asserting the adapter of 9.8 and the checkout selection agree for the same cart; a `422` test for a `MERCHANT` preference that pays more, asserting the detail names the statutory payable; a **status-discrimination test** asserting that the two selector failures do not collapse onto one HTTP code — a `MERCHANT` preference that pays more answers `422`, while a `CANCELLED` claim status reaching the selector answers `500` and writes nothing, which is what proves `CheckoutService.start` catches `UnlawfulDiscountPreferenceException` and not `IllegalArgumentException` (8.1, 10.2, 18); a preference-honoured test on both the checkout and the decision path, including the release-2 `NO_STATUTORY_BENEFIT`-with-`STATUTORY`-preference copy of 11.1; and a Playwright case where the diner chooses the statutory option over a cheaper-looking deal.

**Recorded substitution, release 2 as built - the `CANCELLED` half of the status-discrimination test.** The `422` half is asserted as written (`PublicPromotionIT` at the HTTP boundary, `CheckoutIT` at the service seam). The `CANCELLED` half is **not** asserted as an HTTP `500`, because no caller can reach it: `createPending` always builds its `SelectionInput` from a claim it has just saved as `PENDING`, and `decide` locks the claim and refuses a non-`PENDING` status with `409` before the selector runs, so a `CANCELLED` status is structurally unreachable through both writing paths - which is exactly why 9.5 calls it a programming error. What is asserted instead: `StatutoryDiscountPersistenceIT` hands the selector a `CANCELLED` `SelectionInput` directly and pins `IllegalArgumentException` (not `UnlawfulDiscountPreferenceException`), plus the V14 cancelled-claim query at `0`; and `CheckoutIT` drives a different `IllegalArgumentException` out of the same `createPending` call site and pins that it escapes uncaught, so the global handler answers `500` and nothing is stored. Together those pin the property this row exists for - the two selector failures do not collapse onto one HTTP code - without adding a test-only seam to make an unreachable status reachable. Read this row as satisfied by that pair, not by a literal `CANCELLED`-to-`500` case.

---

## 18. Error and concurrency handling

Each failure names its condition, whether it is recoverable, what the caller receives, and whether and at what level it is logged. Nothing is "handled appropriately".

| Operation | Failure condition | Recoverable | Caller receives | Logged |
|---|---|---|---|---|
| Read candidate facts | the order has no line snapshots | No — corrupted data | `500` | ERROR by the global handler, with the order id only |
| Read candidate facts | per-application footprints do not add up to the stored line discounts (impossible under C3) | No — fail closed, write nothing | `500` | ERROR: "promotion footprints do not add up to the stored line discounts", order id only |
| Candidate arithmetic | `Math.addExact`/`subtractExact` overflow, surfacing as `StatutoryDiscountCalculator`'s `IllegalArgumentException("The order amount is too large")` | No — and unreachable in practice, because `OrderPricingService` already refuses an over-large order total with `OrderRules.invalid("The order total is too large.")`, a `BAD_REQUEST` `ApiProblemException` raised during pricing, before any candidate is built | `500` on both the checkout and the decision path; nothing is written. No handler translates it: `ApiProblemHandler` has no `IllegalArgumentException` handler, so `handleUnexpected` renders it as an opaque `500`, and no `catch (IllegalArgumentException)` is added anywhere on either path — 10.2 forbids a catch wider than `UnlawfulDiscountPreferenceException`, and a wider one would also swallow `requireOrder` and `required(...)` | ERROR, order id only |
| Selector | preference `MERCHANT` while the merchant option pays more (rule 5, release 2) | Yes — resubmit with `BEST` or `STATUTORY` | `422` naming the lower statutory amount, from `UnlawfulDiscountPreferenceException` caught by `CheckoutService.start` and only there | INFO, amounts only |
| Selector | the claim status is `CANCELLED` (the precondition of 9.5) | No — programming error; no caller catches it | `500` | ERROR, order and claim id only |
| Selector | the order does not belong to the tenant, or a required claim field is blank (`requireOrder`, `required`, both pre-existing `IllegalArgumentException`s in the same method) | No — programming error or a bypassed validator | `500` | ERROR |
| Selector | preference or intent is not a known enum value | Yes | `400` from the contract and Bean Validation | none |
| Write snapshot | the order is already frozen | No | `500` "The order calculation is frozen", as today | ERROR |
| Write selection | the selection disagrees with its snapshot, or a reason/option rule is broken | No — the whole transaction rolls back and nothing is written | `500` | ERROR, `integrity_constraint_violation` |
| Write selection | a second selection for one snapshot | No — impossible in practice, since a snapshot id is created in the same transaction | `500` | ERROR |
| Claim decision | two ADMINs decide concurrently | Yes — refresh and retry | `409` "The discount claim changed. Refresh it and try again.", from the existing row lock plus optimistic version check | INFO |
| Claim decision | the claim is already terminal | Yes — idempotent for the same target status, `409` for a different one | as today | INFO |
| Release superseded capacity | a hold was settled by another transaction first | Yes — idempotent; `settle` returns false and nothing changes | the decision still commits | WARN: "a superseded promotion hold was already settled". This should be unreachable, because no payment can exist while the claim is pending and a freeze requires a final snapshot |
| Redeem on payment | a hold is `RELEASED` with `SUPERSEDED` | n/a — skipped by design | redemption proceeds for the other holds | DEBUG |
| Checkout | a limited campaign has no capacity left | Yes — review the order and retry | `409`, before any selection work and before any provider call, as today | INFO |
| Expiry sweep | a promoted, claimed order's hold lapses before review | No for that order | the order becomes `PAYMENT_FAILED` and the claim `CANCELLED`, as today | INFO, by the existing job |
| Quote comparison (release 2) | anything at all | Yes | the quote degrades to the merchant-only answer it returns today; a quote is advisory and must never fail a cart | WARN |

Concurrency properties, all inherited rather than invented:

- The whole checkout, including the provisional snapshot and selection, is one `READ_COMMITTED` transaction under the per-`clientRequestId` advisory lock, so a replay never evaluates or selects again.
- Capacity is taken under a per-promotion row lock in promotion-id order, and `releaseApplications` reuses that order, so no new deadlock cycle is introduced.
- A claim decision holds the claim row lock for the whole transaction, so the snapshot, the selection and the capacity release commit together or not at all.
- The deferred constraint triggers fire at commit, which is the only point at which the snapshot, the selection and the promotion rows are all present.

---

## 19. Security and privacy

- No new personal data is collected, stored or displayed. The claim evidence model, its AES-GCM envelope bound to tenant and claim, the masked reference and the no-ID-image rule are untouched.
- The release-2 quote intent is a claim **type** only. It carries no name, no ID type and no ID reference, it creates no claim, and it stores nothing, so the quote endpoint stays anonymous and uncacheable exactly as it is today.
- `order_discount_selections` contains only amounts, enum codes, counts and foreign keys. It holds no evidence, no campaign name and no customer identity.
- Customer-facing views keep carrying no promotion, campaign, revision or budget identifier. The selection view exposes amounts and reason codes only.
- New log lines carry the selected option, the reason, both candidate payables, the forgone amounts and the excluded-line count. They must never carry a claimant name, an ID reference, an order access token or a campaign identifier. `pnpm scan:secrets` and V25 cover this.
- Authorization is unchanged: the claim queue and the decision remain `ADMIN`-only through the existing `@PreAuthorize` on `StaffDiscountClaimService`; the public surfaces remain scene-token and order-token scoped; every new query is tenant-scoped by `restaurant_id` in its predicate.
- The statutory rates and the VAT multiplier stay compile-time constants (C12), so no merchant configuration can reduce a statutory entitlement — QD-08 and the governing document's "a merchant cannot use promotional terms to eliminate a statutory entitlement".

---

## 20. Rollout in the two approved releases

### Release 1 — stop the stacking

Scope: `V23`; the pure selector and its records, including the `DiscountPreference` type it takes (always `BEST` here); `StatutoryDiscountService.createPending` reduced to the three-argument form of 10.2 and `decide` rewritten around the selector; `CalculationSnapshot.CALCULATION_VERSION` at `3.0`; `ReleaseReason.SUPERSEDED`, the two added `heldBy` columns, `releaseApplications` and the `redeem` skip; selection exposed on the checkout, public-order and staff-claim responses; the `granted` flag on the order's promotion list (11.4); the customer breakdown keyed to the reason codes of 11.1 and the staff review panel explaining the outcome and the reward/bundle split; the contract and the generated client; the two runbooks; the test and fixture changes of section 14.

Not in release 1: any pre-checkout comparison, any customer preference, `V24`, the quote intent.

Shippable on its own because it removes the one conflicting behaviour, satisfies SC-09, PWD-08, TAX-04, PR-12 and QD-09, and automatically selects the lower payable so no diner is left worse off by the change itself. Exit criteria: V1–V27 green, the runbooks updated, and U6 sign-off obtained before production enablement.

### Release 2 — comparison, recommendation and customer selection

Scope: `V24` and the `StatutoryClaim` preference field it backs (8.4); the quote claim intent, the `SelectionInput.fromEvaluation` adapter of 9.8 and `statutoryComparison`; the `preference` on the claim request, the fingerprint bump to `v6`, and the `422` for an unlawful preference; `DiscountChoice.tsx` and the quote-side surfacing; `DiscountSelection.customerPreference` on the contract and the preference plus recommendation on the staff panel; the `CUSTOMER_SELECTED_*` reasons.

This is what satisfies SC-08, PWD-07, PR-13, TAX-07, ON-06, QD-02, QD-03, QD-04 and QD-05, and the governing document's section-9 steps 6 to 8.

Both releases leave the no-claim merchant path unchanged in behaviour and amounts.

---

## 21. Summary of files to change

**Backend, new (all release 1):** `discount/BestEligibleDiscountSelector.java`, `discount/DiscountSelection.java`, `discount/RecordedDiscountSelection.java`, `discount/DiscountSelectionOption.java`, `discount/DiscountSelectionReason.java`, `discount/DiscountPreference.java`, `discount/UnlawfulDiscountPreferenceException.java`, `discount/SelectionInput.java` with its line, application and adjustment records, `discount/OrderDiscountSelection.java`, `discount/OrderDiscountSelectionRepository.java`.

`UnlawfulDiscountPreferenceException` is created in **release 1** for the same reason as `DiscountPreference`: rule 5 of 9.5 is written against it from the first commit. Release 1 never throws it, because it always passes `BEST`. What release 2 adds is the `catch` in `CheckoutService.start` and the `422` it maps to (10.2, 12.4).

`DiscountPreference` is created in **release 1**, not release 2: `SelectionInput` carries it and the selector's rules 3 to 5 are written against it from the first commit, with release 1 always passing `BEST`. What release 2 adds is the persisted column, the request field and the two `CUSTOMER_SELECTED_*` outcomes, not the type.

`RecordedDiscountSelection` is created in **release 1** and is the only selection shape that leaves the `discount` package: it is the Java component the three `StatutoryDiscountService` records, `DiscountClaimViews.CalculationView`, `PublicOrderView.Calculation`, `PendingCheckout` and `CheckoutStart.Calculation` all carry, and it fills the contract's `DiscountSelection` schema (8.1, 12.1, 12.3). Its `customerPreference` component exists from release 1 so the record shape never moves, and it is populated only from release 2 (8.1, 12.2). `ph.quickdish.api.payment` already imports `ph.quickdish.api.discount.StatutoryCalculation`, so `CheckoutStart` carrying it adds no new cross-package direction, and `RecordedDiscountSelection` is neither an `@Entity` nor a `Repository`, so `featuresDoNotUseEachOthersEntitiesOrRepositories` permits it for the reason 8.1 already gives. `discount/DiscountSelection.java` is not a response component on any path; its only consumer outside the package is the release-2 quote comparison (8.1, 12.3).

`BestEligibleDiscountSelector` is annotated `@Component`, following `PromotionEngine` rather than `StatutoryDiscountCalculator`, because two services in two packages inject it; 8.1 states the choice and why the `new`-ed alternative is not a second permitted reading.

**Backend, modified in release 1:** `discount/StatutoryDiscountService.java` (the two readers, the **injected** `BestEligibleDiscountSelector` — a new constructor dependency, per 8.1 — and the selector call, the reduced `createPending`, the rewritten `decide`, `findCurrentCalculation` and `createRegularCalculation` for the selection component of 12.3 — the first reads the stored row, the second passes a literal `null`, and omitting the first is what would leave the repeated-checkout and payment-start responses unexplained — and the injected `EntityManager` of 9.1, which is the first `EntityManager` in the service), `discount/CalculationSnapshot.java` (the `3.0` constant and its replaced Javadoc, 8.6), `discount/DiscountClaimViews.java`, `discount/StaffDiscountClaimService.java`, `ordering/CheckoutService.java` (the claimed branch at `:182` carries `claim.selection()`, and `legacyCalculation` at `:213` passes a literal `null`; `replay` and `resume` need no edit of their own because both take their `CurrentCalculation` from `findCurrentCalculation` — 12.3), `ordering/PendingCheckout.java` (the nullable `RecordedDiscountSelection` component, passed at all three `new PendingCheckout(` sites — 12.3), `payment/CheckoutStart.java` (the nullable component on the nested `Calculation`, the second parameter on `Calculation.from`, and the trailing `RecordedDiscountSelection selection` parameter on all three public factories — `ready`, `awaitingVerification` and `confirmed`; this is the record that actually puts the selection on the wire, since both checkout routes return `ResponseEntity<CheckoutStart>` — 12.3), `payment/PaymentCheckoutService.java` (the three factory call sites at `:92`, `:122` and `:134-135` each pass `pending.selection()` — 12.3), `ordering/PublicOrderService.java`, `ordering/PublicOrderView.java`, `promotion/PromotionReservationService.java`, `promotion/PromotionApplicationService.java` (the `granted` flag of 11.4, which converts `findForOrder` to a `JdbcClient` projection and adds that dependency — this is a release-1 change, not a release-2 one).

**Backend, modified in release 2:** `discount/StatutoryClaim.java` (the `customerPreference` field and the `pending(...)` parameter of 8.4), `discount/StatutoryDiscountService.java` (the `ClaimEvidence` preference component), `discount/DiscountClaimViews.java` and `discount/StaffDiscountClaimService.java` (surfacing the preference for 11.3), `ordering/CheckoutRequest.java`, `ordering/StartCheckoutCommand.java`, `ordering/CheckoutService.java` (fingerprint `v6`), `promotion/PromotionQuoteRequests.java`, `promotion/PromotionQuoteViews.java`, `promotion/PromotionQueryService.java` (the read-only quote comparison method **and** its caller `quote`, plus the injected `BestEligibleDiscountSelector`, which is a bean because 8.1 annotates it `@Component` — the method lives here rather than on `PromotionApplicationService` because that service injects this one, so the other direction is a bean cycle; 8.1, 9.8, 12.3), `promotion/PublicPromotionController.java`. `promotion/PromotionApplicationService.java` is **not** in this list: its release-1 change stands, and release 2 adds nothing to it.

**Unmodified on purpose, in both releases:** `discount/StatutoryDiscountCalculator.java`, `discount/StatutoryCalculation.java`, `discount/StatutoryCalculationInput.java`, `discount/StatutoryPolicy.java`, `discount/MerchantAdjustment.java`, `discount/ClaimEvidenceCipher.java`, `promotion/PromotionEngine.java`, `promotion/PromotionAnalyticsService.java`, `ordering/PayableOrderService.java`, `ordering/OrderPricingService.java`. `discount/StatutoryClaim.java` is unmodified in release 1 only; see the release-2 list above.

**Migrations:** `V23__discount_selection.sql`, `V24__discount_preference.sql`.

**Contract and client:** `contracts/openapi/quickdish.yaml`, regenerated `packages/api-client/src/generated/schema.d.ts`.

**Customer web:** `features/checkout/CalculationBreakdown.tsx` (`claimType` replaces `label`, gains `selection`, gains R1 to R4, its heading drops from `<h2>` to `<h3>`, and it becomes the single breakdown for both surfaces), `features/checkout/PaymentSummary.tsx` (gains the `claimType` and `selection` props, and renders `CalculationBreakdown` in place of its whole `<dl>` once an authoritative calculation exists **and** the selection is non-null, keeping today's rows when it is null — 11.1), `features/checkout/CheckoutSummary.tsx` (passes `selection` from the authoritative calculation and `claimType` from the claim it submitted — 11.1), `features/checkout/checkout-client.ts` (`calculationSchema` gains the nullable `selection` object, with all ten fields of 12.1 including the nullable `customerPreference`; without it the field is stripped at runtime and absent from `StartedCheckout` at compile time — 11.1, 12.1), `lib/customer-api.ts` (`checkoutCalculationSchema` gains the nullable `selection` object with all ten fields of 12.1; it is the BFF hop between `CheckoutStart` and `checkout-client.ts`, and it strips the field with nothing failing at build time, so `checkout-client.ts`'s edit is inert without this one — 11.1, 12.1), `features/order/OrderStatus.tsx` (its inline `StatutoryDiscountStatus` breakdown is replaced by `CalculationBreakdown` per 11.1, which also drops the wrapper's `role="region"` and `aria-label` and its `<h3>` calculation title so the page carries one labelled region and one heading per breakdown; its `!claim || !calculation` early return is unchanged, so this call site keeps no null-selection gate of its own and a historical `2.0` claimed order still renders its stored amounts — 11.1; and the `MerchantSavings` render gate moves per 11.4), `features/order/order-schema.ts` (the `granted` flag of 11.4 **and** the nullable `selection` object of 12.1, parsed with `selectedOption` and `reason` as zod enums over the published values) and `features/order/order-model.ts` (the granted-only fallback of 11.4); release 2 also `features/checkout/DiscountChoice.tsx` (new), `features/checkout/StatutoryClaimForm.tsx`, `features/checkout/checkout-request.ts`, `features/promotions/use-cart-quote.ts`, `features/promotions/PromotionQuote.tsx`, `features/promotions/promotion-schema.ts` (`promotionQuoteSchema` gains the nullable `statutoryComparison` object of 12.2; its `z.ZodType<PromotionQuote>` annotation makes the omission a `pnpm typecheck` failure, and the same schema serves the BFF at `customer-api.ts:285` and the browser at `use-cart-quote.ts:74`, so one edit covers both).

No customer-web route handler is listed in either release, because every one of them forwards the whole object it received: the two checkout routes forward `calculation: checkout.calculation` and the order route forwards `result.order`.

**Staff web:** `features/discounts/DiscountClaimReviewPanel.tsx`, `features/discounts/VerifyClaimDialog.tsx`, `features/discounts/RejectClaimDialog.tsx`, `features/discounts/discount-view.ts`, `features/shared/admin-schemas.ts` (`discountCalculationSchema` gains the nullable `selection` object of 12.1; `discountClaimDetailSchema`'s `z.ZodType<components["schemas"]["DiscountClaimDetail"]>` annotation makes the omission a `pnpm typecheck` failure, so this one cannot ship stripped — unlike the customer-web BFF schema of 12.1).

**Docs:** `docs/runbooks/statutory-discounts.md`, `docs/runbooks/merchant-promotions.md`.

---

## 22. Responses to the independent builder reviews

Nine review rounds have been answered. All nine are recorded, because each round's findings came out of what the previous round's revision changed, and a reader tracing why a particular sentence is worded the way it is needs the chain.

### 22.1 Round 9 — revision 9

Review: `.agents/tasks/discount-compliance-selection-design-review.md` and its machine gate `.json`, verdict `CHANGES_REQUESTED`, 0 HIGH, 1 MEDIUM, 2 NIT, with all three round-8 findings and the two round-3 supplemental findings in `.agents/tasks/discount-compliance-selection-design-review-supplement.md` confirmed closed. **All three findings are confirmed and addressed; none is backlogged and none is dismissed.** All three are the same omission in three forms: section 21 is meant to be the exhaustive file list, and three hand-written zod schemas that parse a shape this design adds a field to were missing from it. The MEDIUM is the one that is not caught at build time, and it is the same defect class as round 8's finding 1, one hop further out — round 8 carried the selection from `PendingCheckout` into the `CheckoutStart` response body, and `apps/customer-web` is a BFF that re-parses that body through a schema of its own before the browser sees it. Nothing touches Approach A, the selector's rules, the candidate identities or the arithmetic.

Every claim the review made about existing code was re-checked against source in this revision before being acted on, and every one held. `customer-api.ts:153` is `const checkoutCalculationSchema = z.object({...})` over exactly the nine `CheckoutCalculation` amounts with no `z.ZodType` annotation; `:164` folds it into `checkoutStartSchema`, also unannotated; `:173` exports `type CheckoutStart = z.infer<typeof checkoutStartSchema>`, derived from the schema rather than from `components["schemas"]["CheckoutStart"]`; `startCheckout` parses the API body at `:200` and `startExistingOrderPayment` at `:211`. Both BFF route handlers answer the browser from the already-parsed object — `app/api/checkout/[scene]/route.ts:81-82` and `app/api/orders/[orderId]/payment/route.ts:29-31` each serialize `calculation: checkout.calculation` — so neither needs an edit, and the order path is genuinely different: `app/api/orders/[orderId]/route.ts:24` forwards `result.order` whole and `fetchPublicOrder` (`customer-api.ts:322`) parses with the same `publicOrderSchema` the browser uses, so one edit covers both ends there. `admin-schemas.ts:29` is an unannotated `discountCalculationSchema` nested inside `discountClaimDetailSchema` at `:30`, which **is** annotated `z.ZodType<components["schemas"]["DiscountClaimDetail"]>`, and `DiscountClaimWorkspace.tsx` passes it to `adminRequest` at `:39`, `:48` and `:55` while `DiscountClaimReviewPanel.tsx:5` types its prop as the generated `DiscountClaimDetail`. `promotion-schema.ts:55` is `export const promotionQuoteSchema: z.ZodType<PromotionQuote> = z.object({...})` with `PromotionQuote` bound to the generated type at `:14`, and it serves both `customer-api.ts:285` and `use-cart-quote.ts:74`. No approved decision in section 6 changed, no rejected alternative in section 7 was reopened, and no unresolved question in section 16 was answered or had its gate weakened.

| # | Severity | Response | Where |
|---|---|---|---|
| 1 | MEDIUM | **Addressed** with the review's three edits. 12.1's count is corrected from two hand-written front-end schemas to three on the customer side, and the new opening paragraph states that one of them sits in the BFF **upstream** of the others, names the file and line numbers, and states why the `checkout-client.ts` edit is inert on its own: with the field stripped at `customer-api.ts:153` and the browser schema spelled required-nullable as 12.1's own house style requires, `startedSchema.safeParse` fails and every checkout answers `unavailable`; spelled optional it is null on every claimed order and 11.1's no-claim gate fires on all of them, failing goal 8, QD-05 and U4's release-1 mitigation on the first surface the diner sees. The paragraph also records the asymmetry so the fix is not over-applied — the order path needs exactly one schema edit — and that neither route handler changes, because both already forward the whole calculation object. 11.1 gains a bullet stating the same requirement at the point of use, with both failure spellings and V22 named as a backstop rather than a specification. 21's release-1 customer-web list gains `lib/customer-api.ts`, and a following sentence says why no route handler is listed in either release. | 11.1, 12.1, 21 |
| 2 | NIT | **Addressed** with the review's sentence. 21's staff-web list gains `features/shared/admin-schemas.ts`, with the note that `discountClaimDetailSchema`'s `z.ZodType<components["schemas"]["DiscountClaimDetail"]>` annotation makes the omission a `pnpm typecheck` failure, so this one cannot ship stripped — unlike the customer-web BFF schema. 12.1 also names it as the fourth hand-written schema that parses this shape, so the section's count is complete on both sides and the build-caught versus not-caught split is stated once. | 12.1, 21 |
| 3 | NIT | **Addressed** with the review's sentence. 21's release-2 customer-web list gains `features/promotions/promotion-schema.ts`, with its `z.ZodType<PromotionQuote>` annotation making the omission a `pnpm typecheck` failure and the note that the same schema serves the BFF at `customer-api.ts:285` and the browser at `use-cart-quote.ts:74`, so one edit covers both ends of the quote path. | 21 |

**No finding in this round changed the design's substance.** Finding 1 replaced one paragraph, added one bullet and added one file to one list; the two NITs added one file each. The approach, the eight approved rules, the two-release split, the eleven follow-on boundaries and the six unresolved questions with their production gates are untouched. No contract schema, no amount, no selector rule and no verification row moved.

### 22.2 Round 8 — revision 8

Review: `.agents/tasks/discount-compliance-selection-design-review.md` and its machine gate `.json`, verdict `CHANGES_REQUESTED`, 0 HIGH, 2 MEDIUM, 1 NIT, with all three round-7 findings and the two round-3 supplemental findings in `.agents/tasks/discount-compliance-selection-design-review-supplement.md` confirmed closed. **All three findings are confirmed and addressed; none is backlogged and none is dismissed.** Both MEDIUMs are carry-through gaps one hop beyond where round 7's finding 1 stopped: the enumeration reached `CurrentCalculation` and `PendingCheckout` but not the response body itself, and the one rule about which Java type crosses the `discount` package boundary was stated twice in a form the release-2 quote wiring contradicts. Neither touches Approach A, the selector's rules, the candidate identities or the arithmetic.

Every claim the review made about existing code was re-checked against source in this revision before being acted on, and every one held. `PublicCheckoutController:45` and `PublicPaymentStartController:32-36` both return `ResponseEntity<CheckoutStart>`, so `CheckoutStart` — not `PendingCheckout` — is the serialized checkout body on both routes. `CheckoutStart` is a record in `ph.quickdish.api.payment` that already imports `ph.quickdish.api.discount.StatutoryCalculation`; its nested `Calculation` (`:40`) carries exactly the nine amounts `quickdish.yaml:4401` declares on `CheckoutCalculation` under `additionalProperties: false`, and is built by the one package-private factory `Calculation.from(StatutoryCalculation)` (`:43`). The three public factories take a `StatutoryCalculation` and nothing else — `ready` (`:23`), `awaitingVerification` (`:28`), `confirmed` (`:34`) — and their three call sites in `PaymentCheckoutService` all pass `pending.calculation()`: `:92` in `start` after `pending.awaitingVerification()`, and `:122` and `:134-135` in the private `startPayment` reached from both `start` and `startExisting` (`:104`). `PendingCheckout` is constructed in exactly three places, `CheckoutService:191`, `:206` and `:226`, with the `CurrentCalculation` local named `currentCalculation` in `start` and `current` in `replay` and `resume`. `PromotionQueryService` is declared `package ph.quickdish.api.promotion;` at `:1`, so the selector's result is held outside the `discount` package on the release-2 quote path. No approved decision in section 6 changed, no rejected alternative in section 7 was reopened, and no unresolved question in section 16 was answered or had its gate weakened.

| # | Severity | Response | Where |
|---|---|---|---|
| 1 | MEDIUM | **Addressed** with the review's resolution. 12.3's release-1 sentence now names `CheckoutStart` and its nested `Calculation` as the checkout response, and says plainly that a component on `PendingCheckout` alone changes nothing a client can see. The source table gains two Carry-through rows: the three `new PendingCheckout(` sites (`:191`, `:206`, `:226`) with the `CurrentCalculation` local each has in scope, and `CheckoutStart.Calculation.from` with the nullable component on `Calculation`, the second parameter on `from`, the trailing `RecordedDiscountSelection selection` parameter on all three public factories, and the three `PaymentCheckoutService` call sites passing `pending.selection()`. The `findCurrentCalculation` Read row is corrected to name `CheckoutStart.awaitingVerification` (`:92`) alongside `confirmed` (`:122`) and `ready` (`:134-135`), which is the factory that answers a replayed claimed checkout and the `AWAITING_VERIFICATION` panel. 11.1 gains the paragraph stating that all three ways the checkout surface can be answered reach the browser as a `CheckoutStart`, so the no-claim gate would otherwise fire on every claimed checkout rather than only a replayed one. 21's release-1 backend list adds `payment/CheckoutStart.java` and `payment/PaymentCheckoutService.java` with the exact edits, and records why the boundary test permits the component there. No amount changes and `CheckoutStart.toString()` is untouched, so no selection amount can reach a log. | 11.1, 12.3, 21 |
| 2 | MEDIUM | **Addressed** with the review's first option, which needs no new type and leaves 9.8 and 12.3 as they are. 8.1's bold rule now reads that `DiscountSelection` never leaves the package **on a response path**, and names the single exception: the release-2 quote comparison, a read-only method on `PromotionQueryService` that reads `selectedOption`, `excludedRewardLineCount` and the two candidates' `payableCentavos()` to build `statutoryComparison` (12.2) and persists nothing — which is why the record is declared `public`. The `RecordedDiscountSelection` Javadoc in the same snippet carries the same qualification and states that the quote publishes only the derived comparison amounts, never a candidate calculation or a superseded application id. 21's rule becomes "`discount/DiscountSelection.java` is not a response component on any path; its only consumer outside the package is the release-2 quote comparison (8.1, 12.3)". | 8.1, 21 |
| 3 | NIT | **Addressed** with the review's sentence. 11.1's `calculationSchema` list is extended to all ten fields of 12.1, including the nullable `customerPreference` zod enum that 12.1 requires both front-end schemas to parse from release 1, with the reason the omission matters: two different `selection` prop shapes at `CalculationBreakdown`'s two call sites, and the release-2 `NO_STATUTORY_BENEFIT`-with-`STATUTORY`-preference sentence unbuildable on the checkout panel. 21's `checkout-client.ts` entry says "all ten fields" so the two places agree. | 11.1, 21 |

**No finding in this round changed the design's substance.** Finding 1 extended one enumeration by two rows and one file list by two files, finding 2 qualified one sentence in two places, and finding 3 added one field to one list. The approach, the eight approved rules, the two-release split, the eleven follow-on boundaries and the six unresolved questions with their production gates are untouched.

### 22.3 Round 7 — revision 7

Review: `.agents/tasks/discount-compliance-selection-design-review.md` and its machine gate `.json`, verdict `CHANGES_REQUESTED`, 0 HIGH, 2 MEDIUM, 1 NIT, with both round-6 findings and the two round-3 supplemental findings in `.agents/tasks/discount-compliance-selection-design-review-supplement.md` confirmed closed. **All three findings are confirmed and addressed; none is backlogged and none is dismissed.** All three land in section 12 and all three come out of what round 6's revision added — the response-side record now exists, and the two statements that place it were each incomplete in a way an implementer could not resolve from the document. None touches Approach A, the selector's rules, the candidate identities or the arithmetic.

Every claim the review made about existing code was re-checked against source in this revision before being acted on, and every one held. `CurrentCalculation` is constructed in **four** places, not one: `StatutoryDiscountService:90` in `createRegularCalculation`, `StatutoryDiscountService:228` in `findCurrentCalculation`, `CheckoutService:182` in `start`'s claimed branch and `CheckoutService:213` in `legacyCalculation`. `CheckoutService.replay` takes its value from `discounts.findCurrentCalculation(earlier.tenantId(), earlier.getId())` at `:202` with `legacyCalculation(earlier)` as the fallback, and `CheckoutService.resume` does the same at `:224`; `PaymentCheckoutService.startExisting` calls `checkouts.resume` at `:104` and hands `pending.calculation()` to `CheckoutStart.confirmed` at `:122` and `CheckoutStart.ready` at `:134-135`. `services/api/src/main/resources/application.yml` configures Jackson only under `deserialization.fail-on-unknown-properties`, with no `serialization` or `default-property-inclusion` key, so response inclusion is the default `ALWAYS`. The contract's nullable house style is `oneOf: [<schema>, type: 'null']` with the field kept in `required`, as `CheckoutStart.checkoutUrl` does at `quickdish.yaml:4446-4452` against the `required` list at `:4435`. And `decide` returns only through `toView` — at `:174` for the idempotent repeat and at `:202` after the snapshot write — so `toView` is the single `ClaimView` construction on that path. No approved decision in section 6 changed, no rejected alternative in section 7 was reopened, and no unresolved question in section 16 was answered or had its gate weakened.

| # | Severity | Response | Where |
|---|---|---|---|
| 1 | MEDIUM | **Addressed** with the review's resolution. 12.3's "exactly two sources, and no path mixes them" is replaced by "exactly two sources — the selector's result on a write, the stored row on a read — and every method that builds one of the three records is listed below", and the table gains the three missing construction sites: a second **Read** row for `findCurrentCalculation`, which reads the stored row the same way `toView` does and is what carries the selection onto `replay`, `resume` and so onto the repeated-checkout and payment-start responses; a **Carry-through** row for `CheckoutService.start`'s claimed branch at `:182`, which takes `claim.selection()` with no second read; and an **Always null** row for `createRegularCalculation` and `legacyCalculation`. 12.3's nullable paragraph now names the two null shapes exactly and states that a claimed `3.0` order is never one of them on any path. 11.1 gains the paragraph that makes its no-claim gate safe to read: a claimed order is answered by `start`, `replay` or `resume`, all three carry the selection, and the gate's condition is "no claim" rather than "no selection carried through". 21 adds `findCurrentCalculation` and `createRegularCalculation` to the release-1 `StatutoryDiscountService` entry and records the two `CheckoutService` sites. V17 gains a replayed `awaiting-verification` case that must render the breakdown and must render no "VAT exemption −₱0.00" row on a merchant-wins fixture. | 11.1, 12.3, 17 (V17), 21 |
| 2 | MEDIUM | **Addressed** with the review's first option, which is the one that keeps 8.1's "the record shape never moves" intact. 12.1's release-1 `DiscountSelection` schema now declares `customerPreference` as `oneOf: [DiscountPreference, type: 'null']` and lists it in `required`, and the `DiscountPreference` enum schema moves into release 1 with it. A new paragraph states why: the schema is `additionalProperties: false`, `RecordedDiscountSelection` is serialized straight into three response bodies, Jackson's inclusion is the default `ALWAYS`, and nothing in the pipeline would catch the forbidden tenth property — `OpenApiContractTest` reads only the YAML, `pnpm check:api` only regenerates `schema.d.ts`, and both front-end zod schemas strip unknown keys. The `@JsonInclude(NON_NULL)` alternative is recorded and rejected, because it would make this the one response field whose absence rather than null means "not recorded", against both the house convention and 11.3's "Not recorded" rendering. 12.2's two bullets are reduced to populating the field and reusing the existing enum, 8.1's description of the record now says all ten components including `customerPreference` and states the conformance reason, the `DiscountPreference` Javadoc records that the OpenAPI enum ships in release 1, 11.3 cites 12.1 for the field and 12.2 for the population, and both front-end zod sub-schemas parse the nullable field from release 1. | 8.1, 11.3, 12.1, 12.2 |
| 3 | NIT | **Addressed** with the review's sentence. 12.3 gains, under the table: `decide` builds its `ClaimView` through `toView`, so on that path the read mapping supplies the component — the selection row is inserted with `saveAndFlush` earlier in the same transaction, which is what makes `findByRestaurantIdAndSnapshotId` return the row this method just wrote; `toView`'s signature is unchanged, and the idempotent early return at `:174` uses the same read. The table's write row is clarified to describe the `OrderDiscountSelection` row and the selector mapping `decide` performs, not a second construction of the response component, so the two rows no longer appear to overlap. | 12.3 |

**No finding in this round changed the design's substance.** Finding 1 completed an enumeration and added one test case, finding 2 moved one contract field and one enum schema a release earlier without changing any Java shape, and finding 3 removed an ambiguity between two outcome-equivalent readings. The approach, the eight approved rules, the two-release split, the eleven follow-on boundaries and the six unresolved questions with their production gates are untouched.

### 22.4 Round 6 — revision 6

Review: `.agents/tasks/discount-compliance-selection-design-review.md`, verdict `CHANGES_REQUESTED`, 0 HIGH, 2 MEDIUM, 0 NIT, with all three round-5 findings and the two round-3 supplemental findings in `.agents/tasks/discount-compliance-selection-design-review-supplement.md` confirmed closed. **Both findings are confirmed and addressed; neither is backlogged and neither is dismissed.** Both sit on the response path rather than on the wiring, which is where every earlier round landed; neither touches Approach A, the selector's rules, the candidate identities or the arithmetic.

Every claim the review made about existing code was re-checked against source in this revision before being acted on, and every one held. `PublicOrderService.pricing` is a `JdbcClient` projection that left-joins `calculation_snapshots` and `statutory_claims` and builds `PublicOrderView.Calculation` from nine snapshot columns, with a null `calculation_version` as its no-calculation test (`PublicOrderService:110-141`); `StatutoryDiscountService.toView(TenantId, StatutoryClaim, CalculationSnapshot)` at `:205` is the private helper every `ClaimView` read goes through, reached from `findForOrder:141`, `findByClaimId:149` and `decide:174,202`, and it builds the view from the two entities; neither method runs the selector. `StatutoryCalculation` has a `payableCentavos()` accessor and eight other amount components, so the two candidate payables are projectable from the selector's result. `DiscountClaimViews.CalculationView` is the twelve-amount record the staff detail carries, with no selection component today. `TenantId` is `record TenantId(UUID value)` and `tenant.value()` is the house call at `StatutoryDiscountService:57,126,140,148,171`; `CalculationSnapshot.getId()` exists at `:115`. And the design's own E1 does have `M_K = 0` against a snapshot merchant discount of `30000`, while E3 has both at `5000`, so the two findings' halves are both in the document already. No approved decision in section 6 changed, no rejected alternative in section 7 was reopened, and no unresolved question in section 16 was answered or had its gate weakened.

| # | Severity | Response | Where |
|---|---|---|---|
| 1 | MEDIUM | **Addressed** with the review's resolution. 8.1 declares the response-side record `RecordedDiscountSelection` beside the selector's `DiscountSelection`, with the contract's ten published fields and nothing else, and states plainly that the selector's own result never leaves the `discount` package — it holds two whole `StatutoryCalculation` objects and the superseded application ids, which 8.2 does not persist in that shape and section 19 does not publish. The three reasons the selector's record cannot be the component are stated where the record is declared: it has no `selectionVersion` and no `provisional`, which are properties of the writing path; it has no `customerPreference`, which 8.2 forbids adding to it; and it cannot be rebuilt on a read, because `PublicOrderService.pricing` and `StatutoryDiscountService.toView` build their views from columns and entities without running the selector. 12.3 renames the component on all three `StatutoryDiscountService` records and adds a two-row table giving the source per path — the selector's result plus the version constant and the path's `provisional` on `createPending` and `decide`, the stored row through `OrderDiscountSelectionRepository.findByRestaurantIdAndSnapshotId` and through `pricing`'s added `left join order_discount_selections` on the other, with `order_discount_selections_snapshot_key` as the at-most-one-row property. 12.1 and 12.2 now say "the contract's `DiscountSelection` schema" where the subject is the published shape, so the schema name is unchanged and no client sees the distinction; 11.3 reads the preference from the contract field filled by `RecordedDiscountSelection.customerPreference`. 21 adds `discount/RecordedDiscountSelection.java` to the release-1 new-file list and records that `customerPreference` exists from release 1 and is populated only from release 2. | 8.1, 11.3, 12.1, 12.2, 12.3, 21 |
| 2 | MEDIUM | **Addressed** with the review's correction and its verification clause. 12.1's false equality is gone. The paragraph now states the true reason: the column is the audit trail of how `M_K` was composed and is **not** the granted merchant amount; the two coincide only on a `STATUTORY` selection, where the snapshot's `merchantDiscountCentavos` *is* `M_K` (9.4, E3's `5000`), while on a `MERCHANT` selection the snapshot carries `Σ m_i` and the column still carries `M_K` (E1's `30000` against `0`), which is the ordinary merchant-wins order rather than a corner. Publishing it would therefore put two amounts that differ on the common case onto one customer-facing object, while every reader that needs the granted merchant amount already has the calculation's own `merchantDiscountCentavos`. The paragraph also records that nothing else checks the column — 8.2's constraint only requires `>= 0`, the deferred agreement trigger does not read it, and V21's SQL reads the snapshot instead — so the rule is pinned by assertion: V4 gains "the selection row's `kept_merchant_discount_centavos` is `0`, not the snapshot's `30000`", and V8's E3 fixture gains the converse at `5000`, so the two rows together pin both halves. | 12.1, 17 (V4, V8) |

**Neither finding in this round changed the design's substance.** Finding 1 added one record declaration and made five sections agree on which type is which, and finding 2 replaced one wrong sentence and made a `not null` column testable. The approach, the eight approved rules, the two-release split, the eleven follow-on boundaries and the six unresolved questions are untouched.

### 22.5 Round 5 — revision 5

Review: `.agents/tasks/discount-compliance-selection-design-review.md`, verdict `CHANGES_REQUESTED`, 0 HIGH, 1 MEDIUM, 2 NIT, with all five round-4 findings and all thirteen round-3 findings — eleven primary and the two in `.agents/tasks/discount-compliance-selection-design-review-supplement.md` — confirmed closed. **All three findings are confirmed and addressed; none is backlogged and none is dismissed.** All three sit in the wiring and the mount decisions revision 4 introduced; none touches Approach A, the record shapes, the selector's rules or the arithmetic.

Every claim the review made about existing code was re-checked against source in this revision before being acted on, and every one held: `StatutoryDiscountCalculator` is `public final class` with no Spring stereotype, there is no `@Bean` method for it anywhere under `services/api/src/main/java` (the six `@Bean` declarations in the service are in `CredentialCipherConfiguration`, `PasswordEncoderConfiguration`, `SecurityConfiguration` and `StorageConfiguration`), and its only instantiation is `this.calculator = new StatutoryDiscountCalculator();` at `StatutoryDiscountService:37`; `PromotionEngine` is `@Component public final class` at `PromotionEngine:45-46` and is a constructor parameter of both `PromotionApplicationService:49` and `PromotionQueryService:87`; `PromotionQueryService` is in `ph.quickdish.api.promotion` (`:1`) while the selector and `SelectionInput` are in `ph.quickdish.api.discount`; `ModuleBoundaryTest`'s six `@ArchTest` rules flag only `@Entity` and `Repository` targets and say nothing about stereotypes; and `StatutoryDiscountStatus` early-returns on `!claim || !calculation` at `OrderStatus.tsx:192` and on nothing else. No approved decision in section 6 changed, no rejected alternative in section 7 was reopened, and no unresolved question in section 16 was answered or had its gate weakened.

| # | Severity | Response | Where |
|---|---|---|---|
| 1 | MEDIUM | **Addressed** with the review's preferred resolution. 8.1 no longer says "in the shape of `StatutoryDiscountCalculator`", which was the phrase that left the bean definition open. It now states the choice outright: `BestEligibleDiscountSelector` is `@Component public final class`, following `PromotionEngine` — the house precedent for a pure, stateless engine that more than one service in more than one package injects — and it is always constructor-injected, never `new`-ed. It holds its own `new StatutoryDiscountCalculator()` exactly as `StatutoryDiscountService` does, so the calculator's wiring is untouched, and unit tests still build the selector with `new`, so `@Component` costs nothing in testability. The `new`-ed alternative is recorded as weighed and rejected, with the explicit note that it is **not** a second permitted reading, because one of the two readings fails context startup with `NoSuchBeanDefinitionException` and takes V15 and V27 with it. 12.3 now says the injection works *because* 8.1 annotates the selector, and that the same bean serves both services. 21 names the injected selector in the release-1 `StatutoryDiscountService` entry, which previously said only "the selector call", and repeats the reason in the release-2 `PromotionQueryService` entry. 8.1's "exactly one dependency" count is restated as "one dependency on another feature package", so the Spring import does not read as a contradiction. | 8.1, 12.3, 21 |
| 2 | NIT | **Addressed** with the review's fix. 9.8's snippet is `public static SelectionInput fromEvaluation(...)`, with the reason stated: the only caller is `PromotionQueryService` in the `promotion` package while `SelectionInput` is in `discount`, so package-private would not compile; `SelectionInput` and both parameter types are already public, so the modifier publishes nothing new; and the two stored-row paths of 9.1, `createPending` and `decide`, build their input from inside the `discount` package and would not have needed it. | 9.8 |
| 3 | NIT | **Addressed** with the review's rule and its verification case. 11.1 now states that the null-selection gate belongs to `PaymentSummary` alone and must not be generalised into the component or copied to the order page, names the one shape that reaches the order page with a null selection and a non-null claim type — a pre-release-1 claimed order on a `QUICKDISH_CALCULATION_2.0` snapshot, which has no selection row — and states the rule for it: render every stored amount and say nothing about a comparison that was never made. It also records why R1, R3 and R4 already produce that outcome, and that gating a statutory row on `selection !== null` would erase a granted benefit from the order history of every historical claim. V17 gains the matching case, and 21's `OrderStatus.tsx` entry records that its `!claim \|\| !calculation` early return is unchanged and that this call site keeps no null-selection gate of its own. | 11.1, 17 (V17), 21 |

**No finding in this round changed the design's substance.** Finding 1 chose between two equivalent wiring shapes and made three sections agree on it, finding 2 added one keyword to a snippet, and finding 3 stated a rule the existing four rules already implied and gave it a test. The approach, the eight approved rules, the two-release split, the eleven follow-on boundaries and the six unresolved questions are untouched.

### 22.6 Round 4 — revision 4

Review: `.agents/tasks/discount-compliance-selection-design-review.md`, verdict `CHANGES_REQUESTED`, 0 HIGH, 3 MEDIUM, 2 NIT, with all thirteen round-3 findings — eleven primary and the two in `.agents/tasks/discount-compliance-selection-design-review-supplement.md` — confirmed closed. **All five findings are confirmed and addressed; none is backlogged and none is dismissed.** All three MEDIUM findings sit in the two places revision 3 rewrote, which is the release-2 quote wiring and the newly named checkout mount point; none touches Approach A, the record shapes, the selector's rules or the arithmetic.

Every claim the review made about existing code was re-checked against source in this revision before being acted on, and every one held: `PromotionQueryService.quote` (its own `bundleLines(...)`, `pricing.price(table, cart)`, `PromotionContext` and `engine.evaluate(context, candidates)` — it calls neither `PromotionApplicationService.bundleCart(...)` nor its `evaluate(...)`), the package-private `PromotionQueryService.BundleLines(List<CheckoutItems.Line>, List<BundleInstance>)`, `PromotionApplicationService`'s constructor (it injects `PromotionQueryService`), its `private static lineDiscounts(int, PromotionEvaluation)`, `OrderPromotions`' ten components, `OrderBundles.bundleOf(int)`, `PromotionEvaluation`'s seven components and its nested `AppliedPromotion`, `ComponentAdjustment` and `RewardLine`, `PromotionEngine.addRewardLine`'s `linePosition = cartLineCount + rewardLines.size()`, `PromotionContext`'s `lines`, `rewardProducts` and `bundles` components, `PromotionContext.BundleInstance.linePositions()`, `ph.quickdish.api.catalog.OrderableProduct` (a plain record, not an entity), `PromotionQueryService.view(...)`'s existing `discountByLine` fold, `spring-boot-starter-parent` 4.2.0 in `services/api/pom.xml` with no `allow-circular-references` anywhere under `services/api/src/main/resources`, `ModuleBoundaryTest`'s six rules, `PaymentSummary.tsx`'s five props and its whole `<dl>`, `CalculationBreakdown.tsx`'s `<section aria-label>`/`<h2>`/six rows, `CheckoutSummary.tsx`'s `authoritativeCalculation` phases, its `statutoryClaim` state and its `idle`-only `restoredPending`, `StatutoryClaimInput.type`, and `OrderStatus.tsx`'s `role="region"` wrapper and `<h3 className="cm-order__calc-title">`. One correction to the review's own fix is recorded in finding 1 below; it strengthens the finding rather than weakening it. No approved decision in section 6 changed, no rejected alternative in section 7 was reopened, and no unresolved question in section 16 was answered or had its gate weakened.

| # | Severity | Response | Where |
|---|---|---|---|
| 1 | MEDIUM | **Addressed**, and the review's suggested signature is corrected in one respect. The adapter now takes `fromEvaluation(PromotionContext context, PromotionEvaluation evaluation, StatutoryClaimType intent)` — the argument and the result of one `engine.evaluate` call, which is the pair `quote` actually holds — and 9.8 states why `OrderBundles`/`OrderPromotions` cannot serve: `quote` calls neither producing method, synthesising an `OrderPromotions` would duplicate the `private static lineDiscounts(...)` fold that 7.7 forbids, and re-routing through `PromotionApplicationService` is finding 2. The self-contradicting sentence is gone. **The correction:** the review proposed `(PricedOrder cart, List<BundleInstance> bundles, PromotionEvaluation evaluation, StatutoryClaimType intent)`, but that signature cannot map the second range. `PromotionEvaluation.rewardLines()` is a `List<RewardLine>`, not a `List<PricedLine>`, and a `RewardLine` carries no `taxTreatment` and no `statutoryDiscountEligible`; on the quote path nothing ever builds a `PricedLine` for a reward line, so those two fields are only reachable through `context.rewardProducts()`. `PromotionContext` carries the bundle instances, the reward products **and** the priced cart lines (`context.lines()` is `priced.lines()` in `quote`), so it replaces both of the first two parameters and removes the chance of a second cart. 9.8's per-line mapping is consequently split into two columns, one per record type, and the `merchantDiscountCentavos` row becomes the `componentAdjustments()` fold the review asked for — stated as the same fold `lineDiscounts(...)` and `view(...)` already perform. The reward test is now `RewardLine.linePosition()`, the position the engine itself assigned, so the boundary and the list agree without a second derivation. The widened cross-package imports are enumerated with the `featuresDoNotUseEachOthersEntitiesOrRepositories` argument for each, and 8.1's "exactly one dependency" count is scoped to the selector class so the two statements cannot be read as contradicting. | 9.8, 8.1 |
| 2 | MEDIUM | **Addressed** with the review's fix, verbatim in substance. 12.3 now states that the quote comparison is a read-only method on **`PromotionQueryService`**, not on `PromotionApplicationService`, gives the reason as a bean cycle — `PromotionApplicationService`'s constructor injects `PromotionQueryService`, Boot 4.2.0 defaults `spring.main.allow-circular-references` to false and nothing under `services/api/src/main/resources` sets it, so the context fails to start and takes V15 and V27 with it — and records that `PublicPromotionController` is no escape hatch because it holds neither a priced cart nor an evaluation. `PromotionQueryService` gains a `BestEligibleDiscountSelector` dependency, permitted because the selector is neither an `@Entity` nor a `Repository`. 9.8's wiring paragraph says the same thing from the adapter's side. 21's release-2 list now names `PromotionQueryService` for both the method and its caller and says explicitly that `PromotionApplicationService` is **not** in it. | 12.3, 9.8, 21 |
| 3 | MEDIUM | **Addressed** with the review's three decisions. 11.1 replaces the one-sentence instruction with: the two new props and their sources, including why `claimType` must come from `CheckoutSummary`'s own claim-form state rather than the response (`StartedCheckout` carries no claim); the render gate, which is an authoritative calculation **and** a non-null selection, at which point the breakdown replaces `PaymentSummary`'s **whole `<dl>`** — Subtotal, "Restaurant discounts", both statutory rows and the Total — keeping only the card chrome, the savings line, the provisional caption and the retry blocks, so nothing renders twice; and the no-claim gate, where a null selection renders exactly today's rows, because goal 5 keeps that panel unchanged. It also records that the one state which could hold a selection without a claim form, `restoredPending`, is reachable only while the phase is `idle`, where nothing mounts. V17 gains the no-claim case the review asked for — no "Eligible amount", no "VAT exemption", no statutory row, exactly one total row — plus its complement on the claimed side, which is what proves the replacement rather than an addition. | 11.1, 17 (V17), 21 |
| 4 | NIT | **Addressed** with the review's sentence, plus the heading level it asked for. 11.1 states that `StatutoryDiscountStatus` keeps the card `<section>`, the `<h2>` status title, the explanation and the masked reference, and drops the `role="region"` and `aria-label` from its `cm-order__calculation` wrapper and its `<h3 className="cm-order__calc-title">`, because `CalculationBreakdown` supplies both an identically named labelled region and a heading. The provisional-versus-final distinction is not lost — it is carried by the component's own `aria-label` and its "Estimated amount"/"Amount due" heading. The component's heading drops from `<h2>` to `<h3>`, stated with the reason: both mount points are cards whose own title is already an `<h2>`, so both surfaces read `h2` then `h3` deliberately. | 11.1, 21 |
| 5 | NIT | **Addressed**, and the imprecise phrase is gone entirely rather than reworded, because finding 1 removed the parameter it described. 9.8 no longer mentions `OrderBundles.items`; it states the guarantee that actually matters, which is that `context.lines()` **is** the `priced.lines()` the context was built from and the evaluation ran against, so one ordering serves the cart lines, the component adjustments and the bundle instances. | 9.8 |

**No finding in this round changed the design's substance.** Finding 1 corrected an adapter signature and split one mapping table in two, finding 2 moved one method to the other side of an existing dependency, finding 3 specified three render decisions the previous wording left implicit, and the two NITs removed a duplicate region and a stale phrase. The approach, the eight approved rules, the two-release split, the follow-on boundary and the six unresolved questions are untouched.

### 22.7 Round 3 — revision 3

Reviews: `.agents/tasks/discount-compliance-selection-design-review.md`, verdict `CHANGES_REQUESTED`, 0 HIGH, 6 MEDIUM, 5 NIT, with all eleven round-2 findings confirmed closed; plus `.agents/tasks/discount-compliance-selection-design-review-supplement.md`, which preserves 1 MEDIUM and 1 NIT raised by a concurrent reviewer whose report was overwritten. **All thirteen findings are confirmed and addressed; none is backlogged and none is dismissed.** Every claim both reviews made about existing code was re-checked against source before being acted on: `ModuleBoundaryTest`'s six `@ArchTest` rules and the seven `Repository` declarations in the `discount` and `promotion` packages, `checkout-client.ts`, `PaymentSummary.tsx`, `CheckoutSummary.tsx`, `use-checkout-start.ts`, `CalculationBreakdown.tsx`, `OrderStatus.tsx`, `order-model.ts`, `order-schema.ts`, `StatutoryDiscountCalculator`, `OrderPricingService`, `OrderRules`, `ApiProblemHandler`, `CalculationSnapshot`, `PromotionDefinition`, `PromotionEvaluation`, `PromotionApplicationService`, `PromotionQueryService` and the absence of `EntityManager` anywhere in `services/api/src/main/java`. No approved decision in section 6 changed, no rejected alternative in section 7 was reopened, and no unresolved question in section 16 was answered by invention.

One claim in the primary review needed correcting rather than copying, and the correction is recorded in 11.1 because it changes an implementation instruction: the review states that `CalculationBreakdown` is imported only by `CheckoutSummary.tsx`. In source it is rendered by **nothing**. `CheckoutSummary` renders `PaymentSummary`, which imports `CalculationBreakdownValue` as a type only and composes its own rows. The finding's substance is unaffected — the selection still cannot reach the checkout surface, for exactly the zod reason the review gives — but the file that mounts the component is `PaymentSummary.tsx`, so that is the file 11.1 and 21 now name.

| # | Severity | Response | Where |
|---|---|---|---|
| 1 | MEDIUM | **Addressed.** 8.5 no longer says `JpaRepository`. It gives the full house-shape declaration — package-private `Repository<OrderDiscountSelection, UUID>` with `saveAndFlush`, both finders declared explicitly and no `delete` method — and states the rule that forbids the alternative, `repositoriesDoNotInheritUnscopedCrudMethods`, together with the V15 and V27 consequence of ignoring it. Verified that all seven repositories in the two packages extend `Repository` and that both finder names satisfy `repositoryQueriesAreExplicitlyTenantScoped`. | 8.5 |
| 2 | MEDIUM | **Addressed**, and widened by one file the review could not have known about. 11.1 now states both facts that stand between the contract field and the diner: `checkout-client.ts` parses the response with its own `calculationSchema`, which strips unknown keys, so it gains the nullable `selection` object with `selectedOption` and `reason` as zod enums; and `CalculationBreakdown` is mounted by `PaymentSummary`, which renders it once an authoritative calculation exists instead of composing its own statutory rows. 12.1 states that both hand-written front-end schemas parse the same shape and which of the two omissions `pnpm typecheck` catches. 21 lists `checkout-client.ts` and `PaymentSummary.tsx` in the release-1 customer-web list. | 11.1, 12.1, 21 |
| 3 | MEDIUM | **Addressed** with the review's restatement, because the design's own worked examples prove the old wording wrong. R1 is now "every granted amount is shown, and only granted amounts": the merchant savings row renders on **either** selection whenever `calculation.merchantDiscountCentavos > 0`, which on a `STATUTORY` selection is the kept footprint `M_K` of E3 and E7; the VAT exemption and benefit rows are omitted on a `MERCHANT` selection; and the rendered rows must satisfy `gross − merchant savings − VAT exemption − {benefit} discount = amount due`. The reason table's row column is restated as the output of R1 and R4 rather than an independent rule, and V17 gains an E3-shaped reconciliation case asserting the ₱1,164.29 total against the rows shown. | 11.1, 17 (V17) |
| 4 | MEDIUM | **Addressed** with the review's rule, as R4. The "Eligible amount" row — which the component renders unconditionally today — is omitted on a `MERCHANT` selection, because 9.3 feeds the merchant candidate a calculator result whose statutory fields are all zero, so the row would tell a diner with a verified claim that nothing they ordered qualified. V17's merchant-wins case now asserts the row's absence alongside the VAT exemption and benefit rows. | 11.1, 17 (V17) |
| 5 | MEDIUM | **Addressed** with the review's gate. 11.4 states that `OrderStatus.tsx` renders `MerchantSavings` on `order.promotions.length > 0 || merchantDiscountCentavos(order) > 0`, names E2 as the shape that is unreachable under the current gate (`M_K = 0`, so the list is replaced by the plain "Total" line), and keeps the `else` branch for an order with neither. V17's order-page assertion now names the `M_K = 0`, one-`granted: false`-promotion fixture explicitly, so the test proves the gate rather than assuming it. | 11.4, 17 (V17) |
| 6 | MEDIUM | **Addressed** by replacing the row with what the code does. The overflow row now names `StatutoryDiscountCalculator`'s `IllegalArgumentException("The order amount is too large")`, answers `500` on both paths, records that `ApiProblemHandler` has no handler for that type, states that no `IllegalArgumentException` catch is added anywhere — which is what keeps 10.2's "that type and nothing wider" true — and notes that `OrderPricingService`'s `OrderRules.invalid("The order total is too large.")` already answers `400` during pricing, before any candidate exists. The "as today: `400`" attribution is gone, since that `400` belongs to the pricing guard and carries a different message. | 18 |
| 7 | NIT | **Addressed.** 11.1 opens with the component signature — `calculation`, `claimType` replacing `label`, `selection`, optional `provisional` — says why `claimType` replaces rather than joins `label`, and states that `OrderStatus` maps `statutoryDiscountCentavos` to `discountCentavos` and passes `provisional` separately **at the call site**, so `CalculationBreakdownValue` stays one shape and the component never learns two field names. | 11.1 |
| 8 | NIT | **Addressed.** 21's parenthetical now names the `granted` flag and the nullable `selection` object with its zod enums, and 12.1 states that `order-schema.ts` and `checkout-client.ts` parse the same selection shape, with the note that only the first failure is caught by `pnpm typecheck`. | 12.1, 21 |
| 9 | NIT | **Addressed.** 8.1 names `ph.quickdish.api.promotion.PromotionDefinition.PromotionType` as the selector's one cross-package dependency, states that there is no top-level `PromotionType`, and states why `featuresDoNotUseEachOthersEntitiesOrRepositories` permits it; "dependency-free" is gone from the selector's description. 9.1 states the `PromotionType.valueOf(row.getString("promotion_type"))` mapping and why it cannot fail on a stored row. | 8.1, 9.1 |
| 10 | NIT | **Addressed.** 9.1 explains why the `saveAndFlush` idiom cannot serve — the rows still needing a flush are written through the `ordering` and `promotion` repositories, which `ModuleBoundaryTest` forbids this feature from touching, so the shared persistence context is the only thing both sides have in common — and states plainly that this is the first `EntityManager` in the service. 21 lists the new constructor dependency. | 9.1, 21 |
| 11 | NIT | **Addressed.** 8.6 states that the constant's Javadoc is replaced in the same edit as the version string, gives the replacement sentence, and ties it to the identical contract-description change in 12.1 so the two copies cannot drift. | 8.6 |
| S1 | MEDIUM (supplement) | **Addressed.** 9.8's adapter signature becomes `fromEvaluation(PricedOrder cart, OrderBundles bundles, OrderPromotions applied, StatutoryClaimType intent)`. Verified in source that `OrderPromotions` has ten components and no `bundles` accessor, and that `OrderBundles.bundleOf(int linePosition)` already exists, so `bundleLine` is now `bundles.bundleOf(position) != null`. The line boundary is made explicit and internally consistent: `applied.lineDiscountCentavos` is built with `cart.lines().size() + applied.rewardLines().size()` entries, so the adapter emits one `SelectionLine` per entry over two consecutive ranges — `cart.lines()` first, `applied.rewardPricedLines()` after — and `promotionRewardLine` is exactly the second range, which is what makes the `position >= cart.lines().size()` test agree with the list it indexes. A short paragraph names where the three records come from and the one rule that binds the wiring: all three must come from one evaluation of one priced cart. **The signature given here is superseded by round 4's finding 1**, which keeps this correction's whole substance — a bundle source separate from the applied promotions, an explicit and internally consistent line boundary, and one rule binding the wiring — on input types `PromotionQueryService.quote` actually holds. | 9.8, 12.3, 21 |
| S2 | NIT (supplement) | **Addressed.** 9.8 names the link field: `ComponentAdjustment` carries no application id, so an adjustment is joined to its promotion by `ComponentAdjustment.promotionId()` matched against `AppliedPromotion.promotionId()` — the same `Map<UUID, UUID>` keyed by promotion id that `PromotionApplicationService.record` already builds at checkout, with a stored application id instead of a synthetic one. | 9.8 |

**No finding in this round changed the design's substance.** Finding 1 corrected one declaration, finding 6 corrected one error-table row, findings 2 to 5 and 7 specified the presentation layer that round 2's refactor decision opened up, the four remaining NITs are precision corrections, and the two supplemental findings corrected one adapter signature and named one field. The approach, the eight approved rules, the two-release split, the follow-on boundary and the six unresolved questions are untouched.

### 22.8 Round 2 — revision 2

Review: `.agents/tasks/discount-compliance-selection-design-review.md`, verdict `CHANGES_REQUESTED`, 0 HIGH, 3 MEDIUM, 8 NIT, with all seventeen round-1 findings confirmed closed. Every claim the review made about existing code was re-checked against source before being acted on: `StatutoryDiscountService` (the two `createPending` overloads, `storedMerchantAdjustment` called only from `decide`), `CheckoutService.start`'s write order (`evaluate` → `storeSnapshots` → `promotions.record` → `createPending`), `PromotionPolicy.VERSION`, `PromotionApplicationService`'s five fields and its repository-backed `findForOrder`, `OrderStatus.tsx`'s inline `StatutoryDiscountStatus`, `StaffDiscountClaimService`'s private `detail(...)` helper, and `use-checkout-start.ts`'s early return on `AWAITING_VERIFICATION`. **All eleven findings are confirmed and addressed; none is backlogged and none is dismissed.** No approved decision in section 6 changed, no rejected alternative in section 7 was reopened, and no unresolved question in section 16 was answered by invention.

| # | Severity | Response | Where |
|---|---|---|---|
| 1 | MEDIUM | **Addressed**, taking the option the review recommended, because the decision is genuinely not a function of the value. `promotionPolicyVersion` is removed from `SelectionInput` — no rule in 9.5 reads it and the unmodified calculator does not take it — and 9.1 now states the source **per writer** in a table: `PromotionPolicy.VERSION` at checkout when the order has any application and null when it has none, read from the order's current snapshot at a claim decision. 8.1 says why the component is gone, 10.2 names the replacement for what `MerchantAdjustment` used to carry, and 9.4's assertion is reworded to point at the writer instead of asserting a mechanism it did not have. New verification row V26 asserts both snapshots of an E3-shaped order carry `QUICKDISH_PROMOTION_1.0`, and that an unpromoted claimed order carries null with a zero merchant discount — which is exactly the `calculation_snapshots_merchant_discount_names_its_policy` boundary the finding identified. | 9.1, 8.1, 9.4, 10.2, 17 (V26) |
| 2 | MEDIUM | **Addressed**, choosing the refactor rather than the duplication, and saying why. 11.1 now states plainly that `OrderStatus.tsx` does **not** render `CalculationBreakdown` today, that its inline `StatutoryDiscountStatus` breakdown is replaced by it, and that `CalculationBreakdown` gains the `selection` and `claimType` props so R1, R2, R3 and the reason-to-copy table are implemented once and apply to both the pending checkout view and the post-decision order view. The E1 regression the finding names — "VAT exemption −₱0.00" on a merchant-wins verified claim — is stated as the reason. Duplicating the seven reason rows is recorded as the rejected alternative. V17 now asserts one case per reason code **through both call sites**, plus an explicit R1 case on the order page, and 21 says what changes in each file. | 11.1, 17 (V17), 21 |
| 3 | MEDIUM | **Addressed** by giving the lawful refusal its own type, as the review proposed. 8.1 adds `UnlawfulDiscountPreferenceException` carrying both candidate payables, with the rule that `IllegalArgumentException` stays reserved for programming errors — the `CANCELLED` precondition, `requireOrder` and `required(...)`, all of which run in the same method. 9.5 rule 5 and the precondition paragraph name their types and their status codes. 10.2 states that `CheckoutService.start` catches that type **and nothing wider**, that everything else rolls the checkout back to a `500`, and that `decide` needs no catch at all because 9.7's stability invariant makes a refusal there a defect. 12.4 and 18 are updated, 18 gains two rows for the `IllegalArgumentException` paths, and the release-2 additions gain a status-discrimination test asserting `422` for the refusal and `500` for a `CANCELLED` status. | 8.1, 9.5, 10.2, 12.4, 18, 17 |
| 4 | NIT | **Addressed** with the review's sentence, expanded into a short paragraph in 8.2 because it resolves a contradiction rather than adding a detail: `customer_preference` is null for every release-1 selection and, from release 2, is copied from the `statutory_claims.customer_preference` row the writing path has already read, so the row and the claim cannot disagree. It also states why `DiscountSelection` carries no preference component — `SelectionInput.preference` is an input to the decision, not the source of the column — which is what makes 11.3's "Not recorded" and 12.2's description true. | 8.2 |
| 5 | NIT | **Addressed** with the first of the two options. `findForOrder` becomes a tenant-scoped `JdbcClient` projection over `order_promotion_applications` left-joined to `promotion_reservations`, and `PromotionApplicationService` gains an injected `JdbcClient` beside its five existing fields. The left join is justified (a missing reservation row reads as granted, the conservative direction), the ordering is stated as unchanged, and the repository-projection alternative is recorded with the reason for rejecting it: the predicate spans two tables with no entity relationship, and a `PromotionReservation` entity would put a mutable-looking mapping over state that `PromotionReservationService` owns. 21 notes the added dependency. | 11.4, 21 |
| 6 | NIT | **Addressed** with the review's sentence, plus why the component is nullable. 12.3 now states that `StatutoryDiscountService.PendingClaim`, `ClaimView` and `CurrentCalculation` each gain a nullable `DiscountSelection` component, and that without them there is no path from the selector to any response, since `CheckoutService.start` builds `PendingCheckout` from the first two and `StaffDiscountClaimService.detail` builds `CalculationView` from `ClaimView`. **The Java type named here is superseded by round 6's finding 1**, which keeps this finding's whole substance — three nullable components, nullable for the same reason, on the same three records — but names the type `RecordedDiscountSelection` rather than the selector's internal `DiscountSelection`. | 12.3 |
| 7 | NIT | **Addressed.** The false claim is removed. 11.1 now states that the `confirm-total` guard does not apply to a claimed order, because `use-checkout-start.ts` resolves `AWAITING_VERIFICATION` and returns before the displayed-total comparison, and that the real protection is the absence of a payment session while the claim is pending. | 11.1 |
| 8 | NIT | **Addressed** by settling on type-neutral copy, which is the option that does not publish campaign shape on an anonymous surface. 9.2 step 8 now says plainly that the count is not limited to added reward lines — it includes bundle lines and `BUY_X_GET_Y`-discounted purchased lines, with the `discountCartUnits` reachability the review named — and that no promotion type is recorded per locked line. 11.1's split sentences are rewritten as "Items priced by a deal keep that deal", the `lockingPromotionTypes` alternative is recorded with its reason for rejection, and the contract field gains the description the review asked for. The field name is kept so the record, the column, the contract and the existing verification rows stay one name. | 9.2, 11.1, 12.1 |
| 9 | NIT | **Addressed.** 11.1's `NO_STATUTORY_BENEFIT` handling is split into three cases rather than one: deal-locked (`excludedRewardLineCount > 0`), no eligible line at all (count `= 0`, where the split sentence must **not** be shown), and the release-2 case this finding names — `customerPreference = STATUTORY` with `NO_STATUTORY_BENEFIT`, which now has its own copy stating that no item qualified, so the diner's stated choice is visibly answered rather than silently dropped. The table row is reworded to point at the three sentences, and V17 plus the release-2 additions assert them. | 11.1, 17 |
| 10 | NIT | **Addressed.** The five replacement characters in the round-1 table and the closing bullets are restored to `₱`, the em dashes and `§2.1`/`§2.3`, and this section is written as UTF-8. | 22.4 |
| 11 | NIT | **Addressed** with the review's wording. 12.3 now says the public method is `get(UUID claimId)` and that the `CalculationView` is assembled by its private helper `detail(TenantId, StatutoryDiscountService.ClaimView)`, which is the method an implementer edits. | 12.3 |

**No finding in this round changed the design's substance.** Finding 1 removed a field that could not be populated, finding 2 named the component to refactor, and finding 3 split one exception type into two. Everything else was a precision or wording correction. The approach, the eight approved rules, the two-release split and the six unresolved questions are untouched.

### 22.9 Round 1 — revision 1

Review: the same file, first revision, verdict `CHANGES_REQUESTED`, 1 HIGH, 6 MEDIUM, 10 NIT. Every claim the review made about existing code was re-checked against source before being acted on, and all seventeen findings were confirmed. **All seventeen were addressed; none was backlogged and none was dismissed.** The round-2 review confirmed all seventeen closed.

| # | Severity | Response | Where |
|---|---|---|---|
| F1 | HIGH | **Addressed.** The footprint predicate is now stated explicitly over the candidate eligible set `E`, not over the raw `statutory_discount_eligible` flag, and 9.2 is restructured as eight ordered steps so each definition depends only on the ones before it. The reviewer's Reading B is adopted, for the reason the review itself gave and this document now argues: a discount on a line the statutory benefit cannot reach does not compete with it, so forfeiting it would cost the diner money for no compliance gain. The `k_i` sentence is restated to claim only what the candidate identity needs (`k_i = 0` on `E`) and to say plainly that `k_i` may be positive on a flagged-but-locked line. E7 prices the difference (₱50 on the reviewer's own figures, and a different *option* in other shapes), and 17.1 names the selector unit test. 9.4's eligibility row and its constraint argument are rewritten against `E`. | 9.2, 9.4, E7, 13, 17.1 |
| F2 | MEDIUM | **Addressed.** Both existing `createPending` overloads are removed and the single replacement signature is given, with the reasoning for dropping `PricedOrder` (one source of truth per 7.7) and `MerchantAdjustment` (`M_K` is not expressible as that record's single pre-deducted total). The regular path's signatures are stated as unchanged. The six `StatutoryDiscountPersistenceIT` call sites are named, with what must change about them. `decide`'s private signature is given verbatim and the preference is specified as read from the locked claim row rather than passed in. | 10.2, 14 |
| F3 | MEDIUM | **Addressed** by the first of the two options the review offered, since the entity is the right owner of a column the entity's own `updatable = false` is supposed to protect. 8.4 now gives the field, the annotation and the new `pending(...)` signature, and adds the preference to `ClaimEvidence` so `createPending` does not change signature twice. 8.6 is corrected to distinguish release 1 (unmodified) from release 2 (modified for this and nothing else), and 21 splits its modified list by release accordingly. | 8.4, 8.6, 21 |
| F4 | MEDIUM | **Addressed.** `DiscountSelection` gains `customerPreference` in release 2, with a new `DiscountPreference` enum schema, in the house nullable style. `DiscountClaimViews` and `StaffDiscountClaimService.get` are named in the release-2 backend list, and 11.3 says what the panel renders when the value is null. | 12.2, 12.3, 11.3, 21 |
| F5 | MEDIUM | **Addressed.** A new 9.8 defines `SelectionInput.fromEvaluation(PricedOrder, OrderPromotions, StatutoryClaimType)` with a field-by-field mapping, including the two derivations the review asked for (`promotionRewardLine` from the appended-line position, `bundleLine` from the bundle instances) and the synthetic per-quote ids. 7.7 gains a scope paragraph binding its rule to the two persisted paths and stating why the advisory quote is exempt and how rule 5 of 9.5 re-validates it at checkout. | 9.8, 7.7, 12.3 |
| F6 | MEDIUM | **Addressed.** 11.1's three unconditional bullets are replaced by three global rules (R1 granted-benefit-only, R2 suppress a zero "not applied" row, R3 comparison sentence only when a comparison decided it) plus a row per reason code. `CLAIM_REJECTED` reuses the existing rejection surface and shows no comparison, as the review required. The provisional-amount label that N8 also asks for is specified here. V17 becomes one case per reason code plus a case for each of R2 and R3. | 11.1, 17 |
| F7 | MEDIUM | **Addressed**, choosing the review's second option and saying why. `findForOrder` gains a left join on `promotion_reservations` and `granted: boolean` flows through `OrderPromotionView`, `PublicOrderView.Promotion` and the `PublicOrderPromotion` schema; `MerchantSavings` marks a non-granted deal and excludes it from the total; `order-model.ts`'s historical fallback sums granted promotions only. Filtering was rejected because 11.1 deliberately names the forgone deal and its amount, so a list that silently omitted it would contradict the row above it. `PromotionApplicationService` moves to the release-1 list, with the two customer-web files. Confirmed in source that `PublicOrderService` is the sole consumer, so there is no staff surface to fix. | 11.4, 12.1, 12.3, 13, 17 (V17), 20, 21 |
| N1 | NIT | **Addressed.** `StaffDiscountClaimService.get(UUID)` returning `DiscountClaimViews.ClaimDetail` throughout; the non-existent `detail` is gone. | 12.3 |
| N2 | NIT | **Addressed.** `DiscountPreference` is a release-1 type, with an explicit note that release 2 adds the column, the request field and the two outcomes rather than the enum. | 8.1, 21 |
| N3 | NIT | **Addressed** by removing rather than defending. `CLAIM_CANCELLED` is dropped from the reason enum, the check constraint and the contract, and the selector instead rejects a `CANCELLED` status as a programming error. Carrying a reason code that no path can produce in a check constraint and a published enum is a worse outcome than an explicit guard. The decision table is renumbered to eight rules and all seven cross-references in the document are updated. V14 asserts that no production path writes one. | 8.1, 8.2, 9.5, 12.1, 17 (V14) |
| N4 | NIT | **Addressed.** 10.5 states that both `heldBy`'s select list and the private `Held` record gain `application_id` and `release_reason`, gives the new record, and notes the nullable read and the unchanged `order by promotion_id`. 10.6's claim is corrected to say the filter column now exists. | 10.5, 10.6 |
| N5 | NIT | **Addressed.** The deferred trigger's predicates are now a five-row table including `s.order_id = new.order_id`, `c.order_id = new.order_id` and `s.provisional = new.provisional`, each with the failure it prevents, and V14 asserts the two new ones. | 8.2, 17 (V14) |
| N6 | NIT | **Addressed.** V21 is now a runnable query, essentially the reviewer's, with the `V19` fact it relies on stated (every application has a reservation row) and the instruction to run it both as a gate query and inside `DiscountSelectionPersistenceIT`. | 17 |
| N7 | NIT | **Addressed.** "six" is now "seven", since E7 was added; the decision-rule count moved from nine to eight for the same reason as N3. | 17.1 |
| N8 | NIT | **Addressed.** The anti-goal is scoped to "within one claim outcome", states the 71429-to-90000 rejection case explicitly, and points at the 11.1 duty to label a provisional amount as conditional — which 11.1 now carries with specimen copy. | 4, 11.1 |
| N9 | NIT | **Addressed.** The house style is chosen and stated: the field stays in `required` with `oneOf: [..., type: 'null']`, generating `selection: DiscountSelection \| null`, so both front ends must handle the null. The alternative and the reason for rejecting it are recorded. | 12.1, 12.2 |
| N10 | NIT | **Addressed.** 12.1 states that `keptMerchantDiscountCentavos` is storage-only and that readers take the granted merchant amount from the calculation's `merchantDiscountCentavos`, because publishing two fields that must always agree invites them to disagree. | 12.1 |

### 22.10 What did not change across any round, and why

- **The approach.** Approach A, snapshot-level selection on `QUICKDISH_CALCULATION_3.0`, in two releases. No review challenged it, all six found the constraint table of section 5 accurate, rounds 3, 5 and 6 re-derived both candidate identities against the real `StatutoryDiscountCalculator` and `StatutoryCalculation.withMerchantDiscount` and confirmed them, and rounds 4, 5 and 6 each confirmed that none of their findings touches the approach, the selector's rules or the arithmetic. Round 6 is the one round that changed a record shape: it added the response-side `RecordedDiscountSelection` of 8.1, which publishes the fields the contract already published and changes no amount.
- **The approved rules of section 6.** Round 1's F1 sharpened the *boundary* of rule 6.1's per-line exclusivity; it did not change the rule. Rounds 2, 3, 4, 5 and 6 raised nothing against section 6 at all, and each round's decision-by-decision check found all eight approved decisions faithfully landed. Nothing in section 6 has moved in any round.
- **The unresolved questions of section 16.** Still six, still unanswered here. All six reviews confirmed that none of them blocks implementation and that none was invented. U4 remains the most consequential. Round 1's F6 reason-to-copy table, round 2's finding 9, round 3's findings 3 and 4, round 4's finding 3, round 5's finding 3 and round 6's finding 1 all strengthen rather than weaken the mitigation U4 depends on — a breakdown that reconciles, does not duplicate a row and does not misstate what qualified is what makes "disclosed plainly before payment" true — and none of them touches U4's production gate.
- **The two-release split and the follow-on boundary.** Sections 15 and 20 are unchanged by all six rounds. No reviewer argued that any follow-on project belongs inside this design, or that anything inside it belongs in a follow-on. Round 4 moved one release-2 method between two existing classes, round 5 only chose how the selector is instantiated, and round 6 added one record and corrected one sentence; none of the three added scope to either release.
- **Two round-1 review observations marked "not verified" in that review's own section 6** — the runbook contents, the expiry chain of 10.4, and the `DiscountClaimReviewPanel`/`CheckoutSummary` details — are left as the design states them. They were verified in the reconnaissance (`.agents/tasks/discounts-compliance-assessment.md` §2.1 and §2.3) and no finding in any round contradicts them, so there is nothing to change; they are flagged here so a later reader knows which claims rest on the reconnaissance rather than on a review. Rounds 3, 4, 5 and 6 left the same three unopened and said so, and round 3 is the round that re-read every customer-web file, which is why the `CheckoutSummary` render path is stated from source in 11.1 rather than from the reconnaissance — round 4 then re-read `CheckoutSummary`, `PaymentSummary`, `CalculationBreakdown` and `OrderStatus` again and 11.1's three mount decisions come from that reading.
