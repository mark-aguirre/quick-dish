# Merchant Menu Highlights Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Show each merchant's most-ordered dishes and today's staff-selected chef recommendations on the customer order page.

**Architecture:** Store the Manila calendar date of a chef recommendation on each product, compute the restaurant's top five products from immutable order snapshots, and add highlight metadata to the existing public menu response. The customer app derives both sections from that response, while a highlight digest extends the menu ETag without changing the checkout menu version.

**Tech Stack:** PostgreSQL 17/Flyway, Java 21/Spring Boot/JPA/JdbcClient, OpenAPI, TypeScript/React/Next.js, Vitest/Testing Library.

**Spec:** `docs/superpowers/specs/2026-11-30-menu-highlights-design.md`

## Global Constraints

- Popularity is isolated by `restaurant_id` and counts only `NEW`, `ACCEPTED`, `PREPARING`, `READY`, and `COMPLETED` orders.
- Return at most five popular products; expose rank, never quantity or revenue.
- Chef recommendations expire at midnight in `Asia/Manila`.
- Highlights contain only products already present and orderable in the published menu.
- Popularity changes alter the menu ETag but never the checkout `menuVersion`.
- Preserve existing cart, modifier, menu search, accessibility, responsive behavior, and QuickDish visual system.

## Review Focus

- A paid order moving from `AWAITING_PAYMENT` to `NEW` must enter popularity without invalidating active carts.
- Orders and products from another restaurant must never affect ranking, including identical product names.
- Deleted, unavailable, category-hidden, or modifier-invalid products must not appear in either highlight section.
- Manila midnight must expire yesterday's recommendation even when the server runs in another timezone.
- Equal quantities must produce stable ranks using latest qualifying order and product id tie-breakers.

---

### Task 1: Persist and expose today's chef recommendation

**Files:**
- Create: `services/api/src/main/resources/db/migration/V13__menu_highlights.sql`
- Modify: `services/api/src/main/java/ph/quickdish/api/catalog/Product.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/catalog/CatalogRequests.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/catalog/ProductDraft.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/catalog/CatalogViews.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/catalog/CatalogMapper.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/catalog/CatalogService.java`
- Test: `services/api/src/test/java/ph/quickdish/api/catalog/CatalogIT.java`

**Interfaces:**
- Produces: `ProductRequest.chefRecommended(): Boolean`, `ProductView.chefRecommended(): boolean`, `Product.isChefRecommended(LocalDate): boolean`, and nullable database column `products.chef_recommended_on date`.
- Consumes: Existing product create/update transaction and menu-version bump behavior.

- [ ] **Step 1: Write failing catalog integration tests**

Add tests proving create/update with `chefRecommended=true` stores the current `Asia/Manila` date, false clears it, yesterday reads false, tenant isolation remains intact, and changing the value bumps `menuVersion` exactly once.

- [ ] **Step 2: Run the focused test and verify RED**

Run: `services/api/mvnw.cmd -f services/api/pom.xml -Dtest=CatalogIT test`
Expected: FAIL because the request/view/entity fields and migration do not exist.

- [ ] **Step 3: Add the migration and domain fields**

Add `chef_recommended_on date null` and implement date conversion through a single `ZoneId.of("Asia/Manila")` clock boundary in catalog code. Extend `Product.create(...)`, `Product.update(...)`, `ProductDraft.from(...)`, request/view records, and mapping without changing unrelated catalog behavior.

- [ ] **Step 4: Run the focused test and verify GREEN**

Run: `services/api/mvnw.cmd -f services/api/pom.xml -Dtest=CatalogIT test`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add services/api/src/main services/api/src/test/java/ph/quickdish/api/catalog/CatalogIT.java
git commit -m "feat(catalog): add daily chef recommendations"
```

### Task 2: Compute tenant-scoped most-ordered ranks and publish highlights

**Files:**
- Create: `services/api/src/main/java/ph/quickdish/api/catalog/ProductPopularityRepository.java`
- Modify: `services/api/src/main/resources/db/migration/V13__menu_highlights.sql`
- Modify: `services/api/src/main/java/ph/quickdish/api/catalog/PublishedMenu.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/catalog/CatalogService.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/diningtable/PublicMenuView.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/diningtable/PublicMenuService.java`
- Test: `services/api/src/test/java/ph/quickdish/api/catalog/CatalogIT.java`
- Test: `services/api/src/test/java/ph/quickdish/api/diningtable/PublicMenuIT.java`

**Interfaces:**
- Produces: `ProductPopularityRepository.topProductIds(UUID restaurantId, int limit): List<UUID>`, `PublishedProduct.mostOrderedRank(): Integer`, `PublishedProduct.chefRecommended(): boolean`, and matching `PublicMenuView.Product` fields.
- Consumes: Task 1 daily recommendation semantics and existing published-menu orderability filtering.

- [ ] **Step 1: Write failing popularity and public-menu tests**

Cover quantity aggregation, qualifying status inclusion, unpaid/failed exclusion, top-five limit, deterministic ties, tenant isolation, hidden/unorderable product exclusion, public rank/recommendation fields, and an ETag change after a qualifying order without a `menuVersion` change.

- [ ] **Step 2: Run focused tests and verify RED**

Run: `services/api/mvnw.cmd -f services/api/pom.xml -Dtest=CatalogIT,PublicMenuIT test`
Expected: FAIL because rank metadata and highlight-aware ETags do not exist.

- [ ] **Step 3: Implement the ranking query and index**

Use one parameterized SQL query grouped by `order_items.product_id`, constrained by `oi.restaurant_id`, joined to same-tenant orders, filtered to the five qualifying statuses, ordered by `sum(quantity) desc`, `max(o.created_at) desc`, and `product_id`, with `limit 5`. Add an index that supports restaurant/product aggregation without changing immutable order rows.

- [ ] **Step 4: Attach metadata only after published-menu filtering**

Compute the top ids once per menu read, assign one-based ranks only to products that survive availability/category/modifier checks, mark chef recommendations using today's Manila date, and keep normal category/product order unchanged.

- [ ] **Step 5: Extend the ETag digest**

Include ordered popular ids/ranks and recommended ids in `PublicMenuService`'s validator digest while preserving `menuVersion` as the catalog/cart consistency value.

- [ ] **Step 6: Run focused tests and verify GREEN**

Run: `services/api/mvnw.cmd -f services/api/pom.xml -Dtest=CatalogIT,PublicMenuIT test`
Expected: PASS.

- [ ] **Step 7: Commit**

```bash
git add services/api/src/main services/api/src/test/java/ph/quickdish/api/catalog/CatalogIT.java services/api/src/test/java/ph/quickdish/api/diningtable/PublicMenuIT.java
git commit -m "feat(menu): publish merchant-scoped dish highlights"
```

### Task 3: Update the API contract, generated client, and staff control

**Files:**
- Modify: `contracts/openapi/quickdish.yaml`
- Modify: `packages/api-client/src/generated/schema.d.ts` (generated)
- Modify: `apps/staff-web/src/features/shared/admin-schemas.ts`
- Modify: `apps/staff-web/src/features/catalog/ProductForm.tsx`
- Modify: `apps/staff-web/src/styles/staff.css`
- Test: `services/api/src/test/java/ph/quickdish/api/contract/OpenApiContractTest.java`
- Test: `apps/staff-web/src/features/catalog/ProductForm.test.tsx`

**Interfaces:**
- Produces: OpenAPI `ProductRequest.chefRecommended`, `Product.chefRecommended`, and `PublicProduct.{chefRecommended,mostOrderedRank}`; staff checkbox `Chef recommends today`.
- Consumes: Task 1 and Task 2 backend fields.

- [ ] **Step 1: Write failing contract and staff-form tests**

Assert required boolean recommendation fields, nullable integer rank with minimum 1, edit-state hydration, create/update payloads, and accessible helper text explaining daily expiry.

- [ ] **Step 2: Run tests and verify RED**

Run: `services/api/mvnw.cmd -f services/api/pom.xml -Dtest=OpenApiContractTest test`
Run: `node node_modules/vitest/vitest.mjs run apps/staff-web/src/features/catalog/ProductForm.test.tsx`
Expected: FAIL for missing schema and checkbox fields.

- [ ] **Step 3: Update the contract and regenerate types**

Run: `packages/api-client/node_modules/.bin/openapi-typescript.cmd contracts/openapi/quickdish.yaml -o packages/api-client/src/generated/schema.d.ts`
Then run: `node packages/api-client/scripts/check-generated.mjs`
Expected: generated schema matches the contract.

- [ ] **Step 4: Implement and style the staff checkbox**

Initialize from `product?.chefRecommended ?? false`, include the value in every product payload, use the label `Chef recommends today`, and explain that it disappears tomorrow unless selected again.

- [ ] **Step 5: Run tests and verify GREEN**

Run the two focused commands from Step 2 plus staff type-check and lint.
Expected: PASS with no lint/type errors.

- [ ] **Step 6: Commit**

```bash
git add contracts packages/api-client apps/staff-web services/api/src/test/java/ph/quickdish/api/contract/OpenApiContractTest.java
git commit -m "feat(staff): manage today's chef recommendations"
```

### Task 4: Render customer highlight sections

**Files:**
- Create: `apps/customer-web/src/features/menu/MenuHighlights.tsx`
- Modify: `apps/customer-web/src/features/menu/menu-model.ts`
- Modify: `apps/customer-web/src/features/menu/MenuScreen.tsx`
- Modify: `apps/customer-web/src/styles/customer.css`
- Test: `apps/customer-web/src/features/menu/MenuScreen.test.tsx`
- Test: `apps/customer-web/src/features/menu/menu-model.test.ts`
- Test: `apps/customer-web/src/styles/customer.landscape.test.tsx`

**Interfaces:**
- Produces: `menuHighlights(menu): { mostOrdered: PublicProduct[]; chefRecommended: PublicProduct[] }` and accessible `MenuHighlights` sections using the existing dish-open/add flow.
- Consumes: Task 3 generated `PublicProduct` fields and existing `DishRow`/modifier/cart behavior.

- [ ] **Step 1: Write failing model and screen tests**

Assert rank ordering, missing-section behavior, no duplicate within a section, normal menu preservation, highlights hidden during search, section headings `Most ordered` and `Chef recommends`, and the existing add/options callback from highlighted products.

- [ ] **Step 2: Run tests and verify RED**

Run: `node node_modules/vitest/vitest.mjs run apps/customer-web/src/features/menu/menu-model.test.ts apps/customer-web/src/features/menu/MenuScreen.test.tsx apps/customer-web/src/styles/customer.landscape.test.tsx`
Expected: FAIL because highlight derivation and UI do not exist.

- [ ] **Step 3: Implement the highlight model and component**

Sort `mostOrdered` by non-null rank, preserve menu order for `chefRecommended`, and render compact responsive sections above category browsing only when not searching. Reuse `DishRow` so accessibility, image loading, availability, modifier selection, and cart actions remain consistent.

- [ ] **Step 4: Add responsive styling**

Use existing cream/green/yellow tokens, horizontal overflow on narrow screens, visible focus, 44px actions, and reduced-motion-safe behavior. Do not duplicate product data or make sales counts visible.

- [ ] **Step 5: Run tests and verify GREEN**

Run the command from Step 2 plus customer type-check and lint.
Expected: PASS with no lint/type errors.

- [ ] **Step 6: Commit**

```bash
git add apps/customer-web
git commit -m "feat(customer): show menu highlights"
```

### Task 5: Full verification and local deployment

**Files:**
- Modify only if a verification failure identifies a feature defect.

**Interfaces:**
- Consumes: Tasks 1–4 completed.
- Produces: Verified Docker deployment and matching public behavior.

- [ ] **Step 1: Run complete backend and web checks**

Run API tests, API client tests/generation check, staff tests/type-check/lint, and customer tests/type-check/lint.
Expected: zero feature-related failures; report any unrelated existing flaky test by name and rerun it independently.

- [ ] **Step 2: Rebuild local Docker**

Run: `docker compose --profile e2e up -d --build`
Expected: API, Postgres, storage, and Caddy healthy; staff and customer containers running.

- [ ] **Step 3: Verify merchant scoping and live UI data**

Seed qualifying orders for E2E A only, mark one E2E A product recommended today, and verify the table scene `D9Yyig3AgZkpQTRMuyVQLcnGcNZs6jle` returns ranks/recommendations only for E2E A. Verify `https://phmanmaguirre01.tailf2c529.ts.net:8443/t/D9Yyig3AgZkpQTRMuyVQLcnGcNZs6jle` returns HTTP 200.

- [ ] **Step 4: Review the final diff**

Run: `git diff --check` and inspect `git status --short`.
Expected: no whitespace errors, generated contract current, no secrets, credentials, or temporary artifacts tracked.
