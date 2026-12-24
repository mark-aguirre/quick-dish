"use client";

import { Store, X } from "lucide-react";
import { useState } from "react";
import { staffProductImageUrl } from "../catalog/product-image-url";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { formatPhp } from "../shared/format";
import { productsInCategory } from "./order-entry-view";
import type { Category, Product } from "./order-entry-view";

/** How many categories the strip shows before the rest go behind "More". A fixed count, so it never reflows. */
const STRIP_LIMIT = 8;

interface MenuPickerProps {
  categories: readonly Category[];
  products: readonly Product[];
  /** The category whose products the grid shows, or undefined for all of them. */
  categoryId: string | undefined;
  /** True once the cart is at the 50-line cap, which is the contract's own limit on one order. */
  full: boolean;
  /** The cashier's search over the whole menu, owned by the workspace because the top bar holds the input. */
  query: string;
  /** How many of each product the cart already holds, so a tile can say so. */
  quantityByProduct: ReadonlyMap<string, number>;
  onCategoryChange: (categoryId: string | undefined) => void;
  onQueryChange: (query: string) => void;
  onPick: (product: Product) => void;
}

/** One product as a touch tile: its photo, its name, its price, and what the order already holds of it. */
function ProductTile({ product, count, full, onPick }: Readonly<{ product: Product; count: number; full: boolean; onPick: (product: Product) => void }>) {
  const [failedImageUrls, setFailedImageUrls] = useState<ReadonlySet<string>>(() => new Set());
  const uploadedImageUrl = staffProductImageUrl(product.imageId);
  const imageUrl = uploadedImageUrl && !failedImageUrls.has(uploadedImageUrl) ? uploadedImageUrl : undefined;

  return (
    <button
      type="button"
      className="qoe-product qd-focusable"
      disabled={product.soldOut || !product.available || full}
      onClick={() => onPick(product)}
    >
      <span className="qoe-product__media">
        {imageUrl ? (
          // Product image hosts are tenant data, so Next Image cannot know their domains at build time.
          // eslint-disable-next-line @next/next/no-img-element
          <img
            className="qoe-product__image"
            src={imageUrl}
            alt=""
            loading="lazy"
            decoding="async"
            onError={() => setFailedImageUrls((current) => new Set(current).add(imageUrl))}
          />
        ) : (
          <span className="qoe-product__nophoto">No photo</span>
        )}
        {count > 0 ? (
          <>
            <span className="qoe-product__badge" aria-hidden="true">{count}</span>
            <span className="qd-sr-only">{count} on this order</span>
          </>
        ) : null}
      </span>
      <span className="qoe-product__name">{product.name}</span>
      <span className="qoe-product__price qo-money">{formatPhp(product.priceCentavos)}</span>
      {product.soldOut ? <span className="qoe-product__flag">Sold out</span> : null}
      {!product.soldOut && !product.available ? <span className="qoe-product__flag">Off the menu</span> : null}
    </button>
  );
}

/**
 * The menu as a counter screen reads it: the categories as one strip of chips across the top of the workspace and
 * the products of the chosen one as a grid of touch tiles below. A sold-out product is shown and disabled rather
 * than hidden, because a cashier being asked for it needs to see that it is the restaurant's answer and not a
 * missing button.
 *
 * A long menu stays usable: the strip and the grid scroll on their own, a floor's worth of categories past the
 * eighth goes behind "More", and the search in the top bar looks across every category.
 */
export function MenuPicker({
  categories,
  products,
  categoryId,
  full,
  query,
  quantityByProduct,
  onCategoryChange,
  onQueryChange,
  onPick,
}: Readonly<MenuPickerProps>) {
  const [moreOpen, setMoreOpen] = useState(false);
  const needle = query.trim().toLocaleLowerCase();
  const shown = needle
    ? productsInCategory(products, undefined).filter((product) => product.name.toLocaleLowerCase().includes(needle))
    : productsInCategory(products, categoryId);
  const overflowing = categories.length > STRIP_LIMIT;
  const onStrip = overflowing ? categories.slice(0, STRIP_LIMIT) : categories;

  function choose(next: string | undefined) {
    onQueryChange("");
    onCategoryChange(next);
    setMoreOpen(false);
  }

  return (
    <section className="qoe-work" aria-labelledby="order-entry-menu-title">
      <h2 id="order-entry-menu-title" className="qd-sr-only">Menu</h2>
      <nav className="qoe-strip" aria-label="Menu categories">
        <button
          type="button"
          className="qoe-chip qd-focusable"
          aria-current={categoryId === undefined ? "true" : undefined}
          onClick={() => choose(undefined)}
        >
          All items
        </button>
        {onStrip.map((category) => (
          <button
            key={category.id}
            type="button"
            className="qoe-chip qd-focusable"
            aria-current={categoryId === category.id ? "true" : undefined}
            onClick={() => choose(category.id)}
          >
            {category.name}
          </button>
        ))}
        {overflowing ? (
          <button type="button" className="qoe-chip qd-focusable" aria-haspopup="dialog" onClick={() => setMoreOpen(true)}>
            More
          </button>
        ) : null}
      </nav>

      {products.length === 0 ? (
        <div className="qoe-empty" data-testid="order-entry-catalog-empty">
          <span className="qoe-empty__icon">
            <Store size={34} strokeWidth={1.8} aria-hidden="true" focusable="false" />
          </span>
          <h2>There is nothing on the menu yet</h2>
          <p>Add products to the menu before taking an order at the counter.</p>
        </div>
      ) : shown.length === 0 ? (
        <p className="qoe-grid__empty">{needle ? "No items match that search." : "No items in this category."}</p>
      ) : (
        <ul className="qoe-grid" aria-label="Menu items">
          {shown.map((product) => (
            <li key={product.id}>
              <ProductTile product={product} count={quantityByProduct.get(product.id) ?? 0} full={full} onPick={onPick} />
            </li>
          ))}
        </ul>
      )}

      {moreOpen ? (
        <AccessibleDialog className="qoe-more-dialog" labelledBy="order-entry-more-title" onClose={() => setMoreOpen(false)}>
          <header className="qoe-dialog__header">
            <h2 id="order-entry-more-title">All categories</h2>
            <button className="qoe-dialog__close qd-focusable" type="button" aria-label="Close" onClick={() => setMoreOpen(false)}>
              <X aria-hidden="true" focusable="false" />
            </button>
          </header>
          <ul className="qoe-more__list" aria-label="Every menu category">
            <li>
              <button type="button" className="qoe-chip qd-focusable" aria-current={categoryId === undefined ? "true" : undefined} onClick={() => choose(undefined)}>All items</button>
            </li>
            {categories.map((category) => (
              <li key={category.id}>
                <button type="button" className="qoe-chip qd-focusable" aria-current={categoryId === category.id ? "true" : undefined} onClick={() => choose(category.id)}>{category.name}</button>
              </li>
            ))}
          </ul>
        </AccessibleDialog>
      ) : null}
    </section>
  );
}
