"use client";

import { paymentMethodLabel, paymentMethodSentence } from "./settings-view";
import type { PaymentMethod } from "./settings-view";

interface PaymentMethodsCardProps {
  supported: readonly PaymentMethod[];
  selected: readonly PaymentMethod[];
  busy: boolean;
  onChange(methods: PaymentMethod[]): void;
}

/**
 * Which of the methods the restaurant's PayMongo setup supports are offered at checkout. The setup is the
 * ceiling: nothing outside `supported` can be chosen here, and the server checks it again.
 */
export function PaymentMethodsCard({ supported, selected, busy, onChange }: PaymentMethodsCardProps) {
  const ready = supported.length > 0;
  const none = ready && selected.length === 0;

  function toggle(method: PaymentMethod, checked: boolean) {
    const next = checked ? [...selected, method] : selected.filter((current) => current !== method);
    onChange(supported.filter((current) => next.includes(current)));
  }

  return (
    <section className="qst-card" aria-labelledby="qst-payments-title">
      <div className="qst-card__head">
        <h2 id="qst-payments-title">Payment methods</h2>
        <p>{ready ? `Your PayMongo setup supports ${paymentMethodSentence(supported)}.` : "Your PayMongo setup isn't ready yet. Ask QuickDish support to finish it."}</p>
      </div>
      {ready && (
        <>
          <fieldset className="qst-methods">
            <legend className="qa-sr-only">Payment methods to offer at checkout</legend>
            {supported.map((method) => (
              <label className="qst-check" key={method}>
                <input type="checkbox" checked={selected.includes(method)} disabled={busy} onChange={(event) => toggle(method, event.target.checked)} />
                <span>{paymentMethodLabel(method)}</span>
              </label>
            ))}
          </fieldset>
          {none && <p className="qst-error" role="alert">Choose at least one payment method.</p>}
        </>
      )}
    </section>
  );
}
