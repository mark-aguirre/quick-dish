"use client";

import { Check, Ellipsis, Pencil, QrCode } from "lucide-react";
import { TableIllustration } from "./TableIllustration";
import { TableStatusBadge } from "./TableStatusBadge";
import { seatsLabel, type TableView } from "./table-view";

interface TableCardProps {
  table: TableView;
  selected: boolean;
  busy: boolean;
  onSelect: () => void;
  onEdit: () => void;
  onRegenerate: () => void;
  onToggleService: () => void;
}

/** One table on the floor: how it looks, how many it seats, what state it is in, and its two daily actions. */
export function TableCard({ table, selected, busy, onSelect, onEdit, onRegenerate, onToggleService }: TableCardProps) {
  const titleId = `table-${table.id}-name`;
  const seats = seatsLabel(table.seats);

  function closeMenu(event: React.MouseEvent<HTMLButtonElement>) {
    event.currentTarget.closest("details")?.removeAttribute("open");
  }

  return (
    <article
      className="qt-card"
      data-selected={selected ? "true" : undefined}
      data-status={table.status}
      aria-labelledby={titleId}
      aria-busy={busy || undefined}
      onClick={onSelect}
    >
      <div className="qt-card__media">
        <TableIllustration seats={table.seats} status={table.status} />
      </div>

      <div className="qt-card__body">
        <h3 className="qt-card__name" id={titleId}>{table.label}</h3>
        {seats && <p className="qt-card__seats">{seats}</p>}
        <TableStatusBadge status={table.status} describedTable={table.label} />
      </div>

      <details className="qt-card__menu">
        <summary className="qt-card__more qd-focusable" aria-label={`More actions for ${table.label}`}>
          <Ellipsis aria-hidden="true" />
        </summary>
        <div className="qt-card__menu-panel">
          <button
            type="button"
            disabled={busy}
            onClick={(event) => {
              closeMenu(event);
              onRegenerate();
            }}
          >
            Regenerate QR code
          </button>
          <button
            className="qt-card__menu-danger"
            type="button"
            disabled={busy}
            onClick={(event) => {
              closeMenu(event);
              onToggleService();
            }}
          >
            {table.active ? "Take out of service" : "Return to service"}
          </button>
        </div>
      </details>

      <div className="qt-card__footer">
        <button
          className="qt-card__qr qd-focusable"
          type="button"
          aria-pressed={selected}
          onClick={onSelect}
        >
          {selected ? <Check aria-hidden="true" /> : <QrCode aria-hidden="true" />}
          View QR
        </button>
        <button className="qt-card__edit qd-focusable" type="button" disabled={busy} onClick={onEdit}>
          <Pencil aria-hidden="true" />
          Edit
        </button>
      </div>
    </article>
  );
}
