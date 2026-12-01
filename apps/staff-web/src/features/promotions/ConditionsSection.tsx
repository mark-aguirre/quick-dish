import type { PromotionDraft } from "./promotion-form";

type Props = { draft: PromotionDraft; update: (patch: Partial<PromotionDraft>) => void };

export function ConditionsSection({ draft, update }: Props) {
  const normalizedCode = draft.code.trim().toUpperCase();
  return <section className="qp-builder__section" aria-labelledby="qp-conditions-heading">
    <header><span aria-hidden="true">2</span><div><h3 id="qp-conditions-heading">Conditions</h3><p>Choose how guests qualify and whether they enter a code.</p></div></header>
    <div className="qp-form-grid">
      <fieldset className="qp-choice-group qp-span"><legend>Activation</legend>
        <label><input type="radio" name="activation" checked={draft.activation === "AUTOMATIC"} onChange={() => update({ activation: "AUTOMATIC" })} />Automatic</label>
        <label><input type="radio" name="activation" checked={draft.activation === "PROMO_CODE"} onChange={() => update({ activation: "PROMO_CODE" })} />Promo code</label>
      </fieldset>
      {draft.activation === "PROMO_CODE" ? <label className="qp-code">Promo code<input value={draft.code} maxLength={64} autoCapitalize="characters" onChange={(event) => update({ code: event.target.value })} />{normalizedCode ? <small>Customers enter {normalizedCode}</small> : null}</label> : null}
      <label>Minimum spend (PHP)<input type="text" inputMode="decimal" value={draft.minimumSpend} onChange={(event) => update({ minimumSpend: event.target.value })} /></label>
      <label className="qp-check qp-span"><input type="checkbox" checked={draft.includeAddOns} onChange={(event) => update({ includeAddOns: event.target.checked })} /><span><strong>Include add-ons in the reward</strong><small>Modifier prices remain payable when this is off.</small></span></label>
    </div>
  </section>;
}
