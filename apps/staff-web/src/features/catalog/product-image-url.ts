/** Same-origin authenticated URL for one uploaded product image in the staff console. */
export function staffProductImageUrl(imageId: string | null | undefined): string | undefined {
  return imageId ? `/api/catalog/product-images/${imageId}` : undefined;
}
