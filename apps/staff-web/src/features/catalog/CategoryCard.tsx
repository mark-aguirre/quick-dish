"use client";

import { ArrowRight, Ellipsis, EyeOff, Pencil } from "lucide-react";
import Link from "next/link";
import type { MouseEvent } from "react";
import { useDemoControlProps } from "../shared/demo";
import { CategoryArtwork } from "./CategoryArtwork";
import { productCountLabel, type CategoryView } from "./category-view";
import { ProductPreviewList } from "./ProductPreviewList";

interface CategoryCardProps {
  category: CategoryView;
  /** False while product data is unavailable, so no card shows a count that might be wrong. */
  countKnown: boolean;
  busy: boolean;
  /** The menu page, filtered to this category. */
  productsHref: string;
  onEdit: () => void;
  onToggleVisibility: () => void;
  onDelete: () => void;
}

/**
 * One category: what it looks like, what is in it, and the two things staff do with it daily.
 * Deleting sits in the overflow menu, never on the face of the card.
 */
export function CategoryCard({ category, countKnown, busy, productsHref, onEdit, onToggleVisibility, onDelete }: CategoryCardProps) {
  const demo = useDemoControlProps();
  const titleId = `category-${category.id}-name`;

  function closeMenu(event: MouseEvent<HTMLButtonElement>) {
    event.currentTarget.closest("details")?.removeAttribute("open");
  }

  return (
    <article
      className="qc-card"
      data-hidden={category.available ? undefined : "true"}
      aria-labelledby={titleId}
      aria-busy={busy || undefined}
    >
      <div className="qc-card__media">
        <CategoryArtwork name={category.name} palette={category.palette} products={category.products} />
        <details className="qc-card__menu">
          <summary className="qc-card__more qd-focusable" aria-label={`More actions for ${category.name}`}>
            <Ellipsis aria-hidden="true" />
          </summary>
          <div className="qc-card__menu-panel">
            <button
              type="button"
              disabled={busy}
              {...demo}
              onClick={(event) => {
                closeMenu(event);
                onToggleVisibility();
              }}
            >
              {category.available ? "Hide from guests" : "Show to guests"}
            </button>
            <button
              className="qc-card__menu-danger"
              type="button"
              disabled={busy}
              {...demo}
              onClick={(event) => {
                closeMenu(event);
                onDelete();
              }}
            >
              Delete category
            </button>
          </div>
        </details>
      </div>

      <div className="qc-card__body">
        <h3 className="qc-card__name" id={titleId}>{category.name}</h3>
        <p className="qc-card__count">
          {countKnown ? productCountLabel(category.products.length) : "Product count unavailable"}
        </p>
        <p className="qc-card__caption">{category.caption}</p>
        {!category.available && (
          <p className="qc-card__flag">
            <EyeOff aria-hidden="true" />
            Hidden from guests
          </p>
        )}
      </div>

      <div className="qc-card__preview">
        <ProductPreviewList categoryName={category.name} products={category.products} countKnown={countKnown} />
      </div>

      <div className="qc-card__footer">
        <button
          className="qc-button qc-button--mint qc-card__edit qd-focusable"
          type="button"
          disabled={busy}
          {...demo}
          onClick={onEdit}
        >
          <Pencil aria-hidden="true" />
          Edit category
        </button>
        <Link
          className="qc-card__link qd-focusable"
          href={productsHref}
          aria-label={`View products in ${category.name}`}
        >
          View products
          <ArrowRight aria-hidden="true" />
        </Link>
      </div>
    </article>
  );
}
