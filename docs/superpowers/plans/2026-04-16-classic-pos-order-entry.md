# Classic POS Order Entry Implementation Plan

> **For agentic workers:** Steps use checkbox (`- [ ]`) syntax for tracking. Implement in order; each task leaves the app buildable.

**Goal:** Re-present `/order-entry` as a classic restaurant POS — receipt-style current order on the left (~34%),
product workspace on the right (~66%), compact top bar, bottom action rail ending in a softer-green `Pay ₱amount` —
without changing any API, domain rule or order flow.

**Architecture:** Presentation and composition only. `OrderEntryWorkspace` stays the single owner of catalog,
channel, table, lines, promo code, claim, request key and phase, and keeps `create()` as the one order-creation
path. `MenuPicker` keeps catalog filtering, `OrderEntryCart` keeps line rendering through the workspace's
callbacks. New work is three small presentational components, one table dialog, one viewport hook, and a rewrite of
the layout sections of the route-scoped stylesheet.

**Tech stack:** Next 16 App Router, React 19, plain BEM-ish global CSS in `apps/staff-web/src/styles/*` imported
from `src/app/globals.css`, tokens from `@quickdish/ui/tokens.css` plus `staff.css`, `lucide-react`, Vitest +
Testing Library (jsdom), Playwright for the browser pass.

**Spec:** `docs/superpowers/specs/2026-04-16-classic-pos-order-entry-design.md`.

**Global constraints**

- No backend, contract, schema, pricing, promotion, VAT, service-charge, payment-route or receipt change.
- `Pay ₱amount` calls the existing `create()` in `OrderEntryWorkspace.tsx` (`POST /api/orders/create` with
  `clientRequestId`, `channel`, optional `tableId`, `toCheckoutItems(lines)`, optional `promoCode`, optional
  `statutoryClaim`). It must not touch `/api/orders/{id}/cash-payment`; cash stays behind the existing `Take cash`
  button that opens `CashTenderDialog`, and `ReceiptDialog` stays behind `View receipt`.
- Keep `useDemoControlProps()` spread on `Pay` and `Take cash`, the `MAX_LINES` cap, `channelNeedsTable` gating, the
  `orderEntryRefusal` wording, and these test ids: `order-entry-created`, `order-entry-amount-due`,
  `order-entry-preview-total`, `order-entry-bar-total`, `order-entry-line`, `order-entry-table-check`,
  `order-entry-catalog-empty`.
- Palette is route-scoped to `.qoe-pos` only (hexes in the spec's token table). No butter yellow, cream, mint card
  styling, mascot, decorative accent or offset shadow on this route. Do not edit `tokens.css`, `staff.css`, or the
  shared `qct-*` / `qnp-*` / `qoe-tile` / `qoe-group` / `qoe-option` / `qoe-consent` rules used by the cash tender,
  modifier dialog and claim dialog (the Orders and Tabs screens share `qct-*`).
- Production implementation first; test consolidation happens in task 9, not per task.

**Deliberate copy change:** the primary action is renamed `Create order` -> `Pay ₱<menu value>` on both the desktop
rail and the narrow drawer, so one action never carries two names. Three Vitest assertions and two Playwright
selectors move with it (tasks 9 and 8).

**Review focus:** that `Pay` still goes through `create()` and never short-circuits to cash; that no cart is mounted
twice (desktop receipt vs narrow drawer) and no hidden control keeps a tab stop; that the route's full-viewport
treatment works in **both** shells (`.qh-shell` for cashiers, `.qs-shell` for administrators and the demo visitor,
which is what the Playwright specs drive); that only the amounts the app truly has are shown before creation.

**Files and responsibilities (after source inspection)**

| File | Responsibility after the change |
| --- | --- |
| `features/order-entry/use-wide-pos.ts` (new) | `useWidePos()`: `matchMedia("(min-width: 900px)")` with a guard and a `change` listener; `false` on first render |
| `features/order-entry/OrderEntryTopBar.tsx` (new) | Compact bar: Dine-in/Takeout radio tiles, table trigger button, menu search input |
| `features/order-entry/TablePickerDialog.tsx` (new) | The existing table radio tiles, chosen-table check and count text, inside `AccessibleDialog` |
| `features/order-entry/OrderEntryActionRail.tsx` (new) | Clear order, Senior/PWD discount, `Pay ₱…`; created-state `Take cash` / `View receipt` / `Start another order` |
| `features/order-entry/MenuPicker.tsx` | Teal category strip (+ `More` dialog), controlled `query`, product tiles with image/no-photo, availability flag, in-cart badge |
| `features/order-entry/OrderEntryCart.tsx` | Receipt lines (name, line price, 48px stepper, note) + summary band |
| `features/order-entry/OrderEntryWorkspace.tsx` | Composition: `.qoe-pos` grid, inline receipt when wide, order bar + drawer when narrow; search and table-dialog state; unchanged handlers |
| `features/order-entry/order-entry-view.ts` | `cartQuantityByProduct` helper (already present in the working tree) |
| `styles/order-entry.css` | Route-scoped POS theme and layout; shared dialog vocabulary untouched |
| `e2e/counter-sales-and-day-close.spec.ts`, `e2e/roles-and-override.spec.ts` | Primary-action selector renamed |
| `features/order-entry/order-entry-view.test.ts`, `OrderEntryWorkspace.test.tsx` | Consolidated focused coverage |

---

- [ ] 1. Add the viewport hook and confirm the cart-count helper.
      Create `use-wide-pos.ts` exporting `useWidePos(): boolean` — `useState(false)`, and an effect that reads
      `window.matchMedia?.("(min-width: 900px)")`, returns early when it is missing, sets `matches`, and subscribes
      with `addEventListener("change", …)` when available (jsdom reports `matches: false`, which is why the narrow
      fallback is what the existing tests keep exercising). Confirm `cartQuantityByProduct` is present in
      `order-entry-view.ts` and re-add it from the spec if the tree was cleaned.
      Files: `apps/staff-web/src/features/order-entry/use-wide-pos.ts`, `apps/staff-web/src/features/order-entry/order-entry-view.ts`
      Verify: `pnpm --filter @quickdish/staff-web typecheck` passes.

- [ ] 2. Create the three new presentational components.
      `OrderEntryTopBar.tsx`: the two `qoe-tile` channel radios (names `Dine-in` / `Takeout` from `CHANNEL_LABELS`,
      hint from `CHANNEL_HINTS`), a table trigger button rendered only when `channelNeedsTable(channel)` and
      labelled with the chosen table or `Choose table` (`aria-haspopup="dialog"`), and the search input keeping
      `type="search"`, the `Search the menu` visually hidden label and the `Search all items` placeholder.
      `TablePickerDialog.tsx`: the current `qoe-tables` fieldset markup moved verbatim into `AccessibleDialog`
      (`labelledBy` a new id, legend `Table`, `order-entry-table-check`, `Chosen: …` / `N tables`, `No active
      tables.`), closing itself after a choice. `OrderEntryActionRail.tsx`: `Clear order` (disabled when the cart is
      empty), the existing Senior/PWD discount button with its current label logic, and the `Pay` button carrying
      `{...demo}`, `aria-busy`, the `Creating…` busy label and the disabled rule
      (`lines.length === 0 || tableMissing || busy`); in the created state it renders the existing `Take cash`,
      `View receipt` and `Start another order` buttons with unchanged names. Props only — no fetch, no state beyond
      the dialog's own.
      Files: `apps/staff-web/src/features/order-entry/OrderEntryTopBar.tsx`, `apps/staff-web/src/features/order-entry/TablePickerDialog.tsx`, `apps/staff-web/src/features/order-entry/OrderEntryActionRail.tsx`
      Verify: `pnpm --filter @quickdish/staff-web typecheck` and `pnpm --filter @quickdish/staff-web lint` pass.

- [ ] 3. Rework `MenuPicker` into the right-hand workspace and wire its new props from the workspace.
      Replace the sidebar rail with a horizontally scrolling category strip (`nav` keeping
      `aria-label="Menu categories"` and `aria-current`), `All items` first, then categories in catalog order; when
      `categories.length > 8`, render the first 8 plus a `More` chip that opens the full list in an
      `AccessibleDialog`. Make the search controlled (`query` / `onQueryChange` props; category taps clear it as
      today) and move the input itself to the top bar. Render each product as one tile button (still calling
      `onPick`) with a media box using `staffProductImageUrl(product.imageId)` plus the failed-URL `Set` and
      `No photo` fallback copied from `features/catalog/ProductCard.tsx` (keep the
      `eslint-disable-next-line @next/next/no-img-element` comment), the name, `formatPhp(product.priceCentavos)`,
      the existing `Sold out` / `Off the menu` flags and disabled rule, and an in-cart badge from a new
      `quantityByProduct: ReadonlyMap<string, number>` prop whose count is part of the button's accessible name.
      Keep `productsInCategory`, the case-insensitive global search, `No items match that search.`,
      `No items in this category.` and the `order-entry-catalog-empty` block. Update `OrderEntryWorkspace` in the
      same task to own `query` state, pass `cartQuantityByProduct(lines)`, and render `OrderEntryTopBar` so the
      screen still compiles and runs.
      Files: `apps/staff-web/src/features/order-entry/MenuPicker.tsx`, `apps/staff-web/src/features/order-entry/OrderEntryWorkspace.tsx`
      Verify: `pnpm --filter @quickdish/staff-web typecheck` passes and
      `pnpm --filter @quickdish/staff-web test -- src/features/order-entry/OrderEntryWorkspace.test.tsx` still finds
      the categories navigation, the search box and the product buttons (the table and primary-action assertions are
      expected to fail until tasks 4 and 9).

- [ ] 4. Compose the POS layout in `OrderEntryWorkspace` and reshape `OrderEntryCart` as the receipt.
      Wrap the ready state in a `.qoe-pos` root holding: the top bar, the receipt column, the workspace column and
      the rail. Add `tableOpen` state for `TablePickerDialog`. When `useWidePos()` is true, render the receipt
      inline (`h2` "Current order", the order-type/table context line, the refusal `role="alert"` banner, then
      either the existing created-order `dl` block or `OrderEntryCart` + promo field + claim chip) and
      `OrderEntryActionRail`; when it is false, render neither and keep today's `.qoe-orderbar` plus the
      `AccessibleDialog` drawer, with the rail's buttons inside the drawer. Exactly one cart is mounted at a time.
      In `OrderEntryCart`, keep the same props and callbacks and restructure each line as name + line price on one
      row, the modifier line, then a 48px stepper and the note input, with the list as its own scroll region, and
      the summary band keeping `order-entry-preview-total`, the `Menu value · N items` label, the
      server-calculates-the-rest hint and the 50-line notice.
      Files: `apps/staff-web/src/features/order-entry/OrderEntryWorkspace.tsx`, `apps/staff-web/src/features/order-entry/OrderEntryCart.tsx`
      Verify: `pnpm --filter @quickdish/staff-web typecheck` and `pnpm --filter @quickdish/staff-web lint` pass.

- [ ] 5. Rewrite the layout half of the route stylesheet in the new palette.
      Replace the `.qoe-page` / `.qoe-workspace` / `.qoe-layout` / `.qoe-setup` / `.qoe-menu` / `.qoe-rail` /
      `.qoe-grid` / `.qoe-product` / `.qoe-orderbar` / card sections with the POS theme: the token block on
      `.qoe-pos` (spec table), the `100dvh` grid (bar 52px / split / rail 64px), the 34/66 columns with the receipt
      capped at 420px, white panels with flat 1px `--qoe-line` dividers, the teal category strip with its selected
      and unselected states, the `minmax(168px, 1fr)` tile grid with the 4:3 media box and the badge, the 48px
      stepper, the summary band, the rail with the `--qoe-pay` button, `--qd-font-sans` forced for `h1`/`h2` inside
      the scope, internal scroll regions (`min-height: 0`, `overscroll-behavior: contain`), a `<900px` block for the
      drawer fallback, the existing `max-height: 700px` tightening, and a `prefers-reduced-motion` block. Keep the
      existing `.qh-shell:has(.qoe-page)` full-viewport rules and add the parallel
      `.qs-shell:has(.qoe-page)` block (`height: 100dvh`, `overflow: hidden`, and `> .qs-main` with `min-height: 0`,
      `overflow: hidden`, the compact padding) so the console shell behaves the same. Leave the `qct-*`, `qnp-*`,
      `qoe-tile`, `qoe-group`, `qoe-option` and `qoe-consent` vocabulary untouched.
      Files: `apps/staff-web/src/styles/order-entry.css`
      Verify: `pnpm --filter @quickdish/staff-web lint` and `pnpm --filter @quickdish/staff-web build` pass.

- [ ] 6. Update the two Playwright selectors that name the old primary action.
      `page.getByRole("button", { name: /^Create order$|^Create the order$/ })` becomes
      `page.getByRole("button", { name: /^Pay ₱/ })` in both specs; nothing else in them changes.
      Files: `e2e/counter-sales-and-day-close.spec.ts` (line 78), `e2e/roles-and-override.spec.ts` (line 201)
      Verify: `Select-String -Path e2e\*.ts,e2e-live\*.ts -Pattern 'Create order|Create the order'` returns nothing;
      the specs themselves run in task 10 only if the Compose stack is available.

- [ ] 7. Consolidate the focused tests for the new structure.
      In `order-entry-view.test.ts` add one case for `cartQuantityByProduct` (two lines of the same product with
      different options count together; an empty cart gives an empty map). In `OrderEntryWorkspace.test.tsx`: update
      the table tests to open the table dialog from the top-bar trigger before asserting the radios, the check and
      the `Chosen: …` / `40 tables` text; rename the three `Create order` assertions to `/^Pay ₱/`; and add a
      wide-viewport `describe` that stubs `window.matchMedia` to report `matches: true` for
      `(min-width: 900px)` and asserts, without opening any dialog, that the receipt heading `Current order`, the
      cart lines, `order-entry-preview-total`, `Clear order` and the `Pay ₱…` button are all present, that
      `Clear order` empties the cart, and that a product already in the cart shows its count on its tile. Keep every
      existing behavior assertion (channel gating, search, modifier group, request body, refusal, empty catalog).
      Files: `apps/staff-web/src/features/order-entry/order-entry-view.test.ts`, `apps/staff-web/src/features/order-entry/OrderEntryWorkspace.test.tsx`
      Verify: `pnpm --filter @quickdish/staff-web test -- src/features/order-entry` — all order-entry suites green.

- [ ] 8. Run the staff-web gate and the populated screenshot review, then report.
      Verify, in order: `pnpm --filter @quickdish/staff-web typecheck`;
      `pnpm --filter @quickdish/staff-web lint`; `pnpm --filter @quickdish/staff-web test -- src/features/order-entry`.
      Then bring up the local stack (`docker compose --profile e2e up -d --build`, `pnpm e2e:install`) and drive the
      real route with an ad-hoc Playwright script written to the git-ignored `.superpowers/visual/order-entry/`:
      sign in at `${E2E_STAFF_URL:-https://app.localtest.me:8443}/login` with `e2e/.state/fixture.json`'s `tenantA`
      (the seeded test fixtures — never production inventory, prices or a hardcoded cart), open `/order-entry`, add
      four or five seeded items **through the UI** including one with a modifier group and one quantity raised with
      the stepper, and screenshot at **1024x680** and **1280x800**. Review both: receipt left with lines and a
      stable summary, teal strip, tile grid with images/no-photo and in-cart badges, the rail with `Pay ₱…`, no page
      scrollbar, and visible focus walking channel -> table -> search -> category -> tile -> stepper -> Clear order
      -> discount -> Pay. If the Compose stack cannot be started, record that as a limitation rather than skipping
      the viewport pass. If it is available, also run
      `pnpm e2e -- e2e/counter-sales-and-day-close.spec.ts --project=chromium`. Do not run the full suite, Maven, the
      backend or unrelated route tests. Pre-existing `FullscreenButton.tsx` / `SidebarToggle.tsx` lint findings, if
      still present, are reported separately.
      Files: none (verification only)
      Verify: the three staff-web commands pass and both screenshots are reviewed.

## Digest

| File | Block to change | Covered by | Verified today |
| --- | --- | --- | --- |
| `apps/staff-web/src/features/order-entry/OrderEntryWorkspace.tsx` (~380 lines) | state block (lines 60-82) gains `query` and `tableOpen`; the `state === "ready"` JSX (lines 171-320) is recomposed; `load`, `changed`, `add`, `pick`, `startAnother`, `create` and the four dialog blocks at the end stay byte-identical | `OrderEntryWorkspace.test.tsx` | read in full |
| `apps/staff-web/src/features/order-entry/MenuPicker.tsx` (105 lines) | whole component: props gain `query`/`onQueryChange`/`quantityByProduct`, local `useState(query)` goes, rail becomes the strip, tiles gain media + badge | `OrderEntryWorkspace.test.tsx` (search, category, tile tests) | read in full |
| `apps/staff-web/src/features/order-entry/OrderEntryCart.tsx` (77 lines) | the `return` JSX only; props and callbacks unchanged | `OrderEntryWorkspace.test.tsx` (total, note, stepper tests) | read in full |
| `apps/staff-web/src/features/order-entry/order-entry-view.ts` (183 lines) | `cartQuantityByProduct` after `cartPreviewCentavos` (line 65) — already in the working tree, uncommitted | `order-entry-view.test.ts` | read in full |
| `apps/staff-web/src/features/order-entry/use-wide-pos.ts` | new file | new wide-viewport describe in `OrderEntryWorkspace.test.tsx` | — |
| `apps/staff-web/src/features/order-entry/OrderEntryTopBar.tsx` | new file (channel tiles + table trigger + search) | `OrderEntryWorkspace.test.tsx` | — |
| `apps/staff-web/src/features/order-entry/TablePickerDialog.tsx` | new file; markup lifted from the `qoe-tables` fieldset at `OrderEntryWorkspace.tsx` lines 196-222 | `OrderEntryWorkspace.test.tsx` table tests | — |
| `apps/staff-web/src/features/order-entry/OrderEntryActionRail.tsx` | new file; buttons lifted from the dock's `qoe-dock__actions` blocks (lines 253-262, 283-296) | `OrderEntryWorkspace.test.tsx` | — |
| `apps/staff-web/src/styles/order-entry.css` (1130 lines) | rewrite lines 591-1130 (the layout half, from the `.qh-shell:has(.qoe-page)` comment to the end) and the `.qoe-grid`/`.qoe-product`/`.qoe-cart`/`.qoe-dock` vocabulary at lines 78-215; leave `.qoe-field`, `.qoe-tile`, `.qoe-group`, `.qoe-option`, `.qoe-consent`, `qct-*` and `qnp-*` as they are | — | read in full |
| `apps/staff-web/src/features/catalog/ProductCard.tsx` + `product-image-url.ts` | not modified — the image/no-photo pattern is copied from `ProductCard` lines 60-93 and `staffProductImageUrl` is imported | `CatalogAdmin`/`ProductTable` tests | read in full |
| `apps/staff-web/src/components/TerminalShell.tsx`, `AppShell.tsx`, `src/app/(protected)/layout.tsx`, `order-entry/page.tsx` | not modified — shell chrome is compacted from route-scoped CSS only | existing page tests | read in full |
| `apps/staff-web/src/features/order-entry/OrderEntryWorkspace.test.tsx` (300 lines) | `openOrder`/`closeOrder` helpers, the two table tests, the three `Create order` assertions; plus a new wide-viewport describe | itself | read in full |
| `apps/staff-web/src/features/order-entry/order-entry-view.test.ts` (164 lines) | add one `cartQuantityByProduct` case | itself | read in full |
| `e2e/counter-sales-and-day-close.spec.ts`, `e2e/roles-and-override.spec.ts` | one selector each (lines 78 and 201) | Playwright, needs the Compose stack | read both order-entry sections; `staff-management.spec.ts` only navigates to the route and needs no change |

**Commands discovered** (README "Development", root and `apps/staff-web` `package.json`): `pnpm lint`,
`pnpm typecheck`, `pnpm test`, `pnpm build`, `pnpm scan:secrets`, `pnpm e2e` (needs
`docker compose --profile e2e up -d --build` and `pnpm e2e:install`); per package,
`pnpm --filter @quickdish/staff-web <lint|typecheck|test|build>`. Vitest config at
`apps/staff-web/vitest.config.ts` (jsdom, `vitest.setup.ts` loads only `@testing-library/jest-dom/vitest`, so
`window.matchMedia` is jsdom's own and reports `matches: false`). No screenshot or visual-regression harness
exists: `apps/staff-web/src/features/catalog/__visual.test.tsx` only dumps DOM and
`scripts/marketing/record-ad-footage.mjs` is the only Playwright screenshot code, so task 8's viewport pass is an
ad-hoc Playwright run against the Compose stack. `.superpowers/`, `marketing-footage/` and `test-results/` are
git-ignored; `.worktrees/` is too.

**Tests passing today** (baseline, run before this plan's changes): not re-run in this planning step — the branch is
`bf300a2` with only the additive `cartQuantityByProduct` helper in the working tree. Task 1's typecheck establishes
the baseline, and task 7 is the first point at which the order-entry suites are expected green again.
