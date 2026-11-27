"use client";

import { Utensils } from "lucide-react";
import { useState } from "react";
import type { CategoryPalette, CategoryProductView } from "./category-view";

interface CategoryArtworkProps {
  name: string;
  palette: CategoryPalette;
  /** The dishes drawn on the banner, in menu order. Only the first two are shown. */
  products: readonly CategoryProductView[];
}

/**
 * The banner on a category card: two of its dishes on a pastel field. The drawing repeats what the
 * card already says in text, so it is one labelled image rather than a stack of described pictures.
 */
export function CategoryArtwork({ name, palette, products }: CategoryArtworkProps) {
  const [failed, setFailed] = useState<ReadonlySet<string>>(() => new Set());
  const dishes = products
    .filter((product): product is CategoryProductView & { imageUrl: string } => Boolean(product.imageUrl))
    .filter((product) => !failed.has(product.imageUrl))
    .slice(0, 2);
  const label = dishes.length > 0
    ? `${name}, illustrated with ${dishes.map((dish) => dish.name).join(" and ")}`
    : `${name}, no dish illustration yet`;

  return (
    <div className="qc-art" data-palette={palette} data-dishes={dishes.length} role="img" aria-label={label}>
      <svg className="qc-art__sparkle" viewBox="0 0 48 48" aria-hidden="true" focusable="false">
        <path d="M14 8v9M9.5 12.5h9" />
        <path d="M37 30v7M33.5 33.5h7" />
      </svg>

      {dishes.length === 0 ? (
        <span className="qc-art__blank" aria-hidden="true">
          <Utensils />
        </span>
      ) : (
        dishes.map((dish) => (
          // Product photos are tenant data, so Next Image cannot know their hosts at build time.
          // eslint-disable-next-line @next/next/no-img-element
          <img
            key={dish.id}
            className="qc-art__dish"
            src={dish.imageUrl}
            alt=""
            loading="lazy"
            decoding="async"
            onError={() => setFailed((current) => new Set(current).add(dish.imageUrl))}
          />
        ))
      )}
    </div>
  );
}
