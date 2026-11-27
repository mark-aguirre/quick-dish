"use client";

import { EyeOff } from "lucide-react";
import { PREVIEW_LIMIT, productCountLabel, type CategoryProductView } from "./category-view";

interface ProductPreviewListProps {
  categoryName: string;
  products: readonly CategoryProductView[];
  /** False while product data is unavailable, so the card never implies an empty category. */
  countKnown: boolean;
}

/**
 * What is inside a category, without opening another page. It stays visually quieter than the
 * category name: staff scan the names first and read the dishes second.
 */
export function ProductPreviewList({ categoryName, products, countKnown }: ProductPreviewListProps) {
  if (!countKnown) {
    return <p className="qc-preview__note">Products could not be counted right now.</p>;
  }
  if (products.length === 0) {
    return <p className="qc-preview__note">No products yet. Add one from the Menu page.</p>;
  }

  const shown = products.slice(0, PREVIEW_LIMIT);
  const remaining = products.length - shown.length;

  return (
    <>
      <ul className="qc-preview" aria-label={`Products in ${categoryName}: ${productCountLabel(products.length)}`}>
        {shown.map((product) => (
          <li className="qc-preview__row" key={product.id}>
            <span className="qc-preview__thumb" aria-hidden="true">
              {product.imageUrl ? (
                // Product photos are tenant data, so Next Image cannot know their hosts at build time.
                // eslint-disable-next-line @next/next/no-img-element
                <img src={product.imageUrl} alt="" loading="lazy" decoding="async" />
              ) : (
                <span className="qc-preview__initial">{product.name.trim().charAt(0).toLocaleUpperCase() || "Q"}</span>
              )}
            </span>
            <span className="qc-preview__name">{product.name}</span>
            {!product.available && (
              <span className="qc-preview__hidden">
                <EyeOff aria-hidden="true" />
                Hidden
              </span>
            )}
          </li>
        ))}
      </ul>
      {remaining > 0 && <p className="qc-preview__note">and {remaining} more</p>}
    </>
  );
}
