"use client";

import { Button, Money } from "@quickdish/ui";
import type { QuoteState } from "./use-cart-quote";

interface PromotionQuoteProps {
  state: QuoteState;
  /** Asks the server for this cart again. */
  onRetry(): void;
}

/**
 * What the restaurant's deals take off this cart, as the server priced it. The amounts are never calculated
 * here: the diner sees the menu subtotal, any item a deal adds at its menu price, each deal by the name it was
 * published with, the savings and what is due. Checkout prices and evaluates again, which the note below says
 * plainly.
 */
export function PromotionQuote({ state, onRetry }: PromotionQuoteProps) {
  if (state.kind === "idle") return null;
  if (state.kind === "loading") {
    return (
      <p className="cm-notice-card" role="status">
        Checking today’s deals…
      </p>
    );
  }
  if (state.kind === "failed") {
    return (
      <div className={`cm-notice-card cm-notice-card--${state.reason === "stale-cart" ? "danger" : "warning"}`} role="alert">
        <p>
          {state.reason === "stale-cart"
            ? "Something on the menu changed. Go back to the menu to review your order."
            : "We couldn’t check today’s deals just now. Your order is still priced when you pay."}
        </p>
        <Button variant="secondary" onClick={onRetry}>
          Try again
        </Button>
      </div>
    );
  }

  const { quote } = state;
  if (quote.merchantDiscountCentavos === 0 && quote.promotions.length === 0) return null;
  return (
    <section className="cm-savings" aria-labelledby="cm-savings-title" aria-live="polite">
      <h2 className="cm-savings__title" id="cm-savings-title">
        Deals on this order
      </h2>
      <dl className="cm-savings__rows">
        <div>
          <dt>Menu subtotal</dt>
          <dd>
            <Money centavos={quote.grossCentavos} />
          </dd>
        </div>
        {quote.rewardLines.map((reward, index) => (
          <div key={`reward:${index}:${reward.productId}`}>
            <dt>
              {reward.quantity} × {reward.productName}{" "}
              <span className="cm-savings__offer">
                {reward.discountCentavos === reward.quantity * reward.unitPriceCentavos ? "free" : "reduced"} with {reward.promotionName}
              </span>
            </dt>
            <dd>
              <Money centavos={reward.quantity * reward.unitPriceCentavos} />
            </dd>
          </div>
        ))}
        {quote.promotions.map((promotion, index) => (
          <div key={`${index}:${promotion.name}`}>
            <dt>
              {promotion.name} <span className="cm-savings__offer">{promotion.offer}</span>
            </dt>
            <dd>
              -<Money centavos={promotion.discountCentavos} />
            </dd>
          </div>
        ))}
        <div className="cm-savings__saved">
          <dt>Merchant savings</dt>
          <dd>
            -<Money centavos={quote.merchantDiscountCentavos} />
          </dd>
        </div>
        <div className="cm-savings__due">
          <dt>Amount due</dt>
          <dd>
            <Money centavos={quote.postPromotionSubtotalCentavos} />
          </dd>
        </div>
      </dl>
      <p className="cm-savings__hint">Deals are confirmed again when you pay. A deal that ends before then is simply not applied.</p>
    </section>
  );
}
