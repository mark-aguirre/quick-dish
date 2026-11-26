"use client";
import type { components } from "@quickdish/api-client";
import { useCallback, useEffect, useState } from "react";
import { adminRequest } from "../shared/admin-api";
import { categoryPageSchema } from "../shared/admin-schemas";
import { ProductForm } from "./ProductForm";
import { ProductTable } from "./ProductTable";
type Category = components["schemas"]["Category"]; type Product = components["schemas"]["Product"];
export function CatalogAdmin() {
  const [categories, setCategories] = useState<Category[]>([]); const [state, setState] = useState<"loading" | "ready" | "error">("loading"); const [editing, setEditing] = useState<Product>(); const [showForm, setShowForm] = useState(false); const [refreshKey, setRefreshKey] = useState(0); const [categoryRefreshKey, setCategoryRefreshKey] = useState(0);
  const loadCategories = useCallback(async (signal: AbortSignal) => { try { const page = await adminRequest("/api/catalog/categories?size=100", categoryPageSchema, { signal }); setCategories(page.items); setState("ready"); } catch (error) { if (!(error instanceof Error && error.name === "AbortError")) setState("error"); } }, []);
  useEffect(() => { const controller = new AbortController(); const timer = window.setTimeout(() => void loadCategories(controller.signal), 0); return () => { window.clearTimeout(timer); controller.abort(); }; }, [categoryRefreshKey, loadCategories]);
  return <section className="qa-section" aria-labelledby="products-heading"><div className="qa-section__heading"><div><h2 id="products-heading">Products</h2><p>Manage prices, modifiers, photos, and availability.</p></div>{state === "ready" && categories.length > 0 && <button className="qa-primary" type="button" onClick={() => { setEditing(undefined); setShowForm(true); }}>Add product</button>}</div>
    {state === "loading" && <p role="status">Loading product editor…</p>}{state === "error" && <div className="qa-state" role="alert"><p>We couldn&apos;t load categories for the product editor.</p><button type="button" onClick={() => { setState("loading"); setCategoryRefreshKey((value) => value + 1); }}>Try again</button></div>}{state === "ready" && categories.length === 0 && <p className="qa-state">Add a category before adding products.</p>}
    {showForm && <div className="qa-panel"><h3>{editing ? `Edit ${editing.name}` : "Add product"}</h3><ProductForm key={editing?.id ?? "new"} categories={categories} product={editing} onSaved={() => { setShowForm(false); setEditing(undefined); setRefreshKey((value) => value + 1); }} onCancel={() => setShowForm(false)} /></div>}
    <ProductTable refreshKey={refreshKey} onEdit={(product) => { setEditing(product); setShowForm(true); }} />
  </section>;
}
