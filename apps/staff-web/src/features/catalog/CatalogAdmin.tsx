"use client";
import type { components } from "@quickdish/api-client";
import { useEffect, useState } from "react";
import { adminRequest } from "../shared/admin-api";
import { categoryPageSchema } from "../shared/admin-schemas";
import { ProductForm } from "./ProductForm";
import { ProductTable } from "./ProductTable";
type Category = components["schemas"]["Category"]; type Product = components["schemas"]["Product"];
export function CatalogAdmin() {
  const [categories, setCategories] = useState<Category[]>([]); const [state, setState] = useState<"loading" | "ready" | "error">("loading"); const [editing, setEditing] = useState<Product>(); const [showForm, setShowForm] = useState(false); const [refreshKey, setRefreshKey] = useState(0);
  useEffect(() => { const controller = new AbortController(); adminRequest("/api/catalog/categories?size=100", categoryPageSchema, { signal: controller.signal }).then((page) => { setCategories(page.items); setState("ready"); }).catch((error) => { if (!(error instanceof Error && error.name === "AbortError")) setState("error"); }); return () => controller.abort(); }, []);
  return <section className="qa-section" aria-labelledby="products-heading"><div className="qa-section__heading"><div><h2 id="products-heading">Products</h2><p>Manage prices, modifiers, photos, and availability.</p></div>{state === "ready" && categories.length > 0 && <button className="qa-primary" type="button" onClick={() => { setEditing(undefined); setShowForm(true); }}>Add product</button>}</div>
    {state === "loading" && <p role="status">Loading product editor…</p>}{state === "error" && <p role="alert">We couldn&apos;t load categories for the product editor.</p>}{state === "ready" && categories.length === 0 && <p className="qa-state">Add a category before adding products.</p>}
    {showForm && <div className="qa-panel"><h3>{editing ? `Edit ${editing.name}` : "Add product"}</h3><ProductForm key={editing?.id ?? "new"} categories={categories} product={editing} onSaved={() => { setShowForm(false); setEditing(undefined); setRefreshKey((value) => value + 1); }} onCancel={() => setShowForm(false)} /></div>}
    <ProductTable refreshKey={refreshKey} onEdit={(product) => { setEditing(product); setShowForm(true); }} />
  </section>;
}
