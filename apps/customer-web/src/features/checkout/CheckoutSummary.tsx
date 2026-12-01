"use client";

import Link from "next/link";
import { useRef, useState, useSyncExternalStore } from "react";
import { Button, Money } from "@quickdish/ui";
import type { CheckoutPolicy } from "../../lib/checkout-policy";
import { useCart } from "../cart/CartProvider";
import { bundleItems, bundleTotal, lineKey } from "../cart/cart-reducer";
import type { CartBundle } from "../cart/cart-reducer";
import { checkoutFailureMessage } from "./checkout-messages";
import { MAX_CHECKOUT_LINES, buildCheckoutRequest, checkoutFingerprint, newClientRequestId } from "./checkout-request";
import type { StatutoryClaimInput } from "./checkout-request";
import { CalculationBreakdown } from "./CalculationBreakdown";
import { getClientRequestId, getSessionStorage, loadPendingClaimPointer } from "./checkout-storage";
import { PaymentRedirect } from "./PaymentRedirect";
import { PromoCodeField } from "../promotions/PromoCodeField";
import { PromotionQuote } from "../promotions/PromotionQuote";
import { useCartQuote } from "../promotions/use-cart-quote";
import { StatutoryClaimForm } from "./StatutoryClaimForm";
import { useCheckoutStart } from "./use-checkout-start";

interface CheckoutSummaryProps {
  scene: string;
  menuVersion: number;
  restaurantName: string;
  tableLabel: string;
  chairLabel: string;
  policy: CheckoutPolicy;
  /** Opens the hosted checkout; tests replace it. */
  navigate?: (url: string) => void;
}

const noSubscription = () => () => undefined;

/** How many order lines the filled bundles add, because the per-order line limit counts them too. */
function bundleLineCount(bundles: readonly CartBundle[]): number {
  return bundles.reduce((count, bundle) => count + bundleItems(bundle).length, 0);
}

/**
 * The last look before paying: every line, the total from the cart, and one Pay action. The browser sends
 * ids, quantities, notes and modifier ids only. When the server prices the order differently the diner sees
 * the new total and must continue on purpose. The cart stays until the order status says it was paid.
 */
export function CheckoutSummary({ scene, menuVersion, restaurantName, tableLabel, chairLabel, policy, navigate }: CheckoutSummaryProps) {
  const cart = useCart();
  const [statutoryClaim, setStatutoryClaim] = useState<StatutoryClaimInput | null>(null);
  const [promoCode, setPromoCode] = useState<string | null>(null);
  const claimRequest = useRef<{ fingerprint: string; clientRequestId: string } | undefined>(undefined);
  const { phase, start, confirm } = useCheckoutStart({ scene, menuVersion, policy });
  const quote = useCartQuote({ scene, items: cart.items, promoCode, bundles: cart.bundles });
  const cartFingerprint = checkoutFingerprint(cart.items, null, null, cart.bundles);
  const restoredPendingOrderId = useSyncExternalStore(noSubscription, () => {
    const storage = getSessionStorage();
    return storage ? loadPendingClaimPointer(storage, scene, menuVersion, cartFingerprint)?.orderId ?? "" : "";
  }, () => "") || undefined;
  const empty = cart.items.length === 0 && cart.bundles.length === 0;
  const tooMany = cart.items.length + bundleLineCount(cart.bundles) > MAX_CHECKOUT_LINES;
  const claimValid = statutoryClaim === null || [statutoryClaim.customerName, statutoryClaim.idType, statutoryClaim.idReference]
    .every((value) => value.trim().length > 0 && !/[\u0000-\u001f\u007f]/.test(value));
  const busy = phase.kind === "starting";
  const restoredPending = phase.kind === "idle" ? restoredPendingOrderId : undefined;
  const leaving = phase.kind === "redirecting" || phase.kind === "confirm-total" || phase.kind === "awaiting-verification"
    || phase.kind === "order-confirmed" || restoredPending !== undefined;
  // The server's price for this cart when it has one; until then, the menu total the diner has been reading.
  const dueCentavos = quote.state.kind === "ready" ? quote.state.quote.postPromotionSubtotalCentavos : cart.totalCentavos;
  const codeOutcome = quote.state.kind === "ready" ? quote.state.quote.promoCode.outcome : "NOT_ENTERED";

  function pay() {
    if (empty || tooMany || !claimValid) return;
    const storage = getSessionStorage();
    const fingerprint = checkoutFingerprint(cart.items, statutoryClaim, promoCode, cart.bundles);
    let clientRequestId: string;
    if (statutoryClaim) {
      if (claimRequest.current?.fingerprint !== fingerprint) claimRequest.current = { fingerprint, clientRequestId: newClientRequestId() };
      clientRequestId = claimRequest.current.clientRequestId;
    } else {
      clientRequestId = storage ? getClientRequestId(storage, scene, fingerprint) : newClientRequestId();
    }
    void start(buildCheckoutRequest(cart.items, clientRequestId, statutoryClaim, promoCode, cart.bundles), dueCentavos);
  }

  return (
    <div className="cm-app cm-co">
      <header className="cm-co__header">
        <Link className="cm-co__back" href={`/t/${scene}`} prefetch={false}>
          <span aria-hidden="true">‹</span> Back to menu
        </Link>
        <h1 className="cm-co__title">Review and pay</h1>
        <p className="cm-co__where">
          {restaurantName} · {tableLabel} · {chairLabel}
        </p>
      </header>
      <main className="cm-co__body">
        {empty ? (
          <p className="cm-empty">Your order is empty. Add dishes from the menu to pay for them.</p>
        ) : (
          <>
            <ul className="cm-co__lines">
              {cart.bundles.map((bundle) => (
                <li key={bundle.instanceId} className="cm-co__line cm-co__line--bundle">
                  <span className="cm-co__qty">1 ×</span>
                  <div className="cm-co__copy">
                    <p className="cm-line__name">{bundle.name}</p>
                    <p className="cm-line__detail">
                      {bundleItems(bundle)
                        .map((item) => (item.selectedModifiers.length === 0 ? item.productName : `${item.productName} (${item.selectedModifiers.map((modifier) => modifier.name).join(", ")})`))
                        .join(", ")}
                    </p>
                  </div>
                  <Money centavos={bundleTotal(bundle)} className="cm-co__price" />
                </li>
              ))}
              {cart.items.map((line) => (
                <li key={lineKey(line)} className="cm-co__line">
                  <span className="cm-co__qty">{line.quantity} ×</span>
                  <div className="cm-co__copy">
                    <p className="cm-line__name">{line.productName}</p>
                    {line.selectedModifiers.length > 0 ? <p className="cm-line__detail">{line.selectedModifiers.map((modifier) => modifier.name).join(", ")}</p> : null}
                    {line.note ? <p className="cm-line__detail">Note: {line.note}</p> : null}
                  </div>
                  <Money centavos={line.unitPriceCentavos * line.quantity} className="cm-co__price" />
                </li>
              ))}
            </ul>
            <p className="cm-co__hint">Prices are checked again when you pay. The final price is confirmed before you are sent to PayMongo.</p>
            {tooMany ? <p className="cm-notice-card cm-notice-card--danger">An order can have up to {MAX_CHECKOUT_LINES} different items. Remove some from the menu to continue.</p> : null}
            {leaving ? null : (
              <>
                <PromotionQuote state={quote.state} onRetry={quote.retry} />
                <PromoCodeField
                  appliedCode={promoCode}
                  outcome={codeOutcome}
                  busy={quote.state.kind === "loading" || busy}
                  onApply={setPromoCode}
                  onRemove={() => setPromoCode(null)}
                />
              </>
            )}
          </>
        )}
        {empty || restoredPending ? null : <StatutoryClaimForm value={statutoryClaim} onChange={setStatutoryClaim} />}
        {restoredPending ? (
          <div className="cm-notice-card cm-notice-card--warning" role="status">
            <p>Verification in progress. Your request is still waiting for restaurant review.</p>
            <Link className="qd-button qd-button--primary qd-focusable cm-order__action" href={`/order/${restoredPending}`}>View verification status</Link>
          </div>
        ) : null}
        {!claimValid ? <p className="cm-notice-card cm-notice-card--danger" role="alert">Enter the customer name and identification details to request this discount.</p> : null}
        {busy ? (
          <p className="cm-notice-card" role="status">
            Starting payment…
          </p>
        ) : null}
        {phase.kind === "failed" ? (
          <p className="cm-notice-card cm-notice-card--danger" role="alert">
            {checkoutFailureMessage(phase.failure, { retryAfterSeconds: phase.retryAfterSeconds })}
          </p>
        ) : null}
        {phase.kind === "confirm-total" ? (
          <div className="cm-notice-card cm-notice-card--warning" role="alert">
            <p>
              The total changed. Your order now comes to <Money centavos={phase.started.amountCentavos} className="cm-co__strong" />. You saw <Money centavos={phase.displayedCentavos} />.
            </p>
            <p>Your order is saved. Continue only if the new total is fine.</p>
          </div>
        ) : null}
        {phase.kind === "order-confirmed" ? (
          <div className="cm-notice-card cm-notice-card--success" role="status">
            <p>Your order is confirmed. Today’s deals covered the whole amount, so there is nothing to pay.</p>
            <Link className="qd-button qd-button--primary qd-focusable cm-order__action" href={`/order/${phase.started.orderId}`}>View your order</Link>
          </div>
        ) : null}
        {phase.kind === "awaiting-verification" ? (
          <div className="cm-notice-card cm-notice-card--warning" role="status">
            <p>Your order is waiting for restaurant verification. Payment has not started.</p>
            <CalculationBreakdown calculation={phase.started.calculation} label={statutoryClaim?.type === "SENIOR_CITIZEN" ? "Senior Citizen" : "PWD"} provisional />
            <Link className="qd-button qd-button--primary qd-focusable cm-order__action" href={`/order/${phase.started.orderId}`}>View verification status</Link>
          </div>
        ) : null}
        {phase.kind === "redirecting" ? <PaymentRedirect checkoutUrl={phase.checkoutUrl} policy={policy} navigate={navigate} /> : null}
      </main>
      {empty ? null : (
        <footer className="cm-co__bar">
          <p className="cm-cart__total">
            <span>Total</span>
            <Money
              centavos={
                phase.kind === "confirm-total" || phase.kind === "awaiting-verification" || phase.kind === "order-confirmed"
                  ? phase.started.amountCentavos
                  : dueCentavos
              }
            />
          </p>
          {phase.kind === "confirm-total" ? (
            <Button onClick={confirm}>Continue to payment</Button>
          ) : phase.kind === "awaiting-verification" || phase.kind === "order-confirmed" || restoredPending ? null : (
            <Button loading={busy} disabled={tooMany || !claimValid || leaving} onClick={pay}>
              {busy ? (
                "Starting payment…"
              ) : statutoryClaim ? (
                "Submit for verification"
              ) : (
                <>
                  Pay <Money centavos={dueCentavos} />
                </>
              )}
            </Button>
          )}
        </footer>
      )}
    </div>
  );
}
