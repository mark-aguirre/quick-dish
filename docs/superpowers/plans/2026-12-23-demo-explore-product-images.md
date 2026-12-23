# Explore Demo Product Image Refresh Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace the Explore Demo catalog's vector or stale product artwork with real product photographs while preserving the existing staff/customer image-ID contract.

**Architecture:** Keep the existing 16-file seed asset contract and product filename mapping. Source photographs through Google Images discovery, download them from their original pages, record provenance, then use the existing upload-then-product-update flow with `-ReplaceImages`; do not change category or frontend code.

**Tech Stack:** PowerShell demo seeder, local PNG/JPEG/WebP assets, QuickDish catalog image API, existing Vitest/Maven/Playwright checks.

**Spec:** `docs/superpowers/specs/2026-12-23-demo-explore-product-images-design.md`

## Global Constraints

- Use Google Images only to discover original source pages; do not commit Google thumbnails or use Google-hosted image URLs.
- Preserve the existing filename-to-product mapping in `scripts/seed-demo-data.ps1`.
- Keep every replacement image within the API's 5 MiB limit and in an accepted JPEG, PNG, or WebP format.
- Use the supported upload-then-update flow; do not edit `product_images`, object storage, or category records directly.
- Keep staff and customer views on the same persisted product `imageId`.
- Do not modify the E2E fixture image set.
- Run only focused verification for this low-risk asset/data change; do not run the full repository gate unless a focused check exposes a regression.

## Review Focus

- **Filename drift:** a renamed or missing asset should fail the seed rather than silently leaving a product without a photo. Verify all 16 mapped files exist before seeding.
- **Unsupported or oversized bytes:** a downloaded source may be SVG, animated, corrupt, or over 5 MiB. Verify each file decodes as an accepted raster type and is below the API limit.
- **Image-ID parity:** replacement creates new immutable IDs. Verify each product's staff image ID matches the UUID embedded in its customer menu image URL.
- **Category banner coverage:** category images are derived from the first two products, not category records. Verify those eight banner products have valid images.
- **Source provenance:** every replacement needs an original source page and reuse/license note in `SOURCES.md`, with no Google thumbnail URL.

---

### Task 1: Refresh Explore Demo photo assets and provenance

**Files:**
- Modify: `scripts/demo-assets/menu/chicken-adobo.png`
- Modify: `scripts/demo-assets/menu/beef-tapa.png`
- Modify: `scripts/demo-assets/menu/pork-sisig.png`
- Modify: `scripts/demo-assets/menu/crispy-pata.png`
- Modify: `scripts/demo-assets/menu/pancit-canton.png`
- Modify: `scripts/demo-assets/menu/pancit-bihon.png`
- Modify: `scripts/demo-assets/menu/pancit-palabok.png`
- Modify: `scripts/demo-assets/menu/lomi.png`
- Modify: `scripts/demo-assets/menu/lumpiang-shanghai.png`
- Modify: `scripts/demo-assets/menu/garlic-rice.png`
- Modify: `scripts/demo-assets/menu/steamed-rice.png`
- Modify: `scripts/demo-assets/menu/chicharon.png`
- Modify: `scripts/demo-assets/menu/calamansi-juice.png`
- Modify: `scripts/demo-assets/menu/iced-tea.png`
- Modify: `scripts/demo-assets/menu/buko-juice.png`
- Modify: `scripts/demo-assets/menu/sago-gulaman.png`
- Modify: `scripts/demo-assets/menu/SOURCES.md`

**Interfaces:**
- Consumes: The exact filename-to-product mapping already used by `scripts/seed-demo-data.ps1`.
- Produces: Sixteen local raster files that the existing seeder can upload, plus source-page and license/provenance entries for each file.

- [ ] **Step 1: Confirm the existing asset contract and product mapping**

  Read the seed mapping and current `SOURCES.md`. Keep the filenames and product assignments unchanged. The target products are Chicken Adobo, Beef Tapa, Pork Sisig, Crispy Pata, Pancit Canton, Pancit Bihon, Pancit Palabok, Lomi, Lumpiang Shanghai, Garlic Rice, Steamed Rice, Chicharon, Calamansi Juice, Iced Tea, Buko Juice, and Sago't Gulaman.

- [ ] **Step 2: Source and prepare the replacement photographs**

  Use Google Images to locate suitable real photographs, open each result's original source page, and download from that page or its first-party CDN. Crop/re-encode each image as a square PNG, JPEG, or WebP under 5 MiB, strip unnecessary metadata, and preserve the exact existing filename.

- [ ] **Step 3: Record provenance in `SOURCES.md`**

  Add or update one entry per asset with the original source page, photographer/attribution when available, and the page's reuse/license information. Do not record a `gstatic`, `encrypted-tbn`, Google Images, or other thumbnail URL as the source.

- [ ] **Step 4: Validate the local asset set**

  Run a focused file check that confirms all 16 mapped paths exist, each file is a decodable accepted raster format, and each file is smaller than 5 MiB. Confirm no file is an SVG or a Google thumbnail.

- [ ] **Step 5: Commit the asset refresh**

  ```powershell
  git add scripts/demo-assets/menu
  git commit -m "chore: refresh explore demo product photos"
  ```

  Expected: the commit contains only the 16 replacement assets and `SOURCES.md`.

---

### Task 2: Replace the Explore Demo tenant images and verify parity

**Files:**
- Use: `scripts/seed-demo-data.ps1`
- Verify: `services/api/src/test/java/ph/quickdish/api/catalog/ProductImageIT.java`
- Verify: `services/api/src/test/java/ph/quickdish/api/diningtable/PublicMenuIT.java`
- Verify: `apps/staff-web/src/features/catalog/category-view.test.ts`
- Verify: `apps/customer-web/src/features/menu/menu-model.test.ts`
- Verify: `apps/customer-web/src/app/api/public/v1/tables/[scene]/product-images/[imageId]/route.test.ts`
- Verify: `e2e/scan-order-pay-kitchen.spec.ts`

**Interfaces:**
- Consumes: The validated 16-file asset set from Task 1 and the configured private API endpoint for the Explore Demo tenant.
- Produces: Updated product image attachments in the Explore Demo tenant, with each product pointing to a distinct valid image ID and staff/customer image parity preserved.

- [ ] **Step 1: Run the guarded replacement seed**

  Use the configured private API endpoint, never the public API host. For the documented loopback Explore Demo environment, run:

  ```powershell
  ./scripts/seed-demo-data.ps1 -ApiBaseUrl http://127.0.0.1:18080 -AllowLoopbackHttp -ReplaceImages
  ```

  If the target environment is not the documented loopback environment, use its existing private API configuration without inventing credentials or changing deployment configuration. Expected: every mapped product uploads its replacement, updates to the returned image ID, and the prior image is released only after the update succeeds.

- [ ] **Step 2: Verify the seeded product image records**

  Query the staff products endpoint for the Explore Demo tenant and confirm all 16 products have a non-null image ID and image URL. Request each staff image URL and expect HTTP 200 with `image/jpeg`, `image/png`, or `image/webp`.

- [ ] **Step 3: Verify staff/customer image-ID parity**

  Query the customer table menu for the same tenant and compare each product's customer image URL UUID with the corresponding staff product `imageId`. Confirm the IDs match and category banners have valid images for Chicken Adobo/Beef Tapa, Pancit Canton/Pancit Bihon, Lumpiang Shanghai/Garlic Rice, and Calamansi Juice/Iced Tea.

- [ ] **Step 4: Run focused regression checks**

  ```powershell
  pnpm --filter @quickdish/staff-web exec vitest run src/features/catalog/category-view.test.ts
  pnpm --filter @quickdish/customer-web exec vitest run src/features/menu/menu-model.test.ts src/app/api/public/v1/tables/[scene]/product-images/[imageId]/route.test.ts
  Push-Location services/api
  ./mvnw -Dtest=ProductImageIT,PublicMenuIT test
  Pop-Location
  pnpm e2e -- e2e/scan-order-pay-kitchen.spec.ts
  ```

  Expected: all focused checks pass. If the E2E environment is unavailable, report that limitation separately after completing the API and asset checks.

- [ ] **Step 5: Commit any verification-only documentation if needed**

  Do not modify application code or test fixtures for this request. If the seeder or verification exposes a real defect outside the approved scope, stop and report it rather than adding an unapproved workaround.
