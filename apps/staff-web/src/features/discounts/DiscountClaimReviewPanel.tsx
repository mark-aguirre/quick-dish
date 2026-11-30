import type { components } from "@quickdish/api-client";
import { Money } from "@quickdish/ui";
import { claimTypeLabel } from "./discount-view";

type Detail = components["schemas"]["DiscountClaimDetail"];

export function DiscountClaimReviewPanel({ claim, busy, onBack, onVerify, onReject }: Readonly<{
  claim: Detail;
  busy: boolean;
  onBack: () => void;
  onVerify: () => void;
  onReject: () => void;
}>) {
  const label = claimTypeLabel(claim.type);
  return <section className="qd-discounts__review" role="region" aria-label="Claim review">
    <button type="button" className="qd-discounts__back qd-focusable" onClick={onBack}>Back to claims</button>
    <header><div><p className="qd-discounts__eyebrow">{label} · {claim.idReferenceMasked}</p><h2>{claim.customerName}</h2><p>{claim.tableNumber}{claim.chairNumber ? ` · ${claim.chairNumber}` : ""} · Order {claim.orderNumber}</p></div></header>
    <section aria-labelledby="claim-items"><h3 id="claim-items">Eligible order items</h3><ul>{claim.items.map((item, index) => <li key={`${item.name}:${index}`}><span>{item.quantity} × {item.name}</span><Money centavos={item.lineTotalCentavos} /></li>)}</ul></section>
    <section aria-labelledby="claim-calc"><h3 id="claim-calc">Calculation</h3><dl className="qd-discounts__calculation">
      <div><dt>Gross</dt><dd><Money centavos={claim.calculation.grossCentavos} /></dd></div>
      <div><dt>Eligible amount</dt><dd><Money centavos={claim.calculation.eligibleBaseCentavos} /></dd></div>
      <div><dt>VAT exemption</dt><dd>-<Money centavos={claim.calculation.vatExemptCentavos} /></dd></div>
      <div><dt>{label} discount</dt><dd>-<Money centavos={claim.calculation.discountCentavos} /></dd></div>
      <div><dt>Amount due</dt><dd><Money centavos={claim.calculation.payableCentavos} /></dd></div>
    </dl></section>
    <div className="qd-discounts__actions"><button type="button" className="qd-discounts__reject qd-focusable" disabled={busy} onClick={onReject}>Reject claim</button><button type="button" className="qd-discounts__verify qd-focusable" disabled={busy} onClick={onVerify}>{busy ? "Saving…" : "Verify claim"}</button></div>
  </section>;
}
