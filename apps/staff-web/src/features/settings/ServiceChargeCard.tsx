"use client";

import { MAX_SERVICE_CHARGE_PERCENT, serviceChargeError } from "./settings-view";

interface ServiceChargeCardProps {
  /** The percentage as the administrator typed it. Empty means the restaurant charges none. */
  percent: string;
  busy: boolean;
  onChange(percent: string): void;
}

/**
 * The dine-in service charge. It is off until an administrator sets a rate, and changing the rate only
 * affects orders placed afterwards, because every order snapshots the rate in force when it was created. The
 * field is a plain percentage because that is how a restaurant states it on its menu; the form turns it into
 * exact basis points before sending, so the money path never sees a decimal.
 */
export function ServiceChargeCard({ percent, busy, onChange }: ServiceChargeCardProps) {
  const error = serviceChargeError(percent);
  const off = percent.trim() === "" || percent.trim() === "0";

  return (
    <section className="qst-card" aria-labelledby="qst-service-charge-title">
      <div className="qst-card__head">
        <h2 id="qst-service-charge-title">Service charge</h2>
        <p>Add a service charge to every order. Diners see it as its own line before they pay.</p>
      </div>
      <div className="qst-field">
        <label htmlFor="qst-service-charge">Service charge rate</label>
        <input
          id="qst-service-charge"
          inputMode="decimal"
          value={percent}
          maxLength={5}
          placeholder="0"
          disabled={busy}
          aria-invalid={error ? true : undefined}
          aria-describedby={error ? "qst-service-charge-error" : "qst-service-charge-hint"}
          onChange={(event) => onChange(event.target.value)}
        />
        <p className="qst-hint" id="qst-service-charge-hint">
          {off
            ? `Leave this empty to charge nothing. Enter up to ${MAX_SERVICE_CHARGE_PERCENT}%, for example 10.`
            : "Charged on the amount a diner owes for food and drink, after any deal and any Senior or PWD discount. Orders already placed keep the rate they were created with."}
        </p>
        {error && <p className="qst-error" id="qst-service-charge-error" role="alert">{error}</p>}
      </div>
    </section>
  );
}
