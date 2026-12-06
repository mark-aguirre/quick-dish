"use client";

import { useId } from "react";
import { Money } from "@quickdish/ui";
import { statutoryClaimLabel } from "../order/order-model";
import type { StatutoryClaimType } from "../order/order-model";
import { noStatutoryBenefit } from "../promotions/promotion-schema";
import type { StatutoryComparison } from "../promotions/promotion-schema";
import type { DiscountPreference } from "./checkout-request";

interface DiscountChoiceProps {
  /** What each option would cost this cart, as the server priced it. */
  comparison: StatutoryComparison;
  /** The claim the diner is making, which is what names their benefit. */
  claimType: StatutoryClaimType;
  /** The preference recorded so far. `BEST` means they have not chosen, so the recommendation is shown. */
  preference: DiscountPreference;
  onChange: (preference: DiscountPreference) => void;
}

/**
 * Lets an eligible diner choose which of the two lawful discounts to take, before they check out. The two
 * are alternatives on the same eligible amount, never a stack, so this is a choice between them rather than
 * a toggle on either.
 *
 * <p>The statutory benefit is always selectable. The restaurant's deal is disabled, with the reason shown,
 * whenever it costs more than the benefit: the law does not allow it and the server refuses it, so the
 * control never offers an option the diner would be refused for.
 */
export function DiscountChoice({ comparison, claimType, preference, onChange }: Readonly<DiscountChoiceProps>) {
  const titleId = useId();
  const reasonId = useId();
  const benefit = statutoryClaimLabel(claimType);
  // BEST is "no choice yet", so the recommendation is what the diner is about to get and what is shown as
  // selected. Picking either row records that explicit choice, which is what staff later see.
  const effective = preference === "BEST" ? comparison.recommendedOption : preference;
  const merchantBlocked = !comparison.merchantSelectable;
  const noBenefitPossible = noStatutoryBenefit(comparison);

  return (
    <fieldset className="cm-choice" role="radiogroup" aria-labelledby={titleId}>
      <legend className="cm-choice__legend" id={titleId}>Which discount to use</legend>
      <div className="cm-choice__options">
        <label className="cm-choice__option" data-selected={effective === "STATUTORY" || undefined}>
          <input
            type="radio"
            name="discount-preference"
            value="STATUTORY"
            checked={effective === "STATUTORY"}
            onChange={() => onChange("STATUTORY")}
          />
          <span className="cm-choice__copy">
            <span className="cm-choice__title">{benefit} discount</span>
            <span className="cm-choice__amount">Pay <Money centavos={comparison.statutoryPayableCentavos} /></span>
          </span>
          {comparison.recommendedOption === "STATUTORY" ? <span className="cm-choice__tag">Recommended</span> : null}
        </label>
        <label className="cm-choice__option" data-selected={effective === "MERCHANT" || undefined} data-disabled={merchantBlocked || undefined}>
          <input
            type="radio"
            name="discount-preference"
            value="MERCHANT"
            checked={effective === "MERCHANT"}
            disabled={merchantBlocked}
            aria-describedby={merchantBlocked ? reasonId : undefined}
            onChange={() => onChange("MERCHANT")}
          />
          <span className="cm-choice__copy">
            <span className="cm-choice__title">Today’s restaurant deal</span>
            <span className="cm-choice__amount">Pay <Money centavos={comparison.merchantPayableCentavos} /></span>
          </span>
          {comparison.recommendedOption === "MERCHANT" ? <span className="cm-choice__tag">Recommended</span> : null}
        </label>
      </div>
      {merchantBlocked ? (
        <p className="cm-choice__reason" id={reasonId}>
          Today’s deal costs more than your {benefit} discount, so it cannot be used instead.
        </p>
      ) : null}
      {/*
        When a deal has priced every eligible line there is no benefit left to grant, so asking for it cannot
        change what this order costs. Both options stay selectable, as design 11.2 requires, and this says
        plainly what the two equal amounts would otherwise imply a choice about.
      */}
      {noBenefitPossible ? (
        <p className="cm-choice__note">
          No items on this order qualify for your {benefit} discount, so today’s deal will be used either way.
        </p>
      ) : comparison.excludedRewardLineCount > 0 ? (
        <p className="cm-choice__note">
          {comparison.excludedRewardLineCount === 1
            ? "1 item is already priced by a restaurant deal, so your discount does not apply to it."
            : `${comparison.excludedRewardLineCount} items are already priced by a restaurant deal, so your discount does not apply to them.`}
        </p>
      ) : null}
    </fieldset>
  );
}
