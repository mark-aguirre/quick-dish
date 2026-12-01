import type { components } from "@quickdish/api-client";
import type { PromotionDraft } from "./promotion-form";
import type { PromotionType } from "./promotion-schemas";

type Product = components["schemas"]["Product"];
type Props = {
  draft: PromotionDraft;
  update: (patch: Partial<PromotionDraft>) => void;
  products: Product[];
  state: "loading" | "ready" | "error";
};

const TYPES: readonly { value: PromotionType; label: string; hint: string }[] = [
  { value: "PERCENTAGE", label: "Percentage discount", hint: "20% off drinks" },
  { value: "FIXED_AMOUNT", label: "Fixed amount discount", hint: "₱100 off orders over ₱1,000" },
  { value: "BUY_X_GET_Y", label: "Buy X get Y", hint: "Buy 1 burger, get 1 free" },
  { value: "FREE_ITEM", label: "Free item", hint: "Free iced tea with any order" },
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
    </div>
  </section>;
}
