"use client";

import type { OrderingMode } from "./settings-view";

interface OrderingModeCardProps {
  mode: OrderingMode;
  busy: boolean;
  onChange(mode: OrderingMode): void;
}

const MODES: readonly (readonly [OrderingMode, string, string])[] = [
  ["PAY_PER_ORDER", "Pay per order", "Every order is its own bill. Diners pay before the kitchen starts, and a chair QR code starts that diner's own checkout."],
  ["TABLE_TAB", "Table tab", "A chair QR code joins the table's tab. Each order goes to the kitchen at once as a round, and the table settles one bill at the end."],
];

/**
 * Which payment model the restaurant runs. The two never run side by side, because a table's staff cannot be
 * asked to hold both in their heads at once, and the switch is refused while any tab is still open.
 */
export function OrderingModeCard({ mode, busy, onChange }: Readonly<OrderingModeCardProps>) {
  return (
    <section className="qst-card" aria-labelledby="qst-ordering-mode-title">
      <div className="qst-card__head">
        <h2 id="qst-ordering-mode-title">Ordering mode</h2>
        <p>How diners pay for what they order.</p>
      </div>
      <fieldset className="qst-modes">
        <legend className="qd-sr-only">Ordering mode</legend>
        {MODES.map(([value, label, hint]) => (
          <label key={value} className="qst-mode" data-selected={mode === value || undefined}>
            <input
              type="radio"
              name="qst-ordering-mode"
              value={value}
              checked={mode === value}
              disabled={busy}
              onChange={() => onChange(value)}
            />
            <span className="qst-mode__label">{label}</span>
            <small>{hint}</small>
          </label>
        ))}
      </fieldset>
      <p className="qst-hint">You can switch the ordering mode once every tab is closed. Orders and tabs already placed keep the model they were created under.</p>
    </section>
  );
}
