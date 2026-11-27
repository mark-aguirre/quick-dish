"use client";

import { X } from "lucide-react";
import { useEffect } from "react";
import { createPortal } from "react-dom";

export interface PrintableQr {
  id: string;
  label: string;
  /** Object URL of the QR the API generated for this table. */
  url: string;
}

interface PrintSheetProps {
  restaurant: string;
  cards: readonly PrintableQr[];
  onClose: () => void;
}

/**
 * The print-friendly layout: one card per table with the restaurant name, the table name, the QR code and a
 * short scanning line. It is rendered next to the console shell and the stylesheet prints this sheet alone,
 * so no navigation, filter or action ends up on paper.
 */
export function PrintSheet({ restaurant, cards, onClose }: PrintSheetProps) {
  useEffect(() => {
    const timer = window.setTimeout(() => window.print(), 120);
    return () => window.clearTimeout(timer);
  }, []);

  useEffect(() => {
    function onKeyDown(event: KeyboardEvent) {
      if (event.key === "Escape") onClose();
    }
    document.addEventListener("keydown", onKeyDown);
    return () => document.removeEventListener("keydown", onKeyDown);
  }, [onClose]);

  if (typeof document === "undefined") return null;

  return createPortal(
    <section className="qt-print" aria-label={`Print preview for ${cards.length === 1 ? cards[0].label : `${cards.length} tables`}`}>
      <div className="qt-print__bar">
        <p>
          Print preview · {cards.length === 1 ? cards[0].label : `${cards.length} table QR codes`}
        </p>
        <button className="qt-print__close qd-focusable" type="button" data-autofocus onClick={onClose}>
          <X aria-hidden="true" />
          Close print view
        </button>
      </div>
      <div className="qt-print__sheet">
        {cards.map((card) => (
          <article className="qt-print__card" key={card.id}>
            <p className="qt-print__restaurant">{restaurant}</p>
            <p className="qt-print__label">{card.label}</p>
            {/* A blob URL cannot go through next/image. */}
            {/* eslint-disable-next-line @next/next/no-img-element */}
            <img className="qt-print__qr" src={card.url} alt={`QR code for ${card.label}`} />
            <p className="qt-print__hint">Scan to see the menu and order from your seat.</p>
          </article>
        ))}
      </div>
    </section>,
    document.body,
  );
}
