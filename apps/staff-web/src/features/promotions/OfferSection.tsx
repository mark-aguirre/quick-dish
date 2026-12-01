import type { PromotionDraft } from "./promotion-form";

type Props = { draft: PromotionDraft; update: (patch: Partial<PromotionDraft>) => void };

export function OfferSection({ draft, update }: Props) {
  return <section className="qp-builder__section" aria-labelledby="qp-offer-heading">
    <header><span aria-hidden="true">1</span><div><h3 id="qp-offer-heading">Offer</h3><p>Name the campaign and choose its reward.</p></div></header>
    <div className="qp-form-grid">
      <label className="qp-span">Promotion name<input value={draft.name} maxLength={120} onChange={(event) => update({ name: event.target.value })} /></label>
      <fieldset className="qp-choice-group qp-span"><legend>Discount type</legend>
        <label><input type="radio" name="promotion-type" checked={draft.type === "PERCENTAGE"} onChange={() => update({ type: "PERCENTAGE" })} />Percentage discount</label>
        <label><input type="radio" name="promotion-type" checked={draft.type === "FIXED_AMOUNT"} onChange={() => update({ type: "FIXED_AMOUNT" })} />Fixed amount discount</label>
      </fieldset>
      {draft.type === "PERCENTAGE" ? <>
        <label>Percentage off<input type="text" inputMode="decimal" value={draft.percentage} onChange={(event) => update({ percentage: event.target.value })} /></label>
        <label>Maximum discount (PHP)<input type="text" inputMode="decimal" value={draft.maximumDiscount} placeholder="No maximum" onChange={(event) => update({ maximumDiscount: event.target.value })} /></label>
      </> : <label>Fixed discount (PHP)<input type="text" inputMode="decimal" value={draft.fixedAmount} onChange={(event) => update({ fixedAmount: event.target.value })} /></label>}
    </div>
  </section>;
}
