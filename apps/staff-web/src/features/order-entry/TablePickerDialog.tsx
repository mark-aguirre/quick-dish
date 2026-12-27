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
 * Shortens a table label for display: "Table 5" becomes "Table 05", plain numbers get zero-padded to 2 digits,
 * and anything else passes through as-is. The underlying data is unchanged.
 */
function formatTableLabel(label: string): string {
  // If the label is a plain number, zero-pad to 2 digits and prefix with "Table".
  if (/^\d+$/.test(label)) {
    return `Table ${label.padStart(2, "0")}`;
  }
  // If the label is "Table N" or "table N", normalize to "Table NN".
  const match = label.match(/^table\s+(\d+)$/i);
  if (match) {
    return `Table ${match[1].padStart(2, "0")}`;
  }
  return label;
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
        {/* Screen-reader-only count for accessibility; visual "Chosen" label removed per design. */}
        <p className="qd-sr-only" aria-live="polite">
          {tables.find((table) => table.id === tableId)
            ? `Selected: ${formatTableLabel(tables.find((table) => table.id === tableId)!.label)}`
            : `${tables.length} ${tables.length === 1 ? "table" : "tables"}`}
        </p>
        <div className="qoe-tables__grid" role="radiogroup" aria-label="Table">
          {tables.map((table) => {
            const isSelected = tableId === table.id;
            return (
              <label key={table.id} className={`qoe-tables__btn${isSelected ? " qoe-tables__btn--selected" : ""}`}>
                <input
                  type="radio"
                  name="order-table"
                  checked={isSelected}
                  onChange={() => onChoose(table.id)}
                />
                <span className="qoe-tables__label">{formatTableLabel(table.label)}</span>
                {isSelected ? (
                  <span className="qoe-tables__check" data-testid="order-entry-table-check" aria-hidden="true">
                    <Check focusable="false" strokeWidth={3} />
                  </span>
                ) : null}
              </label>
            );
          })}
          {tables.length === 0 ? <p className="qoe-tables__empty">No active tables.</p> : null}
        </div>
      </fieldset>
    </AccessibleDialog>
  );
}
