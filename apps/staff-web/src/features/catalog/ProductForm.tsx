"use client";
import type { components } from "@quickdish/api-client";
import { FormEvent, useEffect, useState } from "react";
import { kitchenStationListSchema } from "../kitchen/kitchen-schema";
import type { KitchenStation } from "../kitchen/kitchen-schema";
import { adminRequest } from "../shared/admin-api";
import { productImageSchema, productSchema } from "../shared/admin-schemas";
import { centavosToPesos, pesosToCentavos } from "../shared/format";
import { GroupDraft, ModifierEditor, groupsFromProduct, groupsToPayload } from "./ModifierEditor";
type Category = components["schemas"]["Category"];
type Product = components["schemas"]["Product"];
type ProductRequest = components["schemas"]["ProductRequest"];

/** Where one station's orders go, as the sentence under the routing control. */
function destinationPhrase(station: KitchenStation | undefined): string {
  if (!station) return "the kitchen board";
  if (station.destination === "SEPARATE_BOARD") return `the ${station.name} board`;
  if (station.destination === "NO_TICKET") return "no board: it is ready as soon as the order is paid";
  return "the kitchen board";
}

/**
 * What this product's routing means right now, in the words a cook would use. The station list is what names
 * each destination, so this reads the list the form loads rather than asking the API per product.
 */
function routingHint(
  override: boolean,
  stationId: string,
  category: Category | undefined,
  stations: readonly KitchenStation[],
): string {
  const station = stations.find((candidate) => candidate.id === (override ? stationId : category?.stationId));
  if (!override) {
    return category?.stationId
      ? `This item follows ${category.name} to ${destinationPhrase(station)}.`
      : `This item follows ${category?.name ?? "its category"} to the kitchen board.`;
  }
  return `This item goes to ${destinationPhrase(station)}.`;
}
export function ProductForm({ categories, product, onSaved, onCancel }: { categories: Category[]; product?: Product; onSaved?: (product: Product) => void; onCancel?: () => void }) {
  const [categoryId, setCategoryId] = useState(product?.categoryId ?? categories[0]?.id ?? "");
  const [name, setName] = useState(product?.name ?? "");
  const [description, setDescription] = useState(product?.description ?? "");
  const [price, setPrice] = useState(product ? centavosToPesos(product.priceCentavos) : "0.00");
  const [position, setPosition] = useState(String(product?.position ?? 0));
  const [available, setAvailable] = useState(product?.available ?? true);
  const [chefRecommended, setChefRecommended] = useState(product?.chefRecommended ?? false);
  const [trackStock, setTrackStock] = useState(product?.stockQuantity !== null && product?.stockQuantity !== undefined);
  const [stockQuantity, setStockQuantity] = useState(String(product?.stockQuantity ?? 0));
  const [lowStockThreshold, setLowStockThreshold] = useState(product?.lowStockThreshold === null || product?.lowStockThreshold === undefined ? "" : String(product.lowStockThreshold));
  const [taxTreatment, setTaxTreatment] = useState<ProductRequest["taxTreatment"]>(product?.taxTreatment ?? "VATABLE");
  const [statutoryDiscountEligible, setStatutoryDiscountEligible] = useState(product?.statutoryDiscountEligible ?? true);
  const [stationOverride, setStationOverride] = useState(product?.stationOverride ?? false);
  const [stationId, setStationId] = useState(product?.stationId ?? "");
  const [stations, setStations] = useState<readonly KitchenStation[]>([]);
  const [groups, setGroups] = useState<GroupDraft[]>(product ? groupsFromProduct(product.modifierGroups) : []);
  const [file, setFile] = useState<File>();
  const [preview, setPreview] = useState<string>();
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState("");
  useEffect(() => () => { if (preview) URL.revokeObjectURL(preview); }, [preview]);
  // The stations name every destination the routing control offers. A list that cannot be read hides the
  // control rather than blocking the rest of the form: the product keeps the routing it already has.
  useEffect(() => {
    const controller = new AbortController();
    void adminRequest("/api/kitchen/stations", kitchenStationListSchema, { signal: controller.signal })
      .then((list) => setStations(list.stations))
      .catch(() => undefined);
    return () => controller.abort();
  }, []);
  function selectFile(selected?: File) { if (preview) URL.revokeObjectURL(preview); setFile(selected); setPreview(selected ? URL.createObjectURL(selected) : undefined); }
  async function submit(event: FormEvent) {
    event.preventDefault(); setMessage("");
    const priceCentavos = pesosToCentavos(price); const numericPosition = Number(position); const modifierGroups = groupsToPayload(groups);
    if (!categoryId || !name.trim() || priceCentavos === undefined || !Number.isInteger(numericPosition) || modifierGroups.some((group) => !group.name || group.maxSelections < group.minSelections || group.options.length === 0 || group.options.some((option) => !option.name || option.priceDeltaCentavos === undefined))) { setMessage("Check the product and modifier details."); return; }
    // Null is what switches tracking off, and a threshold only travels with a tracked count: the API refuses one
    // without the other, so the form never sends that pair.
    const stock = trackStock ? Number(stockQuantity) : null;
    const threshold = trackStock && lowStockThreshold.trim() !== "" ? Number(lowStockThreshold) : null;
    if (stock !== null && (!Number.isInteger(stock) || stock < 0 || stock > 99999)) { setMessage("Enter a stock count between 0 and 99999."); return; }
    if (threshold !== null && (!Number.isInteger(threshold) || threshold < 0 || threshold > 99999)) { setMessage("Enter a low stock alert between 0 and 99999."); return; }
    setBusy(true);
    try {
      let imageId = product?.imageId ?? null;
      if (file) { const form = new FormData(); form.set("file", file); imageId = (await adminRequest("/api/catalog/product-images", productImageSchema, { method: "POST", body: form })).id; }
      // A station only travels with an override, and an override with no station is the general kitchen board,
      // which is how a milkshake in Beverages is kept off the bar's own board. The API refuses the other pair.
      const payload: ProductRequest = { categoryId, name: name.trim(), description: description.trim() || null, priceCentavos, taxTreatment, statutoryDiscountEligible, position: numericPosition, available, chefRecommended, stockQuantity: stock, lowStockThreshold: threshold, imageId, stationOverride, stationId: stationOverride && stationId !== "" ? stationId : null, modifierGroups: modifierGroups as ProductRequest["modifierGroups"] };
      const saved = await adminRequest(product ? `/api/catalog/products/${product.id}` : "/api/catalog/products", productSchema, { method: product ? "PUT" : "POST", body: JSON.stringify(payload) });
      setMessage("Product saved."); onSaved?.(saved);
    } catch { setMessage("We couldn't save the product. Your entries are still here."); }
    finally { setBusy(false); }
  }
  return <form className="qa-form qa-product-form" onSubmit={submit}>
    <div className="qa-form-grid">
      <label>Category<select value={categoryId} onChange={(event) => setCategoryId(event.target.value)}>{categories.map((category) => <option key={category.id} value={category.id}>{category.name}</option>)}</select></label>
      <label>Product name<input value={name} onChange={(event) => setName(event.target.value)} /></label>
      <label className="qa-span">Description<textarea value={description ?? ""} onChange={(event) => setDescription(event.target.value)} /></label>
      <label>Price in pesos<input inputMode="decimal" value={price} onChange={(event) => setPrice(event.target.value)} /></label>
      <label>Tax treatment<select value={taxTreatment} onChange={(event) => setTaxTreatment(event.target.value as ProductRequest["taxTreatment"])}><option value="VATABLE">VAT-able</option><option value="VAT_EXEMPT">VAT exempt</option><option value="ZERO_RATED">Zero-rated</option></select></label>
      <div className="qa-span qa-recommendation">
        <label className="qa-check"><input type="checkbox" checked={statutoryDiscountEligible} onChange={(event) => setStatutoryDiscountEligible(event.target.checked)} /> Eligible for Senior/PWD discount</label>
        <p>Product classification controls VAT and statutory discount calculations.</p>
      </div>
      <label>Product position<input type="number" step="1" value={position} onChange={(event) => setPosition(event.target.value)} /></label>
      <label className="qa-check"><input type="checkbox" checked={available} onChange={(event) => setAvailable(event.target.checked)} /> Available</label>
      <div className="qa-recommendation">
        <label className="qa-check"><input type="checkbox" checked={chefRecommended} onChange={(event) => setChefRecommended(event.target.checked)} /> Chef recommends today</label>
        <p>This recommendation disappears tomorrow unless you select it again.</p>
      </div>
      <div className="qa-span qa-recommendation">
        <label className="qa-check"><input type="checkbox" checked={trackStock} onChange={(event) => setTrackStock(event.target.checked)} /> Track stock for this product</label>
        <p>Without tracking, the product stays on the menu until you switch it off.</p>
      </div>
      {trackStock && <>
        <label>Stock count<input type="number" step="1" min="0" max="99999" value={stockQuantity} onChange={(event) => setStockQuantity(event.target.value)} /></label>
        <label>Low stock alert<input type="number" step="1" min="0" max="99999" placeholder="Leave empty for no alert" value={lowStockThreshold} onChange={(event) => setLowStockThreshold(event.target.value)} /></label>
        <p className="qa-span qa-attachment">The product leaves the customer menu when the count reaches 0, and returns when you restock it.</p>
      </>}
      {stations.length > 0 && <>
        <div className="qa-span qa-recommendation">
          <label className="qa-check"><input type="checkbox" checked={stationOverride} onChange={(event) => setStationOverride(event.target.checked)} /> Send this item somewhere else than its category</label>
          <p>{routingHint(stationOverride, stationId, categories.find((category) => category.id === categoryId), stations)}</p>
        </div>
        {stationOverride && <label className="qa-span">Kitchen routing<select value={stationId} onChange={(event) => setStationId(event.target.value)}>
          <option value="">Kitchen (default)</option>
          {stations.map((station) => <option key={station.id} value={station.id}>{station.name}</option>)}
        </select></label>}
      </>}
      <label className="qa-span">Product image<input type="file" accept="image/jpeg,image/png,image/webp" onChange={(event) => selectFile(event.target.files?.[0])} /></label>
      {preview ? <>
        {/* eslint-disable-next-line @next/next/no-img-element */}
        <img className="qa-image-preview" src={preview} alt="New product image preview" />
      </> : product?.imageId ? <p className="qa-attachment">Image attached</p> : <p className="qa-attachment">No image attached</p>}
    </div>
    <ModifierEditor groups={groups} onChange={setGroups} />
    <div className="qa-actions"><button className="qa-primary" type="submit" disabled={busy}>{busy ? "Saving…" : "Save product"}</button>{onCancel && <button type="button" onClick={onCancel}>Cancel</button>}</div>
    {message && <p role={message.includes("couldn't") || message.startsWith("Check") ? "alert" : "status"} aria-live="polite">{message}</p>}
  </form>;
}
