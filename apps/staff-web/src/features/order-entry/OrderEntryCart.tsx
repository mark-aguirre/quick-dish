"use client";

import { MessageSquare, Minus, Plus, Trash2 } from "lucide-react";
import { useEffect, useRef, useState } from "react";
import { formatPhp } from "../shared/format";
import { MAX_LINES, cartPreviewCentavos, cartUnitCount } from "./order-entry-view";
import type { CartLine } from "./order-entry-view";

interface OrderEntryCartProps {
  lines: readonly CartLine[];
  busy: boolean;
  channel: "TAKEOUT" | "DINE_IN_STAFF";
  tableLabel?: string;
  roundMode?: boolean;
  tabLabel?: string;
  /** The key of a line that was just added or incremented — triggers highlight and scroll into view. */
  highlightedKey?: string;
  /** Increments each time the same line is tapped again, so the highlight re-triggers. */
  highlightVersion?: number;
  onQuantityChange: (key: string, quantity: number) => void;
  onNoteChange: (key: string, note: string) => void;
}

/**
 * The order being keyed: its lines, their quantities and the note the kitchen reads. The running total is a
 * preview of the menu value only — it knows nothing of promotions, a Senior Citizen or PWD benefit, VAT or the
 * service charge — so it is labelled as one, and the amount the customer owes is the server's own figure shown
 * after the order is created.
 */
export function OrderEntryCart({
  lines,
  busy,
  highlightedKey,
  highlightVersion,
  onQuantityChange,
  onNoteChange,
}: Readonly<OrderEntryCartProps>) {
  const units = cartUnitCount(lines);
  const [editingNoteKey, setEditingNoteKey] = useState<string | null>(null);
  const lineRefs = useRef<Map<string, HTMLLIElement>>(new Map());
  const [activeHighlight, setActiveHighlight] = useState<string | null>(null);
  const lastHighlightRef = useRef<{ key: string; version: number } | null>(null);

  // Trigger highlight and scroll when highlightedKey changes or version increments (repeat tap).
  useEffect(() => {
    if (!highlightedKey) return;
    // Avoid re-triggering on the same key+version combo
    if (lastHighlightRef.current?.key === highlightedKey && lastHighlightRef.current.version === highlightVersion) return;
    lastHighlightRef.current = { key: highlightedKey, version: highlightVersion ?? 0 };

    const element = lineRefs.current.get(highlightedKey);
    if (element) {
      // scrollIntoView may not exist in test environments (jsdom)
      element.scrollIntoView?.({ behavior: "auto", block: "nearest" });
      setActiveHighlight(highlightedKey);
      // Clear highlight after animation completes (or static highlight duration for reduced motion)
      const timer = window.setTimeout(() => setActiveHighlight(null), 600);
      return () => window.clearTimeout(timer);
    }
  }, [highlightedKey, highlightVersion]);

  if (lines.length === 0) {
    return (
      <div className="qoe-cart">
        <p className="qoe-cart__empty">Tap an item to start this order.</p>
      </div>
    );
  }

  return (
    <div className="qoe-cart">
      {/* Polite aria-live region for screen reader announcements */}
      <div className="qd-sr-only" aria-live="polite" aria-atomic="true">
        {activeHighlight && lines.find((l) => l.key === activeHighlight)
          ? `${lines.find((l) => l.key === activeHighlight)?.name} added to order`
          : null}
      </div>
      <ul className="qoe-cart__lines" aria-label="Order lines">
        {lines.map((line) => {
          const hasNote = line.note.trim().length > 0;
          const isEditingNote = editingNoteKey === line.key;
          const isHighlighted = activeHighlight === line.key;

          return (
            <li
              key={line.key}
              ref={(el) => { if (el) lineRefs.current.set(line.key, el); else lineRefs.current.delete(line.key); }}
              className={isHighlighted ? "qoe-cart__line--highlighted" : undefined}
              data-testid="order-entry-line"
            >
              <div className="qoe-cart__row">
                <span className="qoe-cart__name">{line.name}</span>
                <span className="qoe-stepper">
                  <button
                    type="button"
                    className="qd-focusable"
                    aria-label={line.quantity === 1 ? `Remove ${line.name}` : `One less ${line.name}`}
                    disabled={busy}
                    onClick={() => onQuantityChange(line.key, line.quantity - 1)}
                  >
                    {line.quantity === 1 ? <Trash2 aria-hidden="true" /> : <Minus aria-hidden="true" />}
                  </button>
                  <output aria-label={`${line.name} quantity`}>{line.quantity}</output>
                  <button
                    type="button"
                    className="qd-focusable"
                    aria-label={`One more ${line.name}`}
                    disabled={busy || line.quantity >= 99}
                    onClick={() => onQuantityChange(line.key, line.quantity + 1)}
                  >
                    <Plus aria-hidden="true" />
                  </button>
                </span>
                <button
                  type="button"
                  className={`qoe-cart__note-btn qd-focusable${hasNote ? " qoe-cart__note-btn--active" : ""}`}
                  aria-label={hasNote ? `Edit kitchen note for ${line.name}` : `Add kitchen note for ${line.name}`}
                  aria-pressed={isEditingNote}
                  disabled={busy}
                  onClick={() => setEditingNoteKey(isEditingNote ? null : line.key)}
                >
                  <MessageSquare aria-hidden="true" />
                </button>
                <span className="qoe-cart__price qo-money">{formatPhp(line.unitPriceCentavos * line.quantity)}</span>
              </div>

              {line.modifiers.length > 0 ? (
                <p className="qoe-cart__options">{line.modifiers.map((modifier) => `${modifier.group}: ${modifier.name}`).join(" · ")}</p>
              ) : null}

              {hasNote && !isEditingNote ? (
                <p className="qoe-cart__note-display">Kitchen note: {line.note}</p>
              ) : null}

              {isEditingNote ? (
                <label className="qoe-cart__note-input">
                  <span className="qd-sr-only">Note for {line.name}</span>
                  <input
                    type="text"
                    maxLength={140}
                    placeholder="Note for the kitchen"
                    value={line.note}
                    disabled={busy}
                    autoFocus
                    onChange={(event) => onNoteChange(line.key, event.target.value)}
                    onBlur={() => setEditingNoteKey(null)}
                    onKeyDown={(event) => {
                      if (event.key === "Enter" || event.key === "Escape") {
                        setEditingNoteKey(null);
                      }
                    }}
                  />
                </label>
              ) : null}
            </li>
          );
        })}
      </ul>

      <div className="qoe-cart__summary">
        <p className="qoe-cart__total">
          <span>Menu value · {units} {units === 1 ? "item" : "items"}</span>
          <strong className="qo-money" data-testid="order-entry-preview-total">{formatPhp(cartPreviewCentavos(lines))}</strong>
        </p>
        <p className="qoe-cart__hint">
          Discounts, VAT and service charge calculated at checkout.
        </p>
        {lines.length >= MAX_LINES ? <p className="qoe-cart__hint" role="status">This order is at the {MAX_LINES}-line limit.</p> : null}
      </div>
    </div>
  );
}
