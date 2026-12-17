"use client";

import type { components } from "@quickdish/api-client";
import { useCallback, useEffect, useState } from "react";
import { adminRequest, adminVoid } from "../shared/admin-api";
import { productPageSchema, productSchema } from "../shared/admin-schemas";
import { ProductCard } from "./ProductCard";

type Category = components["schemas"]["Category"];
type Product = components["schemas"]["Product"];

interface ProductTableProps {
  categories: Category[];
  /** The category to start filtered by: an id, or `uncategorized`. Defaults to every product. */
  initialCategoryId?: string;
  onEdit: (product: Product) => void;
  refreshKey: number;
}

const UNCATEGORIZED = "uncategorized";

function productCountLabel(count: number) {
  return `${count} ${count === 1 ? "product" : "products"}`;
}

function availabilityCountLabel(count: number, available: boolean) {
  return `${count} ${available ? "available" : "unavailable"} ${count === 1 ? "product" : "products"}`;
}

function stockCountLabel(count: number, state: string) {
  return `${count} ${count === 1 ? "product" : "products"} ${state}`;
}

function SearchIcon() {
  return (
    <svg viewBox="0 0 24 24" aria-hidden="true">
      <circle cx="11" cy="11" r="6" />
      <path d="m16 16 4 4" />
    </svg>
  );
}

function GridIcon() {
  return (
    <svg viewBox="0 0 24 24" aria-hidden="true">
      <rect x="4" y="4" width="6" height="6" rx="1" />
      <rect x="14" y="4" width="6" height="6" rx="1" />
      <rect x="4" y="14" width="6" height="6" rx="1" />
      <rect x="14" y="14" width="6" height="6" rx="1" />
    </svg>
  );
}

function ListIcon() {
  return (
    <svg viewBox="0 0 24 24" aria-hidden="true">
      <path d="M9 6h11M9 12h11M9 18h11" />
      <circle cx="5" cy="6" r="1" />
      <circle cx="5" cy="12" r="1" />
      <circle cx="5" cy="18" r="1" />
    </svg>
  );
}

function StatIcon({ kind }: { kind: "products" | "available" | "unavailable" }) {
  if (kind === "products") {
    return (
      <svg viewBox="0 0 24 24" aria-hidden="true">
        <path d="M7 3v7m3-7v7M5 6h7M8.5 10v11M16 3v18m0-18c3 2 3 6 0 8" />
      </svg>
    );
  }
  if (kind === "available") {
    return (
      <svg viewBox="0 0 24 24" aria-hidden="true">
        <circle cx="12" cy="12" r="8" />
        <path d="m8.5 12 2.2 2.2 4.8-5" />
      </svg>
    );
  }
  return (
    <svg viewBox="0 0 24 24" aria-hidden="true">
      <circle cx="12" cy="12" r="8" />
      <path d="m7 7 10 10" />
    </svg>
  );
}

function LoadingProducts() {
  return (
    <div className="qm-loading" role="status" aria-label="Loading products">
      <span className="qa-sr-only">Loading products…</span>
      <div className="qm-loading__summary" aria-hidden="true">
        {Array.from({ length: 3 }, (_, index) => <span key={index} />)}
      </div>
      <div className="qm-loading__grid" aria-hidden="true">
        {Array.from({ length: 6 }, (_, index) => <span key={index} />)}
      </div>
    </div>
  );
}

export function ProductTable({ categories = [], initialCategoryId, onEdit, refreshKey }: ProductTableProps) {
  const [items, setItems] = useState<Product[]>([]);
  const [total, setTotal] = useState(0);
  const [state, setState] = useState<"loading" | "ready" | "error">("loading");
  const [busyIds, setBusyIds] = useState<Set<string>>(() => new Set());
  const [message, setMessage] = useState("");
  const [query, setQuery] = useState("");
  const [categoryId, setCategoryId] = useState(initialCategoryId ?? "all");
  const [view, setView] = useState<"grid" | "list">("grid");

  const load = useCallback(async (signal?: AbortSignal) => {
    try {
      const page = await adminRequest("/api/catalog/products?size=100", productPageSchema, { signal });
      setItems(page.items);
      setTotal(page.totalElements);
      setState("ready");
    } catch (error) {
      if (!(error instanceof Error && error.name === "AbortError")) setState("error");
    }
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    const timer = window.setTimeout(() => void load(controller.signal), 0);
    return () => {
      window.clearTimeout(timer);
      controller.abort();
    };
  }, [load, refreshKey]);

  function setProductBusy(productId: string, busy: boolean) {
    setBusyIds((current) => {
      const next = new Set(current);
      if (busy) next.add(productId);
      else next.delete(productId);
      return next;
    });
  }

  async function toggle(product: Product) {
    setProductBusy(product.id, true);
    setMessage("");
    try {
      const saved = await adminRequest(`/api/catalog/products/${product.id}/availability`, productSchema, {
        method: "PATCH",
        body: JSON.stringify({ available: !product.available }),
      });
      setItems((all) => all.map((item) => (item.id === saved.id ? saved : item)));
    } catch {
      setMessage("We couldn't change availability.");
    } finally {
      setProductBusy(product.id, false);
    }
  }

  async function restock(product: Product, addQuantity: number) {
    setProductBusy(product.id, true);
    setMessage("");
    try {
      const saved = await adminRequest(`/api/catalog/products/${product.id}/restock`, productSchema, {
        method: "POST",
        body: JSON.stringify({ addQuantity }),
      });
      setItems((all) => all.map((item) => (item.id === saved.id ? saved : item)));
    } catch {
      setMessage("We couldn't restock the product.");
    } finally {
      setProductBusy(product.id, false);
    }
  }

  async function remove(product: Product) {
    setProductBusy(product.id, true);
    setMessage("");
    try {
      await adminVoid(`/api/catalog/products/${product.id}`, { method: "DELETE" });
      setItems((all) => all.filter((item) => item.id !== product.id));
    } catch {
      setMessage("We couldn't delete the product.");
    } finally {
      setProductBusy(product.id, false);
    }
  }

  if (state === "loading") return <LoadingProducts />;
  if (state === "error") {
    return (
      <div className="qa-state qm-state" role="alert">
        <h3>Products could not load</h3>
        <p>We couldn&apos;t load products. Check your connection and try again.</p>
        <button type="button" onClick={() => { setState("loading"); void load(); }}>
          Try again
        </button>
      </div>
    );
  }

  const availableCount = items.filter((product) => product.available).length;
  const unavailableCount = items.length - availableCount;
  // A product that has run out is counted there and not under low stock, which is what its own badge says too.
  const soldOutCount = items.filter((product) => product.soldOut).length;
  const lowStockCount = items.filter((product) => product.lowStock && !product.soldOut).length;
  const normalizedQuery = query.trim().toLocaleLowerCase();
  const categoryNames = new Map(categories.map((category) => [category.id, category.name]));
  // A product whose category is gone would otherwise be unreachable from any filter.
  const hasUncategorized = items.some((product) => !categoryNames.has(product.categoryId));
  const filteredItems = items.filter((product) => {
    const matchesCategory = categoryId === "all"
      || (categoryId === UNCATEGORIZED ? !categoryNames.has(product.categoryId) : product.categoryId === categoryId);
    const matchesQuery = !normalizedQuery || product.name.toLocaleLowerCase().includes(normalizedQuery);
    return matchesCategory && matchesQuery;
  });
  const filtersActive = Boolean(normalizedQuery) || categoryId !== "all";

  function clearFilters() {
    setQuery("");
    setCategoryId("all");
  }

  return (
    <section className="qm-catalog" aria-labelledby="products-heading">
      <h2 id="products-heading" className="qa-sr-only">Products</h2>

      <section className="qm-summary" aria-label="Menu summary">
        <div className="qm-stat qm-stat--products" aria-label={productCountLabel(items.length)}>
          <span className="qm-stat__icon"><StatIcon kind="products" /></span>
          <strong>{items.length}</strong>
          <span>Products</span>
        </div>
        <div className="qm-stat qm-stat--available" aria-label={availabilityCountLabel(availableCount, true)}>
          <span className="qm-stat__icon"><StatIcon kind="available" /></span>
          <strong>{availableCount}</strong>
          <span>Available</span>
        </div>
        <div className="qm-stat qm-stat--unavailable" aria-label={availabilityCountLabel(unavailableCount, false)}>
          <span className="qm-stat__icon"><StatIcon kind="unavailable" /></span>
          <strong>{unavailableCount}</strong>
          <span>Unavailable</span>
        </div>
        {lowStockCount > 0 && (
          <div className="qm-stat qm-stat--low-stock" aria-label={stockCountLabel(lowStockCount, "low on stock")}>
            <span className="qm-stat__icon"><StatIcon kind="unavailable" /></span>
            <strong>{lowStockCount}</strong>
            <span>Low stock</span>
          </div>
        )}
        {soldOutCount > 0 && (
          <div className="qm-stat qm-stat--sold-out" aria-label={stockCountLabel(soldOutCount, "sold out")}>
            <span className="qm-stat__icon"><StatIcon kind="unavailable" /></span>
            <strong>{soldOutCount}</strong>
            <span>Sold out</span>
          </div>
        )}
      </section>

      {total > items.length && (
        <p className="qm-notice qm-notice--muted" role="status">
          Showing the first {items.length} of {total} products, so some products are not listed here.
        </p>
      )}

      {items.length > 0 && (
        <div className="qm-controls">
          <div className="qm-search-row">
            <label className="qm-search">
              <span className="qa-sr-only">Search products</span>
              <SearchIcon />
              <input
                type="search"
                value={query}
                placeholder="Search food or drinks…"
                onChange={(event) => setQuery(event.target.value)}
              />
            </label>
            <div className="qm-view-toggle" role="group" aria-label="Product view">
              <button type="button" aria-label="Grid view" aria-pressed={view === "grid"} onClick={() => setView("grid")}>
                <GridIcon />
              </button>
              <button type="button" aria-label="List view" aria-pressed={view === "list"} onClick={() => setView("list")}>
                <ListIcon />
              </button>
            </div>
          </div>
          <div className="qm-categories" role="group" aria-label="Filter by category">
            <button type="button" aria-pressed={categoryId === "all"} onClick={() => setCategoryId("all")}>All items</button>
            {categories.map((category) => (
              <button
                key={category.id}
                type="button"
                aria-pressed={categoryId === category.id}
                onClick={() => setCategoryId(category.id)}
              >
                {category.name}
              </button>
            ))}
            {(hasUncategorized || categoryId === UNCATEGORIZED) && (
              <button
                type="button"
                aria-pressed={categoryId === UNCATEGORIZED}
                onClick={() => setCategoryId(UNCATEGORIZED)}
              >
                Uncategorized
              </button>
            )}
          </div>
        </div>
      )}

      {message && <p className="qm-message" role="alert">{message}</p>}

      {items.length === 0 ? (
        <div className="qm-empty">
          <span className="qm-empty__mark" aria-hidden="true"><StatIcon kind="products" /></span>
          <h3>No products yet</h3>
          <p>Add the first product to start building your menu.</p>
        </div>
      ) : filteredItems.length === 0 ? (
        <div className="qm-empty qm-empty--filtered">
          <span className="qm-empty__mark" aria-hidden="true"><SearchIcon /></span>
          <h3>No matching products</h3>
          <p>Try another name or clear the current category.</p>
          <button type="button" onClick={clearFilters} disabled={!filtersActive}>Clear filters</button>
        </div>
      ) : (
        <div className={`qm-grid qm-grid--${view}`}>
          {filteredItems.map((product) => (
            <ProductCard
              key={product.id}
              product={product}
              categoryName={categoryNames.get(product.categoryId) ?? "Uncategorized"}
              busy={busyIds.has(product.id)}
              onEdit={() => onEdit(product)}
              onToggle={() => void toggle(product)}
              onDelete={() => void remove(product)}
              onRestock={(addQuantity) => void restock(product, addQuantity)}
            />
          ))}
        </div>
      )}

      {items.length > 0 && (
        <p className="qm-guidance">
          <span aria-hidden="true"><StatIcon kind="available" /></span>
          Need to hide an item? Change its availability to remove it from customer ordering.
        </p>
      )}
    </section>
  );
}
