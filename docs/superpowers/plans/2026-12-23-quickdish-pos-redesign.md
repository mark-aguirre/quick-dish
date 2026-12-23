# QuickDish POS Visual Redesign Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Update the existing `/order-entry` staff POS presentation to match the supplied QuickDish reference while preserving all current cart, order, payment, and receipt behavior.

**Architecture:** Keep `OrderEntryWorkspace` as the single owner of catalog, cart, channel, table, order creation, payment, and receipt state. Reshape the existing `MenuPicker` and `OrderEntryCart` composition into a route-scoped desktop workspace with a persistent 64/36 menu/order split, and use the existing order bar/drawer as the narrow-screen fallback. Keep visual changes in POS components and `order-entry.css`; do not introduce a second cart or checkout path.

**Tech Stack:** Next.js App Router, React 19, TypeScript, existing QuickDish staff-web components, global route-scoped CSS, Vitest/React Testing Library, Playwright, existing API client and test fixtures.

**Spec:** `docs/superpowers/specs/2026-12-23-quickdish-pos-redesign-design.md`

## Global Constraints

- Preserve existing cart state, search behavior, category filtering, order-type rules, order creation, cash payment, receipt, refusal handling, and API contracts.
- Do not modify backend APIs, order schemas, pricing, promotions, VAT, service charge, payment routes, database logic, or cart helper semantics.
- Keep the existing order bar and order drawer as the narrow-screen checkout fallback; do not create a second live cart.
- Use the supplied reference and assets as visual input, not as a background or flattened interface.
- Keep every new or changed interactive target at least 44 x 44 CSS pixels.
- Use a warm off-white canvas, white cards, thin neutral borders, forest-green controls, pale-mint selection states, and yellow only for the primary checkout/create action.
- Keep changes route-scoped to `/order-entry`; do not redesign unrelated terminal screens or shared tokens globally.
- The reference Charge action continues to invoke the existing order-create handler and must not call cash payment directly.
- The visual verification state must be created through the UI with Takeout and Drinks selected, five cart units, and a displayed total of ₱455.00; do not hardcode cart state, prices, or totals.
- Production code and assets are implemented first. Unit, accessibility, integration, and visual tests are consolidated in Task 5 rather than added as red-green cycles inside each production task.

## Review Focus

- A product with modifiers must still open the existing modifier dialog from the new outlined add control; cover the product-pick path and resulting cart line in Task 5.
- A Dine-in order must still require a table while Takeout must omit the table; cover the channel switch and create guard in Task 5.
- A long cart must scroll inside the order panel while its total and primary action remain reachable; cover the persistent panel at desktop dimensions in Task 5.
- A narrow viewport must expose only one live order summary through the existing order drawer; cover the 390 x 844 layout in Task 5.
- Products with API images, supplied visual assets, no image, sold-out state, and off-menu state must retain the correct presentation and eligibility; cover image/fallback and disabled behavior in Task 5.

---

### Task 1: Preserve workspace behavior while adding the POS header and desktop order composition

**Files:**
- Modify: `apps/staff-web/src/features/order-entry/OrderEntryWorkspace.tsx`
- Modify only if required by the route composition: `apps/staff-web/src/components/TerminalShell.tsx`

**Interfaces:**
- Consumes: the existing `OrderEntryWorkspace` catalog/cart/channel/table/payment state and callbacks, including the current `MenuPicker`, `OrderEntryCart`, `create`, cash-payment, receipt, and reset handlers.
- Produces: one POS-specific header channel control, one desktop Current order composition, and the existing narrow-screen order-bar/drawer fallback using the same live state and callbacks.

- [ ] **Step 1: Reshape `OrderEntryWorkspace` without changing its state or handlers.**

  Render the existing channel controls in a route-scoped POS header, compose `MenuPicker` and `OrderEntryCart` as sibling regions in the desktop workspace, and retain the existing order bar/drawer path for narrow screens through responsive classes. Keep table selection conditional on the existing `channelNeedsTable` rule. Keep the created-order, Take cash, receipt, Start another order, refusal, empty-cart, and loading states reachable. If the shared terminal shell must be touched, gate the change to `/order-entry` and leave kitchen and other terminal routes unchanged.

- [ ] **Step 2: Preserve one source of truth for channel and checkout actions.**

  Keep the existing channel state and radio semantics behind the new header control. Keep Charge connected to the current create-order handler, keep Dine-in table validation unchanged, and keep cash payment and receipt actions downstream of the existing created-order state.

- [ ] **Step 3: Commit the workspace composition.**

  ```text
  git add apps/staff-web/src/features/order-entry/OrderEntryWorkspace.tsx apps/staff-web/src/components/TerminalShell.tsx
  git commit -m "feat(staff): compose POS header and current order panel"
  ```

### Task 2: Implement image-backed horizontal menu cards without changing product eligibility

**Files:**
- Modify: `apps/staff-web/src/features/order-entry/MenuPicker.tsx`
- Modify or create only if required by existing catalog image conventions: `apps/staff-web/src/features/catalog/product-image-url.ts` or a route-local order-entry image resolver
- Create or copy: `apps/staff-web/public/assets/quickdish/pos/calamansi-juice.webp`
- Create or copy: `apps/staff-web/public/assets/quickdish/pos/iced-tea.webp`
- Create or copy: `apps/staff-web/public/assets/quickdish/pos/buko-juice.webp`
- Create or copy: `apps/staff-web/public/assets/quickdish/pos/sagot-gulaman.webp`
- Create or copy if used by the POS header: `apps/staff-web/public/assets/quickdish/pos/quickdish-mark.png`

**Interfaces:**
- Consumes: the existing `MenuPicker` product/category props, product `imageUrl`/`imageId` data, `onPick` callback, category callback, search state, sold-out/off-menu flags, and the supplied design-kit assets.
- Produces: search above category tabs and a two-column grid of horizontal cards with an image/no-photo state, product name, formatted price, availability state, and a 44px outlined add control that calls the existing pick path.

- [ ] **Step 1: Add the supplied visual assets through the staff-web public asset convention.**

  Copy the four drink WebP files and the mark from `.data/Get the QuickDish POS design kit/assets` into the POS public asset directory. Do not alter API data, seed prices, or product eligibility. Use the existing catalog image URL approach first; use a route-local presentation mapping only where needed to connect the supplied kit assets to the reference products, and retain a neutral no-photo fallback.

- [ ] **Step 2: Replace the product button presentation in `MenuPicker` while preserving its filtering and pick semantics.**

  Keep the existing query behavior, category IDs, category clearing, restaurant-position sorting, MAX_LINES disable rule, sold-out/off-menu state, and `onPick(product)` call. Place search before the category tabs and change only the markup needed for horizontal image-backed cards. Use a separate outlined add button with an accessible name and at least 44 x 44 CSS pixels; do not wrap it in a second competing cart action.

- [ ] **Step 3: Commit the menu card and asset changes.**

  ```text
  git add apps/staff-web/src/features/order-entry/MenuPicker.tsx apps/staff-web/src/features/catalog/product-image-url.ts apps/staff-web/public/assets/quickdish/pos
  git commit -m "feat(staff): add image-backed POS menu cards"
  ```

### Task 3: Make the existing cart a stable Current order panel with a pinned total and action

**Files:**
- Modify: `apps/staff-web/src/features/order-entry/OrderEntryCart.tsx`
- Modify: `apps/staff-web/src/features/order-entry/OrderEntryWorkspace.tsx` if panel-only slots or action grouping are required

**Interfaces:**
- Consumes: existing cart lines, modifiers, notes, promo/statutory fields, preview total, server-created order state, quantity/note callbacks, and the current create/cash/receipt/reset handlers.
- Produces: a Current order panel whose line region can scroll independently and whose total and primary action remain visible while lines grow; line names, modifiers, steppers, notes, totals, badges, and existing downstream actions remain available.

- [ ] **Step 1: Refine `OrderEntryCart` markup around the existing callbacks and helpers.**

  Keep `setCartLineQuantity`, `setCartLineNote`, modifier rendering, kitchen notes, promo/statutory inputs, menu-value explanation, server-priced created state, and existing action handlers intact. Group the line list in a scrollable region, align the quantity and line-total columns, add thin row separators, render the channel badge from the existing label, and place total plus the existing create handler in a non-scrolling footer. Keep the current dialogs and post-create controls reachable.

- [ ] **Step 2: Keep the panel usable with empty, loading, created, and long-cart states.**

  Preserve the existing empty-cart message, loading/disabled behavior, server-created totals, Take cash action, receipt action, Start another order action, and refusal handling. Ensure long line lists do not push the footer out of view and do not create a second cart state on narrow screens.

- [ ] **Step 3: Commit the Current order panel changes.**

  ```text
  git add apps/staff-web/src/features/order-entry/OrderEntryCart.tsx apps/staff-web/src/features/order-entry/OrderEntryWorkspace.tsx
  git commit -m "feat(staff): pin POS order totals and checkout action"
  ```

### Task 4: Apply route-scoped responsive styling for the reference layout

**Files:**
- Modify: `apps/staff-web/src/styles/order-entry.css`
- Modify only if needed for a route-scoped class hook: `apps/staff-web/src/features/order-entry/OrderEntryWorkspace.tsx`, `MenuPicker.tsx`, or `OrderEntryCart.tsx`

**Interfaces:**
- Consumes: the new POS header, workspace, menu-card, Current order panel, order-bar, and drawer class hooks from Tasks 1–3.
- Produces: the visual system and responsive behavior required by the approved design at desktop, landscape-tablet, and narrow-phone widths.

- [ ] **Step 1: Add or update route-scoped selectors for the approved visual structure.**

  Define the warm off-white canvas, white card surfaces, thin neutral borders, forest-green controls, pale-mint selected states, restrained radius/spacing, and yellow primary action using local POS values or existing aliases. Do not edit shared tokens or unrelated staff styles.

- [ ] **Step 2: Style the desktop and landscape-tablet composition.**

  Implement the slim header, approximately 64/36 menu/order split, menu scroll region, persistent Current order panel, two-column horizontal product-card grid, stable quantity/total columns, thin row dividers, and pinned order footer. Keep the menu and cart scrollable independently so a long cart cannot push the total or Charge action out of view.

- [ ] **Step 3: Style the narrow-screen fallback.**

  At the narrow breakpoint, switch the menu to one column, keep the existing order bar and drawer as the only live order summary, preserve the current dialog behavior, and keep the total/action reachable. Ensure the header controls, category tabs, add controls, steppers, and drawer actions meet the 44 x 44 target without introducing hover-only interactions.

- [ ] **Step 4: Commit the route-scoped POS styling.**

  ```text
  git add apps/staff-web/src/styles/order-entry.css apps/staff-web/src/features/order-entry/OrderEntryWorkspace.tsx apps/staff-web/src/features/order-entry/MenuPicker.tsx apps/staff-web/src/features/order-entry/OrderEntryCart.tsx
  git commit -m "feat(staff): style responsive QuickDish POS workspace"
  ```

### Task 5: Consolidate unit, accessibility, integration, and visual regression coverage

**Files:**
- Modify: `apps/staff-web/src/features/order-entry/OrderEntryWorkspace.test.tsx`
- Modify: `apps/staff-web/src/features/order-entry/order-entry-view.test.ts`
- Create: `e2e/order-entry-reference-layout.spec.ts` or the repository's established focused POS visual test path
- Modify only if needed: existing E2E fixtures/helpers used to provision the staff POS catalog

**Interfaces:**
- Consumes: the completed presentation changes, existing order-entry test harness, running local E2E environment, existing staff login, and catalog fixtures.
- Produces: consolidated regression coverage for preserved behavior and repeatable browser checks at 1536 x 1024, 1024 x 768, and 390 x 844.

- [ ] **Step 1: Extend focused unit/integration coverage for the new markup while preserving existing behavior assertions.**

  Assert that the POS has a POS-only header with one Dine-in / Takeout control, search before category tabs, product cards with name/price/image/no-photo/add states, a Current order panel with a compact channel badge, aligned line controls, and a total/action region outside the scrollable lines. Retain coverage for global search, category switching, add/remove, quantity changes, empty catalog, no results, modifier entry, sold-out/off-menu products, Dine-in table guards, Charge-to-create handoff, cash payment, receipt, and Start another order. Add assertions that API images are preferred and supplied/fallback assets do not change eligibility.

- [ ] **Step 2: Add the reference-state Playwright test through real UI interactions.**

  Use the repository's existing login and fixture setup. At 1536 x 1024, select Takeout and Drinks, add the relevant drink products through their visible cards/buttons, and assert five cart units and a displayed total of ₱455.00. Assert that the persistent Current order panel and Charge action are visible without opening the drawer. Capture a screenshot as a test artifact for visual inspection; do not commit generated images unless repository convention requires them.

- [ ] **Step 3: Add responsive and long-cart browser coverage.**

  At 1024 x 768, assert the split layout remains usable and the order footer stays visible. At 390 x 844, assert the menu is single-column, the compact order summary/drawer is available, and Charge remains reachable through the existing drawer. Add a long-cart interaction that confirms the line region scrolls without hiding the total/action and that only one live order state is present.

- [ ] **Step 4: Verify checkout handoff remains unchanged in the browser.**

  Use existing E2E request assertions or flow to activate Charge, confirm the existing create-order request, and verify that cash collection and receipt actions remain available through the existing post-create flow. Do not call the cash-payment action directly from the new Charge button.

- [ ] **Step 5: Run the consolidated focused test phase.**

  Run: `pnpm --filter @quickdish/staff-web test -- src/features/order-entry`

  Run: `pnpm e2e -- e2e/order-entry-reference-layout.spec.ts --project=chromium`

  Expected: all order-entry tests and focused browser assertions pass. Review screenshots at all three viewports for hierarchy, spacing, colors, touch targets, and the absence of heavy shadows or gradients.

- [ ] **Step 6: Commit the consolidated regression coverage.**

  ```text
  git add apps/staff-web/src/features/order-entry/OrderEntryWorkspace.test.tsx apps/staff-web/src/features/order-entry/order-entry-view.test.ts e2e/order-entry-reference-layout.spec.ts
  git commit -m "test(e2e): cover QuickDish POS reference layout"
  ```

### Task 6: Run the complete verification gate and record unrelated failures

**Files:**
- Modify: none unless a preceding task exposes a test or type error owned by this redesign
- Review: all files changed by Tasks 1–5

**Interfaces:**
- Consumes: the completed POS presentation changes and consolidated regression coverage.
- Produces: verified test, typecheck, build, and browser results with unrelated pre-existing lint failures clearly separated.

- [ ] **Step 1: Run the focused unit tests.**

  Run: `pnpm --filter @quickdish/staff-web test -- src/features/order-entry`

  Expected: all order-entry tests pass.

- [ ] **Step 2: Run typecheck and the staff-web build.**

  Run: `pnpm --filter @quickdish/staff-web typecheck`

  Run: `pnpm --filter @quickdish/staff-web build`

  Expected: both pass without changing business/API code.

- [ ] **Step 3: Run the focused browser regression alone.**

  Run: `pnpm e2e -- e2e/order-entry-reference-layout.spec.ts --project=chromium`

  Expected: all reference-state, responsive, long-cart, and checkout-handoff assertions pass.

- [ ] **Step 4: Run lint and distinguish pre-existing failures.**

  Run: `pnpm --filter @quickdish/staff-web lint`

  Expected: if the existing `react-hooks/set-state-in-effect` errors in `src/components/FullscreenButton.tsx` and `src/components/SidebarToggle.tsx` remain, report them as pre-existing and confirm no changed POS file is implicated. Fix only lint failures introduced by this redesign.

- [ ] **Step 5: Review the final diff for scope and behavior preservation.**

  Confirm that no API, schema, pricing, payment, receipt, cart-helper, shared-token, or unrelated terminal changes slipped into the diff; supplied assets are present; generated test artifacts are not accidentally committed; and the narrow layout has only one live order state.

- [ ] **Step 6: Commit any verification-only fixes, if required.**

  ```text
  git add <only-files-fixed-after-verification>
  git commit -m "fix(staff): resolve POS redesign verification findings"
  ```
