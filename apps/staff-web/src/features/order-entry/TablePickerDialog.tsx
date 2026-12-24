"use client";

import { Check, X } from "lucide-react";
import { AccessibleDialog } from "../shared/AccessibleDialog";

export interface OrderEntryTable {
  id: string;
  label: string;
  active: boolean;
}

interface TablePickerDialogProps {
  tables: readonly OrderEntryTable[];
  tableId: string;
  disabled: boolean;
  onChoose: (tableId: string) => void;
  onClose: () => void;
}

/**
 * Which table a dine-in order is for. A restaurant's whole floor is tiles rather than a dropdown, so the cashier
 * taps the table they are standing at; the chosen one carries a check as well as the fill, because a fill alone
 * is not a state that can be read under counter lighting or without colour vision.
 *
 * Choosing closes the dialog: naming the table is the only thing to do here.
 */
export function TablePickerDialog({ tables, tableId, disabled, onChoose, onClose }: Readonly<TablePickerDialogProps>) {
  return (
    <AccessibleDialog className="qoe-table-dialog" labelledBy="order-entry-table-title" onClose={onClose}>
      <header className="qoe-dialog__header">
        <h2 id="order-entry-table-title">Choose a table</h2>
        <button className="qoe-dialog__close qd-focusable" type="button" aria-label="Close" onClick={onClose}>
          <X aria-hidden="true" focusable="false" />
        </button>
      </header>

      <fieldset className="qoe-tables" disabled={disabled}>
        <legend className="qd-sr-only">Table</legend>
        <p className="qoe-tables__chosen" aria-live="polite">
          {tables.find((table) => table.id === tableId)
            ? `Chosen: ${tables.find((table) => table.id === tableId)?.label}`
            : `${tables.length} ${tables.length === 1 ? "table" : "tables"}`}
        </p>
        <div className="qoe-tables__list">
          {tables.map((table) => (
            <label key={table.id} className="qoe-tile qoe-tables__option">
              <input
                type="radio"
                name="order-table"
                checked={tableId === table.id}
                onChange={() => onChoose(table.id)}
              />
              <span>{table.label}</span>
              {/* The chosen table says so with a mark as well as the fill; the radio carries it for a screen reader. */}
              {tableId === table.id ? (
                <span className="qoe-tables__check" data-testid="order-entry-table-check" aria-hidden="true">
                  <Check focusable="false" strokeWidth={3} />
                </span>
              ) : null}
            </label>
          ))}
          {tables.length === 0 ? <p className="qoe-grid__empty">No active tables.</p> : null}
        </div>
      </fieldset>
    </AccessibleDialog>
  );
}
