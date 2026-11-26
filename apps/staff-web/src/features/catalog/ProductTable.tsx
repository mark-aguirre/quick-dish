"use client";
import type { components } from "@quickdish/api-client";
import { useCallback, useEffect, useState } from "react";
import { adminRequest, adminVoid } from "../shared/admin-api";
import { productPageSchema, productSchema } from "../shared/admin-schemas";
import { formatPhp } from "../shared/format";
import { AvailabilityToggle } from "./AvailabilityToggle";
type Product = components["schemas"]["Product"];
export function ProductTable({ onEdit, refreshKey }: { onEdit: (product: Product) => void; refreshKey: number }) {
  const [items, setItems] = useState<Product[]>([]); const [state, setState] = useState<"loading" | "ready" | "error">("loading"); const [busyId, setBusyId] = useState<string>(); const [message, setMessage] = useState("");
  const load = useCallback(async (signal?: AbortSignal) => { try { const page = await adminRequest("/api/catalog/products?size=100", productPageSchema, { signal }); setItems(page.items); setState("ready"); } catch (error) { if (!(error instanceof Error && error.name === "AbortError")) setState("error"); } }, []);
  useEffect(() => { const controller = new AbortController(); const timer = window.setTimeout(() => void load(controller.signal), 0); return () => { window.clearTimeout(timer); controller.abort(); }; }, [load, refreshKey]);
  async function toggle(product: Product) { setBusyId(product.id); setMessage(""); try { const saved = await adminRequest(`/api/catalog/products/${product.id}/availability`, productSchema, { method: "PATCH", body: JSON.stringify({ available: !product.available }) }); setItems((all) => all.map((item) => item.id === saved.id ? saved : item)); } catch { setMessage("We couldn't change availability."); } finally { setBusyId(undefined); } }
  async function remove(product: Product) { setBusyId(product.id); setMessage(""); try { await adminVoid(`/api/catalog/products/${product.id}`, { method: "DELETE" }); setItems((all) => all.filter((item) => item.id !== product.id)); } catch { setMessage("We couldn't delete the product."); } finally { setBusyId(undefined); } }
  if (state === "loading") return <p role="status">Loading products…</p>;
  if (state === "error") return <div className="qa-state" role="alert"><p>We couldn&apos;t load products.</p><button type="button" onClick={() => { setState("loading"); void load(); }}>Try again</button></div>;
  return <div>{message && <p role="alert">{message}</p>}{items.length === 0 ? <p className="qa-state">No products yet.</p> : <div className="qa-table-wrap"><table><thead><tr><th>Product</th><th>Price</th><th>Status</th><th><span className="qa-sr-only">Actions</span></th></tr></thead><tbody>{items.map((product) => <tr key={product.id}><td><strong>{product.name}</strong>{product.imageId && <span className="qa-meta">Image attached</span>}</td><td>{formatPhp(product.priceCentavos)}</td><td><AvailabilityToggle name={product.name} available={product.available} busy={busyId === product.id} onChange={() => void toggle(product)} /></td><td><div className="qa-actions"><button type="button" onClick={() => onEdit(product)}>Edit</button><button type="button" aria-label={`Delete ${product.name}`} disabled={busyId === product.id} onClick={() => void remove(product)}>Delete</button></div></td></tr>)}</tbody></table></div>}</div>;
}
