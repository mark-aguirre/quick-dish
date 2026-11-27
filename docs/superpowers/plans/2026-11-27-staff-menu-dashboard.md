# Staff Menu Dashboard Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace the staff Menu table with a responsive, image-led catalog dashboard and align the shared staff shell with the supplied reference.

**Architecture:** Keep `CatalogAdmin` as the category-loading and editor-state owner. Pass categories into a focused `ProductTable` catalog workspace that owns product loading, local filters, totals, and product mutations; extract each visual product unit into `ProductCard`. Preserve the shared `AppShell` structure while adding local SVG marks and CSS-only responsive treatments.

**Tech Stack:** Next.js 16 App Router, React 19, TypeScript, CSS, Vitest, Testing Library

**Spec:** `docs/superpowers/specs/2026-11-27-staff-menu-dashboard-design.md`

## Global Constraints

- Preserve every existing API path, request payload, permission check, and mutation behavior.
- Use uploaded `Product.imageUrl` values and a branded fallback; do not add generated food artwork.
- Add no dependency or icon package.
- Preserve the existing QuickDish tokens, Familjen Grotesk, flat surfaces, hairline borders, and 44px minimum controls.
- Keep unrelated working-tree changes intact, including the current live-status and QR-print additions in `apps/staff-web/src/styles/staff.css`.
- Do not commit from this dirty worktree unless the user explicitly requests it.

## Review Focus

- A product with no image URL or a failed image request still has a stable, readable card.
- Long product and category names wrap without horizontal page overflow.
- A search/category combination with zero matches offers a clear reset without implying the catalog is empty.
- Availability and deletion only disable the affected product, and a failed mutation leaves the loaded catalog visible.
- The shared shell remains usable for administrators with six routes and kitchen users with one route at narrow and wide widths.

---

### Task 1: Product catalog workspace behavior

**Files:**
- Create: `apps/staff-web/src/features/catalog/ProductCard.tsx`
- Modify: `apps/staff-web/src/features/catalog/ProductTable.tsx`
- Modify: `apps/staff-web/src/features/catalog/ProductTable.test.tsx`

**Interfaces:**
- Consumes: `components["schemas"]["Product"]`, `components["schemas"]["Category"]`, `formatPhp`, `AvailabilityToggle`.
- Produces: `ProductTable({ categories, onEdit, refreshKey }: { categories: Category[]; onEdit: (product: Product) => void; refreshKey: number })`.
- Produces: `ProductCard({ product, categoryName, busy, onEdit, onToggle, onDelete })` for one semantic product article.

- [ ] **Step 1: Write failing catalog-dashboard tests**

Add tests that assert:

- Totals report two products, one available, and one unavailable from loaded data.
- Search filters by product name case-insensitively.
- Pressing a category filter shows only products in that category and exposes `aria-pressed`.
- A zero-match search shows “No matching products” and Clear filters restores all products.
- An image URL renders with alt text `${product.name} product photo`; a missing URL renders the fallback.
- The existing availability and deletion requests still update only the selected product.

- [ ] **Step 2: Run the focused test and verify the new assertions fail**

Run: `pnpm --filter @quickdish/staff-web test -- ProductTable.test.tsx`

Expected: FAIL because `ProductTable` has no categories, totals, search, category filters, cards, or filtered empty state.

- [ ] **Step 3: Implement `ProductCard`**

Render one `<article>` with product image/fallback, category name, product name, `formatPhp(product.priceCentavos)`, visible current availability, Edit, Delete, and callbacks. Hide a failed `<img>` and reveal the same fallback used for absent URLs. Keep every action at least 44px and retain the current accessible delete and availability names.

- [ ] **Step 4: Implement the catalog workspace in `ProductTable`**

Keep the current load, retry, toggle, and remove requests. Add local `query` and `categoryId` state, computed totals, case-insensitive filtering, category chips, loading skeleton markup, a filter-specific empty state, and the responsive card list. A product-load error must retain Try again.

- [ ] **Step 5: Run the focused test and verify it passes**

Run: `pnpm --filter @quickdish/staff-web test -- ProductTable.test.tsx`

Expected: PASS.

### Task 2: Menu header and accessible product editor

**Files:**
- Modify: `apps/staff-web/src/features/catalog/CatalogAdmin.tsx`
- Modify: `apps/staff-web/src/features/catalog/CatalogAdmin.test.tsx`
- Modify: `apps/staff-web/src/app/(protected)/menu/page.tsx`
- Modify: `apps/staff-web/src/app/(protected)/protected.test.tsx`

**Interfaces:**
- Consumes: Task 1 `ProductTable` signature and existing `AccessibleDialog`/`ProductForm`.
- Produces: one Menu page `h1` named `Your menu`; Add product and Edit open the existing form in an accessible dialog.

- [ ] **Step 1: Write failing editor and route tests**

Add or update assertions that:

- The protected Menu route has the level-one heading `Your menu`.
- The page shows `Good food, ready to serve.` and Add product after categories load.
- Add product opens a dialog named `Add product`.
- Editing a product opens a dialog named for that product and still loads its exact draft.
- Cancel closes the dialog and focus restoration remains handled by `AccessibleDialog`.

- [ ] **Step 2: Run the focused tests and verify they fail**

Run: `pnpm --filter @quickdish/staff-web test -- CatalogAdmin.test.tsx protected.test.tsx`

Expected: FAIL because the old page heading is `Menu` and the form is an inline panel.

- [ ] **Step 3: Implement the Menu page composition**

Make `page.tsx` a minimal authenticated wrapper around `CatalogAdmin`. In `CatalogAdmin`, render the page header, factual subtitle, Add product action, category bootstrap states, editor `AccessibleDialog`, and `ProductTable categories={categories}`. Keep form save/cancel/refresh semantics unchanged.

- [ ] **Step 4: Run the focused tests and verify they pass**

Run: `pnpm --filter @quickdish/staff-web test -- CatalogAdmin.test.tsx protected.test.tsx`

Expected: PASS.

### Task 3: Shared staff shell identity

**Files:**
- Create: `apps/staff-web/src/components/StaffMarks.tsx`
- Modify: `apps/staff-web/src/components/AppShell.tsx`
- Modify: `apps/staff-web/src/components/PrimaryNav.tsx`
- Modify: `apps/staff-web/src/components/AppShell.test.tsx`

**Interfaces:**
- Produces: `QuickDishMark()` decorative brand SVG and `StaffNavIcon({ id }: { id: string })` decorative route SVG.
- Preserves: `PrimaryNav({ items })`, role-filtered route order, current-route detection, skip link, and account menu behavior.

- [ ] **Step 1: Add a shell regression test**

Assert the brand contains `QuickDish` and `Staff console`, each navigation link keeps the same accessible name and href, and decorative SVGs do not add accessible names or change route text.

- [ ] **Step 2: Run the focused test and verify it fails**

Run: `pnpm --filter @quickdish/staff-web test -- AppShell.test.tsx`

Expected: FAIL because the current lockup says only `Staff` and navigation has no marks.

- [ ] **Step 3: Implement local SVG marks and wire them into the shell**

Use `currentColor`, `aria-hidden="true"`, and no external package. Keep the brand textual, stack `Staff console` beneath `QuickDish`, and render one decorative route mark before each existing label.

- [ ] **Step 4: Run the focused test and verify it passes**

Run: `pnpm --filter @quickdish/staff-web test -- AppShell.test.tsx`

Expected: PASS.

### Task 4: Reference-led responsive styling

**Files:**
- Modify: `apps/staff-web/src/styles/staff.css`
- Modify only if needed for global overflow: `apps/staff-web/src/app/globals.css`

**Interfaces:**
- Consumes: `qm-*` classes from Tasks 1–2 and shell classes from Task 3.
- Produces: desktop mint sidebar, mango active route, warm paper workspace, summary row, search and category controls, responsive product-card grid, switch treatment, loading skeletons, filter empty states, and editor dialog layout.

- [ ] **Step 1: Load the Impeccable craft-floor instructions immediately before editing CSS**

Read `C:\Users\maguirre\.kiro\skills\impeccable\reference\craft-floor.md` and apply its quality checks without changing the approved QuickDish visual system.

- [ ] **Step 2: Add shell and Menu dashboard styles**

Preserve every pre-existing unrelated rule in `staff.css`. Use the token scale and semantic colors, no resting shadows, no gradients, and no arbitrary dependency-specific classes. At 960px and above, make the sidebar mint paper with a hairline edge and mango current-page item. Keep the existing narrow top-bar navigation model.

- [ ] **Step 3: Add responsive and state styles**

Use a fluid grid with `minmax(min(100%, 240px), 1fr)`, a one-column phone layout, shrinkable text tracks, horizontally safe filter controls, visible focus, reduced-motion-safe skeletons, image `object-fit: cover`, and 44px minimum controls. Ensure long content cannot create page-level horizontal scrolling.

- [ ] **Step 4: Run static checks**

Run: `pnpm --filter @quickdish/staff-web lint && pnpm --filter @quickdish/staff-web typecheck`

Expected: both commands exit 0.

### Task 5: Finish-gate verification

**Files:**
- Modify only when verification exposes a defect: files from Tasks 1–4.

**Interfaces:**
- Verifies the complete Menu dashboard and shared shell against the design spec.

- [ ] **Step 1: Run the complete staff test suite**

Run: `pnpm --filter @quickdish/staff-web test`

Expected: all tests pass.

- [ ] **Step 2: Build the staff application**

Run: `pnpm --filter @quickdish/staff-web build`

Expected: Next.js production build exits 0.

- [ ] **Step 3: Inspect rendered layouts**

Render the Menu page with representative products and inspect 320px, 768px, 1024px, and 1440px widths. Verify no horizontal page overflow, readable long names, keyboard-visible focus, correct card-image cropping, stable missing-image fallback, and usable editor dialog.

- [ ] **Step 4: Run the Impeccable detector once**

Run:

`C:\Users\maguirre\.kiro\skills\impeccable\scripts\impeccable.cmd detect --json apps/staff-web/src/app/(protected)/menu/page.tsx apps/staff-web/src/features/catalog/CatalogAdmin.tsx apps/staff-web/src/features/catalog/ProductTable.tsx apps/staff-web/src/features/catalog/ProductCard.tsx apps/staff-web/src/components/AppShell.tsx apps/staff-web/src/components/PrimaryNav.tsx apps/staff-web/src/components/StaffMarks.tsx apps/staff-web/src/styles/staff.css`

Expected: no unresolved mechanical design findings.

- [ ] **Step 5: Review the final diff for scope and unrelated-change preservation**

Run: `git diff -- apps/staff-web docs/superpowers/specs/2026-11-27-staff-menu-dashboard-design.md docs/superpowers/plans/2026-11-27-staff-menu-dashboard.md`

Expected: only the approved Menu dashboard, shared shell treatment, tests, and documentation changed; existing QR/live-status work remains intact.
