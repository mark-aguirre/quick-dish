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
  /**
   * Whether today's deals priced this cart at all. False means there is no second option to choose, so
   * nothing is offered: the comparison would otherwise price and name a deal the restaurant is not running.
   */
  merchantDealApplies: boolean;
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
 * control never offers an option the diner would be refused for. On a cart no deal applies to there is no
 * second option at all, so no choice is offered and the payment summary states the benefit on its own.
 */
export function DiscountChoice({ comparison, merchantDealApplies, claimType, preference, onChange }: Readonly<DiscountChoiceProps>) {
  const titleId = useId();
  const reasonId = useId();
  const benefit = statutoryClaimLabel(claimType);
  const merchantBlocked = !comparison.merchantSelectable;
  // BEST is "no choice yet", so the recommendation is what the diner is about to get and what is shown as
  // selected. Picking either row records that explicit choice, which is what staff later see. A recorded
  // deal the server would now refuse is shown the same way, because checkout sends the recommendation in
  // its place, and the control must not present as selected the option the order will not use.
  const effective = preference === "BEST" || (preference === "MERCHANT" && merchantBlocked)
    ? comparison.recommendedOption
    : preference;
  const noBenefitPossible = noStatutoryBenefit(comparison);

  if (!merchantDealApplies) return null;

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
        When no benefit can be granted, asking for it cannot change what this order costs, so this says
        plainly what the two equal amounts would otherwise imply a choice about. Both options stay
        selectable, as design 11.2 requires. Which sentence is true depends on why nothing can be granted:
        a deal has priced the eligible lines, or the order has no eligible line at all. Design 11.1 splits
        them the same way, so the breakdown after payment explains this cart the way this does before it.
      */}
      {noBenefitPossible && comparison.excludedRewardLineCount > 0 ? (
        <p className="cm-choice__note">
          Items priced by a deal keep that deal. The {benefit} discount cannot also be applied to them, so no {benefit} discount applies to this order.
        </p>
      ) : noBenefitPossible ? (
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
