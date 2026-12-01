import type { components } from "@quickdish/api-client";
import type { PromotionDraft } from "./promotion-form";

type Category = components["schemas"]["Category"];
type Product = components["schemas"]["Product"];
type Table = components["schemas"]["Table"];
type Props = {
  draft: PromotionDraft;
  update: (patch: Partial<PromotionDraft>) => void;
  categories: Category[];
  products: Product[];
  tables: Table[];
  state: "loading" | "ready" | "error";
};

function toggled(values: string[], value: string, checked: boolean): string[] {
  return checked ? [...values, value] : values.filter((candidate) => candidate !== value);
}

export function TargetingSection({ draft, update, categories, products, tables, state }: Props) {
  return <section className="qp-builder__section" aria-labelledby="qp-targeting-heading">
    <header><span aria-hidden="true">3</span><div><h3 id="qp-targeting-heading">Menu &amp; tables</h3><p>Exclude menu choices or limit the offer to selected dining tables.</p></div></header>
    {state === "loading" ? <p role="status">Loading menu and tables…</p> : null}
    {state === "error" ? <p role="alert">Menu and tables could not load. Close the builder and try again.</p> : null}
    {state === "ready" ? <div className="qp-target-groups">
      <fieldset><legend>Product exclusions</legend>{products.length === 0 ? <p>No products to exclude.</p> : products.map((product) => <label key={product.id}><input type="checkbox" checked={draft.excludedProductIds.includes(product.id)} onChange={(event) => update({ excludedProductIds: toggled(draft.excludedProductIds, product.id, event.target.checked) })} />Exclude {product.name}</label>)}</fieldset>
      <fieldset><legend>Category exclusions</legend>{categories.length === 0 ? <p>No categories to exclude.</p> : categories.map((category) => <label key={category.id}><input type="checkbox" checked={draft.excludedCategoryIds.includes(category.id)} onChange={(event) => update({ excludedCategoryIds: toggled(draft.excludedCategoryIds, category.id, event.target.checked) })} />Exclude {category.name} category</label>)}</fieldset>
      <fieldset><legend>Selected tables</legend>{tables.length === 0 ? <p>All tables are eligible.</p> : tables.map((table) => <label key={table.id}><input type="checkbox" checked={draft.tableIds.includes(table.id)} onChange={(event) => update({ tableIds: toggled(draft.tableIds, table.id, event.target.checked) })} />Include {table.label}</label>)}</fieldset>
    </div> : null}
  </section>;
}
