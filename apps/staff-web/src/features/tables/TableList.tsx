"use client";
import type { components } from "@quickdish/api-client";
import { useCallback, useEffect, useState } from "react";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { adminRequest } from "../shared/admin-api";
import { tablePageSchema, tableSchema } from "../shared/admin-schemas";
import { QrDownloadDialog } from "./QrDownloadDialog";
import { TableForm } from "./TableForm";
type Table = components["schemas"]["Table"];
export function TableList() {
  const [items, setItems] = useState<Table[]>([]); const [state, setState] = useState<"loading" | "ready" | "error">("loading"); const [editing, setEditing] = useState<Table>(); const [regenerating, setRegenerating] = useState<Table>(); const [downloading, setDownloading] = useState<Table>(); const [message, setMessage] = useState("");
  const load = useCallback(async (signal?: AbortSignal) => { try { const page = await adminRequest("/api/tables/list?size=100", tablePageSchema, { signal }); setItems(page.items); setState("ready"); } catch (error) { if (!(error instanceof Error && error.name === "AbortError")) setState("error"); } }, []);
  useEffect(() => { const controller = new AbortController(); const timer = window.setTimeout(() => void load(controller.signal), 0); return () => { window.clearTimeout(timer); controller.abort(); }; }, [load]);
  function saved(table: Table) { setItems((all) => all.some(({ id }) => id === table.id) ? all.map((item) => item.id === table.id ? table : item) : [...all, table]); setEditing(undefined); }
  async function toggle(table: Table) { setMessage(""); try { saved(await adminRequest(`/api/tables/${table.id}`, tableSchema, { method: "PATCH", body: JSON.stringify({ active: !table.active }) })); } catch { setMessage("We couldn't change the table status."); } }
  async function regenerate() { if (!regenerating) return; setMessage(""); try { saved(await adminRequest(`/api/tables/${regenerating.id}/regenerate-token`, tableSchema, { method: "POST", body: JSON.stringify({}) })); setRegenerating(undefined); setMessage("QR token regenerated. Download and print the new QR."); } catch { setMessage("We couldn't regenerate the QR. Try again."); } }
  return <section className="qa-section" aria-labelledby="tables-heading"><div className="qa-section__heading"><div><h2 id="tables-heading">Tables</h2><p>Create table labels and manage the QR assigned to each table.</p></div></div><TableForm onSaved={saved} />{editing && <div className="qa-panel"><h3>Edit {editing.label}</h3><TableForm key={editing.id} table={editing} onSaved={saved} onCancel={() => setEditing(undefined)} /></div>}{message && <p role={message.includes("couldn't") ? "alert" : "status"}>{message}</p>}
    {state === "loading" && <p role="status">Loading tables…</p>}{state === "error" && <div className="qa-state" role="alert"><p>We couldn&apos;t load tables.</p><button type="button" onClick={() => { setState("loading"); void load(); }}>Try again</button></div>}{state === "ready" && items.length === 0 && <p className="qa-state">No tables yet.</p>}
    {state === "ready" && items.length > 0 && <ul className="qa-list">{items.map((table) => <li key={table.id}><div><strong>{table.label}</strong><span>{table.active ? "Active" : "Inactive"}</span></div><div className="qa-actions"><button type="button" aria-label={`Edit ${table.label}`} onClick={() => setEditing(table)}>Edit</button><button type="button" aria-label={`${table.active ? "Deactivate" : "Activate"} ${table.label}`} onClick={() => void toggle(table)}>{table.active ? "Deactivate" : "Activate"}</button><button type="button" onClick={() => setDownloading(table)}>Download QR</button><button type="button" aria-label={`Regenerate QR for ${table.label}`} onClick={() => setRegenerating(table)}>Regenerate QR</button></div></li>)}</ul>}
    {regenerating && <AccessibleDialog labelledBy="regenerate-title" onClose={() => setRegenerating(undefined)}><h2 id="regenerate-title">Regenerate QR for {regenerating.label}?</h2><p>The old printed QR will stop working immediately. Download and replace every old copy.</p><div className="qa-actions"><button className="qa-danger" type="button" onClick={() => void regenerate()}>Confirm regeneration</button><button type="button" data-dialog-initial-focus onClick={() => setRegenerating(undefined)}>Keep current QR</button></div></AccessibleDialog>}
    {downloading && <QrDownloadDialog tableId={downloading.id} label={downloading.label} onClose={() => setDownloading(undefined)} />}
  </section>;
}
