"use client";

import { formatPhp } from "../shared/format";
import { productsInCategory } from "./order-entry-view";
import type { Category, Product } from "./order-entry-view";

interface MenuPickerProps {
  categories: readonly Category[];
  products: readonly Product[];
  /** The category whose products the grid shows, or undefined for all of them. */
  categoryId: string | undefined;
  /** True once the cart is at the 50-line cap, which is the contract's own limit on one order. */
  full: boolean;
  onCategoryChange: (categoryId: string | undefined) => void;
  onPick: (product: Product) => void;
}

/**
 * The catalog as a counter screen reads it: the categories down one rail and the products of the chosen one as a
 * grid of 44px targets. A sold-out product is shown and disabled rather than hidden, because a cashier being
 * asked for it needs to see that it is the restaurant's answer and not a missing button.
 */
export function MenuPicker({ categories, products, categoryId, full, onCategoryChange, onPick }: Readonly<MenuPickerProps>) {
  const shown = productsInCategory(products, categoryId);

  return (
    <div className="qoe-menu">
      <nav className="qoe-rail" aria-label="Menu categories">
        <button
          type="button"
          className="qoe-rail__item qd-focusable"
          aria-current={categoryId === undefined ? "true" : undefined}
          onClick={() => onCategoryChange(undefined)}
        >
          All items
        </button>
        {categories.map((category) => (
          <button
            key={category.id}
            type="button"
            className="qoe-rail__item qd-focusable"
            aria-current={categoryId === category.id ? "true" : undefined}
            onClick={() => onCategoryChange(category.id)}
          >
            {category.name}
          </button>
        ))}
      </nav>

      {products.length === 0 ? (
        <div className="qst-state" data-testid="order-entry-catalog-empty">
          <h2>There is nothing on the menu yet</h2>
          <p>Add products to the menu before taking an order at the counter.</p>
        </div>
      ) : shown.length === 0 ? (
        <p className="qoe-grid__empty">No items in this category.</p>
      ) : (
        <ul className="qoe-grid" aria-label="Menu items">
          {shown.map((product) => (
            <li key={product.id}>
              <button
                type="button"
                className="qoe-product qd-focusable"
                disabled={product.soldOut || !product.available || full}
                onClick={() => onPick(product)}
              >
                <span className="qoe-product__name">{product.name}</span>
                <span className="qoe-product__price qo-money">{formatPhp(product.priceCentavos)}</span>
                {product.soldOut ? <span className="qoe-product__flag">Sold out</span> : null}
                {!product.soldOut && !product.available ? <span className="qoe-product__flag">Off the menu</span> : null}
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
