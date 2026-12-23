"use client";

import { ArrowDown, ArrowUp, Pencil, QrCode } from "lucide-react";
import { useDemoControlProps } from "../shared/demo";
import type { Chair } from "./table-view";

interface ChairListProps {
  tableLabel: string;
  chairs: readonly Chair[];
  selectedId?: string;
  onSelect(chair: Chair): void;
  onEdit(chair: Chair): void;
  onMove(index: number, direction: -1 | 1): void;
}

export function ChairList({ tableLabel, chairs, selectedId, onSelect, onEdit, onMove }: ChairListProps) {
  const demo = useDemoControlProps();
  return (
    <ul className="qt-chair-list" role="list" aria-label={`Chairs at ${tableLabel}`}>
      {chairs.map((chair, index) => (
        <li className="qt-chair-row" data-selected={chair.id === selectedId ? "true" : undefined} key={chair.id}>
          <button className="qt-chair-row__main qd-focusable" type="button" onClick={() => onSelect(chair)}>
            <strong>{chair.label}</strong>
            <span>{tableLabel}</span>
            <small data-enabled={chair.orderingEnabled ? "true" : "false"}>{chair.orderingEnabled ? "Ordering enabled" : "Ordering disabled"}</small>
          </button>
          <div className="qt-chair-row__actions">
            <button className="qd-focusable" type="button" onClick={() => onSelect(chair)} aria-label={`View QR for ${chair.label}`}><QrCode aria-hidden="true" /><span>View QR</span></button>
            <button className="qd-focusable" type="button" {...demo} onClick={() => onEdit(chair)} aria-label={`Edit ${chair.label}`}><Pencil aria-hidden="true" /><span>Edit</span></button>
            <button className="qd-focusable" type="button" disabled={index === 0} {...demo} onClick={() => onMove(index, -1)} aria-label={`Move ${chair.label} up`}><ArrowUp aria-hidden="true" /></button>
            <button className="qd-focusable" type="button" disabled={index === chairs.length - 1} {...demo} onClick={() => onMove(index, 1)} aria-label={`Move ${chair.label} down`}><ArrowDown aria-hidden="true" /></button>
          </div>
        </li>
      ))}
    </ul>
  );
}
