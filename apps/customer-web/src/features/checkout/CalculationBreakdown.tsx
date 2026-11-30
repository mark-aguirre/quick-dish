import { Money } from "@quickdish/ui";

export interface CalculationBreakdownValue {
  grossCentavos: number;
  eligibleBaseCentavos: number;
  vatExemptCentavos: number;
  discountCentavos: number;
  payableCentavos: number;
}

export function CalculationBreakdown({ calculation, label, provisional = false }: Readonly<{
  calculation: CalculationBreakdownValue;
  label: string;
  provisional?: boolean;
}>) {
  return (
    <section className="cm-calculation" aria-label={provisional ? "Estimated price calculation" : "Final price calculation"}>
      <h2>{provisional ? "Estimated amount" : "Amount due"}</h2>
      <dl>
        <div><dt>Gross</dt><dd><Money centavos={calculation.grossCentavos} /></dd></div>
        <div><dt>Eligible amount</dt><dd><Money centavos={calculation.eligibleBaseCentavos} /></dd></div>
        <div><dt>VAT exemption</dt><dd>-<Money centavos={calculation.vatExemptCentavos} /></dd></div>
        <div><dt>{label} discount</dt><dd>-<Money centavos={calculation.discountCentavos} /></dd></div>
        <div className="cm-calculation__total"><dt>Amount due</dt><dd><Money centavos={calculation.payableCentavos} /></dd></div>
      </dl>
    </section>
  );
}
