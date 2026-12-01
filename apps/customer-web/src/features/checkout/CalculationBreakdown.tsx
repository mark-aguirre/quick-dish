import { Money } from "@quickdish/ui";

export interface CalculationBreakdownValue {
  grossCentavos: number;
  /** What the restaurant's own deals took off the menu subtotal, before any statutory rule ran. */
  merchantDiscountCentavos: number;
  eligibleBaseCentavos: number;
  vatExemptCentavos: number;
  discountCentavos: number;
  payableCentavos: number;
}

/**
 * The stored calculation in the order its two layers ran: the restaurant's deals reduce the menu subtotal
 * first, then the statutory VAT exemption and discount work from what remained.
 */
export function CalculationBreakdown({ calculation, label, provisional = false }: Readonly<{
  calculation: CalculationBreakdownValue;
  label: string;
  provisional?: boolean;
}>) {
  return (
    <section className="cm-calculation" aria-label={provisional ? "Estimated price calculation" : "Final price calculation"}>
      <h2>{provisional ? "Estimated amount" : "Amount due"}</h2>
      <dl>
        <div><dt>Menu subtotal</dt><dd><Money centavos={calculation.grossCentavos} /></dd></div>
        {calculation.merchantDiscountCentavos > 0 ? (
          <div><dt>Merchant savings</dt><dd>-<Money centavos={calculation.merchantDiscountCentavos} /></dd></div>
        ) : null}
        <div><dt>Eligible amount</dt><dd><Money centavos={calculation.eligibleBaseCentavos} /></dd></div>
        <div><dt>VAT exemption</dt><dd>-<Money centavos={calculation.vatExemptCentavos} /></dd></div>
        <div><dt>{label} discount</dt><dd>-<Money centavos={calculation.discountCentavos} /></dd></div>
        <div className="cm-calculation__total"><dt>Amount due</dt><dd><Money centavos={calculation.payableCentavos} /></dd></div>
      </dl>
    </section>
  );
}
