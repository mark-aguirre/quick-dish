# Customer Review and Pay Redesign Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Rebuild the customer checkout as the approved reference-led “Review and pay” screen while preserving QuickDish pricing, statutory verification, PayMongo, and recovery behavior.

**Architecture:** Keep `CheckoutSummary` as the workflow container, but move order rendering and payment totals into focused presentational components. Add optional, scene-validated image metadata to cart snapshots so checkout can reuse the same uploaded product photo shown on the menu; checkout requests continue stripping all display-only fields. Recompose promo and statutory controls as accessible disclosures and restyle the fixed customer shell without changing backend contracts.

**Tech Stack:** Next.js 16, React 19, TypeScript, CSS, Zod, Vitest, Testing Library, Playwright.

**Spec:** `docs/superpowers/specs/2026-12-05-customer-review-pay-redesign.md`

## Global Constraints

- Preserve all current checkout, quote, statutory verification, zero-pay, changed-total, retry, redirect-safety, cart-retention, and pending-verification behavior.
- Do not change backend services, OpenAPI contracts, pricing rules, promotion rules, PayMongo integration, staff pages, database schema, or infrastructure.
- Only scene-scoped same-origin product image URLs matching `/api/public/v1/tables/{scene}/product-images/{uuid}` may enter or leave cart storage.
- Never send `imageUrl`, product names, prices, discounts, totals, or other display-only fields in quote or checkout request bodies.
- Keep statutory evidence out of browser storage.
- Use the existing QuickDish tokens and Familjen Grotesk; no new logo asset, gradient, glass effect, or resting card shadow.
- Keep every interactive target at least 44px, inputs at 16px, visible focus, semantic HTML, safe-area padding, reduced-motion support, and WCAG 2.2 AA contrast.
- Keep the customer stylesheet free of `vw` units and preserve the fixed shell with a scrolling checkout body and pinned pay bar.
- Follow the user’s preferred sequence: finish all production code first, then add and run unit, integration, E2E, accessibility, and visual checks in one consolidated verification phase.

## Review Focus

- A cart restored from an older session has no `imageUrl`: checkout must render the no-photo state without discarding the cart.
- Stored or menu-provided image URLs point to another scene or origin: strip them and never issue an image request to that location.
- The quote changes while promo disclosure state changes: totals and applied-code feedback must stay consistent with the latest quote only.
- A diner starts an incomplete statutory claim and tries to pay: payment remains blocked with a clear error, while removing the claim restores ordinary payment.
- A short 320px-wide or landscape viewport contains long restaurant, dish, modifier, promotion, or table names: text wraps without covering prices, photos, or the pinned action.

---

### Task 1: Carry safe product photos into cart snapshots

**Files:**
- Create: `apps/customer-web/src/lib/product-image.ts`
- Modify: `apps/customer-web/src/features/cart/cart-reducer.ts`
- Modify: `apps/customer-web/src/features/cart/cart-storage.ts`
- Modify: `apps/customer-web/src/features/menu/menu-model.ts`
- Modify: `apps/customer-web/src/features/menu/DishRow.tsx`
- Modify: `apps/customer-web/src/features/menu/ModifierSheet.tsx`
- Modify: `apps/customer-web/src/features/menu/MenuScreen.tsx`
- Modify: `apps/customer-web/src/features/promotions/BundleBuilder.tsx`

**Interfaces:**
- Produces: `safeProductImageUrl(url: string | null | undefined, scene: string): string | null` in `src/lib/product-image.ts`.
- Produces: optional display-only `CartItem.imageUrl?: string | null`.
- Changes: `buildCartItem(product, selection, quantity, note, scene): CartItem` always derives image metadata through `safeProductImageUrl`.
- Changes: `ModifierSheetProps` and `BundleBuilderProps` receive `scene: string` so direct items and bundle items use the same validator.
- Preserves: `buildQuoteRequest` and `buildCheckoutRequest` continue projecting only request-contract fields.

- [ ] **Step 1: Add the shared image URL validator**

Create `safeProductImageUrl` with the existing exact scene-bound path rule and move callers away from the private regex in `menu-model.ts`.

- [ ] **Step 2: Extend cart display metadata without changing cart identity**

Add `imageUrl?: string | null` to `CartItem`; do not include it in `lineKey`, totals, merge behavior, or request projections.

- [ ] **Step 3: Populate image metadata for every menu add path**

Pass `scene` through `MenuScreen` to `ModifierSheet` and `BundleBuilder`; update direct, modifier, and bundle item builders to store only `safeProductImageUrl(...)` results.

- [ ] **Step 4: Make persisted carts backward-compatible and self-sanitizing**

Allow an optional nullable image field in `cartItemSchema`. After parsing, sanitize every direct and nested bundle item against the `scene` argument passed to `loadCart`; preserve older items that omit the field.

- [ ] **Step 5: Commit production changes**

```powershell
git add apps/customer-web/src/lib/product-image.ts apps/customer-web/src/features/cart apps/customer-web/src/features/menu apps/customer-web/src/features/promotions/BundleBuilder.tsx
git commit -m "feat(customer): carry product photos into checkout"
```

### Task 2: Build the reference-led checkout composition

**Files:**
- Create: `apps/customer-web/src/features/checkout/CheckoutOrderSummary.tsx`
- Create: `apps/customer-web/src/features/checkout/PaymentSummary.tsx`
- Modify: `apps/customer-web/src/features/checkout/CheckoutSummary.tsx`
- Modify: `apps/customer-web/src/features/checkout/StatutoryClaimForm.tsx`
- Modify: `apps/customer-web/src/features/promotions/PromoCodeField.tsx`
- Delete: `apps/customer-web/src/features/promotions/PromotionQuote.tsx`
- Modify: `apps/customer-web/src/components/icons.tsx`

**Interfaces:**
- Consumes: `CartItem.imageUrl?: string | null` and `safeProductImageUrl(...)` from Task 1.
- Produces: `CheckoutOrderSummary({ scene, items, bundles })` for accessible order-line cards with uploaded-image or no-photo rendering.
- Produces: `PaymentSummary({ quoteState, fallbackSubtotalCentavos, authoritativeCalculation, onRetry })` where `authoritativeCalculation` uses the existing checkout calculation shape when checkout has returned one.
- Preserves: `PromoCodeFieldProps` and `StatutoryClaimForm` value/onChange contracts so `CheckoutSummary` remains the only workflow state owner.

- [ ] **Step 1: Add the checkout icon set**

Add focused SVG components for the reference structure: back arrow, tag, identification card, information, check, lock, and forward arrow. Keep the shared icon wrapper’s hidden/focusable behavior.

- [ ] **Step 2: Extract the order summary**

Create `CheckoutOrderSummary` with an `h2` named “Order summary,” semantic list items, a safe `next/image` photo or established `DishIcon` fallback, quantity, modifiers, notes, bundle contents, and tabular line totals. Use the first valid nested item image as a bundle thumbnail without inventing a bundle image.

- [ ] **Step 3: Recompose promo entry as a disclosure**

Keep server outcome handling and apply/remove behavior, but render a 44px “Add a promo code” trigger with `aria-expanded` and `aria-controls`. Show the field, Apply action, errors, and applied-code state in the controlled region; collapsing an unused draft must not apply it.

- [ ] **Step 4: Recompose statutory details as a disclosure**

Render a compact “Senior / PWD discount” row with an Add action when `value` is `null`. Opening shows the existing mutually exclusive benefit choices and evidence fields. Once a claim exists, keep its details available and provide an explicit remove action that calls `onChange(null)`; incomplete claims continue blocking checkout.

- [ ] **Step 5: Build the unified payment summary**

Create a section headed “Payment summary” and remove the superseded `PromotionQuote` component. For a ready quote, show gross subtotal, each server-provided promotion name/amount, merchant savings, total to pay, and a positive savings confirmation only when savings exceed zero. For loading and recoverable failure, preserve stable fallback totals plus the current announcement/retry behavior. For a stale cart, retain the current danger recovery message without introducing a new payment rule. When `authoritativeCalculation` exists, use its gross, merchant discount, and payable amounts instead of advisory quote totals.

- [ ] **Step 6: Recompose `CheckoutSummary` around the new components**

Use a paper header with “Menu,” the QuickDish text wordmark, “Review and pay,” and restaurant/table/chair context. Order content as summary, promo, statutory discount, payment summary, recheck note, and existing workflow notices. Keep one derived `amountDueCentavos` shared by the payment summary and pinned bar. Preserve all current state transitions and request construction.

- [ ] **Step 7: Rebuild the pinned action bar content**

Show the total and a primary action matching the current phase: Pay amount, Submit for verification, Continue to payment, loading, or no action. Add the lock/helper line “Secure checkout via PayMongo” only for ordinary PayMongo payment; use verification-specific helper copy for statutory submission.

- [ ] **Step 8: Commit production changes**

```powershell
git add apps/customer-web/src/features/checkout apps/customer-web/src/features/promotions/PromoCodeField.tsx apps/customer-web/src/components/icons.tsx
git commit -m "feat(customer): redesign review and pay checkout"
```

### Task 3: Implement the responsive visual system

**Files:**
- Modify: `apps/customer-web/src/styles/customer.css`

**Interfaces:**
- Consumes: class names emitted by `CheckoutSummary`, `CheckoutOrderSummary`, `PaymentSummary`, `PromoCodeField`, and `StatutoryClaimForm` from Task 2.
- Preserves: `.cm-app`, `.cm-co__body`, `.cm-co__header`, `.cm-co__bar`, notice, calculation, order-status, safe-area, focus, and short-viewport contracts used elsewhere.

- [ ] **Step 1: Replace checkout header styling**

Implement the cool-paper header, green back action and wordmark, strong 21px title, and muted location line. Keep the top/header safe area and visible green focus ring.

- [ ] **Step 2: Style checkout sections as flat paper cards**

Use white surfaces, 1px `--qd-line` borders, 16px card radii, the existing spacing scale, and no resting shadows. Give order rows a fixed responsive thumbnail column and `minmax(0, 1fr)` text column.

- [ ] **Step 3: Style disclosure rows and expanded content**

Keep triggers at least 44px, use green icons and actions, animate only stateful chevron rotation, and remove that transition under `prefers-reduced-motion`.

- [ ] **Step 4: Style the payment summary and savings confirmation**

Align all amounts with tabular numerals, emphasize “Total to pay,” and use the existing success pair for the savings message. Keep warnings/errors in their existing paired tones.

- [ ] **Step 5: Style the pinned payment bar across breakpoints**

Use a two-column total/action layout where space allows, stack only when required, preserve bottom/side safe areas, and compact at `max-height: 500px` without hiding the amount or action. Keep the app capped at 560px and avoid all `vw` units.

- [ ] **Step 6: Commit production styles**

```powershell
git add apps/customer-web/src/styles/customer.css
git commit -m "style(customer): match checkout reference hierarchy"
```

### Task 4: Add consolidated regression coverage

**Files:**
- Modify: `apps/customer-web/src/features/cart/cart-reducer.test.ts`
- Modify: `apps/customer-web/src/features/menu/menu-model.test.ts`
- Modify: `apps/customer-web/src/features/checkout/CheckoutSummary.test.tsx`
- Modify: `apps/customer-web/src/features/checkout/StatutoryClaimForm.test.tsx`
- Create: `apps/customer-web/src/features/promotions/PromoCodeField.test.tsx`
- Move and modify: `apps/customer-web/src/features/promotions/PromotionQuote.test.tsx` → `apps/customer-web/src/features/checkout/PaymentSummary.test.tsx`
- Modify: `apps/customer-web/src/styles/checkout.css.test.ts`
- Modify: `e2e/merchant-promotions.spec.ts`

**Interfaces:**
- Consumes all production interfaces from Tasks 1–3.
- Produces no runtime interface.

- [ ] **Step 1: Cover cart image safety and compatibility**

Add assertions that an allowed same-scene URL survives direct and bundle storage, cross-scene and external URLs are stripped, old carts without `imageUrl` still restore exactly, and `lineKey`/merge behavior remains unchanged.

- [ ] **Step 2: Cover request privacy**

Add an item with `imageUrl` to quote and checkout tests and assert serialized request bodies contain neither `imageUrl` nor its URL while retaining ids, quantity, notes, and modifier ids.

- [ ] **Step 3: Cover the new checkout hierarchy**

Assert visible headings “Review and pay,” “Order summary,” and “Payment summary”; QuickDish and location context; safe photo/fallback output; promo and statutory controls initially compact; exact total parity between summary and pinned action; and the recheck note.

- [ ] **Step 4: Cover promo disclosure behavior**

Assert accessible `aria-expanded` state, field visibility after opening, normalized apply, applied/removal state, unavailable and better-automatic-deal messages, quote loading, quote replacement, and retry behavior.

- [ ] **Step 5: Cover statutory disclosure behavior**

Assert Add/open, mutually exclusive Senior/PWD choices, required evidence fields, incomplete-claim payment blocking, explicit removal restoring the Pay action, and the existing no-sensitive-storage guarantee.

- [ ] **Step 6: Cover payment summary states**

Assert gross subtotal, named server promotion rows, merchant savings, due total, savings confirmation only above zero, stable loading fallback, stale-cart danger recovery copy without a new payment restriction, recoverable retry, and authoritative calculation overriding an older advisory quote.

- [ ] **Step 7: Cover CSS contracts**

Extend `checkout.css.test.ts` to assert safe areas, fixed scrolling shell, `minmax(0, 1fr)` text grids, 44px disclosure/action targets, fixed thumbnail sizing, no checkout-card shadow, reduced-motion handling, short-landscape compaction, and no `vw` units.

- [ ] **Step 8: Update the promotion E2E journey**

In `e2e/merchant-promotions.spec.ts`, open the promo disclosure before entering a code, then preserve the existing assertions that the code is honored once, never advertised, never increases the total, and appears in the server-priced payment summary.

- [ ] **Step 9: Run the customer test suite**

Run:

```powershell
& 'C:\Users\maguirre\AppData\Local\node\corepack\v1\pnpm\12.21.0\pnpm-native.exe' --filter @quickdish/customer-web test
```

Expected: Vitest reports every customer-web test file and test passing. Ignore PowerShell’s `NativeCommandError` only if the Vitest summary itself reports zero failures.

- [ ] **Step 10: Commit consolidated tests**

```powershell
git add apps/customer-web/src e2e/merchant-promotions.spec.ts
git commit -m "test(customer): cover redesigned checkout"
```

### Task 5: Verify the finished customer checkout

**Files:**
- Modify only if verification exposes a defect in files already listed above.

**Interfaces:**
- Consumes the complete checkout implementation and tests.
- Produces final validation evidence only.

- [ ] **Step 1: Run static checks**

Run:

```powershell
& 'C:\Users\maguirre\AppData\Local\node\corepack\v1\pnpm\12.21.0\pnpm-native.exe' --filter @quickdish/customer-web lint
& 'C:\Users\maguirre\AppData\Local\node\corepack\v1\pnpm\12.21.0\pnpm-native.exe' --filter @quickdish/customer-web typecheck
& 'C:\Users\maguirre\AppData\Local\node\corepack\v1\pnpm\12.21.0\pnpm-native.exe' --filter @quickdish/customer-web build
```

Expected: ESLint, TypeScript, and Next.js build complete with zero errors.

- [ ] **Step 2: Run the focused promotion browser journey**

Confirm the E2E stack is healthy at `https://order.localtest.me:8443`, then run the checkout/promo scenario from `e2e/merchant-promotions.spec.ts`. Treat connection-wide failures as invalid evidence and restore the stack before rerunning.

- [ ] **Step 3: Perform the visual and accessibility finish gate**

Capture and inspect the real checkout at 320×568, 390×844, 768×1024, and a short landscape viewport. Verify keyboard order and visible focus, run axe, and inspect default, expanded promo, expanded statutory, savings, loading, error, changed-total, and pending-verification states. Confirm long names wrap and the pinned bar never covers content.

- [ ] **Step 4: Run the Impeccable detector once**

Run after all UI edits are final:

```powershell
& 'C:\Users\maguirre\.kiro\skills\impeccable\scripts\impeccable.cmd' detect --json apps/customer-web/src/features/checkout apps/customer-web/src/features/promotions/PromoCodeField.tsx apps/customer-web/src/styles/customer.css
```

Expected: no blocking detector findings. Fix true findings, rerun affected checks, and do not rerun the detector merely during concept iteration.

- [ ] **Step 5: Commit verification fixes and approved documents**

```powershell
git add docs/superpowers/specs/2026-12-05-customer-review-pay-redesign.md docs/superpowers/plans/2026-12-05-customer-review-pay-redesign.md apps/customer-web/src e2e/merchant-promotions.spec.ts
git commit -m "docs(customer): record checkout redesign"
```

If verification required code fixes, include those files in a preceding focused fix commit before the documentation commit.
