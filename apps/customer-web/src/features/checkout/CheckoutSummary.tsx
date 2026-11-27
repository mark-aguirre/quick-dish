"use client";

import Link from "next/link";
import { Button, Money } from "@quickdish/ui";
import type { CheckoutPolicy } from "../../lib/checkout-policy";
import { useCart } from "../cart/CartProvider";
import { lineKey } from "../cart/cart-reducer";
import { checkoutFailureMessage } from "./checkout-messages";
import { MAX_CHECKOUT_LINES, buildCheckoutRequest, checkoutFingerprint, newClientRequestId } from "./checkout-request";
import { getClientRequestId, getSessionStorage } from "./checkout-storage";
import { PaymentRedirect } from "./PaymentRedirect";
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

/**
 * The last look before paying: every line, the total from the cart, and one Pay action. The browser sends
 * ids, quantities, notes and modifier ids only. When the server prices the order differently the diner sees
 * the new total and must continue on purpose. The cart stays until the order status says it was paid.
 */
export function CheckoutSummary({ scene, menuVersion, restaurantName, tableLabel, chairLabel, policy, navigate }: CheckoutSummaryProps) {
  const cart = useCart();
  const { phase, start, confirm } = useCheckoutStart({ scene, menuVersion, policy });
  const empty = cart.items.length === 0;
  const tooMany = cart.items.length > MAX_CHECKOUT_LINES;
  const busy = phase.kind === "starting";
  const leaving = phase.kind === "redirecting" || phase.kind === "confirm-total";

  function pay() {
    if (empty || tooMany) return;
    const storage = getSessionStorage();
    const clientRequestId = storage ? getClientRequestId(storage, scene, checkoutFingerprint(cart.items)) : newClientRequestId();
    void start(buildCheckoutRequest(cart.items, clientRequestId), cart.totalCentavos);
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
          </>
        )}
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
        {phase.kind === "redirecting" ? <PaymentRedirect checkoutUrl={phase.checkoutUrl} policy={policy} navigate={navigate} /> : null}
      </main>
      {empty ? null : (
        <footer className="cm-co__bar">
          <p className="cm-cart__total">
            <span>Total</span>
            <Money centavos={phase.kind === "confirm-total" ? phase.started.amountCentavos : cart.totalCentavos} />
          </p>
          {phase.kind === "confirm-total" ? (
            <Button onClick={confirm}>Continue to payment</Button>
          ) : (
            <Button loading={busy} disabled={tooMany || leaving} onClick={pay}>
              {busy ? (
                "Starting payment…"
              ) : (
                <>
                  Pay <Money centavos={cart.totalCentavos} />
                </>
              )}
            </Button>
          )}
        </footer>
      )}
    </div>
  );
}
