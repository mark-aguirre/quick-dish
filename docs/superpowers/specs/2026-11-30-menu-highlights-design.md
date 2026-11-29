# Merchant Menu Highlights Design

## Intent

Help each restaurant promote dishes that customers already choose and dishes the kitchen wants to feature today. The customer order page shows two merchant-scoped sections: **Most ordered** and **Chef recommends**.

## Goals

- Rank a restaurant's five most-ordered available products by total quantity from successfully placed orders.
- Count only `NEW`, `ACCEPTED`, `PREPARING`, `READY`, and `COMPLETED` orders; exclude `AWAITING_PAYMENT` and `PAYMENT_FAILED`.
- Never mix order data between restaurants and never expose order counts publicly.
- Let staff mark available products as today's chef recommendations while creating or editing a product.
- Expire chef recommendations automatically at midnight in `Asia/Manila`; staff must select them again for a new day.
- Keep normal category browsing, search, modifiers, cart behavior, and menu-version checkout protection unchanged.

## Non-goals

- Personalized recommendations per diner.
- Cross-restaurant, paid, sponsored, or manually reordered popularity rankings.
- Historical analytics dashboards or public sales counts.

## Constraints

- The menu contract remains scene-token scoped.
- Popularity changes must update the menu HTTP validator without increasing `menuVersion`, because ordinary orders must not invalidate active carts.
- Only available, orderable products in available categories may appear in highlights.
- Existing tenant isolation, API validation, accessibility, responsive layout, and QuickDish visual direction remain in force.

## Approaches

### Selected: server-computed product metadata

The API computes merchant-scoped popularity and returns `mostOrderedRank` plus `chefRecommended` on each public product. Staff product requests and views carry `chefRecommended`; the API stores the recommendation date. The customer app derives ordered highlight sections from the menu it already receives.

This keeps ranking and tenant rules on the server, avoids a second customer request, and exposes no sales totals.

### Rejected: separate highlight resources

Separate staff and public highlight endpoints would isolate the feature but add requests, cache coordination, and duplicate product lookup logic without a current need.

### Rejected: client-side ranking

The customer cannot safely compute popularity without receiving order totals. Exposing those totals leaks merchant sales information and makes tenant/ranking rules easier to misuse.

## Behavior

- **Most ordered:** up to five products, sorted by summed quantity descending, then most recent qualifying order descending, then product id for deterministic ties. The section is absent until at least one qualifying order exists.
- **Chef recommends:** every currently available and orderable product marked today, shown in normal menu display order. The section is absent when none are marked today.
- Highlights appear above normal category browsing and are hidden while the customer searches.
- Selecting a highlighted dish uses the existing add/options flow.
- Staff sees a checkbox labeled `Chef recommends today`; saving it records today's Manila date. An expired recommendation reads as unchecked.
- The public menu ETag includes the ordered highlight result so a new qualifying order can refresh highlights without changing the checkout `menuVersion`.

## Verification

- Integration tests prove status filtering, quantity aggregation, top-five ordering, tie-breaking, tenant isolation, unavailable-product exclusion, daily expiry, and ETag changes.
- Contract tests cover the new staff and public fields.
- Staff tests cover create/edit payloads and the recommendation control.
- Customer tests cover section visibility, ordering, search behavior, and existing add/options interactions.
