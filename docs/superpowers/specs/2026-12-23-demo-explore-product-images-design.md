# Explore Demo Product Image Refresh

## Intent
Replace the Explore Demo catalog's vector or stale product artwork with real product photographs so Menu cards and category banners show recognizable food. Staff and customer views must continue to show the same persisted product image.

## Scope
- Refresh the 16 local image assets used by `scripts/seed-demo-data.ps1` for the Explore Demo catalog.
- Use Google Images only to discover source pages. Download each image from its original source, retain source and license notes in `scripts/demo-assets/menu/SOURCES.md`, and re-encode supported local image files under the existing size limit.
- Preserve the existing filename-to-product mapping and category/product definitions.
- Run the guarded seed replacement with `-ReplaceImages`, which uploads each asset and updates its product image ID through the supported API flow.

## Non-goals
- No category image records or frontend rendering changes.
- No Google thumbnail URLs, hotlinking, direct object-store edits, or database edits.
- No changes to the E2E fixture image set.

## Approaches
1. Replace the Explore Demo seed assets and run the guarded replacement. **Chosen:** updates the visible demo tenant and future resets while preserving image parity.
2. Replace only E2E fixtures. Rejected because it would not change Explore Demo.
3. Add frontend fallback artwork. Rejected because it would bypass persisted product images and could diverge between staff and customer views.

## Constraints and verification
- Each product keeps a distinct uploaded image ID; image replacement is upload-then-update.
- Verify the seed command completes, every Explore Demo product has a valid image, staff and customer responses refer to the same image IDs, and image URLs return HTTP 200 with an accepted image content type.
- Run focused catalog/public-menu checks and the relevant E2E flow when the target environment is available.
