# E2E Demo Menu Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Seed a realistic eight-item illustrated Filipino menu for repeatable phone order-flow testing.

**Architecture:** Keep menu definitions and static PNG fixtures in `e2e/`, then have Playwright global setup upload each image and create or update categories and products through authenticated staff APIs. Verify the public menu and image endpoints before retaining the existing full checkout journey.

**Tech Stack:** TypeScript, Playwright APIRequestContext, Spring Boot staff/public APIs, PNG fixture assets.

**Spec:** `docs/superpowers/specs/2026-11-27-e2e-demo-menu-design.md`

## Global Constraints
- Keep all data under the `local-e2e` flow; no production migration or seed.
- Use only locally authored PNG files; no runtime download or third-party imagery.
- Preserve Chicken Adobo and the required `Steamed rice` selector used by acceptance tests.
- Upload images through `POST /api/staff/v1/product-images` and attach returned IDs through product requests.
- Do not commit unless the user asks.

## Review Focus
- A failed image upload must fail global setup with the product name and HTTP status.
- An existing product with an image must not create another unattached image on rerun.
- Category and product positions must remain deterministic.
- Both E2E tenants must own separate uploaded image records.
- Public image URLs must be scoped to the seeded scene and return PNG bytes.

---

### Task 1: Menu contract and image fixtures

**Files:**
- Create: `e2e/menu-fixtures.ts`
- Create: `e2e/assets/menu/README.md`
- Create: `e2e/assets/menu/*.png`
- Modify: `e2e/scan-order-pay-kitchen.spec.ts`

**Interfaces:**
- Produces: `MENU_CATEGORIES`, `MENU_PRODUCTS`, `MenuProductFixture`, and eight 640×480 PNG files.
- Consumes: existing `fixture()` and public menu endpoint conventions.

- [ ] Add an acceptance test that requests `/api/public/v1/tables/{scene}/menu`, expects the four category names and eight exact product names, requires every product to have an image URL, then fetches each image and expects `200`, `image/png`, and non-empty bytes.
- [ ] Run the test and verify it fails because only Chicken Adobo exists and has no image.
- [ ] Define the exact categories, products, prices, descriptions, positions, modifiers, and image filenames from the spec.
- [ ] Add eight locally generated 640×480 PNG illustrations and document that they are repository-authored E2E fixtures.

### Task 2: Repeatable API seeding

**Files:**
- Modify: `e2e/global-setup.ts`
- Test: `e2e/scan-order-pay-kitchen.spec.ts`

**Interfaces:**
- Consumes: `MENU_CATEGORIES` and `MENU_PRODUCTS` from Task 1.
- Produces: each tenant's seeded category/product IDs; `TenantFixture.categoryId` and `productId` continue to identify Mains and Chicken Adobo.

- [ ] Replace the one-category/one-product setup with helpers that create or update every category in deterministic position order.
- [ ] Add an authenticated multipart image uploader that reads the matching PNG and returns the API image ID.
- [ ] Create missing products with their uploaded image IDs; update existing products from the list response and upload only when their image ID is absent.
- [ ] Keep table and scene provisioning unchanged, and return the Mains/Chicken Adobo identifiers through the existing fixture contract.
- [ ] Run the new menu/image acceptance test and verify it passes.
- [ ] Run the existing Chromium order journey and verify cart, fake payment, kitchen progression, and final status still pass.
- [ ] Run customer tests, type checking, lint, and secret scanning.
