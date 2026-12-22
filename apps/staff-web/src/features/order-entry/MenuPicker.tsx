"use client";

import { Search, Store } from "lucide-react";
import { useState } from "react";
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
 * The catalog as a counter screen reads it: the categories in a sidebar card of their own and the products of the
 * chosen one as a grid of touch targets in the card beside it. A sold-out product is shown and disabled rather
 * than hidden, because a cashier being asked for it needs to see that it is the restaurant's answer and not a
 * missing button.
 *
 * A long menu stays usable: the sidebar and the grid scroll on their own, and the search looks across every
 * category.
 */
export function MenuPicker({ categories, products, categoryId, full, onCategoryChange, onPick }: Readonly<MenuPickerProps>) {
  const [query, setQuery] = useState("");
  const needle = query.trim().toLocaleLowerCase();
  const shown = needle
    ? productsInCategory(products, undefined).filter((product) => product.name.toLocaleLowerCase().includes(needle))
    : productsInCategory(products, categoryId);

  return (
    <div className="qoe-menu">
      <aside className="qoe-card qoe-categories">
        <h2 className="qoe-card__title">Categories</h2>
        <nav className="qoe-rail" aria-label="Menu categories">
          <button
            type="button"
            className="qoe-rail__item qd-focusable"
            aria-current={categoryId === undefined ? "true" : undefined}
            onClick={() => { setQuery(""); onCategoryChange(undefined); }}
          >
            All items
          </button>
          {categories.map((category) => (
            <button
              key={category.id}
              type="button"
              className="qoe-rail__item qd-focusable"
              aria-current={categoryId === category.id ? "true" : undefined}
              onClick={() => { setQuery(""); onCategoryChange(category.id); }}
            >
              {category.name}
            </button>
          ))}
        </nav>
      </aside>

      <div className="qoe-card qoe-menu__items">
      {products.length > 0 ? (
        <label className="qoe-search">
          <Search aria-hidden="true" />
          <span className="qd-sr-only">Search the menu</span>
          <input type="search" placeholder="Search all items" autoComplete="off" value={query} onChange={(event) => setQuery(event.target.value)} />
        </label>
      ) : null}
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
    </div>
  );
}
