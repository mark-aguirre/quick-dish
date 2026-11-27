"use client";

import type { components } from "@quickdish/api-client";
import { X } from "lucide-react";
import { type FormEvent, useState } from "react";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { AdminApiError, adminRequest } from "../shared/admin-api";
import { chairSchema } from "../shared/admin-schemas";

type Chair = components["schemas"]["Chair"];
interface ChairFormDialogProps {
  tableId: string;
  tableLabel: string;
  chair?: Chair;
  suggestedLabel: string;
  onSaved(chair: Chair, created: boolean): void;
  onClose(): void;
}

export function ChairFormDialog({ tableId, tableLabel, chair, suggestedLabel, onSaved, onClose }: ChairFormDialogProps) {
  const [label, setLabel] = useState(chair?.label ?? suggestedLabel);
  const [note, setNote] = useState(chair?.internalNote ?? "");
  const [enabled, setEnabled] = useState(chair?.orderingEnabled ?? true);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");

  async function submit(event: FormEvent) {
    event.preventDefault();
    const value = label.trim();
    if (!value) { setError("Enter a chair label."); return; }
    if (value.length > 40) { setError("Use a shorter chair label."); return; }
    setBusy(true); setError("");
    try {
      const saved = await adminRequest(
        chair ? `/api/tables/${tableId}/chairs/${chair.id}` : `/api/tables/${tableId}/chairs`,
        chairSchema,
        { method: chair ? "PATCH" : "POST", body: JSON.stringify({ label: value, orderingEnabled: enabled, internalNote: note.trim() }) },
      );
      onSaved(saved, !chair);
    } catch (problem) {
      setError(problem instanceof AdminApiError && problem.status === 409 ? "Chair labels must be unique within this table." : "We couldn't save the chair. Try again.");
    } finally { setBusy(false); }
  }

  return (
    <AccessibleDialog className="qt-dialog" labelledBy="qt-chair-form-title" onClose={onClose}>
      <form className="qt-dialog__form" onSubmit={submit}>
        <div className="qt-dialog__heading">
          <div><h2 id="qt-chair-form-title">{chair ? `Edit ${chair.label}` : "Add chair"}</h2><p>{tableLabel}. Renaming never changes the chair QR code.</p></div>
          <button className="qt-dialog__close qd-focusable" type="button" aria-label="Close" onClick={onClose}><X aria-hidden="true" /></button>
        </div>
        <label className="qt-field">Chair label<input data-dialog-initial-focus value={label} maxLength={40} onChange={(event) => setLabel(event.target.value)} /></label>
        <label className="qt-field">Internal note<textarea value={note} maxLength={500} rows={3} onChange={(event) => setNote(event.target.value)} /><span className="qt-field__hint">Visible to staff only.</span></label>
        <label className="qt-switch"><input type="checkbox" checked={enabled} onChange={(event) => setEnabled(event.target.checked)} /><span><strong>Allow guest ordering</strong><small>Guests can place an order by scanning this chair’s QR code.</small></span></label>
        {error && <p className="qt-notice qt-notice--alert" role="alert">{error}</p>}
        <div className="qt-dialog__actions"><button className="qt-button qt-button--mint" type="button" onClick={onClose}>Cancel</button><button className="qt-button qt-button--primary" type="submit" disabled={busy}>{busy ? "Saving…" : chair ? "Save chair" : "Add chair"}</button></div>
      </form>
    </AccessibleDialog>
  );
}
