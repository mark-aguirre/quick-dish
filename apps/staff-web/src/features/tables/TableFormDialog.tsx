"use client";

import type { components } from "@quickdish/api-client";
import { Minus, Plus, X } from "lucide-react";
import { type FormEvent, useMemo, useState } from "react";
import { z } from "zod";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { AdminApiError, adminRequest } from "../shared/admin-api";
import { chairSchema, tablePageSchema, tableSchema } from "../shared/admin-schemas";

type Table = components["schemas"]["Table"];
interface TableFormDialogProps { table?: Table; onSaved(table: Table, created: boolean): void; onClose(): void }

const defaultLabel = (index: number) => `Chair ${String(index + 1).padStart(2, "0")}`;

export function TableFormDialog({ table, onSaved, onClose }: TableFormDialogProps) {
  const initialCount = table?.chairCount ?? 4;
  const [label, setLabel] = useState(table?.label ?? "");
  const [count, setCount] = useState(initialCount);
  const [labels, setLabels] = useState(() => Array.from({ length: initialCount }, (_, index) => table?.chairs[index]?.label ?? defaultLabel(index)));
  const [keepIds, setKeepIds] = useState<string[]>(table ? table.chairs.map((chair) => chair.id) : []);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const reducing = Boolean(table && count < table.chairCount);
  const duplicate = useMemo(() => {
    const keys = labels.slice(0, count).map((value) => value.trim().toLocaleLowerCase()).filter(Boolean);
    return new Set(keys).size !== keys.length;
  }, [count, labels]);

  function changeCount(next: number) {
    const safe = Math.max(1, Math.min(20, Math.trunc(next || 1)));
    setCount(safe);
    setLabels((current) => Array.from({ length: safe }, (_, index) => current[index] ?? defaultLabel(index)));
    if (table && safe < table.chairCount) setKeepIds([]);
    else if (table) setKeepIds(table.chairs.map((chair) => chair.id));
  }

  function setChairLabel(index: number, value: string) {
    setLabels((current) => current.map((item, position) => position === index ? value : item));
  }

  async function submit(event: FormEvent) {
    event.preventDefault();
    const tableLabel = label.trim();
    const chairLabels = labels.slice(0, count).map((value) => value.trim());
    if (!tableLabel) { setError("Enter a table number."); return; }
    if (chairLabels.some((value) => !value)) { setError("Enter a chair label."); return; }
    if (chairLabels.some((value) => value.length > 40)) { setError("Use a shorter chair label."); return; }
    if (duplicate) { setError("Chair labels must be unique within this table."); return; }
    if (reducing && keepIds.length !== count) { setError(`Choose exactly ${count} ${count === 1 ? "chair" : "chairs"} to keep.`); return; }
    setBusy(true); setError("");
    try {
      if (!table) {
        const created = await adminRequest("/api/tables/create", tableSchema, { method: "POST", body: JSON.stringify({ label: tableLabel, chairLabels }) });
        onSaved(created, true);
        return;
      }
      if (reducing) {
        const archiveIds = table.chairs.filter((chair) => !keepIds.includes(chair.id)).map((chair) => chair.id);
        await adminRequest(`/api/tables/${table.id}/chairs/archive`, z.array(chairSchema), { method: "POST", body: JSON.stringify({ chairIds: archiveIds }) });
      }
      const retained = table.chairs.filter((chair) => !reducing || keepIds.includes(chair.id));
      if (!reducing) {
        for (let index = 0; index < Math.min(retained.length, count); index++) {
          const chair = retained[index];
          const nextLabel = chairLabels[index];
          if (chair && nextLabel && chair.label !== nextLabel) {
            await adminRequest(`/api/tables/${table.id}/chairs/${chair.id}`, chairSchema, { method: "PATCH", body: JSON.stringify({ label: nextLabel }) });
          }
        }
      }
      for (let index = retained.length; index < count; index++) {
        await adminRequest(`/api/tables/${table.id}/chairs`, chairSchema, { method: "POST", body: JSON.stringify({ label: chairLabels[index], orderingEnabled: true, internalNote: "" }) });
      }
      await adminRequest(`/api/tables/${table.id}`, tableSchema, { method: "PATCH", body: JSON.stringify({ label: tableLabel }) });
      const page = await adminRequest("/api/tables/list?size=100", tablePageSchema);
      const saved = page.items.find((item) => item.id === table.id);
      if (!saved) throw new Error("The updated table could not be reloaded.");
      onSaved(saved, false);
    } catch (problem) {
      setError(problem instanceof AdminApiError && problem.status === 409 ? "That table or chair label is already in use, or a selected chair has an active order." : "We couldn't save the table. Try again.");
    } finally { setBusy(false); }
  }

  return (
    <AccessibleDialog className="qt-dialog qt-dialog--table" labelledBy="qt-form-title" onClose={onClose}>
      <form className="qt-dialog__form" onSubmit={submit}>
        <div className="qt-dialog__heading"><div><h2 id="qt-form-title">{table ? `Edit ${table.label}` : "Add table"}</h2><p>{table ? "Renaming keeps every printed chair QR working." : "Set the table and prepare one QR code for every chair."}</p></div><button className="qt-dialog__close qd-focusable" type="button" aria-label="Close" onClick={onClose}><X aria-hidden="true" /></button></div>
        <label className="qt-field">Table number<input data-dialog-initial-focus value={label} maxLength={40} onChange={(event) => setLabel(event.target.value)} placeholder="Table 01" /></label>
        <div className="qt-field"><label htmlFor="qt-chair-count">Number of chairs</label><div className="qt-stepper"><button type="button" aria-label="Remove one chair" onClick={() => changeCount(count - 1)} disabled={count <= 1}><Minus aria-hidden="true" /></button><input id="qt-chair-count" aria-label="Number of chairs" type="number" min={1} max={20} value={count} onChange={(event) => changeCount(Number(event.target.value))} /><button type="button" aria-label="Add one chair" onClick={() => changeCount(count + 1)} disabled={count >= 20}><Plus aria-hidden="true" /></button></div><span className="qt-field__hint">Each chair will receive its own ordering QR code.</span></div>
        <fieldset className="qt-chair-preview"><legend>Chair creation preview</legend><div className="qt-chair-preview__table" aria-hidden="true" />{labels.slice(0, count).map((chairLabel, index) => <label key={index}>Chair {String(index + 1).padStart(2, "0")} label<input value={chairLabel} maxLength={40} onChange={(event) => setChairLabel(index, event.target.value)} /></label>)}</fieldset>
        {reducing && <fieldset className="qt-archive-review"><legend>Choose which chairs to keep</legend><p>Chairs not selected will be archived. Chairs with active orders cannot be archived.</p>{table?.chairs.map((chair) => <label key={chair.id}><input type="checkbox" checked={keepIds.includes(chair.id)} onChange={() => setKeepIds((current) => current.includes(chair.id) ? current.filter((id) => id !== chair.id) : [...current, chair.id])} />{chair.label}</label>)}</fieldset>}
        {error && <p className="qt-notice qt-notice--alert" role="alert">{error}</p>}
        <div className="qt-dialog__actions"><button className="qt-button qt-button--mint" type="button" onClick={onClose}>Cancel</button><button className="qt-button qt-button--primary" type="submit" disabled={busy}>{busy ? "Saving…" : table ? "Save table" : `Create table and ${count} ${count === 1 ? "chair" : "chairs"}`}</button></div>
      </form>
    </AccessibleDialog>
  );
}
