# QuickDish Payments Page Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build the production, read-only QuickDish staff Payments workspace using authoritative provider data and safe order context.

**Architecture:** Expand the tenant-scoped staff payment read model with order metadata, grouped summaries, search, and a nullable payment method captured only from verified PayMongo paid webhooks. Replace the basic table with a responsive React master-detail workspace that loads order items from the existing order endpoint and keeps printing/exporting in the browser.

**Tech Stack:** Spring Boot, PostgreSQL/Flyway, OpenAPI, Next.js 16, React 19, TypeScript, Zod, Lucide, Vitest/Testing Library.

**Spec:** `docs/superpowers/specs/2026-11-27-quickdish-payments-page-design.md`

## Global Constraints

- Preserve existing uncommitted work; do not revert, overwrite, or reformat unrelated files.
- Keep all payment actions read-only and ADMIN/tenant scoped.
- Return only masked provider identifiers and safe payment metadata.
- Treat `PAID` as successful, `CREATING`/`PENDING` as pending, and `FAILED`/`EXPIRED` as failed.
- Unknown payment methods remain unavailable; never infer or fabricate them.
- Do not commit changes unless the user asks.

## Review Focus

- Summary totals remain independent of the selected status group and include only the selected date/search scope.
- A masked copied reference can be searched without exposing its full stored identifier.
- Existing payments with no captured method render and export as unavailable.
- Export walks every matching page and safely escapes CSV formula-like values.
- Selection, detail loading, printing, and deep links remain correct after filters or live refreshes change the list.

---

### Task 1: Extend the authoritative payment read model

**Files:**
- Create: `services/api/src/main/resources/db/migration/V11__payment_method.sql`
- Modify: `services/api/src/main/java/ph/quickdish/api/payment/PayMongoEvent.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/payment/Payment.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/payment/PaymentSettlement.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/payment/StaffPaymentViews.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/payment/StaffPaymentService.java`
- Modify: `services/api/src/main/java/ph/quickdish/api/payment/StaffPaymentController.java`
- Modify: `services/api/src/test/java/ph/quickdish/api/payment/StaffPaymentQueryIT.java`
- Modify: relevant PayMongo event/settlement tests
- Modify: `contracts/openapi/quickdish.yaml`
- Regenerate: `packages/api-client/src/generated/schema.d.ts`

**Produces:**
- `StaffPayment` fields `orderNumber`, `tableNumber`, `restaurantName`, `paymentMethod`.
- `StaffPaymentPage.summary` with total, successful, pending, and failed counts plus collected/pending centavos.
- Optional `group` (`SUCCESSFUL`, `PENDING`, `FAILED`) and `query` parameters.

- [ ] Write failing webhook tests proving a verified `source.type` from the paid payment is allowlisted and persisted, while missing/unknown values become null.
- [ ] Write failing staff-query tests proving tenant-safe order metadata, grouped totals, group filtering, order/table/method/reference search, masked output, Manila date boundaries, and old null methods.
- [ ] Add nullable `payments.payment_method` with a database constraint for `card`, `gcash`, `paymaya`, and `qrph`.
- [ ] Parse the verified webhook method, pass it through settlement, and persist it with `markPaid(String providerPaymentId, String paymentMethod, Instant now)`.
- [ ] Join `orders` in `StaffPaymentService`, add fixed parameterized search/group predicates, and calculate the summary from the date/search scope before group pagination.
- [ ] Update controller and OpenAPI schemas/parameters, regenerate the API client, and update the OpenAPI contract assertions.
- [ ] Run targeted Java tests, `pnpm generate:api`, `pnpm check:api`, and API type checks.

### Task 2: Add tested frontend payment-domain helpers

**Files:**
- Create: `apps/staff-web/src/features/payments/payment-view.ts`
- Create: `apps/staff-web/src/features/payments/payment-view.test.ts`
- Modify: `apps/staff-web/src/features/shared/admin-schemas.ts`
- Modify: `apps/staff-web/src/features/shared/format.ts`

**Produces:**
- Typed status presentation and group mapping.
- Manila date-range helpers.
- Safe CSV creation and download data.
- Payment reference and method labels.

- [ ] Write failing tests for group labels, summary arithmetic, Manila “Today”, method labels, safe unknown values, CSV escaping/formula neutralization, and export fields.
- [ ] Implement the minimal pure helpers and extend the Zod schemas to match the generated contract.
- [ ] Run the helper tests and staff-web typecheck.

### Task 3: Build the responsive Payments workspace

**Files:**
- Replace: `apps/staff-web/src/features/payments/PaymentList.tsx`
- Replace/update: `apps/staff-web/src/features/payments/PaymentList.test.tsx`
- Create: `apps/staff-web/src/styles/payments.css`
- Modify: `apps/staff-web/src/app/globals.css`
- Modify: `apps/staff-web/src/app/(protected)/payments/page.tsx`
- Modify: `apps/staff-web/src/app/api/payments/[...path]/route.test.ts`

**Produces:**
- `PaymentWorkspace`, summary cards, toolbar, status filters, activity rows, status badges, details panel, skeleton/empty/error/delay notices, print record, and help strip.

- [ ] Write failing component tests for accurate summaries, search/group/date requests, default selection, keyboard row selection, selected-order detail loading, copied masked reference announcement, pending/failed details, no mutation controls, retry/empty/loading states, and all-page filtered CSV export.
- [ ] Implement the header using the established QuickDish page treatment; derive restaurant-open status from the same catalog availability rule used by existing staff pages and link the bell to Orders.
- [ ] Implement live payment loading, grouped filters, debounced search, pagination, stable selection, and existing order-detail loading with stale-request protection.
- [ ] Implement successful/pending/failed detail states, order-item totals, masked-reference copy feedback, View order, Print receipt/payment record, and filtered CSV export.
- [ ] Add responsive desktop/tablet/mobile CSS, print-only CSS, 44px controls, visible focus, semantic list/table behavior, `aria-live` selection/copy announcements, skeletons, and reduced-motion handling.
- [ ] Run payment component tests, staff-web lint, typecheck, and build.

### Task 4: Deep-link the related order and finish verification

**Files:**
- Modify: `apps/staff-web/src/features/orders/OrderList.tsx`
- Modify: `apps/staff-web/src/features/orders/OrderList.test.tsx`
- Modify: `e2e/staff-admin.spec.ts` only where existing fixtures support the Payments route.

- [ ] Write a failing order-list test proving `?order=<uuid>` opens the matching order detail and ignores invalid values.
- [ ] Implement the query-param deep link without changing existing order-list behavior.
- [ ] Run the full staff-web test suite and relevant backend tests; report any unrelated pre-existing failures by name.
- [ ] Render and inspect the Payments page at 1440px, 1024px, 768px, and 320px; verify print preview contains only the payment record.
- [ ] Run axe/accessibility checks and keyboard navigation for search, filters, rows, copy, View order, Print, and Export.
- [ ] Run the Impeccable detector once over changed UI targets and fix valid findings.
- [ ] Report changed files, migration/API changes, assumptions, verification commands, and results.