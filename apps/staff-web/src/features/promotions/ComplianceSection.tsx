import type { PromotionDraft } from "./promotion-form";

type Props = { draft: PromotionDraft; update: (patch: Partial<PromotionDraft>) => void };

export function ComplianceSection({ draft, update }: Props) {
  return <section className="qp-builder__section" aria-labelledby="qp-compliance-heading">
    <header><span aria-hidden="true">6</span><div><h3 id="qp-compliance-heading">Compliance</h3><p>Record the permit information supplied by the restaurant.</p></div></header>
    <div className="qp-compliance-note">
      <strong>Compliance reminder</strong>
      <p>Depending on the structure and scope of this promotion, regulatory requirements may apply. Verify applicable DTI/DOH requirements before publishing.</p>
      <a href="https://fairtrade.dti.gov.ph/services/sales-promotion-permits/" target="_blank" rel="noreferrer">View official DTI sales promotion guidance</a>
    </div>
    <div className="qp-form-grid">
      <label>Permit status<select value={draft.permitRequirement} onChange={(event) => update({ permitRequirement: event.target.value as PromotionDraft["permitRequirement"] })}><option value="NOT_SURE">Not sure</option><option value="YES">Yes</option><option value="NO">No</option></select></label>
      <label>Agency<input value={draft.agency} maxLength={80} placeholder="DTI or other agency" onChange={(event) => update({ agency: event.target.value })} /></label>
      <label>Permit number<input value={draft.permitNumber} maxLength={120} onChange={(event) => update({ permitNumber: event.target.value })} /></label>
      <label>Valid from<input type="date" value={draft.validFrom} onChange={(event) => update({ validFrom: event.target.value })} /></label>
      <label>Valid until<input type="date" value={draft.validUntil} onChange={(event) => update({ validUntil: event.target.value })} /></label>
    </div>
  </section>;
}
