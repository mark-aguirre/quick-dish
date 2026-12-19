import type { components } from "@quickdish/api-client";
import { Money } from "@quickdish/ui";
import { claimTypeLabel, claimantLabel } from "./discount-view";

type Claim = components["schemas"]["DiscountClaimSummary"];

export function DiscountClaimList({ claims, selectedId, onSelect }: Readonly<{
  claims: readonly Claim[];
  selectedId?: string;
  onSelect: (claim: Claim) => void;
}>) {
  return <ul className="qd-discounts__list" aria-label="Pending discount claims">
    {claims.map((claim) => <li key={claim.id}>
      <button type="button" className="qd-discounts__row qd-focusable" aria-pressed={selectedId === claim.id} aria-label={`Review ${claimantLabel(claim)}`} onClick={() => onSelect(claim)}>
        <span><strong>{claimantLabel(claim)}</strong><small>{claimTypeLabel(claim.type)} · {claim.idReferenceMasked}</small></span>
        <span><strong>{claim.tableNumber}{claim.chairNumber ? ` · ${claim.chairNumber}` : ""}</strong><small>{claim.orderNumber}</small></span>
        <Money centavos={claim.payableCentavos} />
      </button>
    </li>)}
  </ul>;
}
