# QuickDish POS visual redesign

## Intent

Update the existing QuickDish staff POS screen to match the supplied visual reference at `reference/quickdish-pos.png` and the assets in `.data/Get the QuickDish POS design kit`. The screen should become a fast, touch-friendly order-entry workspace with a persistent desktop order panel while retaining the current order flow.

The redesign is presentation-only. Existing cart state, search behavior, category filtering, order-type rules, order creation, cash payment, receipt, refusal handling, and API contracts remain the source of truth.

## Goals

- Match the reference composition at desktop and landscape-tablet sizes:
  - slim POS-specific header;
  - Dine-in / Takeout control in the header;
  - menu and persistent Current order panel in an approximately 64/36 split;
  - search above the All items, Mains, Noodles, Sides, and Drinks tabs;
  - two-column grid of horizontal product cards;
  - product image, name, price, and outlined add action;
  - aligned quantity controls and line totals with thin row dividers;
  - small order-type badge;
  - full-width yellow primary checkout/create action.
- Use the supplied drink images and the existing product image contract without hardcoding a reference cart, prices, or totals.
- Keep all existing cart and checkout behavior wired through the current workspace callbacks and helpers.
- Keep the current order bar and order drawer as the narrow-screen checkout fallback, with a single-column menu on narrow screens.
- Preserve accessible semantics, keyboard operation, visible focus, responsive behavior, and touch targets of at least 44 x 44 CSS pixels.
- Verify the requested reference state through the real UI: Takeout selected, Drinks selected, five cart units, and a displayed total of ₱455.00.

## Non-goals

- No changes to backend APIs, order schemas, pricing, promotions, VAT, service charge, payment routes, receipt behavior, or database logic.
- No changes to the cart reducer/helpers, catalog loading, product eligibility rules, modifier validation, order-channel guards, or server-priced totals.
- No global redesign of the terminal shell or unrelated staff screens.
- No new order state model, duplicate cart, alternate checkout flow, or route that bypasses the existing order-entry workspace.
- No hardcoded reference products, cart contents, prices, totals, or test-only production behavior.
- No broad shared-token, typography, or component refactor unless an existing route-scoped value cannot satisfy the design.

## Anti-goals

- Do not make the reference screenshot a CSS background or flatten the interface into an image.
- Do not remove the current post-create state, Take cash action, receipt action, Start another order action, kitchen notes, modifier details, promo code, statutory claim, or the explanation of server-calculated totals.
- Do not change the meaning of the reference's Charge label. It remains connected to the existing order-create handler and must not call the cash-payment endpoint directly.
- Do not add resting heavy shadows, decorative gradients, oversized type, or yellow styling outside the primary checkout action and the existing intentional brand accents.
- Do not make desktop depend on opening a drawer to inspect or charge the current order.

## Constraints and current facts

- The authenticated POS route is `/order-entry`. `OrderEntryWorkspace` owns the active catalog, order channel, table, cart lines, payment, receipt, and drawer state.
- `MenuPicker` owns search input state and category presentation. It must retain case-insensitive global search when a query is present, category clearing behavior, category IDs, sorting, modifier entry, sold-out/off-menu state, and the 50-line cap.
- `OrderEntryCart` already owns the visual rendering of cart lines and receives quantity and note callbacks from the workspace. It must continue to use those callbacks and preserve modifiers, notes, promo code, statutory claim, server-priced created order state, and existing actions.
- Dine-in still requires a table. Takeout still omits the table and keeps its current hint. The header control must retain the existing radio semantics and channel state rather than introduce a second control model.
- Order creation still posts to `/api/orders/create` with the current channel, optional table, checkout items, promo code, and statutory claim. Cash collection and receipt remain downstream actions.
- The shared terminal shell is used by other terminal routes. Any POS-specific header composition must be gated to `/order-entry` or be implemented inside the route without changing unrelated terminal screens.
- The existing styles are global route-scoped CSS in `apps/staff-web/src/styles/order-entry.css`. Shared tokens should not be changed for unrelated screens.
- The design kit provides suggested values, not original source tokens. Use its warm off-white canvas, white surface, neutral hairlines, forest green controls, pale mint selected states, and checkout yellow through route-level styles or existing aliases. Keep the existing QuickDish staff typography unless a local treatment is required.
- Supplied assets are under `.data/Get the QuickDish POS design kit/assets`: `calamansi-juice.webp`, `iced-tea.webp`, `buko-juice.webp`, `sagot-gulaman.webp`, and `quickdish-mark.png`. They are presentation assets and must be made available to the staff app through the existing asset conventions without changing API behavior.
- When a product has an API image URL, the product image should remain consistent with the existing catalog image handling. If no image is available, retain a clear no-photo state rather than substituting an unrelated illustration.

## Approaches considered

### Reshape the existing POS components and route-scoped CSS, selected

Keep `OrderEntryWorkspace`, `MenuPicker`, and `OrderEntryCart` as the behavior owners. Change their composition and markup only where needed to achieve the reference: a POS-only header, persistent desktop order panel, search/tabs ordering, horizontal product cards, and responsive fallback. Reuse the current callbacks, helpers, guards, and dialogs.

This has the smallest behavior risk and keeps tests and future POS changes in one implementation.

### Build a parallel POS implementation, rejected

Create a new screen or route with its own cart and checkout presentation, then switch between the old and new versions. This would make visual experimentation easy but would duplicate state and payment wiring, increasing the chance that search, modifiers, pricing, order-channel rules, or cash handling diverge.

### Use CSS-only changes, rejected

Restyle the existing layout without changing component composition. This would preserve code structure but cannot reliably move order type into the header, keep the cart persistent on desktop, or add the required product-card image/add-button structure. It would not match the reference closely enough.

## Selected design

### Desktop and landscape tablet composition

Within the POS route, render a slim header with the QuickDish mark/wordmark, Point of sale label, and the existing Dine-in / Takeout control. Under it, render a two-column workspace near a 64/36 split. The left column owns menu navigation and product browsing. The right column owns the existing `OrderEntryCart` in a white Current order panel with its own line-item scrolling region.

Keep the total and primary Charge/create action in a non-scrolling footer of the order panel. The line list can grow without hiding the total or action. Existing post-create and payment controls remain reachable in the same panel or its existing dialog flow.

Use a compact order-type badge inside the order panel. Keep the table selector available when Dine-in is active, using the existing table state and guard. Do not create a second order-type source of truth.

### Menu

Place the existing search control above a horizontal category tab row. Keep All items followed by the available category labels in the existing catalog order, with the requested reference categories visible when present. Preserve category IDs, global search behavior, empty states, and result filtering.

Render products in a two-column grid of horizontal cards. The card includes a product image or no-photo state on the left and the product name, formatted price, availability state, and a separate outlined add control on the right. The add control remains at least 44 x 44 CSS pixels and calls the current product-pick path so modifier products still open the modifier dialog.

Use API-provided product images when available. Use the supplied kit images for the matching visual products through the repository's normal public-asset path, without mapping prices or cart contents in code.

### Current order panel

Retain all current cart capabilities. Each line keeps its product/modifier text, quantity stepper, line total, kitchen note, and existing accessibility labels. Align quantities and totals in stable columns and separate rows with thin neutral dividers. Keep promo code, statutory claim, menu-value explanation, and existing created/payment states available without changing their handlers.

The primary yellow action is labeled Charge for the visual match but continues to invoke the current create-order handler. The current server response remains authoritative for created totals and payment state. Do not call cash payment until the existing Take cash action is used.

### Narrow screens

At narrow widths, change the menu to one column and keep the existing compact order bar and order drawer as the order summary/checkout surface. Do not render two competing live carts. The drawer remains the path to the total and Charge action. Keep search, tabs, add buttons, steppers, order-type controls, and drawer actions touch-friendly.

Use intentional breakpoints for desktop, landscape tablet, and narrow phone widths. Preserve independent scrolling so the menu and long cart remain usable.

### Accessibility and visual states

Use semantic controls and existing accessible names where possible. Keep keyboard focus visible, preserve native radio semantics for channel selection, and provide state differences beyond color for selected, disabled, sold-out, empty, loading, and error states. Respect reduced-motion preferences if transitions are introduced. Avoid relying on hover for any action.

Use a warm off-white canvas, white cards, thin neutral borders, forest-green controls, pale-mint selection, and yellow only for the primary checkout action. Keep resting shadows restrained or absent.

## Verification

The implementation is complete only when these checks pass or are explicitly recorded as pre-existing failures:

- Focused order-entry tests continue to pass, including search, category switching, add/remove, quantity changes, order-type switching, checkout handoff, empty catalog, no results, and existing post-create flows.
- Staff-web typecheck passes.
- Staff-web build passes.
- A focused browser or visual check exercises the real UI at approximately 1536 x 1024, 1024 x 768, and 390 x 844. At the reference state, it selects Takeout and Drinks, adds the relevant products through the UI, and verifies five units and ₱455.00 without seeding a hardcoded cart.
- The visual check confirms a persistent desktop Current order panel, stable total/action visibility during a long cart, the narrow-screen drawer fallback, 44px touch targets, and no regression in order creation/cash-payment/receipt handoff.
- Existing unrelated lint failures in `FullscreenButton.tsx` and `SidebarToggle.tsx` remain separately reported if they are still present; they are outside this change.

## Builder decisions

The builder may choose the exact component boundaries, CSS selectors, breakpoint values, image fallback implementation, and test fixture setup as long as the goals, constraints, selected approach, and verification requirements above remain true. The builder should avoid modifying business or API layers and should report any requirement that cannot be met without such a change.
