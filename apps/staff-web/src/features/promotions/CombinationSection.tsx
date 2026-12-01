import type { PromotionDraft } from "./promotion-form";

type Props = { draft: PromotionDraft; update: (patch: Partial<PromotionDraft>) => void };

export function CombinationSection({ draft, update }: Props) {
  return <section className="qp-builder__section" aria-labelledby="qp-combination-heading">
    <header><span aria-hidden="true">5</span><div><h3 id="qp-combination-heading">Combination</h3><p>Control whether another compatible merchant promotion can apply.</p></div></header>
    <div className="qp-form-grid">
      <fieldset className="qp-choice-group qp-span"><legend>Stacking</legend>
        <label><input type="radio" name="stacking" checked={draft.stacking === "EXCLUSIVE"} onChange={() => update({ stacking: "EXCLUSIVE" })} />Do not combine</label>
        <label><input type="radio" name="stacking" checked={draft.stacking === "COMPATIBLE"} onChange={() => update({ stacking: "COMPATIBLE" })} />Combine with merchant promotions</label>
      </fieldset>
      <label>Priority<input type="number" min="0" max="1000000" step="1" value={draft.priority} onChange={(event) => update({ priority: event.target.value })} /><small>Lower numbers are evaluated first.</small></label>
    </div>
  </section>;
}
