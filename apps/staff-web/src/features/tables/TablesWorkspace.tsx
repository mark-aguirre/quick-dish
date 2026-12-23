"use client";

import type { components } from "@quickdish/api-client";
import { Armchair, Bell, CircleCheck, CircleSlash, Lightbulb, Plus, Printer, RotateCcw, Search, Users } from "lucide-react";
import Link from "next/link";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { z } from "zod";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { DEMO_READ_ONLY_MESSAGE, adminRequest, isDemoReadOnly } from "../shared/admin-api";
import { chairSchema, tablePageSchema, tableSchema } from "../shared/admin-schemas";
import { kitchenBoardSchema } from "../kitchen/kitchen-schema";
import { ChairFormDialog } from "./ChairFormDialog";
import { ChairQrPanel } from "./ChairQrPanel";
import { useDemoControlProps } from "../shared/demo";
import { PrintSheet, type PrintableQr } from "./PrintSheet";
import { TableCard } from "./TableCard";
import { TableFormDialog } from "./TableFormDialog";
import { TableDetailPanel } from "./TableQrPanel";
import {
  chairSelectionAnnouncement,
  filterChipLabel,
  filtersFor,
  filterTables,
  occupiedLabelsOf,
  selectionAnnouncement,
  summarizeTables,
  tableCountLabel,
  toTableViews,
  type Chair,
  type TableFilterId,
  type TableView,
} from "./table-view";
import { loadChairQrs } from "./useTableQr";

type Table = components["schemas"]["Table"];
type Notice = { tone: "status" | "alert"; text: string };
type Confirmation = { kind: "chair-toggle" | "chair-regenerate" | "chair-archive"; table: TableView; chair: Chair } | { kind: "table-service"; table: Table };

interface TablesWorkspaceProps { restaurant: string }

export function TablesWorkspace({ restaurant }: TablesWorkspaceProps) {
  const demo = useDemoControlProps();
  const [tables, setTables] = useState<Table[]>([]);
  const [tableTotal, setTableTotal] = useState(0);
  const [listState, setListState] = useState<"loading" | "ready" | "error">("loading");
  const [occupied, setOccupied] = useState<ReadonlySet<string>>(() => new Set());
  const [openOrders, setOpenOrders] = useState(0);
  const [query, setQuery] = useState("");
  const [filter, setFilter] = useState<TableFilterId>("all");
  const [selectedId, setSelectedId] = useState<string>();
  const [selectedChairId, setSelectedChairId] = useState<string>();
  const [editingTable, setEditingTable] = useState<{ table?: Table }>();
  const [editingChair, setEditingChair] = useState<{ chair?: Chair }>();
  const [confirmation, setConfirmation] = useState<Confirmation>();
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<Notice>();
  const [announcement, setAnnouncement] = useState("");
  const [printCards, setPrintCards] = useState<PrintableQr[]>();
  const [printLoading, setPrintLoading] = useState(false);
  const [layoutOriginal, setLayoutOriginal] = useState<Chair[]>();
  const printAbort = useRef<AbortController | undefined>(undefined);

  const load = useCallback(async (signal?: AbortSignal) => {
    const [list, board] = await Promise.allSettled([
      adminRequest("/api/tables/list?size=100", tablePageSchema, { signal }),
      adminRequest("/api/kitchen/orders", kitchenBoardSchema, { signal }),
    ]);
    if (signal?.aborted) return;
    if (board.status === "fulfilled") { setOccupied(occupiedLabelsOf(board.value.orders)); setOpenOrders(board.value.orders.length); }
    if (list.status === "fulfilled") { setTables(list.value.items); setTableTotal(list.value.totalElements); setListState("ready"); }
    else setListState("error");
  }, []);

  useEffect(() => { const controller = new AbortController(); const timer = window.setTimeout(() => void load(controller.signal), 0); return () => { window.clearTimeout(timer); controller.abort(); }; }, [load]);
  useEffect(() => () => printAbort.current?.abort(), []);

  const views = useMemo(() => toTableViews(tables, { occupied }), [occupied, tables]);
  const summary = useMemo(() => summarizeTables(views), [views]);
  const filters = useMemo(() => filtersFor(views), [views]);
  const visible = useMemo(() => filterTables(views, query, filter), [filter, query, views]);
  const selected = views.find((view) => view.id === selectedId) ?? views[0];
  const selectedTable = tables.find((table) => table.id === selected?.id);
  const selectedChair = selected?.chairs.find((chair) => chair.id === selectedChairId) ?? selected?.chairs[0];

  function selectTable(view: TableView) {
    setSelectedId(view.id); setSelectedChairId(view.chairs[0]?.id); setLayoutOriginal(undefined); setNotice(undefined); setAnnouncement(selectionAnnouncement(view));
  }
  function selectChair(chair: Chair) {
    if (!selected) return;
    setSelectedChairId(chair.id); setAnnouncement(chairSelectionAnnouncement(selected, chair));
  }
  function replaceTable(saved: Table) {
    setTables((all) => all.map((item) => item.id === saved.id ? saved : item));
  }
  function replaceChair(tableId: string, saved: Chair) {
    setTables((all) => all.map((table) => {
      if (table.id !== tableId) return table;
      const exists = table.chairs.some((chair) => chair.id === saved.id);
      const next = exists ? table.chairs.map((chair) => chair.id === saved.id ? saved : chair) : [...table.chairs, saved];
      return { ...table, chairs: next, chairCount: next.length, enabledChairCount: next.filter((chair) => chair.orderingEnabled).length };
    }));
  }

  async function preparePrint(tableViews: readonly TableView[]) {
    const requests = tableViews.flatMap((table) => table.chairs.filter((chair) => !chair.archived).map((chair) => ({ id: chair.id, tableId: table.id, tableLabel: table.label, chairLabel: chair.label })));
    if (!requests.length) { setNotice({ tone: "alert", text: "There are no chair QR codes to print." }); return; }
    printAbort.current?.abort(); const controller = new AbortController(); printAbort.current = controller; setPrintLoading(true);
    try { setPrintCards(await loadChairQrs(requests, controller.signal)); }
    catch (error) { if (!(error instanceof Error && error.name === "AbortError")) setNotice({ tone: "alert", text: "We couldn't prepare every QR code. Try again." }); }
    finally { setPrintLoading(false); }
  }

  function closePrint() { for (const card of printCards ?? []) URL.revokeObjectURL(card.url); setPrintCards(undefined); }

  function moveChair(index: number, direction: -1 | 1) {
    if (!selected) return;
    const target = index + direction;
    if (target < 0 || target >= selected.chairs.length) return;
    if (!layoutOriginal) setLayoutOriginal(selected.chairs);
    const reordered = [...selected.chairs];
    [reordered[index], reordered[target]] = [reordered[target]!, reordered[index]!];
    setTables((all) => all.map((table) => table.id === selected.id ? { ...table, chairs: reordered.map((chair, position) => ({ ...chair, displayOrder: position })) } : table));
  }

  async function saveLayout() {
    if (!selected) return;
    setBusy(true);
    try {
      const chairs = await adminRequest(`/api/tables/${selected.id}/chairs/reorder`, z.array(chairSchema), { method: "POST", body: JSON.stringify({ chairIds: selected.chairs.map((chair) => chair.id) }) });
      setTables((all) => all.map((table) => table.id === selected.id ? { ...table, chairs } : table));
      setLayoutOriginal(undefined); setNotice({ tone: "status", text: `${selected.label} chair layout saved` });
    } catch (error) { setNotice({ tone: "alert", text: isDemoReadOnly(error) ? DEMO_READ_ONLY_MESSAGE : "We couldn't save the chair layout. Try again." }); }
    finally { setBusy(false); }
  }

  function cancelLayout() {
    if (!selected || !layoutOriginal) return;
    setTables((all) => all.map((table) => table.id === selected.id ? { ...table, chairs: layoutOriginal } : table));
    setLayoutOriginal(undefined);
  }

  async function runConfirmation() {
    if (!confirmation || busy) return;
    setBusy(true);
    try {
      if (confirmation.kind === "table-service") {
        const saved = await adminRequest(`/api/tables/${confirmation.table.id}`, tableSchema, { method: "PATCH", body: JSON.stringify({ active: !confirmation.table.active }) });
        replaceTable(saved); setNotice({ tone: "status", text: `${saved.label} ${saved.active ? "returned to service" : "taken out of service"}` });
      } else if (confirmation.kind === "chair-toggle") {
        const saved = await adminRequest(`/api/tables/${confirmation.table.id}/chairs/${confirmation.chair.id}`, chairSchema, { method: "PATCH", body: JSON.stringify({ orderingEnabled: !confirmation.chair.orderingEnabled }) });
        replaceChair(confirmation.table.id, saved); setNotice({ tone: "status", text: `${saved.label} ordering ${saved.orderingEnabled ? "enabled" : "disabled"}` });
      } else if (confirmation.kind === "chair-regenerate") {
        const saved = await adminRequest(`/api/tables/${confirmation.table.id}/chairs/${confirmation.chair.id}/regenerate-token`, chairSchema, { method: "POST", body: JSON.stringify({}) });
        replaceChair(confirmation.table.id, saved); setNotice({ tone: "status", text: `${saved.label} has a new QR code. Replace the printed copy.` });
      } else {
        const remaining = await adminRequest(`/api/tables/${confirmation.table.id}/chairs/archive`, z.array(chairSchema), { method: "POST", body: JSON.stringify({ chairIds: [confirmation.chair.id] }) });
        setTables((all) => all.map((table) => table.id === confirmation.table.id ? { ...table, chairs: remaining, chairCount: remaining.length, enabledChairCount: remaining.filter((chair) => chair.orderingEnabled).length } : table));
        setSelectedChairId(remaining[0]?.id); setNotice({ tone: "status", text: `${confirmation.chair.label} archived` });
      }
      setConfirmation(undefined);
    } catch (error) { setNotice({ tone: "alert", text: isDemoReadOnly(error) ? DEMO_READ_ONLY_MESSAGE : "That change couldn't be saved. Check for active orders and try again." }); }
    finally { setBusy(false); }
  }

  return (
    <section className="qt-workspace" aria-labelledby="tables-heading">
      <header className="qt-header"><div className="qt-header__titles"><h1 id="tables-heading" className="qd-title-accent">Your tables &amp; QR</h1><p>A seat for every guest. A scan to get started.</p></div><div className="qt-header__actions"><p className="qt-open" data-open={views.some((view) => view.active) ? "true" : "false"}><span className="qt-open__dot" />{views.some((view) => view.active) ? "Tables in service" : "No table in service"}</p><Link className="qt-bell qd-focusable" href="/orders" aria-label={`Orders: ${openOrders} in progress`}><Bell aria-hidden="true" /></Link><button className="qt-button qt-button--outline" type="button" disabled={printLoading || !views.length} {...demo} onClick={() => void preparePrint(views)}><Printer aria-hidden="true" />{printLoading ? "Preparing…" : "Print QR codes"}</button><button className="qt-button qt-button--primary" type="button" {...demo} onClick={() => setEditingTable({})}><Plus aria-hidden="true" /> Add table</button></div></header>
      <p className="qa-sr-only" role="status">{announcement}</p>
      {listState === "loading" && <div className="qt-state" role="status">Loading tables…</div>}
      {listState === "error" && <div className="qt-state" role="alert"><h2>Tables could not load</h2><p>Check your connection and try again.</p><button className="qt-button qt-button--primary" type="button" onClick={() => { setListState("loading"); void load(); }}><RotateCcw aria-hidden="true" /> Try again</button></div>}
      {listState === "ready" && !views.length && <div className="qt-state qt-state--empty"><Armchair aria-hidden="true" /><h2>No tables yet</h2><p>Add a table and prepare one QR code for every chair.</p><button className="qt-button qt-button--primary" type="button" {...demo} onClick={() => setEditingTable({})}><Plus aria-hidden="true" /> Add table</button></div>}
      {listState === "ready" && views.length > 0 && <>
        <div className="qt-summary" aria-label="Table summary"><p className="qt-stat qt-stat--total"><Armchair aria-hidden="true" /><strong>{summary.total}</strong><span>{summary.total === 1 ? "table" : "tables"}</span></p><p className="qt-stat qt-stat--available"><CircleCheck aria-hidden="true" /><strong>{summary.available}</strong><span>available</span></p><p className="qt-stat qt-stat--occupied"><Users aria-hidden="true" /><strong>{summary.occupied}</strong><span>occupied</span></p>{summary.offline > 0 && <p className="qt-stat qt-stat--offline"><CircleSlash aria-hidden="true" /><strong>{summary.offline}</strong><span>out of service</span></p>}</div>
        {tableTotal > views.length && <p className="qt-notice qt-notice--muted" role="status">Showing the first {views.length} of {tableTotal} tables, so some tables are not listed here.</p>}
        <div className="qt-controls"><label className="qt-search"><span className="qa-sr-only">Search tables</span><Search aria-hidden="true" /><input type="search" value={query} placeholder="Search tables..." onChange={(event) => setQuery(event.target.value)} /></label><div className="qt-filters" role="group" aria-label="Filter tables by status">{filters.map((id) => <button key={id} className="qt-filter" type="button" aria-pressed={filter === id} onClick={() => setFilter(id)}>{filterChipLabel(id)}</button>)}</div></div>
        {notice && <p className={`qt-notice qt-notice--${notice.tone}`} role={notice.tone}>{notice.text}</p>}
        <div className="qt-layout qt-layout--chairs"><div className="qt-list"><h2 className="qa-sr-only">Tables ({tableCountLabel(visible.length)})</h2><div className="qt-grid">{visible.map((view) => <TableCard key={view.id} table={view} selected={view.id === selected?.id} busy={busy} onSelect={() => selectTable(view)} onEdit={() => setEditingTable({ table: tables.find((item) => item.id === view.id) })} onToggleService={() => { const item = tables.find((table) => table.id === view.id); if (item) setConfirmation({ kind: "table-service", table: item }); }} />)}</div></div>{selected && <TableDetailPanel table={selected} selectedChairId={selectedChair?.id} layoutDirty={Boolean(layoutOriginal)} onSelectChair={selectChair} onAddChair={() => setEditingChair({})} onEditTable={() => selectedTable && setEditingTable({ table: selectedTable })} onEditChair={(chair) => setEditingChair({ chair })} onPrint={() => void preparePrint([selected])} onMove={moveChair} onSaveLayout={() => void saveLayout()} onCancelLayout={cancelLayout} />}{selected && selectedChair && <ChairQrPanel table={selected} chair={selectedChair} restaurant={restaurant} busy={busy} onEdit={() => setEditingChair({ chair: selectedChair })} onToggle={() => setConfirmation({ kind: "chair-toggle", table: selected, chair: selectedChair })} onRegenerate={() => setConfirmation({ kind: "chair-regenerate", table: selected, chair: selectedChair })} onArchive={() => setConfirmation({ kind: "chair-archive", table: selected, chair: selectedChair })} />}</div>
      </>}
      <p className="qt-help"><Lightbulb aria-hidden="true" /> Put the matching chair QR card at each seat so every order stays traceable.</p>
      {editingTable && <TableFormDialog table={editingTable.table} onSaved={(saved, created) => { setTables((all) => all.some((item) => item.id === saved.id) ? all.map((item) => item.id === saved.id ? saved : item) : [...all, saved]); setSelectedId(saved.id); setSelectedChairId(saved.chairs[0]?.id); setEditingTable(undefined); setNotice({ tone: "status", text: created ? `${saved.label} and ${saved.chairCount} ${saved.chairCount === 1 ? "chair" : "chairs"} created` : `${saved.label} updated` }); }} onClose={() => setEditingTable(undefined)} />}
      {editingChair && selected && <ChairFormDialog tableId={selected.id} tableLabel={selected.label} chair={editingChair.chair} suggestedLabel={`Chair ${String(selected.chairCount + 1).padStart(2, "0")}`} onSaved={(saved, created) => { replaceChair(selected.id, saved); setSelectedChairId(saved.id); setEditingChair(undefined); setNotice({ tone: "status", text: created ? `${saved.label} added to ${selected.label}` : `${saved.label} updated` }); }} onClose={() => setEditingChair(undefined)} />}
      {confirmation && <AccessibleDialog labelledBy="qt-confirm-title" onClose={() => setConfirmation(undefined)}><h2 id="qt-confirm-title">{confirmation.kind === "chair-regenerate" ? `Regenerate the QR code for ${confirmation.chair.label}?` : confirmation.kind === "chair-archive" ? `Archive ${confirmation.chair.label}?` : confirmation.kind === "chair-toggle" ? `${confirmation.chair.orderingEnabled ? "Disable" : "Enable"} ordering for ${confirmation.chair.label}?` : `${confirmation.table.active ? "Take" : "Return"} ${confirmation.table.label} ${confirmation.table.active ? "out of" : "to"} service?`}</h2><p>{confirmation.kind === "chair-regenerate" ? "The currently printed QR code will stop working and must be replaced." : confirmation.kind === "chair-archive" ? "New orders will no longer be accepted from this chair. Historical orders will be preserved." : confirmation.kind === "chair-toggle" ? "This changes new guest orders only. Other chairs at the table are not affected." : "Chair identities and historical orders are preserved."}</p><div className="qt-dialog__actions"><button className="qt-button qt-button--mint" type="button" onClick={() => setConfirmation(undefined)}>Cancel</button><button className={`qt-button ${confirmation.kind === "chair-toggle" && !confirmation.chair.orderingEnabled ? "qt-button--primary" : "qt-button--danger"}`} type="button" disabled={busy} {...demo} onClick={() => void runConfirmation()}>{confirmation.kind === "chair-regenerate" ? "Regenerate QR" : confirmation.kind === "chair-archive" ? "Archive chair" : confirmation.kind === "chair-toggle" ? confirmation.chair.orderingEnabled ? "Disable chair" : "Enable chair" : confirmation.table.active ? "Take out of service" : "Return to service"}</button></div></AccessibleDialog>}
      {printCards && <PrintSheet restaurant={restaurant} cards={printCards} onClose={closePrint} />}
    </section>
  );
}
