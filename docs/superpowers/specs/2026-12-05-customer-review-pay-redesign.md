# Customer Review and Pay Redesign

**Date:** 2026-12-05  
**Surface:** `apps/customer-web`, `/t/[scene]/checkout`

## Intent

Turn the existing customer checkout into the reference-led “Review and pay” screen shown by the user. A diner should scan the order, understand every discount, add optional promo or statutory details, and start PayMongo checkout with one clear action.

The redesign preserves the current checkout workflow and backend contracts. It changes presentation and local disclosure behavior, not pricing or payment authority.

## Goals

- Recreate the reference’s hierarchy: branded page header, order summary, optional discount rows, payment summary, savings feedback, and pinned total/pay action.
- Keep the restaurant, table, and chair visible near the page title.
- Show each uploaded product image in checkout when the cart has a valid scene-scoped image URL; otherwise show the established no-photo state.
- Keep promo entry and Senior/PWD details compact until the diner chooses to use them.
- Show server-quoted merchant discounts and the amount due in one payment summary.
- Preserve the existing total-change confirmation, statutory verification, hosted PayMongo redirect, pending-verification restoration, retry, error, zero-pay, and cart-retention behavior.
- Meet WCAG 2.2 AA with semantic controls, visible focus, 44px touch targets, reduced motion support, and phone-first responsive behavior.

## Non-goals

- No backend, API, pricing, promotion-rule, statutory-policy, or PayMongo changes.
- No new logo asset or imitation of the reference’s leaf mark; the screen uses the existing QuickDish text identity.
- No editable quantities or cart removal on checkout; diners return to the menu to change the order.
- No staff Orders-page changes.
- No invented promotion labels or savings. The screen shows only server-provided quote data.

## Constraints

- The server remains the source of truth for prices and discounts. Browser totals remain advisory until checkout confirms them.
- Payment success still requires verified server-side PayMongo webhooks; the browser redirect is not payment proof.
- Statutory claims remain mutually exclusive and require restaurant verification before payment.
- Full statutory evidence must not enter browser storage.
- Product image URLs must pass the existing scene-scoped allowlist. The checkout request must continue sending only product/modifier identifiers, quantities, notes, bundle references, promo code, and claim input.
- Existing carts without image metadata must continue loading.
- Preserve the fixed customer shell, independently scrolling body, safe-area padding, and the stylesheet’s no-`vw` rule.

## Approaches

### Chosen: integrated reference-led redesign

Recompose the existing behavior into the reference hierarchy, add optional image metadata to cart snapshots, and turn promo/statutory controls into accessible disclosures. This gives the requested result while retaining QuickDish’s established business rules and visual language.

### Considered: visual-only reskin

Keep the current inline promo/statutory forms and text-only order rows. This touches fewer files, but it does not reproduce the compact reference structure and leaves the checkout visually fragmented.

### Rejected: exact screenshot clone

Copy the reference’s logo treatment, shadows, typography, and static discount examples. This would conflict with QuickDish’s identity and could present unverified or fabricated savings.

## Visual direction

### Color

Use the current tokens:

- Bottle green `#0d4b3a` for navigation, brand, focus, and commitment actions.
- Bottle green deep `#083a2c` for active/hover states.
- Cool paper `#f7faf8` for the page.
- Surface white `#ffffff` for grouped checkout sections.
- Mango `#f7c948` only for order-in-progress accents, not as a general decoration.
- Mint/success pair `#e2f3e8` / `#14532d` for verified savings.
- Existing warning, danger, neutral, and disabled pairs for system states.

### Type

Keep self-hosted Familjen Grotesk. Use the existing 21px checkout headline, 18px section headings, 15–16px body/control text, and tabular money. The total receives the strongest weight, not an oversized decorative treatment.

### Layout

```text
┌────────────────────────────────────────┐
│ ← Menu                     QuickDish   │
│ Review and pay                        │
│ Restaurant · Table · Chair            │
├────────────────────────────────────────┤
│ ORDER SUMMARY                         │
│ [photo] Dish / options       ₱price   │
│         Qty n / note                   │
├────────────────────────────────────────┤
│ [tag] Add a promo code             ›  │
│       [expanded input and Apply]       │
├────────────────────────────────────────┤
│ [ID]  Senior / PWD discount     Add   │
│       [expanded claim controls]        │
├────────────────────────────────────────┤
│ PAYMENT SUMMARY                       │
│ Subtotal                    ₱gross     │
│ Promotion                  −₱saving    │
│ Total to pay                 ₱due      │
│ ✓ You’re saving ₱… on this order.     │
├────────────────────────────────────────┤
│ Prices and offers are rechecked…       │
╞════════════════════════════════════════╡
│ Total ₱due      [ Pay ₱due → ]         │
│                  Secure via PayMongo   │
└────────────────────────────────────────┘
```

The reference’s white header is adapted into a cool-paper header with green navigation and wordmark. This is a checkout-specific treatment: the commitment action still carries the bottle-green chrome role. Cards stay flat with 1px hairlines and no resting shadows, following QuickDish’s “Carinderia Ticket” design system.

At narrow widths, order rows use a fixed 88–104px image and a shrinkable text column. At short landscape heights, the header and pay bar compact while the checkout body keeps scrolling. The screen remains capped at 560px and centered on wider viewports.

## Interaction and state design

- **Promo code:** A full-width row opens the existing field. Apply, remove, loading, unavailable, and better-automatic-deal outcomes stay visible in the same section.
- **Senior/PWD discount:** “Add” opens mutually exclusive Senior Citizen/PWD choices and the existing evidence fields. Selecting a claim changes the pinned action to “Submit for verification.” Removing the claim restores normal payment.
- **Quote loading:** Keep stable subtotal/total rows and announce that deals are being checked.
- **Quote failure:** Show the current recovery message and retry action without blocking checkout unless the cart is stale.
- **Savings:** Show only positive server-quoted merchant savings. List server-provided promotion names and amounts, then show one concise savings confirmation.
- **Checkout busy:** Disable duplicate submission and announce “Starting payment…”.
- **Changed total:** Keep the explicit second confirmation before redirecting.
- **Awaiting verification:** Replace payment controls with verification status and the existing calculation breakdown.
- **Zero-pay order:** Keep the confirmed-order state and status link without opening PayMongo.
- **Empty order:** Keep the explanatory empty state and return-to-menu path.
- **Images:** Store only an optional validated same-origin image URL with a cart item. Old carts and products without images render the established no-photo icon.

## Implementation boundary

Expected changes are limited to the customer checkout/cart presentation and focused regression tests:

- Checkout summary composition and small presentational components.
- Promo and statutory disclosure presentation.
- Optional cart image metadata populated from the public menu and validated during storage restore.
- Checkout-specific styles and responsive checks.
- Component, cart-storage, and accessibility-focused tests.

No service, database, OpenAPI, staff-console, infrastructure, or deployment changes are expected.
