# Merchant Promotions V1 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let a restaurant create, publish, display, apply, limit, and measure commercial promotions without treating them as statutory Senior Citizen/PWD discounts.

**Architecture:** Add a tenant-scoped `promotion` module with immutable published revisions, typed conditions and rewards, a pure deterministic evaluation engine, and immutable order application/adjustment records. Catalog pricing remains the trusted gross-price source; merchant promotions produce line-level net amounts first, then the existing statutory calculator runs against those stored net amounts, and payment freezes the combined calculation snapshot.

**Tech Stack:** PostgreSQL 17/Flyway, Java 21/Spring Boot 4.2/JPA/JdbcClient, OpenAPI-generated TypeScript, Next.js 16/React 19, Zod, Vitest/Testing Library, Testcontainers, Playwright, PayMongo Hosted Checkout.

**Spec:** `.data/promos.md`

## Global Constraints

- V1 covers the source document's recommended capabilities: percentage discount, fixed discount, Buy X Get Y, free item, fixed and choose-your-own bundles, one promo code, schedules/happy hour, and minimum spend.
- Keep merchant promotions separate from `StatutoryDiscountService`; merchant adjustments run first, and statutory VAT/discount rules run from stored post-promotion line amounts.
- Use whole PHP centavos. Percentage rewards use basis points (`1..10000`) and `HALF_UP`; proportional line allocation uses largest remainder with line position as the stable tie-breaker.
- The backend remains the only price authority. Public requests may name products, modifiers, one normalized code, and explicit bundle selections, but never prices, discounts, totals, status, priority, or usage counters.
- A restaurant is currently the tenant and one location. V1 has no restaurant-group/branch model; a promotion applies to the current restaurant and may optionally target its dining tables.
- The only current channel is `DINE_IN_QR`. Takeout, delivery, online ordering, and cross-branch campaigns stay out of this plan.
- Diners are anonymous. Per-customer limits, first-order, returning-customer, loyalty, birthday, and spend-history eligibility stay out until QuickDish has a durable customer identity model.
- Accept at most one entered promo code per order. Normalize with `trim()` plus locale-independent uppercase; return one generic unavailable message for unknown, foreign, expired, paused, exhausted, or ineligible codes.
- Promotion windows use `Asia/Manila`, overall start inclusive/end exclusive, and recurring local start inclusive/end exclusive. V1 rejects an overnight recurring window; merchants split it into two windows.
- Minimum spend is evaluated against trusted catalog gross before merchant discounts. Modifiers count toward order-level spend, but item/category rewards exclude modifier deltas unless the merchant explicitly enables add-ons.
- BOGO chooses the cheapest eligible base-product units; ties use line position. Free/auto-added reward products must have no required modifier group. Bundle prices cover base products; selected modifier deltas remain payable.
- Multiple compatible automatic promotions apply by ascending priority, then promotion UUID. An exclusive promotion is evaluated alone. The engine selects the lowest payable valid path; an entered code never makes the customer pay more than the no-code path.
- A promotion cannot reduce an eligible component below zero. A zero-pay order bypasses PayMongo and is released through an audited zero-value order path.
- Limited promotions reserve redemption count and budget for 30 minutes. A reservation is released only after no provider session exists or PayMongo confirms the session was expired; a paid/ongoing/racing session keeps the reservation.
- Storage lifecycle is `DRAFT`, `PUBLISHED`, `PAUSED`, or `ARCHIVED`; dashboard status derives `Draft`, `Scheduled`, `Active`, `Paused`, `Ended`, or `Limit reached` from lifecycle, time, and usage.
- Publishing creates an immutable revision. Editing a published campaign creates a draft revision while the last published revision remains live until `Publish changes` succeeds.
- Do not make a legal determination. Store merchant-supplied permit metadata and show: “Depending on the structure and scope of this promotion, regulatory requirements may apply. Verify applicable DTI/DOH requirements before publishing.”
- Follow the current QuickDish design system, `.qd-title-accent`, WCAG 2.2 AA, 44px targets, semantic forms/tables, visible focus, reduced motion, and intentional desktop/mobile layouts.

## Deferred After V1

- Restaurant groups, shared campaigns, and branch comparison.
- Customer accounts, loyalty, birthday campaigns, customer history, and enforceable per-customer limits.
- Takeout, delivery, and web-order channel targeting.
- Promotion permit document upload; V1 stores permit metadata only.
- Raffles, games, contests, drawings, and other chance-based promotions.
- Refund/reversal effects on promotion budgets and analytics; QuickDish has no refund workflow yet.
- Causal uplift, impression-based redemption rate, new/returning customer metrics, and claims such as “revenue generated.” V1 reports attributable sales only.

## Review Focus

- Two concurrent checkouts competing for the final redemption or budget centavo must produce one reservation, never oversubscribe, and never leak the other order.
- Promotion edits, pauses, schedule changes, catalog changes, and retries must not mutate a stored order; the original idempotent request must return its original order, applications, token, and amount.
- Merchant adjustment allocation must reconcile exactly at line, order, calculation-snapshot, payment, statutory, and analytics boundaries, including zero totals and half-cent percentage cases.
- A PayMongo paid webhook racing a 30-minute expiration must either redeem and release the order or expire and release the reservation, never both.
- Foreign product/category/table IDs, foreign promo codes, and cross-tenant staff IDs must fail as not found/unavailable without disclosing another restaurant's data.

---

## File Map

### Promotion domain

- `services/api/src/main/java/ph/quickdish/api/promotion/PromotionDefinition.java`: typed conditions, rewards, schedule, scope, stacking, limits, and compliance records.
- `services/api/src/main/java/ph/quickdish/api/promotion/PromotionEngine.java`: pure eligibility, reward, stacking, allocation, and best-price evaluation.
- `services/api/src/main/java/ph/quickdish/api/promotion/PromotionService.java`: draft/revision lifecycle and publication validation.
- `services/api/src/main/java/ph/quickdish/api/promotion/PromotionQueryService.java`: active definitions for a scene/menu/quote.
- `services/api/src/main/java/ph/quickdish/api/promotion/PromotionApplicationService.java`: order snapshots, reservations, redemption, and analytics boundaries.
- `services/api/src/main/java/ph/quickdish/api/promotion/StaffPromotionController.java`: ADMIN management and analytics routes.
- `services/api/src/main/java/ph/quickdish/api/promotion/PublicPromotionController.java`: scene-scoped quote route.

### Persistence

- `V17__merchant_promotions.sql`: campaigns, immutable revisions, scopes, schedules, codes, and compliance metadata.
- `V18__order_promotion_snapshots.sql`: order applications/adjustments, line net amounts, and combined calculation snapshot fields.
- `V19__promotion_reservations.sql`: count/budget reservations, counters, expiry leases, and supporting indexes.
- `V20__item_reward_promotions.sql`: Buy X Get Y/free-item definition fields and reward-line provenance.
- `V21__promotion_bundles.sql`: bundle groups, choices, bundle instances, and order-line grouping.
- `V22__promotion_analytics_indexes.sql`: paid-attribution query indexes only after queries are fixed.

### Staff web

- `apps/staff-web/src/features/promotions/`: dashboard, builder sections, schemas, status badges, analytics, and tests.
- `apps/staff-web/src/app/(protected)/promotions/page.tsx`: ADMIN route.
- `apps/staff-web/src/app/api/promotions/[...path]/route.ts`: authenticated BFF proxy.
- `apps/staff-web/src/styles/promotions.css`: responsive workspace styles.

### Customer web

- `apps/customer-web/src/features/promotions/`: deal cards/badges, quote model, promo-code control, bundle builder, and tests.
- `apps/customer-web/src/app/api/quote/[scene]/route.ts`: strict scene-scoped quote BFF.
- Existing menu, cart, checkout, order-status, and API route files receive only the promotion integration they own.

---

### Task 1: Persist versioned promotion definitions

**Files:**
- Create: `services/api/src/main/resources/db/migration/V17__merchant_promotions.sql`
- Create: `services/api/src/main/java/ph/quickdish/api/promotion/PromotionDefinition.java`
- Create: `services/api/src/main/java/ph/quickdish/api/promotion/Promotion.java`
- Create: `services/api/src/main/java/ph/quickdish/api/promotion/PromotionRevision.java`
- Create: `services/api/src/main/java/ph/quickdish/api/promotion/PromotionTarget.java`
- Create: tenant-scoped repositories beside those entities
- Modify: `services/api/src/test/java/ph/quickdish/api/architecture/ModuleBoundaryTest.java`
- Test: `services/api/src/test/java/ph/quickdish/api/promotion/PromotionPersistenceIT.java`

**Interfaces:**
- Produces: `PromotionDefinition` with `PromotionType`, `ActivationMode`, `StackingPolicy`, `PromotionWindow`, `PromotionScope`, `UsageLimits`, `Compliance`, and sealed `Reward` records.
- Produces: immutable `(restaurant_id, promotion_id, revision_number)` published revisions and one optional active normalized code per restaurant.
- Produces: target rows with exactly one same-tenant `product_id`, `category_id`, or `table_id`, plus include/exclude purpose.

- [ ] **Step 1: Write the failing persistence tests**

Add tests named `publishedRevisionCannotChangeOrDelete`, `codeIsUniqueWithinOneRestaurantOnly`, `targetMustBelongToRevisionRestaurant`, `scheduleRejectsOvernightWindow`, and `archiveKeepsHistoricalRevision`. Assert composite foreign keys start with `restaurant_id`, money/rates are non-negative, and another tenant may reuse the same code.

- [ ] **Step 2: Run the tests and verify RED**

Run: `services/api/mvnw.cmd -f services/api/pom.xml -Dtest=PromotionPersistenceIT,ModuleBoundaryTest test`

Expected: FAIL because the module, migration, and known feature boundary do not exist.

- [ ] **Step 3: Implement V17 and focused domain records**

Create `promotions`, `promotion_revisions`, `promotion_targets`, `promotion_schedules`, and `promotion_codes`. Keep reward columns typed for `PERCENTAGE` and `FIXED_AMOUNT`; later migrations extend the allowed types. Add database checks for lifecycle, activation, basis points, schedule bounds, one-of targets, date validity, versioning, and immutable published revisions.

- [ ] **Step 4: Add the promotion package to architecture enforcement**

Append `promotion` to `ModuleBoundaryTest.FEATURES`; repositories must use explicit `RestaurantId` methods, entities implement `TenantScoped`, and other modules consume only public promotion services/records.

- [ ] **Step 5: Run the focused tests and verify GREEN**

Run the command from Step 2.

Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add services/api
git commit -m "feat(promotions): persist versioned campaign definitions"
```

### Task 2: Implement deterministic percentage and fixed-discount evaluation

**Files:**
- Create: `services/api/src/main/java/ph/quickdish/api/promotion/PromotionContext.java`
- Create: `services/api/src/main/java/ph/quickdish/api/promotion/PromotionEvaluation.java`
- Create: `services/api/src/main/java/ph/quickdish/api/promotion/PromotionEngine.java`
- Create: `services/api/src/test/java/ph/quickdish/api/promotion/PromotionEngineTest.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/catalog/OrderableProduct.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/catalog/CatalogPricingService.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/PricedOrder.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/OrderPricingService.java`
- Modify: `services/api/src/test/java/ph/quickdish/api/ordering/OrderPricingTest.java`

**Interfaces:**
- Produces: `PromotionEvaluation evaluate(PromotionContext context, List<PromotionDefinition> candidates)`.
- `PromotionContext` contains `Instant now`, `DINE_IN_QR`, table ID, trusted priced lines with category/base/modifier components, and nullable normalized code.
- `PromotionEvaluation` contains gross, merchant discount, post-promotion subtotal, applied promotions, component adjustments, code outcome, and reward lines.

- [ ] **Step 1: Write failing pure-engine tests**

Cover these exact outcomes:

```text
20% of 50_001 centavos = 10_000 centavos (HALF_UP)
fixed 100_000 against 60_000 eligible = 60_000, never negative
minimum spend uses catalog gross, not a prior discounted subtotal
end instant and recurring end time are exclusive
excluded product beats included category
includeAddOns=false leaves modifier deltas unchanged
exclusive candidates choose the lowest payable result
compatible promotions apply priority then UUID on remaining components
an entered code cannot produce a higher payable total than no code
allocated component discounts sum exactly to the promotion discount
```

Also test empty candidates, unavailable code, maximum discount, table targeting, Manila day boundaries, overflow, and tenant mismatch rejection.

- [ ] **Step 2: Run tests and verify RED**

Run: `services/api/mvnw.cmd -f services/api/pom.xml -Dtest=PromotionEngineTest,OrderPricingTest test`

Expected: FAIL because category/component pricing and the engine do not exist.

- [ ] **Step 3: Expose trusted category and component data to the engine**

Add `categoryId` to `OrderableProduct` and `PricedLine`. Preserve base price and selected modifier deltas as separate server-owned components; do not add any customer price field.

- [ ] **Step 4: Implement the pure engine**

Use integer centavos plus `BigDecimal` only for percentage rounding. Apply aggregate reward caps, then allocate by largest remainder. Evaluate automatic, exclusive, and entered-code paths deterministically and select the lowest payable path while retaining an explicit code outcome.

- [ ] **Step 5: Run tests and verify GREEN**

Run the command from Step 2.

Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add services/api
git commit -m "feat(promotions): evaluate percentage and fixed offers"
```

### Task 3: Add ADMIN promotion lifecycle APIs and OpenAPI contracts

**Files:**
- Create: `services/api/src/main/java/ph/quickdish/api/promotion/PromotionRequests.java`
- Create: `services/api/src/main/java/ph/quickdish/api/promotion/PromotionViews.java`
- Create: `services/api/src/main/java/ph/quickdish/api/promotion/PromotionService.java`
- Create: `services/api/src/main/java/ph/quickdish/api/promotion/StaffPromotionController.java`
- Test: `services/api/src/test/java/ph/quickdish/api/promotion/StaffPromotionIT.java`
- Modify: `contracts/openapi/quickdish.yaml`
- Modify generated: `packages/api-client/src/generated/schema.d.ts`
- Modify: `services/api/src/test/java/ph/quickdish/api/contract/OpenApiContractTest.java`

**Interfaces:**
- Produces: `GET/POST /api/staff/v1/promotions`.
- Produces: `GET/PUT /api/staff/v1/promotions/{promotionId}` with `expectedVersion`.
- Produces: `POST .../{promotionId}/publish`, `/pause`, `/resume`, and `/archive`.
- Produces list filters `status`, `type`, `activation`, `page`, `size`; default order is active/scheduled first, then start time, then name/ID.

- [ ] **Step 1: Write failing lifecycle/security tests**

Test ADMIN success, KITCHEN/anonymous 403/401, cross-tenant 404, stale version 409, draft validation, immutable published revision, edit-clones-draft behavior, code uniqueness, pause/resume, archive, status projection at boundaries, and generic foreign-target failure.

- [ ] **Step 2: Run tests and verify RED**

Run: `services/api/mvnw.cmd -f services/api/pom.xml -Dtest=StaffPromotionIT,OpenApiContractTest test`

Expected: FAIL because endpoints and schemas do not exist.

- [ ] **Step 3: Implement lifecycle service and controller**

Validate all product/category/table references through narrow catalog/table application-service methods scoped to `CurrentStaff`'s tenant. Publish only `PERCENTAGE` and `FIXED_AMOUNT` in this task. Create a new immutable revision and switch the active code/current revision atomically.

- [ ] **Step 4: Add exact OpenAPI schemas and regenerate**

Define strict request objects (`additionalProperties: false`), centavo/basis-point ranges, nullable code, schedules, targets/exclusions, stacking, compliance metadata, derived status, usage summary, and optimistic version.

Run: `pnpm generate:api && pnpm check:api`

Expected: generated types match the contract.

- [ ] **Step 5: Run focused tests and verify GREEN**

Run the command from Step 2 plus `pnpm check:api`.

Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add services/api contracts packages/api-client
git commit -m "feat(promotions): manage campaign lifecycle"
```

### Task 4: Build the staff promotions dashboard and core builder

**Files:**
- Modify: `apps/staff-web/src/lib/staff-access.ts`
- Modify: `apps/staff-web/src/components/StaffMarks.tsx`
- Modify: `apps/staff-web/src/components/AppShell.test.tsx`
- Create: `apps/staff-web/src/app/(protected)/promotions/page.tsx`
- Create: `apps/staff-web/src/app/api/promotions/[...path]/route.ts`
- Test: `apps/staff-web/src/app/api/promotions/[...path]/route.test.ts`
- Create: `apps/staff-web/src/features/promotions/PromotionWorkspace.tsx`
- Create: `apps/staff-web/src/features/promotions/PromotionDashboard.tsx`
- Create: `apps/staff-web/src/features/promotions/PromotionBuilder.tsx`
- Create focused builder section components and `promotion-schemas.ts`
- Create: `apps/staff-web/src/features/promotions/PromotionWorkspace.test.tsx`
- Create: `apps/staff-web/src/styles/promotions.css`
- Modify: `apps/staff-web/src/app/globals.css`

**Interfaces:**
- Produces ADMIN route `/promotions` and navigation label `Promotions`, separate from `Discount claims`.
- Produces builder sequence: Offer → Conditions → Menu & tables → Schedule → Combination → Compliance → Review.
- Initially exposes percentage/fixed templates, automatic/code activation, minimum spend, max discount, product/category exclusions, selected tables, priority/stacking, schedules, and permit metadata.

- [ ] **Step 1: Write failing route, dashboard, and builder tests**

Assert loading/error/empty states; filters `Active`, `Scheduled`, `Draft`, `Paused`, `Ended`; create/edit/publish/pause actions; exact centavo payload conversion; code normalization preview; overnight-window prevention; stale-version refresh; destructive archive confirmation; keyboard labels; and no branch/per-customer controls.

- [ ] **Step 2: Run tests and verify RED**

Run: `pnpm --filter @quickdish/staff-web test -- PromotionWorkspace.test.tsx route.test.ts AppShell.test.tsx`

Expected: FAIL because the route and workspace do not exist.

- [ ] **Step 3: Implement the authenticated BFF route and Zod response validation**

Reuse `BackendProxy`/session refresh conventions. Allowlist only the lifecycle paths/methods above; never accept a backend URL from request data.

- [ ] **Step 4: Implement the dashboard and builder**

Use one primary `Create promotion` action, compact status rows/cards, progressive sections, server validation messages, saved-draft recovery, `.qd-title-accent`, and the required compliance reminder. Link official DTI guidance without claiming a permit is or is not required.

- [ ] **Step 5: Verify responsive/accessibility behavior**

Run the command from Step 2, then:

Run: `pnpm --filter @quickdish/staff-web typecheck && pnpm --filter @quickdish/staff-web lint`

Expected: PASS with no positive tabindex, inaccessible controls, or narrow-screen overflow.

- [ ] **Step 6: Commit**

```bash
git add apps/staff-web
git commit -m "feat(staff): create and publish promotions"
```

### Task 5: Publish active deals and add a server-priced quote API

**Files:**
- Create: `services/api/src/main/java/ph/quickdish/api/promotion/PromotionQueryService.java`
- Create: `services/api/src/main/java/ph/quickdish/api/promotion/PublicPromotionController.java`
- Create: `services/api/src/main/java/ph/quickdish/api/promotion/PromotionQuoteRequests.java`
- Create: `services/api/src/main/java/ph/quickdish/api/promotion/PromotionQuoteViews.java`
- Test: `services/api/src/test/java/ph/quickdish/api/promotion/PublicPromotionIT.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/diningtable/PublicMenuView.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/diningtable/PublicMenuService.java`
- Modify: `services/api/src/test/java/ph/quickdish/api/diningtable/PublicMenuIT.java`
- Modify: `contracts/openapi/quickdish.yaml`
- Regenerate: `packages/api-client/src/generated/schema.d.ts`

**Interfaces:**
- `PublicMenu` adds `promotions: PublicPromotion[]`; products add `promotionBadges: string[]`.
- Produces: `POST /api/public/v1/tables/{scene}/quote` with checkout item identifiers and optional `promoCode`, but no order creation/reservation.
- Quote returns gross, merchant discount, post-promotion subtotal, applications, line adjustments, reward lines, and code outcome.

- [ ] **Step 1: Write failing public API tests**

Test active/scheduled/paused/ended visibility, hidden versus public code, category/product/table targeting, another tenant's isolation, ETag change at a schedule/revision transition without `menuVersion` change, quote tampering refusal, generic unavailable-code response, and quote totals matching `PromotionEngine`.

- [ ] **Step 2: Run tests and verify RED**

Run: `services/api/mvnw.cmd -f services/api/pom.xml -Dtest=PublicPromotionIT,PublicMenuIT test`

Expected: FAIL because public promotion fields and quote route do not exist.

- [ ] **Step 3: Implement scene-scoped querying and menu projection**

Resolve tenant/table only from the scene. Publish customer-safe text and current schedule, never usage budget internals or foreign IDs. Extend the ETag digest with current active revision IDs and state so time transitions invalidate a cached menu while cart `menuVersion` stays catalog-only.

- [ ] **Step 4: Implement stateless quote pricing**

Reuse strict item mapping and `OrderPricingService` inside a read-only transaction, then call `PromotionEngine`. A quote is advisory and creates no order, reservation, usage count, or analytics event.

- [ ] **Step 5: Update contract, regenerate, and verify GREEN**

Run: `pnpm generate:api && pnpm check:api`

Run the focused Maven command from Step 2.

Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add services/api contracts packages/api-client
git commit -m "feat(promotions): publish deals and quote carts"
```

### Task 6: Apply promotions at checkout and extend immutable calculations

**Files:**
- Create: `services/api/src/main/resources/db/migration/V18__order_promotion_snapshots.sql`
- Create: `services/api/src/main/java/ph/quickdish/api/promotion/OrderPromotionApplication.java`
- Create: `services/api/src/main/java/ph/quickdish/api/promotion/OrderPromotionAdjustment.java`
- Create: `services/api/src/main/java/ph/quickdish/api/promotion/PromotionApplicationService.java`
- Test: `services/api/src/test/java/ph/quickdish/api/promotion/PromotionCheckoutIT.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/CheckoutRequest.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/StartCheckoutCommand.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/CheckoutService.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/OrderItem.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/PayableOrderService.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/discount/CalculationSnapshot.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/discount/StatutoryDiscountService.java`
- Modify related public/staff order/calculation views, tests, and OpenAPI schemas

**Interfaces:**
- Checkout request adds nullable `promoCode`; fingerprint version increments and includes its normalized value.
- `order_items` adds immutable `source`, `merchant_discount_centavos`, and `net_line_total_centavos` with `net = line_total - merchant_discount`.
- Calculation version becomes `QUICKDISH_CALCULATION_2.0`, adding `promotionPolicyVersion`, `merchantDiscountCentavos`, and `postPromotionGrossCentavos`.
- Exact identity: `payable = gross - merchantDiscount - vatExempt - statutoryDiscount`.

- [ ] **Step 1: Write failing checkout/snapshot tests**

Cover automatic and code application, no client prices, normalized-code idempotency, changed code with same request ID returning 409, replay after pause/edit returning the original result, append-only applications/adjustments, exact line/snapshot identities, cross-tenant codes, quote/checkout drift, provider aggregate line reconciliation, and no-promo regression.

Add statutory cases proving merchant discount runs first and a rejected claim preserves merchant promotions while removing only statutory benefit.

Add zero-pay cases proving no payment row/provider call and one audited transition to `NEW`.

- [ ] **Step 2: Run tests and verify RED**

Run: `services/api/mvnw.cmd -f services/api/pom.xml -Dtest=PromotionCheckoutIT,CheckoutIT,StatutoryDiscountPersistenceIT,VerifiedDiscountPaymentIT test`

Expected: FAIL because promotion snapshots and v2 calculations do not exist.

- [ ] **Step 3: Add migration and immutable order application records**

Persist promotion/revision/name/type/activation snapshots, each component adjustment, and line net amounts. Add append-only triggers and arithmetic checks. Existing v1 calculations migrate with zero merchant discount and `post_promotion_gross_centavos = gross_centavos`.

- [ ] **Step 4: Integrate the evaluator in checkout**

Price catalog lines first, evaluate active promotions once, augment reward-free results, store order/items/applications/calculation in the existing checkout transaction, and never re-evaluate an idempotent replay.

- [ ] **Step 5: Run statutory calculation from stored net lines**

Keep statutory policy ownership unchanged. Verification/rejection reads `net_line_total_centavos`; rejection creates a no-statutory snapshot with the same merchant applications.

- [ ] **Step 6: Generalize payment and zero-pay release**

Use one positive aggregate provider line whenever gross and payable differ. Add `ORDER_CONFIRMED` to checkout state for zero-pay orders and release them through a service that requires a frozen zero-pay calculation and records no payment.

- [ ] **Step 7: Update contracts/types and verify GREEN**

Run: `pnpm generate:api && pnpm check:api`

Run the Maven command from Step 2.

Expected: PASS.

- [ ] **Step 8: Commit**

```bash
git add services/api contracts packages/api-client
git commit -m "feat(promotions): apply immutable checkout adjustments"
```

### Task 7: Show deals, promo codes, and savings to diners

**Files:**
- Create: `apps/customer-web/src/app/api/quote/[scene]/route.ts`
- Test: `apps/customer-web/src/app/api/quote/[scene]/route.test.ts`
- Create: `apps/customer-web/src/features/promotions/TodayDeals.tsx`
- Create: `apps/customer-web/src/features/promotions/PromotionBadge.tsx`
- Create: `apps/customer-web/src/features/promotions/PromotionQuote.tsx`
- Create: `apps/customer-web/src/features/promotions/PromoCodeField.tsx`
- Create: `apps/customer-web/src/features/promotions/promotion-schema.ts`
- Test: `apps/customer-web/src/features/promotions/PromotionQuote.test.tsx`
- Modify: menu model/screen/fixtures/tests
- Modify: checkout request/client/state/summary/breakdown/tests
- Modify: order schema/model/status/tests
- Modify: `apps/customer-web/src/styles/customer.css`
- Modify: `apps/customer-web/src/styles/checkout.css`

**Interfaces:**
- Produces a strict BFF quote route that never returns/sets an order token.
- Checkout summary auto-quotes current cart, accepts one code through an explicit `Apply` action, and sends the normalized code only with final checkout.
- Customer calculation shows `Menu subtotal`, named merchant promotions, `Merchant savings`, statutory rows when present, and `Amount due`.

- [ ] **Step 1: Write failing BFF/component/state tests**

Assert current deals at menu entry, item badges, no hidden code disclosure, quote loading/error/retry, apply/remove code, generic unavailable message, better-automatic-deal message, quote drift confirmation, zero-pay confirmation, statutory-plus-promotion breakdown, keyboard/focus behavior, and no secrets or calculated values in browser requests/storage.

- [ ] **Step 2: Run tests and verify RED**

Run: `pnpm --filter @quickdish/customer-web test -- PromotionQuote.test.tsx MenuScreen.test.tsx CheckoutSummary.test.tsx OrderStatus.test.tsx route.test.ts`

Expected: FAIL because promotion UI and quote proxy do not exist.

- [ ] **Step 3: Implement the quote BFF and schemas**

Validate request/response with strict Zod schemas, forward only the scene and body to the configured backend, preserve no-store headers, and classify backend problems through existing customer-safe errors.

- [ ] **Step 4: Implement menu merchandising and checkout flow**

Keep deals compact inside the existing fixed-shell scrolling region. Reuse dish rows rather than duplicating product controls. Announce code and total changes, show that checkout reconfirms availability, and keep the PayMongo/verification flows intact.

- [ ] **Step 5: Verify UI quality**

Run the command from Step 2, then customer typecheck/lint and landscape tests.

Expected: PASS at 320px width, landscape, keyboard-only use, reduced motion, and normal desktop emulation.

- [ ] **Step 6: Commit**

```bash
git add apps/customer-web
git commit -m "feat(customer): show and apply restaurant deals"
```

### Task 8: Enforce redemption and budget limits with safe expiration

**Files:**
- Create: `services/api/src/main/resources/db/migration/V19__promotion_reservations.sql`
- Create: `services/api/src/main/java/ph/quickdish/api/promotion/PromotionReservationService.java`
- Create: `services/api/src/main/java/ph/quickdish/api/promotion/PromotionReservationExpiryJob.java`
- Test: `services/api/src/test/java/ph/quickdish/api/promotion/PromotionReservationIT.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/payment/PaymentGateway.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/payment/PayMongoGateway.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/payment/FakePaymentGateway.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/payment/Payment.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/payment/PaymentSettlement.java`
- Modify: payment gateway/settlement/reconciliation tests
- Modify: promotion staff API/contract/UI limit fields and usage display

**Interfaces:**
- Produces: `reserve(TenantId, orderId, PromotionEvaluation, Instant)`, `redeem(TenantId, orderId, Instant)`, and `release(TenantId, orderId, ReleaseReason, Instant)`.
- Produces count/cost states `RESERVED`, `REDEEMED`, `RELEASED`; counters reconcile to their rows.
- Produces gateway operation to expire a hosted checkout session; reservation hold is exactly 30 minutes.

- [ ] **Step 1: Write failing limit/concurrency/race tests**

Test one winner for final count/budget under concurrent transactions, rollback restoring capacity, quote not consuming capacity, paid webhook converting reservation once, zero-pay redemption, pending statutory reservation expiry/cancellation, provider-expire success releasing capacity, provider-paid/ongoing refusal retaining capacity, network retry, and paid-webhook-versus-expiry race.

- [ ] **Step 2: Run tests and verify RED**

Run: `services/api/mvnw.cmd -f services/api/pom.xml -Dtest=PromotionReservationIT,PayMongoGatewayTest,PayMongoWebhookIT,PayMongoWebhookSchedulingIT test`

Expected: FAIL because reservation and provider-expiry behavior do not exist.

- [ ] **Step 3: Add counters, reservations, and atomic checkout reservation**

Lock applied promotions in stable UUID order to prevent deadlocks. Count reserved plus redeemed against limits and budget. Insert reservations in the same transaction as order/application creation; a failed reservation rejects checkout before any provider call.

- [ ] **Step 4: Redeem in the verified payment transaction**

Call `PromotionReservationService.redeem` only when `PaymentSettlement` successfully releases the order. Repeated webhooks are idempotent. Zero-pay release redeems in its own order-release transaction.

- [ ] **Step 5: Implement two-phase expiration**

Lease due rows, call PayMongo's expire endpoint outside a database transaction, and only then mark payment `EXPIRED`, order `PAYMENT_FAILED`, claim `CANCELLED` when applicable, and reservations `RELEASED`. Never release on an ambiguous/provider-ongoing result.

- [ ] **Step 6: Expose limits and usage to staff**

Add unlimited/count/budget controls; show paid `Used` separately from active reservations; derive `Limit reached`; and disable resume/publish when the configured limit is already exhausted.

- [ ] **Step 7: Verify GREEN and commit**

Run the command from Step 2 plus focused staff tests, full API contract generation/check, and the checkout tests from Task 6.

Expected: PASS.

```bash
git add services/api contracts packages/api-client apps/staff-web
git commit -m "feat(promotions): enforce redemption and budget limits"
```

### Task 9: Add Buy X Get Y and free-item rewards

**Files:**
- Create: `services/api/src/main/resources/db/migration/V20__item_reward_promotions.sql`
- Modify: promotion definition/entity/request/view/engine/service files
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/PricedOrder.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/CheckoutService.java`
- Test: `services/api/src/test/java/ph/quickdish/api/promotion/ItemRewardPromotionTest.java`
- Test: `services/api/src/test/java/ph/quickdish/api/promotion/PromotionCheckoutIT.java`
- Modify: staff builder and tests
- Modify: customer deals/quote/order display and tests
- Modify: kitchen/staff order views and tests for generated reward lines

**Interfaces:**
- Adds `BuyXGetYReward(buyQuantity, qualifierScope, rewardQuantity, rewardProductId, rewardDiscountBasisPoints)`.
- Adds `FreeItemReward(rewardProductId, quantity)`; minimum spend/category purchase remains a condition.
- Reward lines carry `source=PROMOTION_REWARD` and a promotion label; kitchen receives them as normal fulfillment lines.

- [ ] **Step 1: Write failing reward tests**

Assert Buy 1 Get 1, Buy 2 Get 1, second item 50%, cheapest-base selection, modifiers charged, distinct free item auto-added, repeated qualifying groups, 99-quantity ceiling, unavailable/deleted reward ineligibility, required-modifier publish rejection, stacking allocation, zero-pay handling, and immutable kitchen/order snapshots.

- [ ] **Step 2: Run tests and verify RED**

Run: `services/api/mvnw.cmd -f services/api/pom.xml -Dtest=ItemRewardPromotionTest,PromotionCheckoutIT test`

Expected: FAIL because item reward types and generated lines do not exist.

- [ ] **Step 3: Extend schema, engine, and publication validation**

Enable `BUY_X_GET_Y` and `FREE_ITEM`, validate same-tenant orderable reward products at publish, and evaluate units without reusing a unit in the same reward application. Keep add-ons outside the reward amount.

- [ ] **Step 4: Persist and present reward lines**

Auto-add only validated no-required-modifier products. Store catalog gross plus an equal/partial promotion adjustment, display the promotion label to customer/staff, and send the item to the kitchen with no price-driven kitchen behavior.

- [ ] **Step 5: Extend merchant/customer UI and verify GREEN**

Add templates/fields/examples to the builder and accurate menu/cart labels. Run backend tests, staff/customer focused tests, typecheck, lint, and API generation/check.

Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add services/api contracts packages/api-client apps/staff-web apps/customer-web
git commit -m "feat(promotions): add item rewards and BOGO"
```

### Task 10: Add fixed and choose-your-own bundles

**Files:**
- Create: `services/api/src/main/resources/db/migration/V21__promotion_bundles.sql`
- Create: `services/api/src/main/java/ph/quickdish/api/promotion/BundleSelection.java`
- Modify promotion definition/engine/service/request/view files
- Test: `services/api/src/test/java/ph/quickdish/api/promotion/BundlePromotionTest.java`
- Modify checkout request/command/fingerprint and tests
- Modify order item snapshots/views for bundle instance/label
- Create: `apps/customer-web/src/features/promotions/BundleBuilder.tsx`
- Test: `apps/customer-web/src/features/promotions/BundleBuilder.test.tsx`
- Modify customer cart reducer/storage/models/tests
- Modify staff builder and tests

**Interfaces:**
- Request adds `bundles[]`, each with `promotionId`, published `revision`, and grouped product/modifier selections; it still carries no amount.
- `BundleReward` defines fixed price plus named groups with required quantity and allowed product/category targets.
- Bundle selections flatten into normal trusted priced lines tagged by generated `bundleInstanceId`; they do not also appear in ordinary `items`.

- [ ] **Step 1: Write failing backend/frontend bundle tests**

Cover a fixed one-click meal, choose one main/side/drink, invalid count, duplicate/reused selection, foreign or stale promotion/revision, product outside group, required modifiers, unavailable item, multiple bundle instances, base-price-only bundle with add-ons charged, proportional savings allocation, 50-line limit, storage migration, and keyboard-accessible group completion.

- [ ] **Step 2: Run tests and verify RED**

Run: `services/api/mvnw.cmd -f services/api/pom.xml -Dtest=BundlePromotionTest,PromotionCheckoutIT test`

Run: `pnpm --filter @quickdish/customer-web test -- BundleBuilder.test.tsx cart-reducer.test.ts checkout-request.test.ts`

Expected: FAIL because bundles do not exist.

- [ ] **Step 3: Add bundle persistence and validation**

Create revision-owned bundle groups/targets with tenant-prefixed foreign keys. Reject a bundle price above the minimum valid normal base total and reject empty/impossible groups.

- [ ] **Step 4: Implement explicit bundle pricing**

Validate the published revision at quote and checkout, server-price every selection, add modifiers on top of the bundle fixed price, allocate bundle savings across base components, and exclude bundled components from another item-level reward unless both definitions explicitly allow stacking.

- [ ] **Step 5: Implement merchant and diner bundle builders**

Use the same group model in staff preview and customer selection. Provide progress, unavailable handling, modifier sheets, final normal-versus-bundle price, and normal kitchen line grouping.

- [ ] **Step 6: Verify GREEN and commit**

Run both focused commands, API generation/check, staff/customer typecheck/lint, and promotion checkout regression.

Expected: PASS.

```bash
git add services/api contracts packages/api-client apps/staff-web apps/customer-web
git commit -m "feat(promotions): add configurable meal bundles"
```

### Task 11: Add attributable promotion analytics

**Files:**
- Create: `services/api/src/main/resources/db/migration/V22__promotion_analytics_indexes.sql`
- Create: `services/api/src/main/java/ph/quickdish/api/promotion/PromotionAnalyticsService.java`
- Test: `services/api/src/test/java/ph/quickdish/api/promotion/PromotionAnalyticsIT.java`
- Modify: `StaffPromotionController.java`, views, OpenAPI, and generated types
- Create: `apps/staff-web/src/features/promotions/PromotionAnalytics.tsx`
- Test: `apps/staff-web/src/features/promotions/PromotionAnalytics.test.tsx`

**Interfaces:**
- Produces: `GET /api/staff/v1/promotions/{promotionId}/analytics?from=&to=`.
- Returns paid orders, catalog gross, merchant discount, sales after merchant promotion, final paid sales, average paid order, quantity by product, and table performance.
- Labels attributable totals as `Sales from promoted orders`, never causal `Revenue generated` or `Revenue increased`.

- [ ] **Step 1: Write failing analytics tests**

Test paid-only inclusion, reserved/unpaid/expired exclusion, historical revision roll-up, merchant-versus-statutory separation, zero-pay orders, exact centavo reconciliation, date boundaries in Manila, tenant isolation, stable top-item order, and no customer identity fields.

- [ ] **Step 2: Run tests and verify RED**

Run: `services/api/mvnw.cmd -f services/api/pom.xml -Dtest=PromotionAnalyticsIT test`

Expected: FAIL because analytics service/indexes do not exist.

- [ ] **Step 3: Implement queries before indexes**

Build parameterized tenant-scoped queries from immutable applications, adjustments, order status, payment, and calculation snapshots. Add only indexes demonstrated by `EXPLAIN (ANALYZE, BUFFERS)` against seeded realistic data.

- [ ] **Step 4: Implement the analytics panel**

Show clear metric definitions, selected date range, revision history, loading/error/empty states, and product/table breakdowns. Do not fabricate redemption rate, new/returning customers, branch data, or uplift.

- [ ] **Step 5: Verify GREEN and commit**

Run focused backend/frontend tests, API generation/check, typecheck, and lint.

Expected: PASS.

```bash
git add services/api contracts packages/api-client apps/staff-web
git commit -m "feat(promotions): report attributable campaign sales"
```

### Task 12: Complete end-to-end, security, accessibility, and operating verification

**Files:**
- Create: `e2e/merchant-promotions.spec.ts`
- Modify: `e2e/global-setup.ts` and fixture types only for deterministic promotion seeding
- Modify: `e2e/security.spec.ts`
- Create: `docs/runbooks/merchant-promotions.md`
- Modify: `README.md`
- Modify production code only for defects exposed by verification

**Interfaces:**
- Consumes: Tasks 1–11.
- Produces: one documented, tested V1 promotion release with rollback/operating guidance.

- [ ] **Step 1: Add one browser acceptance journey per release slice**

Cover ADMIN create/publish → customer menu badge → quote/code → checkout/payment → kitchen item → analytics; scheduled happy hour; final redemption concurrency through API; BOGO/free item; choose-your-own bundle; promotion plus verified statutory claim; zero-pay order; and expired reservation.

- [ ] **Step 2: Add security and accessibility assertions**

Prove cross-tenant IDs/codes return 404/unavailable, client prices/discounts are rejected, order tokens stay HttpOnly, permit metadata is staff-only, logs/storage contain no secrets or claim evidence, ADMIN/KITCHEN access is correct, and Axe reports no critical violations on staff builder, menu deals, bundle builder, and checkout.

- [ ] **Step 3: Write the operating runbook**

Document lifecycle/status derivation, 30-minute reservations, provider expiration/retry behavior, schedule timezone, zero-pay orders, code handling, metric definitions, compliance disclaimer, troubleshooting, rollback, and known V1 limitations.

- [ ] **Step 4: Run full repository verification**

Run:

```text
services/api/mvnw.cmd -f services/api/pom.xml verify
pnpm lint
pnpm typecheck
pnpm check:api
pnpm test
pnpm build
pnpm scan:secrets
pnpm e2e
```

Expected: all commands exit `0`.

- [ ] **Step 5: Rebuild and smoke-test the deterministic stack**

Run: `docker compose --profile e2e up -d --build`

Verify staff/customer HTTPS endpoints, one real fake-gateway paid promotion, one zero-pay promotion, one limit expiration, and database arithmetic/counter reconciliation queries.

- [ ] **Step 6: Review the final diff and migration safety**

Run: `git diff --check`, `git status --short`, and inspect every migration against an existing V16 database. Confirm no generated drift, plaintext credentials, customer evidence, uploaded permit files, temporary output, or unrelated refactor.

- [ ] **Step 7: Commit**

```bash
git add e2e docs README.md
git commit -m "test(promotions): verify merchant promotion journeys"
```

---

## Rollout Order

1. Ship Tasks 1–7 with only unlimited percentage/fixed campaigns enabled for publishing.
2. Ship Task 8, then enable count/budget fields and limited campaigns.
3. Ship Task 9, then enable BOGO/free-item templates.
4. Ship Task 10, then enable bundle templates.
5. Ship Task 11 analytics after enough paid application data exists to validate query plans.
6. Complete Task 12 before production enablement; do not publish dormant UI controls ahead of their backend gate.

## External References

- DTI describes the sales-promotion permit service and directs applicants to IRegIS: [Sales Promotion Permits](https://fairtrade.dti.gov.ph/services/sales-promotion-permits/) and [Sales Promotion Application](https://www.dti.gov.ph/dti-consumer-space/dti-newly-accredited-licensed-business/dti-sales-promotion-application).
- PayMongo documents an endpoint for expiring an unpaid Hosted Checkout session: [Expire checkout session](https://docs.paymongo.com/reference/create_checkout_sessions_id_expire).

Content was rephrased for compliance with licensing restrictions. Confirm legal/accounting treatment and PayMongo TEST/LIVE behavior before production launch.
