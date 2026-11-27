"use client";

import { Check, Ellipsis, Pencil, Printer, Users } from "lucide-react";
import { TableIllustration } from "./TableIllustration";
import { TableStatusBadge } from "./TableStatusBadge";
import { chairSummary, type TableView } from "./table-view";

interface TableCardProps {
  table: TableView;
  selected: boolean;
  busy: boolean;
  onSelect: () => void;
  onPrint: () => void;
  onEdit: () => void;
  onToggleService: () => void;
}

export function TableCard({ table, selected, busy, onSelect, onPrint, onEdit, onToggleService }: TableCardProps) {
  const titleId = `table-${table.id}-name`;
  return (
    <article className="qt-card" data-selected={selected ? "true" : undefined} data-status={table.status} aria-labelledby={titleId} aria-busy={busy || undefined}>
      <button className="qt-card__select qd-focusable" type="button" onClick={onSelect} aria-label={`Select ${table.label}`} />
      <div className="qt-card__media"><TableIllustration seats={table.chairCount} status={table.status} /></div>
      <div className="qt-card__body">
        <h3 className="qt-card__name" id={titleId}>{table.label}</h3>
        <p className="qt-card__seats">{chairSummary(table)}</p>
        <TableStatusBadge status={table.status} describedTable={table.label} />
      </div>
      <details className="qt-card__menu">
        <summary className="qt-card__more qd-focusable" aria-label={`More actions for ${table.label}`}><Ellipsis aria-hidden="true" /></summary>
        <div className="qt-card__menu-panel">
          <button type="button" disabled={busy} onClick={(event) => { event.currentTarget.closest("details")?.removeAttribute("open"); onToggleService(); }}>
            {table.active ? "Take table out of service" : "Return table to service"}
          </button>
        </div>
      </details>
      <div className="qt-card__footer">
        <button className="qt-card__qr qd-focusable" type="button" aria-pressed={selected} onClick={onSelect}>
          {selected ? <Check aria-hidden="true" /> : <Users aria-hidden="true" />} View chairs
        </button>
        <button className="qt-card__edit qd-focusable" type="button" onClick={onPrint}><Printer aria-hidden="true" /> Print all</button>
        <button className="qt-card__edit qd-focusable" type="button" disabled={busy} onClick={onEdit}><Pencil aria-hidden="true" /> Edit table</button>
      </div>
    </article>
  );
}
