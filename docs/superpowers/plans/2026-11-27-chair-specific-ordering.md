# Chair-Specific Ordering Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Give every table one or more independently managed chairs with stable opaque QR identities and preserve table/chair context through ordering, payment-linked records, kitchen work, and history.

**Architecture:** Move scene-token ownership from `dining_tables` to a new tenant-scoped `dining_chairs` aggregate. Public scene resolution returns restaurant, table, and chair context; checkout revalidates that exact relationship and stores immutable table/chair snapshots. The staff console keeps the approved table-card hierarchy, adds a selected-table chair workspace, and opens chair-specific QR details without exposing raw identifiers in public URLs.

**Tech Stack:** PostgreSQL/Flyway, Spring Boot/JPA/JdbcClient, OpenAPI, Next.js/React/TypeScript, Zod, Vitest/Testing Library, Playwright, Lucide React.

**Spec:** User-approved session brief and supplied Tables & QR mockup; no separate design document per the request for less documentation.

## Global Constraints

- Preserve current table QR URLs by migrating each existing table token to a generated `Chair 01` whose id equals the former table token subject id.
- Keep pre-migration orders honest: their chair fields remain null and staff views label them as legacy table orders rather than inventing a chair.
- New tables require 1–20 chairs; labels are trimmed, 1–40 characters, and unique within a table ignoring case.
- Table labels remain unique within a restaurant ignoring case.
- QR tokens remain 192-bit opaque random values, hash-indexed and AES-GCM sealed; labels and database ids never enter public URLs.
- Table service status, chair ordering status, QR state, and occupancy remain separate concepts.
- All mutations use the authenticated restaurant scope; foreign tenant resources look missing.
- Preserve the approved QuickDish mockup, colors, typography, tactile controls, 44px targets, visible focus, responsive layouts, and accessible chair-list alternative.
- Do not change unrelated pages except where order, kitchen, payment, and guest views must display chair provenance.

## Review Focus

- Concurrent chair label creation or rename must produce one clean conflict, not duplicate records.
- Token regeneration must invalidate only the selected chair and preserve its identity and history.
- A disabled or archived chair must reject new checkout even if the menu was loaded before the state changed.
- Archiving must fail atomically when any selected chair has an unpaid or active kitchen order.
- Legacy orders must remain readable while every post-migration order requires a valid matching table/chair pair.

---

### Task 1: Persist chairs and migrate existing QR identities

**Files:**
- Create: `services/api/src/main/resources/db/migration/V12__dining_chairs.sql`
- Create: `services/api/src/main/java/ph/quickdish/api/diningtable/DiningChair.java`
- Create: `services/api/src/main/java/ph/quickdish/api/diningtable/DiningChairRepository.java`
- Create: `services/api/src/main/java/ph/quickdish/api/diningtable/ChairRules.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/diningtable/DiningTable.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/diningtable/DiningTableRepository.java`
- Test: `services/api/src/test/java/ph/quickdish/api/diningtable/StaffTableIT.java`
- Test: `services/api/src/test/java/ph/quickdish/api/ordering/CheckoutIT.java`

**Interfaces:**
- Produces `DiningChair` with stable id, restaurant/table ownership, label, display order, ordering-enabled flag, archive timestamp, note, and one active sealed scene token.
- Produces composite database constraints for `(restaurant_id, table_id, chair_id)` order references and case-insensitive `(restaurant_id, table_id, label)` chair uniqueness.

- [ ] Add failing migration/integration assertions for migrated `Chair 01`, preserved existing scene token resolution, nullable legacy order chair fields, and database rejection of orphan/mismatched chairs.
- [ ] Run the focused tests and confirm failure because `dining_chairs` and order chair columns do not exist.
- [ ] Add V12: copy each table token into `Chair 01`, remove token columns from `dining_tables`, add chair snapshot columns/FKs to `orders`, and retain null snapshots for old orders.
- [ ] Add chair entity, repository, and label/count validation; simplify `DiningTable` to table identity and service status.
- [ ] Run focused migration tests and the complete backend suite.

### Task 2: Add atomic table/chair administration and QR operations

**Files:**
- Create: `services/api/src/main/java/ph/quickdish/api/diningtable/ChairService.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/diningtable/SceneTokenService.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/diningtable/TableRequests.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/diningtable/TableViews.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/diningtable/TableService.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/diningtable/StaffTableController.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/diningtable/QrSvg.java`
- Test: `services/api/src/test/java/ph/quickdish/api/diningtable/StaffTableIT.java`
- Test: `services/api/src/test/java/ph/quickdish/api/diningtable/QrSvgTest.java`

**Interfaces:**
- `CreateTableRequest(label, chairLabels)` creates one table and all chair/token rows in one transaction.
- Table responses include `chairCount`, `enabledChairCount`, and ordered chair summaries.
- Chair operations support add, edit, ordering toggle, reorder, archive batch, regenerate token, QR SVG, and no-store ordering-link retrieval.

- [ ] Add failing API tests for 1–20-chair creation, default/editable labels, duplicate detection, tenant isolation, independent enable/disable, reorder, active-order archive rejection, single-chair regeneration, and QR output containing readable table and chair labels.
- [ ] Verify tests fail against the current table-only API.
- [ ] Implement transaction-scoped table/chair creation and tenant-scoped chair commands.
- [ ] Bind token sealing to chair ids; preserve migrated ciphertext by retaining the existing purpose and migrated chair id.
- [ ] Resolve active, disabled, expired, regenerated, archived, and invalid token states without exposing secrets.
- [ ] Render high-contrast SVG QR cards with quiet zone and table/chair text.
- [ ] Run focused and complete backend tests.

### Task 3: Carry chair context through guest ordering and immutable order history

**Files:**
- Modify: `services/api/src/main/java/ph/quickdish/api/diningtable/TableResolution.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/diningtable/OrderableTableService.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/diningtable/PublicMenuView.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/diningtable/PublicMenuService.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/CheckoutService.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/Order.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/PublicOrderView.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/StaffOrderViews.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/StaffOrderService.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/KitchenOrderView.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/ordering/KitchenOrderService.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/payment/StaffPaymentViews.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/payment/StaffPaymentService.java`
- Test: `services/api/src/test/java/ph/quickdish/api/diningtable/PublicMenuIT.java`
- Test: `services/api/src/test/java/ph/quickdish/api/ordering/CheckoutIT.java`
- Test: relevant staff order, kitchen, and payment integration tests

**Interfaces:**
- `TableResolution` adds `chairId`, `chairLabel`, and ordering state.
- Every new `Order` stores immutable table/chair ids and display snapshots.
- Staff order, kitchen, payment, receipt, and public order views expose chair display context while legacy rows remain explicit.

- [ ] Add failing tests for correct scan resolution, separate orders from two chairs, repeated orders from one chair, rename-safe snapshots, disabled-chair checkout rejection, and table/chair mismatch rejection.
- [ ] Verify the tests fail for missing chair context.
- [ ] Extend menu identity/ETag, checkout fingerprint, locked checkout validation, order persistence, and all operational read models.
- [ ] Keep payment records linked through the immutable order snapshot; add chair display context to payment responses without duplicating ownership.
- [ ] Run focused and complete backend tests.

### Task 4: Update the contract, generated client, and staff proxy

**Files:**
- Modify: `contracts/openapi/quickdish.yaml`
- Regenerate: `packages/api-client/src/generated/quickdish.ts`
- Modify: `apps/staff-web/src/lib/backend-proxy.ts`
- Modify: `apps/staff-web/src/app/api/tables/[...path]/route.ts`
- Modify: `apps/staff-web/src/features/shared/admin-schemas.ts`
- Test: `apps/staff-web/src/app/api/tables/[...path]/route.test.ts`
- Test: API contract checks under `packages/api-client`

- [ ] Add failing proxy and schema tests for every chair route and strict chair/table/order/payment response.
- [ ] Update OpenAPI descriptions and schemas without exposing token text in normal JSON resources.
- [ ] Regenerate the typed client and map allowed chair operations through the BFF.
- [ ] Run API contract generation/check, proxy tests, and TypeScript checks.

### Task 5: Build the approved staff table/chair workspace

**Files:**
- Modify: `apps/staff-web/src/features/tables/TablesWorkspace.tsx`
- Modify: `apps/staff-web/src/features/tables/TableCard.tsx`
- Modify: `apps/staff-web/src/features/tables/TableFormDialog.tsx`
- Replace: `apps/staff-web/src/features/tables/TableQrPanel.tsx` with selected-table and selected-chair components
- Create: `apps/staff-web/src/features/tables/ChairMap.tsx`
- Create: `apps/staff-web/src/features/tables/ChairList.tsx`
- Create: `apps/staff-web/src/features/tables/ChairFormDialog.tsx`
- Create: `apps/staff-web/src/features/tables/ChairQrPanel.tsx`
- Modify: `apps/staff-web/src/features/tables/PrintSheet.tsx`
- Modify: `apps/staff-web/src/features/tables/useTableQr.ts`
- Modify: `apps/staff-web/src/features/tables/table-view.ts`
- Modify: `apps/staff-web/src/styles/tables.css`
- Test: `apps/staff-web/src/features/tables/TablesWorkspace.test.tsx`
- Test: `apps/staff-web/src/features/tables/table-view.test.ts`

- [ ] Add failing component tests for chair preview/edit validation, dynamic create copy, selection announcements, map/list parity, independent status, QR actions, archive review, reordering controls, and table/chair print labels.
- [ ] Verify failures before UI implementation.
- [ ] Extend table cards with chair counts and “View chairs”; keep QR details out of top-level cards.
- [ ] Build the desktop table → chair workspace and chair QR pane from the approved mockup; use a simplified accessible grid/list above readable-map capacity.
- [ ] Implement tablet side sheet and mobile table/chair/detail screens without compressing every QR onto one screen.
- [ ] Add add/edit/archive/regenerate confirmations, keyboard reordering, focus management, reduced motion, and live announcements.
- [ ] Run staff component tests, typecheck, lint, and visual review at 320, 768, 1024, and 1440px.

### Task 6: Show and retain chair context in the guest app

**Files:**
- Modify: `apps/customer-web/src/features/menu/MenuHeader.tsx`
- Modify: `apps/customer-web/src/features/menu/MenuScreen.tsx`
- Modify: `apps/customer-web/src/app/t/[scene]/page.tsx`
- Modify: customer API result parsing and unavailable/not-found states under `apps/customer-web/src/lib` and `apps/customer-web/src/app/t/[scene]`
- Modify: order confirmation/status components that display table context
- Test: `apps/customer-web/src/features/menu/MenuScreen.test.tsx`
- Test: relevant checkout and order-status component tests

- [ ] Add failing tests for “Table 01 · Chair 03”, the scan confirmation, disabled-chair friendly copy, generic invalid-token copy, and chair context through confirmation/status.
- [ ] Implement public-safe disabled resolution and guest copy without requiring manual table/chair entry.
- [ ] Keep the opaque scene in cart/session ownership so separate browser scans remain independent and one chair may order repeatedly.
- [ ] Run customer tests, typecheck, lint, and responsive/accessibility checks.

### Task 7: End-to-end verification and visual finish

**Files:**
- Modify: `e2e/scan-order-pay-kitchen.spec.ts`
- Add or modify focused staff Tables & QR Playwright coverage under `e2e/`

- [ ] Exercise Table 01 creation with Chair 01–04 and assert four distinct tokens indirectly through four distinct QR destinations.
- [ ] Verify each scan resolves the correct table/chair, two chairs order independently, and one chair orders repeatedly.
- [ ] Verify renames preserve QR validity and historical snapshots.
- [ ] Verify regenerate/disable/archive affect only the chosen chair and active orders block archive.
- [ ] Verify explicit chair selection on capacity reduction and printed table/chair labels.
- [ ] Run backend tests, workspace tests, lint, typecheck, build, API contract check, and Playwright browser tests available in the environment.
- [ ] Visually inspect staff and guest layouts at desktop/tablet/mobile sizes, keyboard focus, reduced motion, and print preview; record the existing Vitest worker-pool baseline separately from assertion failures.
