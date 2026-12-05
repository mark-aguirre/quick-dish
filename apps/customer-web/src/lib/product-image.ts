const PRODUCT_IMAGE_URL = /^\/api\/public\/v1\/tables\/([A-Za-z0-9_-]{32})\/product-images\/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

/** Accepts only QuickDish's same-origin product-image path for the current table scene. */
export function safeProductImageUrl(url: string | null | undefined, scene: string): string | null {
  if (!url) return null;
  const match = PRODUCT_IMAGE_URL.exec(url);
  return match?.[1] === scene ? url : null;
}
