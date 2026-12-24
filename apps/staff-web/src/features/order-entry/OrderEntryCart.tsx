"use client";

import { Minus, Plus, Trash2 } from "lucide-react";
import { formatPhp } from "../shared/format";
import { MAX_LINES, cartPreviewCentavos, cartUnitCount } from "./order-entry-view";
import type { CartLine } from "./order-entry-view";

interface OrderEntryCartProps {
  lines: readonly CartLine[];
  busy: boolean;
  onQuantityChange: (key: string, quantity: number) => void;
  onNoteChange: (key: string, note: string) => void;
}

/**
 * The order being keyed: its lines, their quantities and the note the kitchen reads. The running total is a
 * preview of the menu value only — it knows nothing of promotions, a Senior Citizen or PWD benefit, VAT or the
 * service charge — so it is labelled as one, and the amount the customer owes is the server's own figure shown
 * after the order is created.
 */
export function OrderEntryCart({ lines, busy, onQuantityChange, onNoteChange }: Readonly<OrderEntryCartProps>) {
  const units = cartUnitCount(lines);

  if (lines.length === 0) {
    return <p className="qoe-cart__empty">Tap an item to start this order.</p>;
  }

  return (
    <div className="qoe-cart">
      <ul className="qoe-cart__lines" aria-label="Order lines">
        {lines.map((line) => (
          <li key={line.key} data-testid="order-entry-line">
            <div className="qoe-cart__head">
              <span className="qoe-cart__name">{line.name}</span>
              <span className="qo-money">{formatPhp(line.unitPriceCentavos * line.quantity)}</span>
            </div>
            {line.modifiers.length > 0 ? (
              <p className="qoe-cart__options">{line.modifiers.map((modifier) => `${modifier.group}: ${modifier.name}`).join(" · ")}</p>
            ) : null}
            <div className="qoe-cart__controls">
              <span className="qoe-stepper">
                <button type="button" className="qd-focusable" aria-label={`One less ${line.name}`} disabled={busy} onClick={() => onQuantityChange(line.key, line.quantity - 1)}>
                  {line.quantity === 1 ? <Trash2 aria-hidden="true" /> : <Minus aria-hidden="true" />}
                </button>
                <output aria-label={`${line.name} quantity`}>{line.quantity}</output>
                <button type="button" className="qd-focusable" aria-label={`One more ${line.name}`} disabled={busy || line.quantity >= 99} onClick={() => onQuantityChange(line.key, line.quantity + 1)}>
                  <Plus aria-hidden="true" />
                </button>
              </span>
              <label className="qoe-cart__note">
                <span className="qd-sr-only">Note for {line.name}</span>
                <input type="text" maxLength={140} placeholder="Note for the kitchen" value={line.note} disabled={busy} onChange={(event) => onNoteChange(line.key, event.target.value)} />
              </label>
            </div>
          </li>
        ))}
      </ul>

      <div className="qoe-cart__summary">
        <p className="qoe-cart__total">
          <span>Menu value · {units} {units === 1 ? "item" : "items"}</span>
          <strong className="qo-money" data-testid="order-entry-preview-total">{formatPhp(cartPreviewCentavos(lines))}</strong>
        </p>
        <p className="qoe-cart__hint">
          Deals, Senior Citizen and PWD discounts, VAT and the service charge are worked out by QuickDish when the
          order is created.
        </p>
        {lines.length >= MAX_LINES ? <p className="qoe-cart__hint" role="status">This order is at the {MAX_LINES}-line limit.</p> : null}
      </div>
    </div>
  );
}
