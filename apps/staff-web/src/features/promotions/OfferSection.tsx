import type { components } from "@quickdish/api-client";
import { defaultBundleGroup } from "./promotion-form";
import type { BundleGroupDraft, PromotionDraft } from "./promotion-form";
import type { PromotionType } from "./promotion-schemas";

type Product = components["schemas"]["Product"];
type Category = components["schemas"]["Category"];
type Props = {
  draft: PromotionDraft;
  update: (patch: Partial<PromotionDraft>) => void;
  products: Product[];
  categories: Category[];
  state: "loading" | "ready" | "error";
};

const TYPES: readonly { value: PromotionType; label: string; hint: string }[] = [
  { value: "PERCENTAGE", label: "Percentage discount", hint: "20% off drinks" },
  { value: "FIXED_AMOUNT", label: "Fixed amount discount", hint: "₱100 off orders over ₱1,000" },
  { value: "BUY_X_GET_Y", label: "Buy X get Y", hint: "Buy 1 burger, get 1 free" },
  { value: "FREE_ITEM", label: "Free item", hint: "Free iced tea with any order" },
  { value: "BUNDLE", label: "Bundle or meal deal", hint: "Barkada Meal at ₱999" },
];

/** The menu products a reward may use. A product with a required choice cannot be given away. */
function RewardProductField({ draft, update, products, state, label, hint }: Props & { label: string; hint: string }) {
  const missing = draft.rewardProductId !== "" && !products.some((product) => product.id === draft.rewardProductId);
  return <label className="qp-span">{label}
    <select value={draft.rewardProductId} onChange={(event) => update({ rewardProductId: event.target.value })} disabled={state !== "ready"}>
      <option value="">{hint}</option>
      {products.map((product) => <option key={product.id} value={product.id}>{product.name}</option>)}
      {missing ? <option value={draft.rewardProductId}>Unavailable item</option> : null}
    </select>
    {state === "loading" ? <small role="status">Loading menu items…</small> : null}
    {state === "error" ? <small role="alert">Menu items could not load. Close the builder and try again.</small> : null}
    {missing && state === "ready" ? <small role="alert">This item is no longer on the menu. Choose another one.</small> : null}
    <small>Guests cannot be given an item with a required choice, such as a size.</small>
  </label>;
}

export function OfferSection(props: Props) {
  const { draft, update } = props;
  return <section className="qp-builder__section" aria-labelledby="qp-offer-heading">
    <header><span aria-hidden="true">1</span><div><h3 id="qp-offer-heading">Offer</h3><p>Name the campaign and choose its reward.</p></div></header>
    <div className="qp-form-grid">
      <label className="qp-span">Promotion name<input value={draft.name} maxLength={120} onChange={(event) => update({ name: event.target.value })} /></label>
      <fieldset className="qp-choice-group qp-span"><legend>Reward type</legend>
        {TYPES.map(({ value, label, hint }) => <label key={value}>
          <input type="radio" name="promotion-type" checked={draft.type === value} onChange={() => update({ type: value })} />
          <span>{label}<small>{hint}</small></span>
        </label>)}
      </fieldset>
      {draft.type === "PERCENTAGE" ? <>
        <label>Percentage off<input type="text" inputMode="decimal" value={draft.percentage} onChange={(event) => update({ percentage: event.target.value })} /></label>
        <label>Maximum discount (PHP)<input type="text" inputMode="decimal" value={draft.maximumDiscount} placeholder="No maximum" onChange={(event) => update({ maximumDiscount: event.target.value })} /></label>
      </> : null}
      {draft.type === "FIXED_AMOUNT" ? <label>Fixed discount (PHP)<input type="text" inputMode="decimal" value={draft.fixedAmount} onChange={(event) => update({ fixedAmount: event.target.value })} /></label> : null}
      {draft.type === "BUY_X_GET_Y" ? <>
        <label>Guests buy<input type="text" inputMode="numeric" value={draft.buyQuantity} onChange={(event) => update({ buyQuantity: event.target.value })} /></label>
        <label>Guests get<input type="text" inputMode="numeric" value={draft.rewardQuantity} onChange={(event) => update({ rewardQuantity: event.target.value })} /></label>
        <label>Reward discount (%)<input type="text" inputMode="decimal" value={draft.rewardPercentage} onChange={(event) => update({ rewardPercentage: event.target.value })} /><small>100 gives the item free. 50 gives the next one at half price.</small></label>
        <fieldset className="qp-choice-group qp-span"><legend>Which items count towards buying</legend>
          <label><input type="radio" name="qualifier-scope" checked={draft.qualifierScope === "REWARD_PRODUCT"} onChange={() => update({ qualifierScope: "REWARD_PRODUCT" })} /><span>Only the reward item<small>Buy 1 milk tea, get 1 milk tea.</small></span></label>
          <label><input type="radio" name="qualifier-scope" checked={draft.qualifierScope === "SCOPE_TARGETS"} onChange={() => update({ qualifierScope: "SCOPE_TARGETS" })} /><span>Any item this promotion covers<small>Buy any 2 pizzas, get the reward item.</small></span></label>
        </fieldset>
        <RewardProductField {...props} label="Reward item" hint={draft.qualifierScope === "REWARD_PRODUCT" ? "Choose the item" : "Cheapest covered item in the order"} />
      </> : null}
      {draft.type === "FREE_ITEM" ? <>
        <RewardProductField {...props} label="Free item" hint="Choose the item" />
        <label>How many<input type="text" inputMode="numeric" value={draft.rewardQuantity} onChange={(event) => update({ rewardQuantity: event.target.value })} /></label>
        <p className="qp-hint qp-span">Add-ons on the guest&apos;s own items stay payable, and the free item is added to the order when it qualifies.</p>
      </> : null}
      {draft.type === "BUNDLE" ? <BundleFields {...props} /> : null}
    </div>
  </section>;
}

/**
 * The bundle: one price and the choices guests fill. A choice with one item is a fixed part of the bundle; a
 * choice with several lets the guest pick. The price covers the base prices of the chosen items.
 */
function BundleFields({ draft, update, products, categories, state }: Props) {
  function patchGroup(index: number, patch: Partial<BundleGroupDraft>) {
    update({ bundleGroups: draft.bundleGroups.map((group, position) => (position === index ? { ...group, ...patch } : group)) });
  }

  return <>
    <label>Bundle price (PHP)<input type="text" inputMode="decimal" value={draft.bundlePrice} onChange={(event) => update({ bundlePrice: event.target.value })} /><small>Must be below what the chosen items cost normally.</small></label>
    <div className="qp-span">
      {draft.bundleGroups.map((group, index) => <fieldset className="qp-choice-group" key={index}>
        <legend>Choice {index + 1}</legend>
        <label>Name<input value={group.name} maxLength={80} placeholder="1 Main" onChange={(event) => patchGroup(index, { name: event.target.value })} /></label>
        <label>How many items<input type="text" inputMode="numeric" value={group.requiredQuantity} onChange={(event) => patchGroup(index, { requiredQuantity: event.target.value })} /></label>
        <label>Items guests may choose
          <select multiple value={group.productIds} disabled={state !== "ready"}
            onChange={(event) => patchGroup(index, { productIds: selectedValues(event.target) })}>
            {products.map((product) => <option key={product.id} value={product.id}>{product.name}</option>)}
          </select>
        </label>
        <label>Or whole categories
          <select multiple value={group.categoryIds} disabled={state !== "ready"}
            onChange={(event) => patchGroup(index, { categoryIds: selectedValues(event.target) })}>
            {categories.map((category) => <option key={category.id} value={category.id}>{category.name}</option>)}
          </select>
        </label>
        <button type="button" className="qp-button qp-button--quiet" onClick={() => update({ bundleGroups: draft.bundleGroups.filter((unused, position) => position !== index) })}>
          Remove choice {index + 1}
        </button>
      </fieldset>)}
      <button type="button" className="qp-button qp-button--quiet" onClick={() => update({ bundleGroups: [...draft.bundleGroups, defaultBundleGroup()] })}>
        Add a choice
      </button>
      {state === "loading" ? <small role="status">Loading menu items…</small> : null}
      {state === "error" ? <small role="alert">Menu items could not load. Close the builder and try again.</small> : null}
    </div>
    <p className="qp-hint qp-span">Guests pick one set of choices per bundle. Add-ons they choose inside the bundle are charged on top of the bundle price, and a bundle has no minimum spend: its price is the condition.</p>
  </>;
}

/** The chosen options of a multiple select, in the order the merchant sees them. */
function selectedValues(select: HTMLSelectElement): string[] {
  return Array.from(select.selectedOptions, (option) => option.value);
}
