"use client";
import type { components } from "@quickdish/api-client";
import { FormEvent, useState } from "react";
import { adminRequest } from "../shared/admin-api";
import { tableSchema } from "../shared/admin-schemas";
type Table = components["schemas"]["Table"];
export function TableForm({ table, onSaved, onCancel }: { table?: Table; onSaved: (table: Table) => void; onCancel?: () => void }) {
  const [label, setLabel] = useState(table?.label ?? ""); const [message, setMessage] = useState(""); const [busy, setBusy] = useState(false);
  async function submit(event: FormEvent) { event.preventDefault(); if (!label.trim()) { setMessage("Enter a table label."); return; } setBusy(true); setMessage(""); try { const saved = await adminRequest(table ? `/api/tables/${table.id}` : "/api/tables/create", tableSchema, { method: table ? "PATCH" : "POST", body: JSON.stringify({ label: label.trim() }) }); onSaved(saved); if (!table) setLabel(""); } catch { setMessage("We couldn't save the table. Try again."); } finally { setBusy(false); } }
  return <form className="qa-form qa-form--inline" onSubmit={submit}><label>Table label<input value={label} onChange={(event) => setLabel(event.target.value)} /></label><button className="qa-primary" type="submit" disabled={busy}>{table ? "Save table" : "Add table"}</button>{onCancel && <button type="button" onClick={onCancel}>Cancel</button>}{message && <p role="alert">{message}</p>}</form>;
}
