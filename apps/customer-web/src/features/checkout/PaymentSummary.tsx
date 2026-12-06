"use client";

import { Button, Money } from "@quickdish/ui";
import { CheckIcon } from "../../components/icons";
import { statutoryClaimLabel } from "../order/order-model";
import type { StatutoryClaimType } from "../order/order-model";
import { noStatutoryBenefit } from "../promotions/promotion-schema";
import type { QuoteState } from "../promotions/use-cart-quote";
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
  const totalCentavos = authoritativeCalculation?.payableCentavos ?? quote?.postPromotionSubtotalCentavos ?? fallbackSubtotalCentavos;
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
          <div className="cm-payment__total">
            <dt>{provisional ? "Estimated total" : "Total to pay"}</dt>
            <dd><Money centavos={totalCentavos} /></dd>
          </div>
        </dl>
      )}
      {comparison ? (
        <div className="cm-payment__compare">
          <p className="cm-payment__compare-title">Your discount options</p>
          <p>
            With your {benefit} discount you pay <Money centavos={comparison.statutoryPayableCentavos} />. With today’s
            restaurant deal you pay <Money centavos={comparison.merchantPayableCentavos} />.{" "}
            {noStatutoryBenefit(comparison)
              ? <>No items on this order qualify for your {benefit} discount, so today’s deal will be used.</>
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
          {/*
            The clamp line explains why the recorded choice changed; the sentence above is the only statement
            of which discount will be used, so the two never read as two competing claims.
          */}
          {preferenceClamped ? (
            <p>Today’s deal now costs more than your {benefit} discount, so it can’t be kept on this order.</p>
          ) : null}
          {comparison.excludedRewardLineCount > 0 && !noStatutoryBenefit(comparison) ? (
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
          <p>{quoteState.reason === "stale-cart"
            ? "Something on the menu changed. Go back to the menu to review your order."
            : "We couldn’t check today’s deals just now. Your order is still priced when you pay."}</p>
          <Button variant="secondary" onClick={onRetry}>Try again</Button>
        </div>
      ) : null}
    </section>
  );
}
