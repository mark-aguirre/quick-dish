# Classic POS order entry (receipt left, products right)

## Intent

Re-present `/order-entry` as a classic high-density restaurant POS: a receipt-style current order pinned on the
**left**, a dominant product workspace on the **right**, and a bottom action rail ending in a prominent `Pay ₱amount`
action. The screen is optimized for landscape iPads, especially 1024x680 and larger, and never scrolls as a page.

The change is presentation and composition only. Catalog loading, cart helpers, order-channel rules, modifier
validation, order creation, cash tender, receipt and refusal handling stay exactly as they are, and every amount a
customer is told still comes from the server.

## Goals

- Full-viewport, non-page-scrolling split: receipt ~34% left, product workspace ~66% right, each region scrolling
  internally.
- Compact top bar carrying the order-type control, the table context, and menu search, under the shell bar that
  already carries QuickDish and the existing account controls.
- Receipt panel: "Current order" heading with order-type/table context, compact lines (name, line price, 48px
  minus/quantity/plus, existing kitchen note), internally scrolling line list, and a summary of only the values the
  app truly has before creation.
- Product workspace: teal category strip (All items first, `More` overflow when needed), then a large touch-tile
  grid with the existing uploaded-image / no-photo logic, name, price, availability state and an in-cart quantity
  badge.
- Bottom action rail with only the actions QuickDish supports today, ending in a softer-green `Pay ₱amount` that
  invokes the existing create-order path.
- Every primary target >=48px where practical, keyboard and screen-reader operable, visible focus, reduced-motion
  safe.
- The receipt stays visually stable while products are tapped; the product panel is the repeated-tap area.

## Non-goals

- No backend, API, schema, pricing, promotion, VAT, service-charge, payment-route or receipt changes.
- No change to `order-entry-view.ts` behavior beyond the additive `cartQuantityByProduct` helper.
- No new order state model, second cart, or path that creates an order or takes cash outside the existing handlers.
- No redesign of the terminal shell, the console shell, or any unrelated staff route; shared tokens and the shared
  `qct-*` cash-tender / `qnp-*` number-pad vocabulary stay untouched.
- No account, cashier-identity, shift or "order management" feature that does not exist today.

## Anti-goals

- No butter yellow, cream, mint card styling, mascot, decorative title accent, playful offset shadows, or copied
  retail branding on this route.
- No fake retail actions borrowed from the reference (hold, split, customer lookup, loyalty, printer actions).
- Do not let `Pay` call the cash-payment endpoint or bypass order creation; it is the create-order action.
- Do not hardcode products, prices, carts or totals for the screenshot state.
- Do not keep the desktop receipt's controls in the tab order when the narrow fallback is showing.

## Constraints and current facts

- Route: `apps/staff-web/src/app/(protected)/order-entry/page.tsx` renders `<div class="qs-page qoe-page">`.
  `requireStaffRoute("order-entry")` is untouched.
- Two shells reach this route. `TerminalShell` (`.qh-shell`) for CASHIER/KITCHEN, `AppShell` (`.qs-shell`) for
  administrators and the demo visitor (`roleHomeFor` returns null for them). Today only `.qh-shell:has(.qoe-page)`
  gets the full-viewport treatment; the E2E specs drive this route as an administrator, so the console branch needs
  the same treatment.
- The shell bar (`.qh-bar`) already carries the QuickDish wordmark, the Home link and `RoleMenu` (display name,
  email, sign-out). These are the only cashier/account controls that exist; nothing is invented.
- `OrderEntryWorkspace` owns catalog, channel, table, lines, promo code, claim, request key, phase and the drawer
  flag. `MenuPicker` owns search state and category presentation. `OrderEntryCart` renders lines and calls the
  workspace's quantity/note callbacks.
- Order creation posts `/api/orders/create` from `create()` with `clientRequestId`, `channel`, optional `tableId`,
  `toCheckoutItems(lines)`, optional `promoCode`, optional `statutoryClaim`. Cash is a separate downstream step
  (`CashTenderDialog` -> `/api/orders/{id}/cash-payment`), then `ReceiptDialog`.
- Dine-in requires a table (`channelNeedsTable`); Takeout omits it and keeps its hint. The 50-line cap
  (`MAX_LINES`) and the demo read-only gating (`useDemoControlProps`) stay.
- Before creation the app has exactly one amount: `cartPreviewCentavos(lines)`, the menu value. Deals, statutory
  discount, service charge and amount due exist only on the created-order response.
- Uploaded images: `staffProductImageUrl(product.imageId)` plus the `ProductCard` failed-URL set and the "No photo"
  fallback. `MenuPicker` shows no image today; it adopts the same logic.
- Styles are route-scoped global CSS in `apps/staff-web/src/styles/order-entry.css`, imported from `globals.css`.
  `.qs-main h1, .qs-main h2 { font-family: var(--qs-font-display) }` is global, so the POS scope must override it.

## Rejected earlier direction

The previous attempt put the **menu on the left and the order on the right**, keeping the cream/butter launcher
styling. The user replaced it outright: the order belongs on the left as a receipt, and the palette is neutral POS.
Those three uncommitted files were reverted to HEAD before this spec was written. Also rejected:

- A parallel POS route or component tree: duplicates cart, channel and payment wiring.
- CSS-only restyling: cannot move search into a top bar, cannot make the receipt persistent, cannot add tile images
  or the in-cart badge.
- A `<select>` for the table: loses the radio semantics, the 48px tiles and the chosen-table check.

## Selected structure

```
.qh-bar / .qs-chrome        QuickDish wordmark, Home, RoleMenu          (shell, compacted for this route)
.qoe-pos                    grid: bar / split / rail, 100dvh, no page scroll
  .qoe-bar                  Dine-in | Takeout · Table trigger · search   (~52px, spans both columns)
  .qoe-receipt (34%)        Current order + context · scrolling lines · summary · promo · claim chip
  .qoe-work    (66%)        category strip (teal) · scrolling product tile grid
  .qoe-rail                 Clear order · Senior/PWD discount · [Pay ₱amount]   (~64px, spans both columns)
```

- **Table selection** moves into a dialog opened from a top-bar trigger (`Table 04` / `Choose table`,
  `aria-haspopup="dialog"`). The dialog keeps the existing radio tiles, the chosen-table check and the
  "Chosen: …"/count text verbatim. A compact bar cannot hold 40 tiles, and the dialog is the only option that keeps
  the radio semantics and 48px targets. Cost: one extra tap per dine-in order; the chosen table stays visible in
  both the bar and the receipt context line.
- **Category strip** replaces the sidebar rail: `All items` first, then available categories in catalog order, as
  one horizontally scrolling row of >=44px chips. Selected is dark teal with white text; unselected is light teal.
  When there are more than 8 categories, the strip shows the first 8 and a `More` chip that opens the full list in
  a dialog. A fitting/measurement loop was rejected as over-engineering: a count threshold is deterministic and
  testable.
- **Product tiles** keep one button per product (so the modifier dialog still opens through `pick`) with a 4:3 media
  box (uploaded image or the neutral "No photo" fallback), name, price, a `Sold out` / `Off the menu` flag when the
  current data says so, and a teal in-cart badge driven by `cartQuantityByProduct(lines)`.
- **Pay** is the existing `create()` handler, labelled `Pay ₱<cartPreviewCentavos>`, disabled while the cart is
  empty, while a dine-in order has no table, and while busy (`aria-busy` during creation). After creation the
  receipt swaps to the server's figures and the rail swaps to the existing `Take cash` / `Start another order`, then
  `View receipt` / `Start another order`. Nothing calls cash payment until `Take cash` is pressed. The label changes
  on both the desktop rail and the narrow drawer so the same action never has two names.
- **Clear order** is the existing local `startAnother()` reset, disabled when the cart is empty. No confirmation
  dialog is added: none exists today and nothing server-side is undone.
- **Receipt summary** before creation shows only `Menu value · N items` with the existing explanation that QuickDish
  works out deals, statutory discounts, VAT and the service charge at creation, the promo-code field, and the
  statutory claim as a chip (the app has no client-side discount amount). Discount and total rows appear only in the
  created state, from the server response.

## Route-scoped tokens

Declared on `.qoe-pos` (and on `.qoe-order-dialog` for the narrow drawer), used nowhere else. Contrast figures are
against the surface each one is used on.

| Token | Hex | Use | Contrast |
| --- | --- | --- | --- |
| `--qoe-canvas` | `#F1F4F6` | page behind the panels | — |
| `--qoe-surface` | `#FFFFFF` | receipt, workspace, tiles | — |
| `--qoe-surface-sunk` | `#F7F9FA` | search field, summary band, media box | — |
| `--qoe-ink` | `#1F2A2E` | charcoal body and figures | 14.5:1 on white |
| `--qoe-ink-muted` | `#5F6E74` | secondary labels, options line | 5.3:1 on white |
| `--qoe-line` | `#E2E8EA` | flat 1px dividers (decorative) | — |
| `--qoe-border-control` | `#7C8E95` | input/stepper borders (sole control boundary) | 3.37:1 on white |
| `--qoe-teal` | `#07594A` (`--color-primary`) | selected category, badges, focus ring | 8.2:1 with white |
| `--qoe-teal-dark` | `#03483D` (`--color-primary-dark`) | pressed state | — |
| `--qoe-teal-soft` | `#E3F0ED` | unselected category chip fill | teal text 7.0:1 |
| `--qoe-teal-soft-hover` | `#D3E7E2` | chip hover | — |
| `--qoe-teal-soft-border` | `#C3DCD6` | chip border | — |
| `--qoe-pay` | `#1E7A4D` | Pay action only | white text 5.3:1 |
| `--qoe-pay-hover` | `#196A42` | Pay hover | — |
| `--qoe-pay-pressed` | `#155838` | Pay pressed | — |
| `--qoe-danger-bg` / `--qoe-danger-fg` | `#FCE8E6` / `#9B2C1B` | refusal banner | 6.0:1 |

`#1E7A4D` is the deliberate "softer green": clearly not the dark teal, calm beside it, and dark enough to carry
white label text at AA. The reference's blue is replaced by `--qoe-teal` everywhere.

## Type and layout rules

- One family on this route: `--qd-font-sans` (Nunito). The POS scope overrides the global display-font rule for
  `h1`/`h2`, so no heading gets the Baloo display treatment.
- Sizes: panel headings 1.05rem/700; line name 0.95rem/600 clamped to two lines; money 0.95rem/700 with
  `font-variant-numeric: tabular-nums`; summary total 1.15rem/800; `Pay` 1.15rem/800; chips and flags 0.8rem/700.
- Spacing scale on this route: 4 / 8 / 12 / 16. Panel padding 12px; line row padding 8px 0; grid gap 10px.
- Radii: 10px on panels and tiles, 8px on chips and controls, 999px on badges. No shadows at rest; no gradients.
- Chrome budget at 1024x680: shell bar 44px, POS bar 52px, rail 64px; the remainder is the split.
- Grid: `grid-template-columns: minmax(300px, 34fr) minmax(0, 66fr)` with the receipt capped at 420px; tiles
  `repeat(auto-fill, minmax(168px, 1fr))`, min tile height 132px (3-4 columns at 1024, 4-5 at 1280).

## Interaction states

- Category chip: unselected light teal; hover `--qoe-teal-soft-hover`; selected dark teal + white + `aria-current`;
  focus 3px `--qoe-teal` ring, 2px offset.
- Product tile: hover raises the border to `--qoe-teal`; active scales 0.98 (suppressed under reduced motion);
  sold out / off the menu renders `disabled` with the sunk fill, muted text and the existing word flag; the in-cart
  badge is teal with white text and is announced as part of the tile's accessible name.
- Stepper: 48x48 buttons, teal border on hover, existing `One less …` / `One more …` labels, trash icon at
  quantity 1, `<output>` quantity with the existing accessible name.
- Pay: default `--qoe-pay`, hover/pressed darker, `disabled` rendered as the sunk fill with muted text; `aria-busy`
  with the existing `Creating…` label while the request is in flight.
- Refusal: the existing `role="alert"` banner at the top of the receipt panel, in the danger pair.
- Loading / catalog-empty / no-results / cart-empty states keep their current copy and test ids.

## Responsive behavior

- `>=900px`: the split, with the inline receipt and the rail.
- `<900px`: the receipt column and the rail are not rendered at all; the existing `.qoe-orderbar` and the
  `AccessibleDialog` drawer return as the order surface, with the same `Pay ₱amount` primary. Only one cart is
  mounted at a time — the switch is a `matchMedia("(min-width: 900px)")` hook, not `display: none` — so no hidden
  receipt control stays in the tab order and no label or test id is duplicated.
- `max-height: 700px`: the channel hint is hidden and the rail tightens to 56px, as the route already does.
- Independent scrolling: receipt lines, category strip and tile grid each own their scroll; the page never scrolls.

## Accessibility

- Native radios keep channel selection; the table dialog keeps radio tiles; `aria-current` marks the category.
- The `h1` stays visually hidden ("New order"); the receipt uses `h2` ("Current order"), the workspace `h2` is the
  category navigation's existing `aria-label`.
- Visible 3px teal focus ring with offset on every interactive element, including tiles and chips.
- Every state carries a non-colour cue: a word for sold out / off the menu, a check for the chosen table, a numeral
  for the in-cart count, `aria-current` for the category.
- No hover-only affordance; targets >=48px except the category chips (44px) and the promo-code field (44px).
- `prefers-reduced-motion: reduce` removes the tile press transform and any transition added here.
- axe must report no critical violation on the route (the existing E2E already asserts this).

## Verification

Complete only when all of these pass or are recorded as pre-existing failures:

1. `pnpm --filter @quickdish/staff-web typecheck`.
2. `pnpm --filter @quickdish/staff-web lint` (pre-existing `FullscreenButton.tsx` / `SidebarToggle.tsx` findings, if
   still present, are reported separately).
3. `pnpm --filter @quickdish/staff-web test -- src/features/order-entry` — the focused order-entry suites.
4. Populated screenshot review of the real route at **1024x680** and **1280x800**, signed in against the local
   stack, with the cart built **through the UI** from the seeded test fixtures (never production inventory, prices
   or a hardcoded cart): receipt on the left with lines and a stable summary, teal category strip, tile grid with
   images and badges, the rail with `Pay ₱…`, no page scrollbar at either size, and visible focus walking
   channel -> table -> search -> category -> tile -> stepper -> Clear order -> discount -> Pay.
5. Full-suite, Maven, backend and unrelated-route tests are out of scope for this change.
