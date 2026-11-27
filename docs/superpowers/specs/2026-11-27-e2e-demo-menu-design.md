# E2E demo menu design

## Intent
Give phone-based order-flow testing a realistic menu instead of a single product, while keeping the environment deterministic and disposable.

## Goals
- Seed eight available Filipino menu items across Mains, Noodles, Sides, and Drinks.
- Preserve Chicken Adobo, its required Steamed rice modifier, and existing acceptance-test selectors.
- Attach a distinct locally authored PNG illustration to every product.
- Seed through authenticated staff APIs so image validation, tenant ownership, storage, and catalog behavior remain exercised.
- Keep setup offline and repeatable for both E2E tenants.

## Non-goals
- Do not add production seed data or migrations.
- Do not download or embed third-party food photography.
- Do not change customer menu layout or production catalog behavior.

## Menu

| Category | Product | Price | Modifier |
|---|---|---:|---|
| Mains | Chicken Adobo | ₱250 | Required rice: Steamed rice +₱50 |
| Mains | Beef Tapa | ₱280 | Optional egg: Fried egg +₱35 |
| Mains | Pork Sisig | ₱295 | Optional heat: Mild, Spicy, Extra spicy |
| Noodles | Pancit Canton | ₱220 | Required size: Regular, Large +₱70 |
| Sides | Lumpiang Shanghai | ₱160 | None |
| Sides | Garlic Rice | ₱60 | None |
| Drinks | Calamansi Juice | ₱90 | Required size: Regular, Large +₱30 |
| Drinks | Iced Tea | ₱80 | Required size: Regular, Large +₱30 |

## Approaches
- **Authenticated E2E API seeding, selected:** exercises real product-image upload and catalog rules, remains repeatable, and leaves production untouched.
- **Direct SQL seed:** faster but bypasses image inspection, tenant ownership, object storage, and API validation.
- **Manual staff-console entry:** useful for exploratory testing but not repeatable after environment resets.

## Image design
Each item gets a distinct 640×480 PNG illustration stored under `e2e/assets/menu/`. The illustrations use simple food-card shapes and colors created locally for this repository. No external network request, attribution, or runtime image-generation dependency is required.

## Verification
- A new acceptance assertion confirms four categories, all eight names, and non-null image URLs.
- Each public image URL must return `200`, `image/png`, and non-empty bytes.
- The existing Chicken Adobo checkout and payment journey must continue passing.
