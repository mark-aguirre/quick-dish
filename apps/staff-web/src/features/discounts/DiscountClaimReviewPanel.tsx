"use client";

import type { components } from "@quickdish/api-client";
import { Money } from "@quickdish/ui";
import { useDemoControlProps } from "../shared/demo";
import { claimPreferenceLabel, claimTypeLabel, claimantLabel, selectedOptionLabel, selectionReasonLabel } from "./discount-view";

type Detail = components["schemas"]["DiscountClaimDetail"];

export function DiscountClaimReviewPanel({ claim, busy, onBack, onVerify, onReject }: Readonly<{
  claim: Detail;
  busy: boolean;
  onBack: () => void;
  onVerify: () => void;
  onReject: () => void;
}>) {
  const demo = useDemoControlProps();
  const label = claimTypeLabel(claim.type);
  return <section className="qd-discounts__review" role="region" aria-label="Claim review">
    <button type="button" className="qd-discounts__back qd-focusable" onClick={onBack}>Back to claims</button>
    <header><div><p className="qd-discounts__eyebrow">{label} · {claim.idReferenceMasked}</p><h2>{claimantLabel(claim)}</h2><p>{claim.tableNumber}{claim.chairNumber ? ` · ${claim.chairNumber}` : ""} · Order {claim.orderNumber}</p></div></header>
    <section aria-labelledby="claim-items"><h3 id="claim-items">Eligible order items</h3><ul>{claim.items.map((item, index) => <li key={`${item.name}:${index}`}><span>{item.quantity} × {item.name}</span><Money centavos={item.lineTotalCentavos} /></li>)}</ul></section>
    <section aria-labelledby="claim-calc"><h3 id="claim-calc">Calculation</h3><dl className="qd-discounts__calculation">
      <div><dt>Gross</dt><dd><Money centavos={claim.calculation.grossCentavos} /></dd></div>
      <div><dt>Merchant savings</dt><dd>-<Money centavos={claim.calculation.merchantDiscountCentavos} /></dd></div>
      <div><dt>Eligible amount</dt><dd><Money centavos={claim.calculation.eligibleBaseCentavos} /></dd></div>
      <div><dt>VAT exemption</dt><dd>-<Money centavos={claim.calculation.vatExemptCentavos} /></dd></div>
      <div><dt>{label} discount</dt><dd>-<Money centavos={claim.calculation.discountCentavos} /></dd></div>
      <div><dt>Amount due</dt><dd><Money centavos={claim.calculation.payableCentavos} /></dd></div>
    </dl></section>
    <SelectionSummary selection={claim.calculation.selection} />
    <div className="qd-discounts__actions"><button type="button" className="qd-discounts__reject qd-focusable" disabled={busy} {...demo} onClick={onReject}>Reject claim</button><button type="button" className="qd-discounts__verify qd-focusable" disabled={busy} {...demo} onClick={onVerify}>{busy ? "Saving…" : "Verify claim"}</button></div>
  </section>;
}

/**
 * What verifying will grant, before the reviewer verifies. The restaurant deal and the statutory benefit are
 * alternatives on the same eligible amount, so both candidate amounts are shown beside the one that was
 * selected. The customer's preference sits next to that selection, so a reviewer can tell a default outcome
 * from the diner's own choice without reading the reason first. A claim with no selection row predates the
 * selection rule and has nothing to compare; a selection with no preference predates the preference and
 * reads "Not recorded" rather than inventing a default.
 */
function SelectionSummary({ selection }: Readonly<{ selection: Detail["calculation"]["selection"] }>) {
  if (!selection) return null;
  return <section aria-labelledby="claim-selection"><h3 id="claim-selection">Discount comparison</h3><dl className="qd-discounts__calculation">
    <div><dt>Restaurant deal pays</dt><dd><Money centavos={selection.merchantPayableCentavos} /></dd></div>
    <div><dt>Statutory benefit pays</dt><dd><Money centavos={selection.statutoryPayableCentavos} /></dd></div>
    <div><dt>Selected</dt><dd>{selectedOptionLabel(selection.selectedOption)}</dd></div>
    <div><dt>Customer preference</dt><dd>{claimPreferenceLabel(selection.customerPreference)}</dd></div>
    <div><dt>Reason</dt><dd>{selectionReasonLabel(selection.reason)}</dd></div>
    <div><dt>Deal-priced eligible lines</dt><dd>{selection.excludedRewardLineCount}</dd></div>
  </dl></section>;
}
