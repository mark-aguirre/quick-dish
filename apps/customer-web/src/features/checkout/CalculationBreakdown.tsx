import { Money, serviceChargeLabel } from "@quickdish/ui";
import { statutoryClaimLabel } from "../order/order-model";
import type { StatutoryClaimType } from "../order/order-model";
import type { DiscountSelection } from "./checkout-client";

export interface CalculationBreakdownValue {
  grossCentavos: number;
  /** What the restaurant's own deals granted on this order. Zero when the statutory option was selected alone. */
  merchantDiscountCentavos: number;
  eligibleBaseCentavos: number;
  vatExemptCentavos: number;
  discountCentavos: number;
  payableCentavos: number;
  /** The rate the order snapshotted, in basis points. Zero when the restaurant charges no service charge. */
  serviceChargeRateBasisPoints: number;
  serviceChargeCentavos: number;
  /** `payableCentavos + serviceChargeCentavos`: what the diner pays. */
  amountDueCentavos: number;
}

/** The reasons where a second lawful option was actually weighed, so a comparison sentence is true (R3). */
const COMPARED: ReadonlySet<DiscountSelection["reason"]> = new Set([
  "MERCHANT_LOWER_PAYABLE",
  "STATUTORY_LOWER_PAYABLE",
  "EQUAL_PAYABLE_STATUTORY_PREFERRED",
  "CUSTOMER_SELECTED_STATUTORY",
  "CUSTOMER_SELECTED_MERCHANT",
]);

/**
 * The one explanation of what the diner is charged, for both customer surfaces. The merchant deal and the
 * statutory benefit are alternatives on the same eligible amount, so this lists what the selected option
 * granted, names what the other option would have given, and says which comparison decided it.
 *
 * A null selection means there was nothing to choose between: an order with no claim, or a historical
 * QUICKDISH_CALCULATION_2.0 order whose amounts were calculated before the selection rule existed. Both
 * render their stored amounts with no comparison.
 */
export function CalculationBreakdown({ calculation, claimType, selection, provisional = false }: Readonly<{
  calculation: CalculationBreakdownValue;
  claimType: StatutoryClaimType | null;
  selection: DiscountSelection | null;
  provisional?: boolean;
}>) {
  const benefit = claimType === null ? "Senior / PWD" : statutoryClaimLabel(claimType);
  const merchantSelected = selection?.selectedOption === "MERCHANT";
  const statutoryGranted = !merchantSelected;

  return (
    <section className="cm-calculation" aria-label={provisional ? "Estimated price calculation" : "Final price calculation"}>
      <h3>{provisional ? "Estimated amount" : "Amount due"}</h3>
      <dl>
        <div><dt>Menu subtotal</dt><dd><Money centavos={calculation.grossCentavos} /></dd></div>
        {calculation.merchantDiscountCentavos > 0 ? (
          <div><dt>Merchant savings</dt><dd>-<Money centavos={calculation.merchantDiscountCentavos} /></dd></div>
        ) : null}
        {statutoryGranted ? (
          <>
            <div><dt>Eligible amount</dt><dd><Money centavos={calculation.eligibleBaseCentavos} /></dd></div>
            <div><dt>VAT exemption</dt><dd>-<Money centavos={calculation.vatExemptCentavos} /></dd></div>
            <div><dt>{benefit} discount</dt><dd>-<Money centavos={calculation.discountCentavos} /></dd></div>
          </>
        ) : null}
        <NotAppliedRow benefit={benefit} selection={selection} />
        {/*
          The service charge is added after both discount options, because it is charged on what the diner
          owes for food and drink: whichever option gave them more, the charge follows that amount down.
        */}
        {calculation.serviceChargeCentavos > 0 ? (
          <div><dt>{serviceChargeLabel(calculation.serviceChargeRateBasisPoints)}</dt><dd><Money centavos={calculation.serviceChargeCentavos} /></dd></div>
        ) : null}
        <div className="cm-calculation__total"><dt>Amount due</dt><dd><Money centavos={calculation.amountDueCentavos} /></dd></div>
      </dl>
      {selection && COMPARED.has(selection.reason) ? (
        <p className="cm-calculation__why">{comparisonSentence(benefit, selection)}</p>
      ) : null}
      <SplitSentence benefit={benefit} selection={selection} />
    </section>
  );
}

/**
 * What the option that was not selected would have taken off, named rather than priced into the total. It
 * appears only where a second lawful option was actually weighed: a claim that was refused, or an order the
 * statutory benefit grants nothing on, forgoes nothing the diner could have had, and the rejection surface
 * carries that explanation. R2 then suppresses the row when the amount is zero, so a diner who never had a
 * deal never reads "Deal not applied -₱0.00".
 */
function NotAppliedRow({ benefit, selection }: Readonly<{ benefit: string; selection: DiscountSelection | null }>) {
  if (!selection || !COMPARED.has(selection.reason)) return null;
  if (selection.selectedOption === "MERCHANT") {
    if (selection.statutoryBenefitForgoneCentavos === 0) return null;
    return <div><dt>{benefit} benefit not applied</dt><dd><Money centavos={selection.statutoryBenefitForgoneCentavos} /></dd></div>;
  }
  if (selection.merchantDiscountForgoneCentavos === 0) return null;
  return <div><dt>Deal not applied</dt><dd><Money centavos={selection.merchantDiscountForgoneCentavos} /></dd></div>;
}

/** The sentence for the one reason that decided the outcome. Selected amount first, forgone amount second. */
function comparisonSentence(benefit: string, selection: DiscountSelection) {
  const merchant = <Money centavos={selection.merchantPayableCentavos} />;
  const statutory = <Money centavos={selection.statutoryPayableCentavos} />;
  switch (selection.reason) {
    case "MERCHANT_LOWER_PAYABLE":
      return <>Today’s deal gave you more than the {benefit} benefit on this order ({merchant} instead of {statutory}).</>;
    case "STATUTORY_LOWER_PAYABLE":
      return <>The {benefit} benefit gave you more than today’s deal on this order ({statutory} instead of {merchant}).</>;
    case "CUSTOMER_SELECTED_STATUTORY":
      return <>You chose the {benefit} benefit ({statutory}) instead of today’s deal ({merchant}).</>;
    case "CUSTOMER_SELECTED_MERCHANT":
      return <>You chose today’s deal ({merchant}) instead of the {benefit} benefit ({statutory}).</>;
    default:
      return <>Today’s deal and the {benefit} benefit came to the same amount, so your {benefit} benefit was applied.</>;
  }
}

/**
 * The reward and bundle split: exactly one of four sentences, or none. The wording is deliberately neutral
 * about campaign type, because `excludedRewardLineCount` counts a reward line, a line inside a bundle and an
 * ordinary purchased line a Buy-one-get-one campaign discounted alike, and records no type per line.
 */
function SplitSentence({ benefit, selection }: Readonly<{ benefit: string; selection: DiscountSelection | null }>) {
  if (!selection) return null;
  const excluded = selection.excludedRewardLineCount > 0;
  const statutoryGranted = selection.selectedOption === "STATUTORY";
  let sentence: string | null = null;
  if (excluded && statutoryGranted) {
    sentence = `Items priced by a deal keep that deal. The ${benefit} discount applies to your other eligible items.`;
  } else if (selection.reason === "NO_STATUTORY_BENEFIT") {
    if (excluded) {
      sentence = `Items priced by a deal keep that deal. The ${benefit} discount cannot also be applied to them, so no ${benefit} discount applies to this order.`;
    } else if (selection.customerPreference === "STATUTORY") {
      sentence = `No items on this order qualify for the ${benefit} benefit, so today’s deal was applied instead.`;
    } else {
      sentence = `No items on this order qualify for the ${benefit} benefit.`;
    }
  }
  return sentence === null ? null : <p className="cm-calculation__split">{sentence}</p>;
}
