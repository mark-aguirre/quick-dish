"use client";

import type { components } from "@quickdish/api-client";
import {
  ArrowUpDown,
  Bell,
  CircleOff,
  LayoutGrid,
  Lightbulb,
  Plus,
  RotateCcw,
  Search,
  Utensils,
  X,
} from "lucide-react";
import Link from "next/link";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { kitchenBoardSchema, kitchenStationListSchema } from "../kitchen/kitchen-schema";
import type { KitchenStation } from "../kitchen/kitchen-schema";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { AdminApiError, DEMO_READ_ONLY_MESSAGE, adminRequest, adminVoid, isDemoReadOnly } from "../shared/admin-api";
import { categoryPageSchema, categorySchema, productPageSchema } from "../shared/admin-schemas";
import { useDemoControlProps } from "../shared/demo";
import { CategoryCard } from "./CategoryCard";
import { CategoryFormDialog } from "./CategoryFormDialog";
import { CategoryOrderPanel } from "./CategoryOrderPanel";
import { ReorderCategoriesDialog } from "./ReorderCategoriesDialog";
import {
  categoryCountLabel,
  filterCategories,
  nextPosition,
  orderChanges,
  productCountLabel,
  ReorderPartialError,
  summarizeCategories,
  toCategoryViews,
  type CategoryView,
} from "./category-view";

type Category = components["schemas"]["Category"];
type Product = components["schemas"]["Product"];
type Notice = { tone: "status" | "alert"; text: string };

/** The menu page, filtered to one category. */
function productsHref(categoryId: string) {
  return `/menu?category=${encodeURIComponent(categoryId)}`;
}

function LoadingCategories() {
  return (
    <div className="qc-loading" role="status">
      <span className="qa-sr-only">Loading categories…</span>
      <div className="qc-loading__chips" aria-hidden="true">
        {Array.from({ length: 3 }, (_, index) => <span key={index} />)}
      </div>
      <div className="qc-loading__grid" aria-hidden="true">
        {Array.from({ length: 3 }, (_, index) => <span key={index} />)}
      </div>
    </div>
  );
}

/**
 * The Categories workspace: every menu section, what is inside it, and the order guests meet them in.
 * Products are never written from this page. A category can only be deleted once it is empty, which is
 * the API's rule, so deleting a category can never take products with it.
 */
export function CategoriesWorkspace() {
  const demo = useDemoControlProps();
  const [categories, setCategories] = useState<Category[]>([]);
  const [products, setProducts] = useState<Product[]>([]);
  const [productsKnown, setProductsKnown] = useState(true);
  const [productTotal, setProductTotal] = useState(0);
  const [listState, setListState] = useState<"loading" | "ready" | "error">("loading");
  const [openOrders, setOpenOrders] = useState(0);
  const [stations, setStations] = useState<readonly KitchenStation[]>([]);
  const [stationsUnavailable, setStationsUnavailable] = useState(false);
  const [query, setQuery] = useState("");
  const [editing, setEditing] = useState<{ category?: Category }>();
  const [deletingId, setDeletingId] = useState<string>();
  const [deleteState, setDeleteState] = useState<"idle" | "pending" | "blocked" | "error">("idle");
  const [reordering, setReordering] = useState(false);
  const [busyId, setBusyId] = useState<string>();
  const [notice, setNotice] = useState<Notice>();
  /** Bumped on every category write, so a load that started before one cannot paint over it. */
  const writes = useRef(0);

  const load = useCallback(async function load(signal?: AbortSignal): Promise<void> {
    const startedAt = writes.current;
    const [categoryPage, productPage, board, stationList] = await Promise.allSettled([
      adminRequest("/api/catalog/categories?size=100", categoryPageSchema, { signal }),
      adminRequest("/api/catalog/products?size=100", productPageSchema, { signal }),
      adminRequest("/api/kitchen/orders", kitchenBoardSchema, { signal }),
      adminRequest("/api/kitchen/stations", kitchenStationListSchema, { signal }),
    ]);
    if (signal?.aborted) return;
    // A write landed while this load was in flight, so its category list is older than the screen: read again.
    if (writes.current !== startedAt) return load(signal);

    if (board.status === "fulfilled") setOpenOrders(board.value.orders.length);
    // A station list that cannot be read never blocks renaming a category; the picker says so instead.
    if (stationList.status === "fulfilled") {
      setStations(stationList.value.stations);
      setStationsUnavailable(false);
    } else {
      setStationsUnavailable(true);
    }
    if (productPage.status === "fulfilled") {
      setProducts(productPage.value.items);
      setProductTotal(productPage.value.totalElements);
      setProductsKnown(true);
    } else {
      setProductsKnown(false);
    }
    if (categoryPage.status === "fulfilled") {
      setCategories(categoryPage.value.items);
      setListState("ready");
    } else {
      setListState("error");
    }
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    const timer = window.setTimeout(() => void load(controller.signal), 0);
    return () => {
      window.clearTimeout(timer);
      controller.abort();
    };
  }, [load]);

  const views = useMemo(() => toCategoryViews(categories, products), [categories, products]);
  const summary = useMemo(() => summarizeCategories(categories, products), [categories, products]);
  const visible = useMemo(() => filterCategories(views, query), [views, query]);
  const deleting = views.find((view) => view.id === deletingId);
  const searching = query.trim().length > 0;
  const partialProducts = productsKnown && productTotal > products.length;

  // Guests can order when a visible category holds something a kitchen can make.
  const menuLive = productsKnown
    ? views.some((view) => view.available && view.products.some((product) => product.available))
    : views.some((view) => view.available);

  function applySaved(saved: Category, created: boolean) {
    writes.current++;
    setCategories((all) => (all.some(({ id }) => id === saved.id) ? all.map((item) => (item.id === saved.id ? saved : item)) : [...all, saved]));
    setEditing(undefined);
    setNotice({ tone: "status", text: created ? `Category saved. ${saved.name} is on your menu.` : "Category saved" });
  }

  async function toggleVisibility(view: CategoryView) {
    setNotice(undefined);
    setBusyId(view.id);
    try {
      const saved = await adminRequest(`/api/catalog/categories/${view.id}`, categorySchema, {
        method: "PUT",
        // updateCategory replaces the whole document, so the current station travels with every write.
        body: JSON.stringify({
          name: view.name,
          position: view.position,
          available: !view.available,
          stationId: view.stationId,
        }),
      });
      writes.current++;
      setCategories((all) => all.map((item) => (item.id === saved.id ? saved : item)));
      setNotice({
        tone: "status",
        text: `${saved.name} is now ${saved.available ? "visible to guests" : "hidden from guests"}. Its products are unchanged.`,
      });
    } catch (error) {
      setNotice({ tone: "alert", text: isDemoReadOnly(error) ? DEMO_READ_ONLY_MESSAGE : "We couldn't change that category's visibility. Try again." });
    } finally {
      setBusyId(undefined);
    }
  }

  async function remove(view: CategoryView) {
    if (deleteState === "pending") return;
    setDeleteState("pending");
    setBusyId(view.id);
    try {
      await adminVoid(`/api/catalog/categories/${view.id}`, { method: "DELETE" });
      writes.current++;
      setCategories((all) => all.filter(({ id }) => id !== view.id));
      setDeletingId(undefined);
      setDeleteState("idle");
      setNotice({ tone: "status", text: `${view.name} is deleted. No products were deleted.` });
    } catch (problem) {
      // A 409 means products arrived in the category since this page loaded: show the truth again.
      const blocked = problem instanceof AdminApiError && problem.status === 409;
      setDeleteState(blocked ? "blocked" : "error");
      if (blocked) void load();
    } finally {
      setBusyId(undefined);
    }
  }

  /**
   * Writes the drafted order as positions 1, 2, 3…, one category at a time. This is intentionally
   * non-atomic: there is no bulk reorder endpoint, so each category is a separate PUT and each bumps
   * the menu version. A failure part-way leaves a mix of the old and new order. That is recoverable —
   * the catch reloads the true order from the server — but the caller must be told whether anything was
   * written (ReorderPartialError) so it does not claim the menu is untouched.
   */
  async function saveOrder(ordered: readonly CategoryView[]) {
    const changes = orderChanges(ordered);
    if (changes.length === 0) {
      setReordering(false);
      setNotice({ tone: "status", text: "Menu order unchanged." });
      return;
    }
    const saved: Category[] = [];
    try {
      for (const change of changes) {
        saved.push(await adminRequest(`/api/catalog/categories/${change.id}`, categorySchema, {
          method: "PUT",
          body: JSON.stringify(change.body),
        }));
      }
    } catch (problem) {
      // A partial write already changed the menu, so reload the true order and tell the caller.
      if (saved.length > 0) {
        void load();
        throw new ReorderPartialError(problem);
      }
      throw problem;
    }
    writes.current++;
    setCategories((all) => all.map((item) => saved.find(({ id }) => id === item.id) ?? item));
    setReordering(false);
    setNotice({ tone: "status", text: "Menu order updated" });
  }

  return (
    <section className="qc-workspace" aria-labelledby="categories-heading">
      <header className="qc-header">
        <div className="qc-header__titles">
          <h1 id="categories-heading" className="qd-title-accent">Your categories</h1>
          <p>A little order for your delicious menu.</p>
        </div>
        <div className="qc-header__actions">
          <p className="qc-open" data-open={menuLive ? "true" : "false"}>
            <span className="qc-open__dot" aria-hidden="true" />
            {menuLive ? "Menu ready" : "Menu not ready"}
          </p>
          <Link
            className="qc-bell qd-focusable"
            href="/orders"
            aria-label={`Orders: ${openOrders} in progress. Open the orders screen.`}
          >
            <Bell aria-hidden="true" />
            {openOrders > 0 && <span className="qc-bell__dot" aria-hidden="true" />}
          </Link>
          <button
            className="qc-button qc-button--primary qd-focusable"
            type="button"
            {...demo}
            onClick={() => {
              setNotice(undefined);
              setEditing({});
            }}
          >
            <Plus aria-hidden="true" />
            Add category
          </button>
        </div>
      </header>

      {listState === "loading" && <LoadingCategories />}

      {listState === "error" && (
        <div className="qc-state" role="alert">
          <h2>Categories could not load</h2>
          <p>We couldn&apos;t load your categories, so none are shown. Check your connection and try again.</p>
          <button
            className="qc-button qc-button--primary qd-focusable"
            type="button"
            onClick={() => {
              setListState("loading");
              void load();
            }}
          >
            <RotateCcw aria-hidden="true" />
            Try again
          </button>
        </div>
      )}

      {listState === "ready" && (
        <>
          <div className="qc-summary" aria-label="Category summary">
            <p className="qc-stat qc-stat--categories">
              <span className="qc-stat__icon" aria-hidden="true"><LayoutGrid /></span>
              <strong>{summary.categories}</strong>
              <span>{summary.categories === 1 ? "category" : "categories"}</span>
            </p>
            <p
              className="qc-stat qc-stat--products"
              aria-label={productsKnown ? productCountLabel(summary.products) : "Product count unavailable"}
            >
              <span className="qc-stat__icon" aria-hidden="true"><Utensils /></span>
              <strong>{productsKnown ? summary.products : "—"}</strong>
              <span>products</span>
            </p>
            {productsKnown && summary.uncategorized > 0 ? (
              <Link className="qc-stat qc-stat--attention qd-focusable" href={productsHref("uncategorized")}>
                <span className="qc-stat__icon" aria-hidden="true"><CircleOff /></span>
                <strong>{summary.uncategorized}</strong>
                <span>uncategorized — review</span>
              </Link>
            ) : (
              <p className="qc-stat qc-stat--quiet">
                <span className="qc-stat__icon" aria-hidden="true"><CircleOff /></span>
                <strong>{productsKnown ? 0 : "—"}</strong>
                <span>uncategorized</span>
              </p>
            )}
          </div>

          {!productsKnown && (
            <p className="qc-notice qc-notice--muted">
              Products are unavailable right now, so this page shows categories without their contents.
            </p>
          )}
          {partialProducts && (
            <p className="qc-notice qc-notice--muted">
              Showing the first {products.length} of {productTotal} products, so a long category may preview fewer dishes.
            </p>
          )}

          {categories.length > 0 && (
            <div className="qc-controls">
              <label className="qc-search">
                <span className="qa-sr-only">Search categories</span>
                <Search aria-hidden="true" />
                <input
                  type="search"
                  value={query}
                  placeholder="Search categories..."
                  onChange={(event) => setQuery(event.target.value)}
                />
                {searching && (
                  <button
                    className="qc-search__clear qd-focusable"
                    type="button"
                    aria-label="Clear search"
                    onClick={() => setQuery("")}
                  >
                    <X aria-hidden="true" />
                  </button>
                )}
              </label>
              <button
                className="qc-button qc-button--outline qd-focusable"
                type="button"
                disabled={views.length < 2}
                {...demo}
                onClick={() => {
                  setNotice(undefined);
                  setReordering(true);
                }}
              >
                <ArrowUpDown aria-hidden="true" />
                Reorder
              </button>
            </div>
          )}

          {notice && <p className={`qc-notice qc-notice--${notice.tone}`} role={notice.tone}>{notice.text}</p>}

          {categories.length === 0 ? (
            <div className="qc-empty">
              <span className="qc-empty__mark" aria-hidden="true"><LayoutGrid /></span>
              <h2>No categories yet</h2>
              <p>Add your first category, then add products to it from the Menu page.</p>
              <button className="qc-button qc-button--primary qd-focusable" type="button" {...demo} onClick={() => setEditing({})}>
                <Plus aria-hidden="true" />
                Add category
              </button>
            </div>
          ) : visible.length === 0 ? (
            <div className="qc-empty">
              <span className="qc-empty__mark" aria-hidden="true"><Search /></span>
              <h2>No categories found</h2>
              <p>Try another search or add a new category.</p>
              <button className="qc-button qc-button--mint qd-focusable" type="button" onClick={() => setQuery("")}>
                <X aria-hidden="true" />
                Show all categories
              </button>
            </div>
          ) : (
            <>
              <h2 className="qa-sr-only" id="qc-grid-heading">
                Categories ({categoryCountLabel(visible.length)})
              </h2>
              <div className="qc-grid" aria-labelledby="qc-grid-heading">
                {visible.map((view) => (
                  <CategoryCard
                    key={view.id}
                    category={view}
                    countKnown={productsKnown}
                    busy={busyId === view.id}
                    productsHref={productsHref(view.id)}
                    onEdit={() => {
                      setNotice(undefined);
                      setEditing({ category: categories.find(({ id }) => id === view.id) });
                    }}
                    onToggleVisibility={() => void toggleVisibility(view)}
                    onDelete={() => {
                      setNotice(undefined);
                      setDeleteState(view.products.length > 0 && productsKnown ? "blocked" : "idle");
                      setDeletingId(view.id);
                    }}
                  />
                ))}
              </div>
            </>
          )}

          <p className="qc-help">
            <Lightbulb aria-hidden="true" />
            Keep categories simple so guests can find their favorites faster.
          </p>

          {views.length > 0 && <CategoryOrderPanel categories={views} onChangeOrder={() => setReordering(true)} />}
        </>
      )}

      {editing && (
        <CategoryFormDialog
          key={editing.category?.id ?? "new"}
          category={editing.category}
          categories={categories}
          suggestedPosition={nextPosition(categories)}
          stations={stations}
          stationsUnavailable={stationsUnavailable}
          onSaved={applySaved}
          onClose={() => setEditing(undefined)}
        />
      )}

      {reordering && views.length > 1 && (
        <ReorderCategoriesDialog
          categories={views}
          onSave={saveOrder}
          onClose={() => setReordering(false)}
        />
      )}

      {deleting && (
        <AccessibleDialog labelledBy="qc-delete-title" className="qc-dialog" onClose={() => setDeletingId(undefined)}>
          {deleteState === "blocked" ? (
            <>
              <h2 id="qc-delete-title">Move the products in {deleting.name} first</h2>
              <p>
                {deleting.name} still holds {productCountLabel(deleting.products.length)}. QuickDish never deletes
                products with a category, so give them another category on the Menu page, then delete {deleting.name}.
              </p>
              <div className="qc-dialog__actions">
                <button
                  className="qc-button qc-button--mint qd-focusable"
                  type="button"
                  data-dialog-initial-focus
                  onClick={() => setDeletingId(undefined)}
                >
                  Keep category
                </button>
                <Link className="qc-button qc-button--primary qd-focusable" href={productsHref(deleting.id)}>
                  Open these products
                </Link>
              </div>
            </>
          ) : (
            <>
              <h2 id="qc-delete-title">Delete {deleting.name}?</h2>
              <p>Guests stop seeing this category when they browse the menu. No products are deleted.</p>
              {deleteState === "error" && (
                <p className="qc-notice qc-notice--alert" role="alert">
                  We couldn&apos;t delete {deleting.name}. It is still on your menu, so try again.
                </p>
              )}
              <div className="qc-dialog__actions">
                <button
                  className="qc-button qc-button--mint qd-focusable"
                  type="button"
                  data-dialog-initial-focus
                  onClick={() => setDeletingId(undefined)}
                >
                  Keep category
                </button>
                <button
                  className="qc-button qc-button--danger qd-focusable"
                  type="button"
                  disabled={deleteState === "pending"}
                  aria-busy={deleteState === "pending" || undefined}
                  onClick={() => void remove(deleting)}
                >
                  {deleteState === "pending" ? "Deleting…" : "Delete category"}
                </button>
              </div>
            </>
          )}
        </AccessibleDialog>
      )}
    </section>
  );
}
