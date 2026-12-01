import type { PromotionDraft } from "./promotion-form";

type Props = { draft: PromotionDraft; update: (patch: Partial<PromotionDraft>) => void };

export function LimitsSection({ draft, update }: Props) {
  return <section className="qp-builder__section" aria-labelledby="qp-limits-heading">
    <header><span aria-hidden="true">5</span><div><h3 id="qp-limits-heading">Limits</h3><p>Cap how many orders may redeem the offer, how much it may cost, or neither.</p></div></header>
    <div className="qp-form-grid">
      <fieldset className="qp-choice-group qp-span"><legend>Promotion limit</legend>
        <label><input type="radio" name="limit" checked={!draft.limited} onChange={() => update({ limited: false })} />Unlimited</label>
        <label><input type="radio" name="limit" checked={draft.limited} onChange={() => update({ limited: true })} />Limited</label>
      </fieldset>
      {draft.limited ? <>
        <label>Maximum redemptions<input type="number" min="1" step="1" value={draft.maximumRedemptions} onChange={(event) => update({ maximumRedemptions: event.target.value })} /><small>Leave empty to limit by cost only.</small></label>
        <label>Maximum promotion cost (PHP)<input type="text" inputMode="decimal" value={draft.maximumBudget} onChange={(event) => update({ maximumBudget: event.target.value })} /><small>Leave empty to limit by redemptions only.</small></label>
        <p className="qp-span"><small>The promotion ends for diners as soon as a limit is reached. An order being paid holds its redemption and cost for 30 minutes.</small></p>
      </> : null}
    </div>
  </section>;
}
