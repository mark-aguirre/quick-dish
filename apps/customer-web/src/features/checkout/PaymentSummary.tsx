"use client";

import { Button, Money, serviceChargeLabel } from "@quickdish/ui";
import { CheckIcon } from "../../components/icons";
import { statutoryClaimLabel } from "../order/order-model";
import type { StatutoryClaimType } from "../order/order-model";
import { DEFAULT_ORDERING_PAUSED_MESSAGE } from "../../lib/ordering-paused";
import { merchantDealApplies, noStatutoryBenefit } from "../promotions/promotion-schema";
import type { QuoteFailureReason, QuoteState } from "../promotions/use-cart-quote";
import { CalculationBreakdown } from "./CalculationBreakdown";
import type { CalculationBreakdownValue } from "./CalculationBreakdown";
import type { DiscountSelection } from "./checkout-client";
import type { DiscountPreference } from "./checkout-request";

interface PaymentSummaryProps {
  quoteState: QuoteState;
  fallbackSubtotalCentavos: number;
  authoritativeCalculation?: CalculationBreakdownValue;
  /** The claim this page submitted, which is what names the benefit. Null on every order without one. */
  claimType: StatutoryClaimType | null;
  /** The recorded choice between the merchant and the statutory option. Null on every order without a claim. */
  selection: DiscountSelection | null;
  /**
   * Which discount the diner asked for on the claim this page holds: `BEST` while they have not chosen, and
   * null on every order without a claim. The comparison block states the option this value makes effective,
   * so a diner who has chosen is never told the other one will be used.
   */
  preference?: DiscountPreference | null;
  /** True when the recorded `MERCHANT` choice stopped being lawful, so this checkout sends `BEST` instead. */
  preferenceClamped?: boolean;
  /** True while restaurant review can still change a statutory discount. */
  provisional?: boolean;
  onRetry(): void;
}

/**
 * Server-priced discounts and the amount due, with the cart total as a stable loading fallback. Once a
 * claimed order has been priced, `CalculationBreakdown` supplies every row instead, because it is the one
 * place that explains which of the two lawful options was selected and why.
 */
export function PaymentSummary({ quoteState, fallbackSubtotalCentavos, authoritativeCalculation, claimType, selection, preference = null, preferenceClamped = false, provisional = false, onRetry }: PaymentSummaryProps) {
  const quote = quoteState.kind === "ready" ? quoteState.quote : undefined;
  const subtotalCentavos = authoritativeCalculation?.grossCentavos ?? quote?.grossCentavos ?? fallbackSubtotalCentavos;
  const merchantSavingsCentavos = authoritativeCalculation?.merchantDiscountCentavos ?? quote?.merchantDiscountCentavos ?? 0;
  const vatExemptCentavos = authoritativeCalculation?.vatExemptCentavos ?? 0;
  const statutoryDiscountCentavos = authoritativeCalculation?.discountCentavos ?? 0;
  // The service charge is on top of the food and drink, so it is its own row and the total includes it. The
  // quote states the rate and the amount before any order exists, which is what makes it visible before payment.
  const serviceChargeCentavos = authoritativeCalculation?.serviceChargeCentavos ?? quote?.serviceChargeCentavos ?? 0;
  const serviceChargeRateBasisPoints = authoritativeCalculation?.serviceChargeRateBasisPoints ?? quote?.serviceChargeRateBasisPoints ?? 0;
  const totalCentavos = authoritativeCalculation?.amountDueCentavos ?? quote?.amountDueCentavos ?? fallbackSubtotalCentavos;
  const totalSavingsCentavos = merchantSavingsCentavos + vatExemptCentavos + statutoryDiscountCentavos;
  const showAdvisoryDetails = authoritativeCalculation === undefined && quote !== undefined;
  const showMerchantSavingsRow = merchantSavingsCentavos > 0 && (!showAdvisoryDetails || (quote?.promotions.length ?? 0) === 0);
  // A selection exists only once a claimed order has been priced, and only then does the breakdown have
  // something to explain. Every order without a claim keeps the rows below, unchanged.
  const explained = authoritativeCalculation !== undefined && selection !== null;
  const benefit = claimType === null ? "Senior / PWD" : statutoryClaimLabel(claimType);
  // Before any order exists, the quote already prices both lawful options for a diner who stated a claim
  // type. Showing it here is what makes the comparison, the recommendation and the lines a deal has already
  // priced visible BEFORE checkout rather than only on the breakdown afterwards.
  const comparison = showAdvisoryDetails ? quote?.statutoryComparison ?? null : null;
  // The comparison is priced from the claim intent alone, so a cart at a restaurant with no applicable
  // campaign still carries a merchant candidate: the cart at catalog price. Nothing about a deal is stated
  // for that cart. The benefit estimate is, because this block is the only place it appears before payment.
  const dealApplies = quote !== undefined && merchantDealApplies(quote);
  // No benefit can be granted on this cart, and whether a deal priced the eligible lines is what decides
  // which explanation of that is true (design 11.1).
  const noBenefit = comparison !== null && noStatutoryBenefit(comparison);
  const dealLocked = comparison !== null && comparison.excludedRewardLineCount > 0;

  return (
    <section className="cm-co-card cm-payment" aria-labelledby="cm-payment-title" aria-live="polite">
      <h2 className="cm-co-card__title" id="cm-payment-title">Payment summary</h2>
      {explained && authoritativeCalculation ? (
        <CalculationBreakdown calculation={authoritativeCalculation} claimType={claimType} selection={selection} provisional={provisional} />
      ) : (
        <dl className="cm-payment__rows">
          <div>
            <dt>Subtotal</dt>
            <dd><Money centavos={subtotalCentavos} /></dd>
          </div>
          {showAdvisoryDetails && quote ? quote.rewardLines.map((reward, index) => (
            <div key={`reward:${index}:${reward.productId}`}>
              <dt>{reward.quantity} × {reward.productName}</dt>
              <dd><Money centavos={reward.quantity * reward.unitPriceCentavos} /></dd>
            </div>
          )) : null}
          {showAdvisoryDetails && quote ? quote.promotions.map((promotion, index) => (
            <div className="cm-payment__discount" key={`${index}:${promotion.name}`}>
              <dt>{promotion.name}</dt>
              <dd>−<Money centavos={promotion.discountCentavos} /></dd>
            </div>
          )) : null}
          {showMerchantSavingsRow ? (
            <div className="cm-payment__discount cm-payment__savings-row">
              <dt>Restaurant discounts</dt>
              <dd>−<Money centavos={merchantSavingsCentavos} /></dd>
            </div>
          ) : null}
          {vatExemptCentavos > 0 ? (
            <div className="cm-payment__discount">
              <dt>VAT exemption</dt>
              <dd>−<Money centavos={vatExemptCentavos} /></dd>
            </div>
          ) : null}
          {statutoryDiscountCentavos > 0 ? (
            <div className="cm-payment__discount">
              <dt>Senior / PWD discount</dt>
              <dd>−<Money centavos={statutoryDiscountCentavos} /></dd>
            </div>
          ) : null}
          {serviceChargeCentavos > 0 ? (
            <div>
              <dt>{serviceChargeLabel(serviceChargeRateBasisPoints)}</dt>
              <dd><Money centavos={serviceChargeCentavos} /></dd>
            </div>
          ) : null}
          <div className="cm-payment__total">
            <dt>{provisional ? "Estimated total" : "Total to pay"}</dt>
            <dd><Money centavos={totalCentavos} /></dd>
          </div>
        </dl>
      )}
      {comparison ? (
        <div className="cm-payment__compare">
          <p className="cm-payment__compare-title">{dealApplies ? "Your discount options" : `Your ${benefit} discount`}</p>
          {dealApplies ? (
            <p>
              With your {benefit} discount you pay <Money centavos={comparison.statutoryPayableCentavos} />. With today’s
              restaurant deal you pay <Money centavos={comparison.merchantPayableCentavos} />.{" "}
              {/*
                A cart a deal has priced every eligible line of is explained by the split sentence below, in
                the words design 11.1 gives the breakdown after payment. Nothing here may say that no item
                qualifies, because those items do qualify: a deal priced them.
              */}
              {noBenefit
                ? dealLocked ? null : <>No items on this order qualify for your {benefit} discount, so today’s deal will be used.</>
                : preferenceClamped
                  ? <>We will use your {benefit} discount.</>
                  : preference === "STATUTORY"
                    ? <>You chose your {benefit} discount, so we will use it.</>
                    : preference === "MERCHANT"
                      ? <>You chose today’s deal, so we will use it.</>
                      : comparison.recommendedOption === "STATUTORY"
                        ? <>We will use your {benefit} discount unless you choose the deal.</>
                        : <>We will use today’s deal unless you choose your {benefit} discount.</>}
            </p>
          ) : (
            <p>
              {noBenefit
                ? <>No items on this order qualify for your {benefit} discount.</>
                : <>With your {benefit} discount you pay <Money centavos={comparison.statutoryPayableCentavos} />. We will use it.</>}
            </p>
          )}
          {/*
            The clamp line explains why the recorded choice changed; the sentence above is the only statement
            of which discount will be used, so the two never read as two competing claims. With no deal on
            the cart there is nothing that could have become the dearer option, and the sentence above
            already states the one discount that will be used, so the line is not shown.
          */}
          {dealApplies && preferenceClamped ? (
            <p>Today’s deal now costs more than your {benefit} discount, so it can’t be kept on this order.</p>
          ) : null}
          {noBenefit && dealLocked ? (
            <p>Items priced by a deal keep that deal. The {benefit} discount cannot also be applied to them, so no {benefit} discount applies to this order.</p>
          ) : dealLocked ? (
            <p>
              {comparison.excludedRewardLineCount === 1
                ? <>1 item is already priced by a restaurant deal, so your {benefit} discount does not apply to it.</>
                : <>{comparison.excludedRewardLineCount} items are already priced by a restaurant deal, so your {benefit} discount does not apply to them.</>}
            </p>
          ) : null}
        </div>
      ) : null}
      {/*
        While the claim is pending every amount above is conditional on verification, and a rejection grants
        the restaurant deal instead — so the caption names what a rejection costs rather than only warning
        that the total can move. The fallback payable is already in hand as the merchant candidate, so this
        needs no extra call. Before the server has priced the claim there is no selection and no amount to
        name, which is the one case that keeps the generic caption.
      */}
      {provisional ? (
        <p className="cm-payment__provisional">
          {selection !== null
            ? <>This is the amount if your {benefit} ID is accepted. If it is not, today’s deal applies instead and you will pay <Money centavos={selection.merchantPayableCentavos} />.</>
            : "This total may change after the restaurant reviews your discount."}
        </p>
      ) : null}
      {totalSavingsCentavos > 0 ? (
        <p className="cm-payment__saved" role="status">
          <span className="cm-payment__saved-icon" aria-hidden="true"><CheckIcon /></span>
          <span>{provisional ? <>Estimated savings: <Money centavos={totalSavingsCentavos} /> if your discount is approved.</> : <>You’re saving <Money centavos={totalSavingsCentavos} /> on this order.</>}</span>
        </p>
      ) : null}
      {authoritativeCalculation === undefined && quoteState.kind === "loading" ? <p className="cm-payment__status" role="status">Checking today’s deals…</p> : null}
      {authoritativeCalculation === undefined && quoteState.kind === "failed" ? (
        <div className={`cm-payment__status cm-notice-card cm-notice-card--${quoteState.reason === "stale-cart" ? "danger" : "warning"}`} role="alert">
          <p>{quoteState.reason === "ordering-paused" ? quoteState.message ?? DEFAULT_ORDERING_PAUSED_MESSAGE : quoteFailureMessage(quoteState.reason, quoteState.retryAfterSeconds)}</p>
          {/* Asking again cannot clear a pause, so the diner is not offered a control that would do nothing. */}
          {quoteState.reason === "ordering-paused" ? null : <Button variant="secondary" onClick={onRetry}>Try again</Button>}
        </div>
      ) : null}
    </section>
  );
}

/** What the diner reads when the price could not be checked: what happened, that the order is safe, and what to do. */
function quoteFailureMessage(reason: Exclude<QuoteFailureReason, "ordering-paused">, retryAfterSeconds: number | undefined): string {
  switch (reason) {
    case "stale-cart":
      return "Something on the menu changed. Go back to the menu to review your order.";
    case "rate-limited":
      return `Too many attempts. Try again ${retryAfterSeconds === undefined ? "in a moment" : `in ${retryAfterSeconds} ${retryAfterSeconds === 1 ? "second" : "seconds"}`}. Your order is still priced when you pay.`;
    case "unavailable":
      return "We couldn’t check today’s deals just now. Your order is still priced when you pay.";
  }
}
