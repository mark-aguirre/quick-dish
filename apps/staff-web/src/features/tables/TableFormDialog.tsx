"use client";

import type { components } from "@quickdish/api-client";
import { X } from "lucide-react";
import { type FormEvent, useState } from "react";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { AdminApiError, adminRequest } from "../shared/admin-api";
import { tableSchema } from "../shared/admin-schemas";

type Table = components["schemas"]["Table"];

interface TableFormDialogProps {
  /** The table being renamed, or nothing when adding one. */
  table?: Table;
  onSaved: (table: Table, created: boolean) => void;
  onClose: () => void;
}

/** Adds a table or renames one. A new table gets its own QR code from the API the moment it is saved. */
export function TableFormDialog({ table, onSaved, onClose }: TableFormDialogProps) {
  const [label, setLabel] = useState(table?.label ?? "");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const titleId = "qt-form-title";

  async function submit(event: FormEvent) {
    event.preventDefault();
    const value = label.trim();
    if (!value) {
      setError("Enter a table name, for example Table 07.");
      return;
    }
    setBusy(true);
    setError("");
    try {
      const saved = await adminRequest(
        table ? `/api/tables/${table.id}` : "/api/tables/create",
        tableSchema,
        { method: table ? "PATCH" : "POST", body: JSON.stringify({ label: value }) },
      );
      onSaved(saved, !table);
    } catch (problem) {
      setError(
        problem instanceof AdminApiError && problem.status === 409
          ? `A table called ${value} already exists. Try another name.`
          : "We couldn't save the table. Try again.",
      );
    } finally {
      setBusy(false);
    }
  }

  return (
    <AccessibleDialog className="qt-dialog" labelledBy={titleId} onClose={onClose}>
      <form className="qt-dialog__form" onSubmit={submit}>
        <div className="qt-dialog__heading">
          <div>
            <h2 id={titleId}>{table ? `Edit ${table.label}` : "Add table"}</h2>
            <p>{table ? "Renaming keeps the printed QR code working." : "A new table gets its own QR code straight away."}</p>
          </div>
          <button className="qt-dialog__close qd-focusable" type="button" aria-label="Close" onClick={onClose}>
            <X aria-hidden="true" />
          </button>
        </div>

        <label className="qt-field">
          Table name
          <input
            data-dialog-initial-focus
            value={label}
            maxLength={40}
            autoComplete="off"
            onChange={(event) => setLabel(event.target.value)}
          />
          <span className="qt-field__hint">Guests see this name on the QR card. Up to 40 characters.</span>
        </label>

        {error && <p className="qt-notice qt-notice--alert" role="alert">{error}</p>}

        <div className="qt-dialog__actions">
          <button className="qt-button qt-button--mint qd-focusable" type="button" onClick={onClose}>Cancel</button>
          <button className="qt-button qt-button--primary qd-focusable" type="submit" disabled={busy}>
            {busy ? "Saving…" : table ? "Save table" : "Add table"}
          </button>
        </div>
      </form>
    </AccessibleDialog>
  );
}
