# QuickDish Staff Menu Dashboard Design

## Intent

Turn the staff Menu screen into a fast, visual catalog workspace inspired by the supplied reference. Restaurant administrators should be able to scan menu health, find a product, change availability, and open editing without reading a dense table.

The screen stays inside QuickDish's established "Carinderia Ticket" design system. The reference supplies composition and density, not copied branding or fabricated product data.

## Goals

- Replace the product table with a responsive product-card workspace.
- Show totals for all products, available products, and unavailable products from the loaded catalog.
- Add client-side product search and category filters.
- Display each uploaded product image, with a branded fallback when an image is absent or fails to load.
- Keep add, edit, delete, image upload, modifier editing, and availability behavior intact.
- Refresh the shared staff shell with a mint paper sidebar, mango current-page treatment, recognizable icons, and a compact QuickDish staff lockup.
- Meet WCAG 2.2 AA, including keyboard access, visible focus, 44px targets, semantic status text, and responsive layouts.

## Non-goals

- No backend, schema, API, authentication, or permission changes.
- No fabricated restaurant-open status, notification counts, product counts, claims, or menu artwork.
- No generated illustrated food library. Uploaded restaurant photos remain the source of truth.
- No redesign of Orders, Payments, Tables, Categories, or Kitchen content in this change. The shared shell treatment will appear around those pages.
- No new dependency or icon package.

## Constraints

- Preserve the existing QuickDish palette, Familjen Grotesk typography, flat paper surfaces, hairline borders, and no resting card shadows.
- Use `Product.imageUrl` for imagery and keep all prices formatted in PHP.
- Preserve existing request paths and mutation behavior.
- Keep existing unrelated working-tree changes intact, especially the QR and live-status rules already present in `apps/staff-web/src/styles/staff.css`.
- The desktop card grid must collapse cleanly through tablet and phone widths without horizontal page scrolling.
- Search and filters are local to the already-loaded product page; they do not imply server-side search.

## Approaches

### Keep the current table and only restyle it

Lowest implementation risk, but it misses the reference's visual scanning model and does not make photos or availability prominent. Rejected because it would look polished without changing the core experience the user asked for.

### Build a reference-led menu dashboard inside the existing design system

Use computed summary tiles, search, category chips, responsive product cards, visible availability controls, and an editor dialog. Refresh only the shared shell chrome needed to establish the reference's composition. This is the chosen approach because it delivers the requested screen while preserving product truth and existing APIs.

### Redesign the entire staff console at once

Would create stronger cross-page consistency, but expands scope into several independent workflows and increases regression risk. Deferred. Other staff pages keep their current content and inherit only the refreshed shell.

## Screen Design

### Desktop

```text
┌──────────── mint staff sidebar ────────────┬──────────────── menu workspace ────────────────┐
│ QuickDish                                  │ Your menu                         Add product   │
│ Staff console                             │ Good food, ready to serve.                     │
│                                           │ [products] [available] [unavailable]           │
│ [Menu]                                    │ [Search products.............................] │
│  Categories                               │ [All items] [Mains] [Sides] ...                │
│  Tables & QR                              │ ┌ product ┐ ┌ product ┐ ┌ product ┐            │
│  Orders                                   │ │ photo   │ │ photo   │ │ photo   │            │
│  Payments                                 │ │ details │ │ details │ │ details │            │
│  Kitchen                                  │ └─────────┘ └─────────┘ └─────────┘            │
│                                           │ Availability guidance                          │
│ account                                   │                                                 │
└───────────────────────────────────────────┴─────────────────────────────────────────────────┘
```

- The page title and Add product action form one clear header.
- Summary tiles are compact and factual, with color used only for state.
- Search precedes category chips because name lookup is the broadest filter.
- Product cards prioritize image, name, PHP price, category, and availability.
- Edit is the primary card action. Delete remains available as a clearly named destructive action.
- Add and edit use the existing accessible dialog pattern so the grid remains stable.

### Responsive behavior

- At desktop widths, the shell uses a fixed-width sidebar and a fluid card grid.
- At tablet widths, the shared shell retains its existing top-bar and horizontal-navigation behavior; cards use two columns when space permits.
- At phone widths, cards become one column, page actions stack, filters remain horizontally scrollable when needed, and every control stays at least 44px.
- Long names and categories wrap without expanding the viewport.

## States

- Loading: summary and card skeletons communicate pending catalog data.
- Load error: an alert explains that products could not load and offers Try again.
- No catalog products: a directional empty state offers Add product when categories exist.
- No search or category matches: show a filter-specific empty state and a Clear filters action without hiding the catalog itself.
- Mutation error: preserve the current inline alert copy and the loaded list.
- Busy availability or deletion: disable only the affected product controls.
- Missing or broken image: show the same branded food-photo fallback with the product's initial.

## Accessibility

- Keep one `h1` named “Your menu” and a logical heading hierarchy.
- Search has a persistent accessible label, even when visually compact.
- Category filters expose pressed state.
- Availability controls expose the exact action and visible current state.
- Product images use the product name in alt text; decorative fallback marks are hidden.
- Icon-only controls have accessible names and visible focus.
- The dialog traps focus, closes with Escape, and restores focus through `AccessibleDialog`.
- State is never conveyed by color alone.

## Verification

- Component tests cover computed totals, search, category filtering, empty filtered results, image rendering, availability updates, deletion, and editor behavior.
- Existing AppShell and protected-route tests remain green.
- Staff app lint, typecheck, and test commands pass.
- The built page is inspected at 320px, 768px, 1024px, and 1440px.
- The Impeccable detector runs once against all changed UI targets after implementation.
