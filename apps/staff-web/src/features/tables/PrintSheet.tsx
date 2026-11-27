"use client";

import { X } from "lucide-react";
import { useEffect } from "react";
import { createPortal } from "react-dom";

export interface PrintableQr {
  id: string;
  tableLabel: string;
  chairLabel: string;
  url: string;
}

interface PrintSheetProps { restaurant: string; cards: readonly PrintableQr[]; onClose: () => void }

export function PrintSheet({ restaurant, cards, onClose }: PrintSheetProps) {
  useEffect(() => { const timer = window.setTimeout(() => window.print(), 120); return () => window.clearTimeout(timer); }, []);
  useEffect(() => {
    function onKeyDown(event: KeyboardEvent) { if (event.key === "Escape") onClose(); }
    document.addEventListener("keydown", onKeyDown);
    return () => document.removeEventListener("keydown", onKeyDown);
  }, [onClose]);
  if (typeof document === "undefined") return null;
  const countLabel = `${cards.length} ${cards.length === 1 ? "chair" : "chairs"}`;
  return createPortal(
    <section className="qt-print" aria-label={`Print preview for ${countLabel}`}>
      <div className="qt-print__bar">
        <p>Print preview · {countLabel}</p>
        <button className="qt-print__close qd-focusable" type="button" onClick={onClose}><X aria-hidden="true" /> Close print view</button>
      </div>
      <div className="qt-print__sheet">
        {cards.map((card) => (
          <article className="qt-print__card" key={card.id}>
            <p className="qt-print__restaurant">{restaurant}</p>
            <p className="qt-print__table">{card.tableLabel}</p>
            <p className="qt-print__label">{card.chairLabel}</p>
            {/* eslint-disable-next-line @next/next/no-img-element */}
            <img className="qt-print__qr" src={card.url} alt={`QR code for ${card.tableLabel} · ${card.chairLabel}`} />
            <p className="qt-print__hint">Scan to order from this seat.</p>
          </article>
        ))}
      </div>
    </section>, document.body,
  );
}
