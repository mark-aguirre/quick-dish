"use client";

import type { components } from "@quickdish/api-client";
import { useCallback, useEffect, useState } from "react";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { adminRequest } from "../shared/admin-api";
import { categoryPageSchema } from "../shared/admin-schemas";
import { useDemoControlProps } from "../shared/demo";
import { ProductForm } from "./ProductForm";
import { ProductTable } from "./ProductTable";

type Category = components["schemas"]["Category"];
type Product = components["schemas"]["Product"];

function AddIcon() {
  return (
    <svg viewBox="0 0 24 24" aria-hidden="true">
      <path d="M12 5v14M5 12h14" />
    </svg>
  );
}

function CloseIcon() {
  return (
    <svg viewBox="0 0 24 24" aria-hidden="true">
      <path d="m6 6 12 12M18 6 6 18" />
    </svg>
  );
}

interface CatalogAdminProps {
  /** A category id, or `uncategorized`, to open the list already filtered. */
  initialCategoryId?: string;
}

export function CatalogAdmin({ initialCategoryId }: CatalogAdminProps = {}) {
  const demo = useDemoControlProps();
  const [categories, setCategories] = useState<Category[]>([]);
  const [categoryTotal, setCategoryTotal] = useState(0);
  const [state, setState] = useState<"loading" | "ready" | "error">("loading");
  const [editing, setEditing] = useState<Product>();
  const [showForm, setShowForm] = useState(false);
  const [refreshKey, setRefreshKey] = useState(0);
  const [categoryRefreshKey, setCategoryRefreshKey] = useState(0);

  const loadCategories = useCallback(async (signal: AbortSignal) => {
    try {
      const page = await adminRequest("/api/catalog/categories?size=100", categoryPageSchema, { signal });
      setCategories(page.items);
      setCategoryTotal(page.totalElements);
      setState("ready");
    } catch (error) {
      if (!(error instanceof Error && error.name === "AbortError")) setState("error");
    }
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    const timer = window.setTimeout(() => void loadCategories(controller.signal), 0);
    return () => {
      window.clearTimeout(timer);
      controller.abort();
    };
  }, [categoryRefreshKey, loadCategories]);

  function closeEditor() {
    setShowForm(false);
    setEditing(undefined);
  }

  return (
    <section className="qm-dashboard" aria-labelledby="menu-heading">
      <header className="qm-header">
        <div>
          <h1 id="menu-heading" className="qd-title-accent">Your menu</h1>
          <p>Good food, ready to serve.</p>
        </div>
        {state === "ready" && categories.length > 0 && (
          <div className="qm-header__actions">
            <span className="qm-catalog-status"><span aria-hidden="true" />Catalog ready</span>
            <button
              className="qm-add qd-focusable"
              type="button"
              onClick={() => {
                setEditing(undefined);
                setShowForm(true);
              }}
              {...demo}
            >
              <AddIcon />
              Add product
            </button>
          </div>
        )}
      </header>

      {state === "loading" && <p className="qm-bootstrap" role="status">Loading product editor…</p>}
      {state === "error" && (
        <div className="qa-state qm-state" role="alert">
          <h2>Categories could not load</h2>
          <p>We couldn&apos;t load categories for the product editor.</p>
          <button
            type="button"
            onClick={() => {
              setState("loading");
              setCategoryRefreshKey((value) => value + 1);
            }}
          >
            Try again
          </button>
        </div>
      )}
      {state === "ready" && categories.length === 0 && (
        <div className="qa-state qm-state">
          <h2>Add a category first</h2>
          <p>Add a category before adding products.</p>
        </div>
      )}

      {showForm && (
        <AccessibleDialog labelledBy="product-editor-title" onClose={closeEditor} className="qa-dialog--wide qm-editor">
          <div className="qm-editor__heading">
            <div>
              <h2 id="product-editor-title">{editing ? `Edit ${editing.name}` : "Add product"}</h2>
              <p>{editing ? "Update this product's menu details." : "Add a product to your customer menu."}</p>
            </div>
            <button className="qm-editor__close qd-focusable" type="button" aria-label="Close product editor" onClick={closeEditor}>
              <CloseIcon />
            </button>
          </div>
          <ProductForm
            key={editing?.id ?? "new"}
            categories={categories}
            product={editing}
            onSaved={() => {
              closeEditor();
              setRefreshKey((value) => value + 1);
            }}
            onCancel={closeEditor}
          />
        </AccessibleDialog>
      )}

      {categoryTotal > categories.length && (
        <p className="qm-notice qm-notice--muted" role="status">
          Showing the first {categories.length} of {categoryTotal} categories, so some categories are not listed here.
        </p>
      )}

      <ProductTable
        categories={categories}
        initialCategoryId={initialCategoryId}
        refreshKey={refreshKey}
        onEdit={(product) => {
          setEditing(product);
          setShowForm(true);
        }}
      />
    </section>
  );
}
