"use client";

import type { components } from "@quickdish/api-client";
import {
  Armchair,
  Bell,
  CalendarDays,
  CircleCheck,
  CircleSlash,
  Lightbulb,
  Plus,
  Printer,
  RotateCcw,
  Search,
  Users,
} from "lucide-react";
import Link from "next/link";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { adminRequest } from "../shared/admin-api";
import { tablePageSchema, tableSchema } from "../shared/admin-schemas";
import { kitchenBoardSchema } from "../kitchen/kitchen-schema";
import { PrintSheet, type PrintableQr } from "./PrintSheet";
import { TableCard } from "./TableCard";
import { TableFormDialog } from "./TableFormDialog";
import { TableQrPanel } from "./TableQrPanel";
import {
  filterChipLabel,
  filtersFor,
  filterTables,
  occupiedLabelsOf,
  selectionAnnouncement,
  summarizeTables,
  TABLE_STATUSES,
  tableCountLabel,
  toTableViews,
  type TableFilterId,
  type TableView,
} from "./table-view";
import { loadTableQrs } from "./useTableQr";

type Table = components["schemas"]["Table"];
type Notice = { tone: "status" | "alert"; text: string };
type Confirmation = { kind: "regenerate" | "service"; table: Table };

interface TablesWorkspaceProps {
  /** Printed on every QR card so a card found later still says where it belongs. */
  restaurant: string;
}

function LoadingTables() {
  return (
    <div className="qt-loading" role="status">
      <span className="qa-sr-only">Loading tables…</span>
      <div className="qt-loading__chips" aria-hidden="true">
        {Array.from({ length: 4 }, (_, index) => <span key={index} />)}
      </div>
      <div className="qt-loading__layout" aria-hidden="true">
        <div className="qt-loading__grid">
          {Array.from({ length: 6 }, (_, index) => <span key={index} />)}
        </div>
        <span className="qt-loading__panel" />
      </div>
    </div>
  );
}

/**
 * The Tables & QR workspace: every table with the state it is in, a QR code for the selected one, and the
 * few things staff do to a table during service. Status is read from the live floor, never toggled here.
 */
export function TablesWorkspace({ restaurant }: TablesWorkspaceProps) {
  const [tables, setTables] = useState<Table[]>([]);
  const [listState, setListState] = useState<"loading" | "ready" | "error">("loading");
  const [occupied, setOccupied] = useState<ReadonlySet<string>>(() => new Set());
  const [occupancyKnown, setOccupancyKnown] = useState(true);
  const [openOrders, setOpenOrders] = useState(0);
  const [query, setQuery] = useState("");
  const [filter, setFilter] = useState<TableFilterId>("all");
  const [selectedId, setSelectedId] = useState<string>();
  const [editing, setEditing] = useState<{ table?: Table }>();
  const [confirmation, setConfirmation] = useState<Confirmation>();
  const [confirmState, setConfirmState] = useState<"idle" | "pending" | "error">("idle");
  const [busyId, setBusyId] = useState<string>();
  const [notice, setNotice] = useState<Notice>();
  const [announcement, setAnnouncement] = useState("");
  const [printState, setPrintState] = useState<"idle" | "loading" | "error">("idle");
  const [printCards, setPrintCards] = useState<PrintableQr[]>();
  const printAbort = useRef<AbortController>(undefined);

  const load = useCallback(async (signal?: AbortSignal) => {
    const [list, board] = await Promise.allSettled([
      adminRequest("/api/tables/list?size=100", tablePageSchema, { signal }),
      adminRequest("/api/kitchen/orders", kitchenBoardSchema, { signal }),
    ]);
    if (signal?.aborted) return;
    if (board.status === "fulfilled") {
      setOccupied(occupiedLabelsOf(board.value.orders));
      setOpenOrders(board.value.orders.length);
      setOccupancyKnown(true);
    } else {
      setOccupancyKnown(false);
    }
    if (list.status === "fulfilled") {
      setTables(list.value.items);
      setListState("ready");
    } else if (!(list.reason instanceof Error && list.reason.name === "AbortError")) {
      setListState("error");
    }
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    const timer = window.setTimeout(() => void load(controller.signal), 0);
    return () => {
      window.clearTimeout(timer);
      controller.abort();
    };
  }, [load]);

  useEffect(() => () => printAbort.current?.abort(), []);

  const views = useMemo(() => toTableViews(tables, { occupied }), [tables, occupied]);
  const summary = useMemo(() => summarizeTables(views), [views]);
  const filters = useMemo(() => filtersFor(views), [views]);
  const visible = useMemo(() => filterTables(views, query, filter), [views, query, filter]);

  // A table is always selected: the chosen one, or the first on the floor when it is gone or none was picked.
  const selected: TableView | undefined = views.find((view) => view.id === selectedId) ?? views[0];
  const selectedTable = tables.find((table) => table.id === selected?.id);

  function select(view: TableView) {
    if (view.id === selected?.id) return;
    setSelectedId(view.id);
    setNotice(undefined);
    setAnnouncement(selectionAnnouncement(view));
  }

  function applySaved(saved: Table, created = false) {
    setTables((all) => (all.some(({ id }) => id === saved.id) ? all.map((item) => (item.id === saved.id ? saved : item)) : [...all, saved]));
    setEditing(undefined);
    setSelectedId(saved.id);
    setNotice({ tone: "status", text: created ? `${saved.label} added. Its QR code is ready to print.` : `${saved.label} saved.` });
  }

  async function runConfirmation() {
    if (!confirmation || confirmState === "pending") return;
    const { kind, table } = confirmation;
    setConfirmState("pending");
    setBusyId(table.id);
    try {
      const saved = kind === "regenerate"
        ? await adminRequest(`/api/tables/${table.id}/regenerate-token`, tableSchema, { method: "POST", body: JSON.stringify({}) })
        : await adminRequest(`/api/tables/${table.id}`, tableSchema, { method: "PATCH", body: JSON.stringify({ active: !table.active }) });
      setTables((all) => all.map((item) => (item.id === saved.id ? saved : item)));
      setConfirmation(undefined);
      setConfirmState("idle");
      setNotice({
        tone: "status",
        text: kind === "regenerate"
          ? `${saved.label} has a new QR code. Replace every printed copy.`
          : saved.active
            ? `${saved.label} is back in service.`
            : `${saved.label} is out of service. Its QR code no longer opens the menu.`,
      });
    } catch {
      setConfirmState("error");
    } finally {
      setBusyId(undefined);
    }
  }

  async function printEveryQr() {
    const printable = views.filter((view) => view.active);
    if (printable.length === 0) {
      setNotice({ tone: "alert", text: "No table is in service, so there is nothing to print." });
      return;
    }
    printAbort.current?.abort();
    const controller = new AbortController();
    printAbort.current = controller;
    setPrintState("loading");
    setNotice(undefined);
    try {
      setPrintCards(await loadTableQrs(printable.map(({ id, label }) => ({ id, label })), controller.signal));
      setPrintState("idle");
    } catch (error) {
      if (error instanceof Error && error.name === "AbortError") return;
      setPrintState("error");
      setNotice({ tone: "alert", text: "We couldn't prepare every QR code. Try again, or print tables one at a time." });
    }
  }

  function closePrintSheet() {
    for (const card of printCards ?? []) URL.revokeObjectURL(card.url);
    setPrintCards(undefined);
  }

  const openForOrdering = summary.total > 0 && views.some((view) => view.active);

  return (
    <section className="qt-workspace" aria-labelledby="tables-heading">
      <header className="qt-header">
        <div className="qt-header__titles">
          <h1 id="tables-heading">Your tables &amp; QR</h1>
          <p>A seat for every guest. A scan to get started.</p>
        </div>
        <div className="qt-header__actions">
          <p className="qt-open" data-open={openForOrdering ? "true" : "false"}>
            <span className="qt-open__dot" aria-hidden="true" />
            {openForOrdering ? "Restaurant open" : "No table in service"}
          </p>
          <Link
            className="qt-bell qd-focusable"
            href="/orders"
            aria-label={`Orders: ${openOrders} in progress. Open the orders screen.`}
          >
            <Bell aria-hidden="true" />
            {openOrders > 0 && <span className="qt-bell__dot" aria-hidden="true" />}
          </Link>
          <button
            className="qt-button qt-button--outline qd-focusable"
            type="button"
            disabled={printState === "loading" || listState !== "ready"}
            onClick={() => void printEveryQr()}
          >
            <Printer aria-hidden="true" />
            {printState === "loading" ? "Preparing…" : "Print QR codes"}
          </button>
          <button
            className="qt-button qt-button--primary qd-focusable"
            type="button"
            onClick={() => {
              setNotice(undefined);
              setEditing({});
            }}
          >
            <Plus aria-hidden="true" />
            Add table
          </button>
        </div>
      </header>

      <p className="qa-sr-only" role="status">{announcement}</p>

      {listState === "loading" && <LoadingTables />}

      {listState === "error" && (
        <div className="qt-state" role="alert">
          <h2>Tables could not load</h2>
          <p>We couldn&apos;t load your tables, so none are shown. Check your connection and try again.</p>
          <button
            className="qt-button qt-button--primary qd-focusable"
            type="button"
            onClick={() => {
              setListState("loading");
              void load();
            }}
          >
            <RotateCcw aria-hidden="true" />
            Try again
          </button>
        </div>
      )}

      {listState === "ready" && summary.total === 0 && (
        <div className="qt-state qt-state--empty">
          <span className="qt-state__mark" aria-hidden="true"><Armchair /></span>
          <h2>No tables yet</h2>
          <p>Add your first table and QuickDish gives it a QR code guests can scan from their seats.</p>
          <button className="qt-button qt-button--primary qd-focusable" type="button" onClick={() => setEditing({})}>
            <Plus aria-hidden="true" />
            Add table
          </button>
        </div>
      )}

      {listState === "ready" && summary.total > 0 && (
        <>
          <div className="qt-summary" aria-label="Table summary">
            <p className="qt-stat qt-stat--total" aria-label={tableCountLabel(summary.total)}>
              <span className="qt-stat__icon" aria-hidden="true"><Armchair /></span>
              <strong>{summary.total}</strong>
              <span>{summary.total === 1 ? "table" : "tables"}</span>
            </p>
            <p className="qt-stat qt-stat--available" aria-label={`${summary.available} available`}>
              <span className="qt-stat__icon" aria-hidden="true"><CircleCheck /></span>
              <strong>{summary.available}</strong>
              <span>available</span>
            </p>
            <p className="qt-stat qt-stat--occupied" aria-label={`${summary.occupied} occupied`}>
              <span className="qt-stat__icon" aria-hidden="true"><Users /></span>
              <strong>{summary.occupied}</strong>
              <span>occupied</span>
            </p>
            <p className="qt-stat qt-stat--reserved" aria-label={`${summary.reserved} reserved`}>
              <span className="qt-stat__icon" aria-hidden="true"><CalendarDays /></span>
              <strong>{summary.reserved}</strong>
              <span>reserved</span>
            </p>
            {summary.offline > 0 && (
              <p className="qt-stat qt-stat--offline" aria-label={`${summary.offline} out of service`}>
                <span className="qt-stat__icon" aria-hidden="true"><CircleSlash /></span>
                <strong>{summary.offline}</strong>
                <span>out of service</span>
              </p>
            )}
          </div>

          {!occupancyKnown && (
            <p className="qt-notice qt-notice--muted">
              Live occupancy is unavailable right now, so tables with open orders may still read as available.
            </p>
          )}

          <div className="qt-controls">
            <label className="qt-search">
              <span className="qa-sr-only">Search tables</span>
              <Search aria-hidden="true" />
              <input
                type="search"
                value={query}
                placeholder="Search tables..."
                onChange={(event) => setQuery(event.target.value)}
              />
            </label>
            <div className="qt-filters" role="group" aria-label="Filter tables by status">
              {filters.map((id) => (
                <button
                  key={id}
                  className="qt-filter qd-focusable"
                  type="button"
                  aria-pressed={filter === id}
                  onClick={() => setFilter(id)}
                >
                  {filterChipLabel(id)}
                </button>
              ))}
            </div>
          </div>

          {notice && <p className={`qt-notice qt-notice--${notice.tone}`} role={notice.tone}>{notice.text}</p>}

          <div className="qt-layout">
            <div className="qt-list">
              <h2 className="qa-sr-only" id="table-list-heading">
                Tables{filter === "all" ? "" : `, ${filterChipLabel(filter).toLocaleLowerCase()}`} ({tableCountLabel(visible.length)})
              </h2>
              {visible.length === 0 ? (
                <div className="qt-state qt-state--filtered">
                  <span className="qt-state__mark" aria-hidden="true"><Search /></span>
                  <h3>{query.trim() ? `No table matches “${query.trim()}”` : TABLE_STATUSES[filter === "all" ? "available" : filter].emptyTitle}</h3>
                  <p>{query.trim() ? "Check the table name, or clear the search to see every table." : TABLE_STATUSES[filter === "all" ? "available" : filter].emptyNote}</p>
                  <button
                    className="qt-button qt-button--mint qd-focusable"
                    type="button"
                    disabled={!query.trim() && filter === "all"}
                    onClick={() => {
                      setQuery("");
                      setFilter("all");
                    }}
                  >
                    Show all tables
                  </button>
                </div>
              ) : (
                <div className="qt-grid" aria-labelledby="table-list-heading">
                  {visible.map((view) => (
                    <TableCard
                      key={view.id}
                      table={view}
                      selected={view.id === selected?.id}
                      busy={busyId === view.id}
                      onSelect={() => select(view)}
                      onEdit={() => {
                        select(view);
                        setNotice(undefined);
                        setEditing({ table: tables.find((table) => table.id === view.id) });
                      }}
                      onRegenerate={() => {
                        const table = tables.find((item) => item.id === view.id);
                        if (!table) return;
                        setConfirmState("idle");
                        setConfirmation({ kind: "regenerate", table });
                      }}
                      onToggleService={() => {
                        const table = tables.find((item) => item.id === view.id);
                        if (!table) return;
                        setConfirmState("idle");
                        setConfirmation({ kind: "service", table });
                      }}
                    />
                  ))}
                </div>
              )}
            </div>

            {selected && selectedTable && (
              <TableQrPanel
                key={selected.id}
                table={selected}
                restaurant={restaurant}
                busy={busyId === selected.id}
                onEdit={() => setEditing({ table: selectedTable })}
                onRegenerate={() => {
                  setConfirmState("idle");
                  setConfirmation({ kind: "regenerate", table: selectedTable });
                }}
                onToggleService={() => {
                  setConfirmState("idle");
                  setConfirmation({ kind: "service", table: selectedTable });
                }}
              />
            )}
          </div>
        </>
      )}

      <p className="qt-help">
        <Lightbulb aria-hidden="true" />
        Place a QR code on each table so guests can order from their seats.
      </p>

      {editing && (
        <TableFormDialog
          key={editing.table?.id ?? "new"}
          table={editing.table}
          onSaved={(saved, created) => applySaved(saved, created)}
          onClose={() => setEditing(undefined)}
        />
      )}

      {confirmation && (
        <AccessibleDialog labelledBy="qt-confirm-title" onClose={() => setConfirmation(undefined)}>
          {confirmation.kind === "regenerate" ? (
            <>
              <h2 id="qt-confirm-title">Regenerate the QR code for {confirmation.table.label}?</h2>
              <p>The printed QR code stops working immediately. Print the new one and replace every old copy on the table.</p>
            </>
          ) : confirmation.table.active ? (
            <>
              <h2 id="qt-confirm-title">Take {confirmation.table.label} out of service?</h2>
              <p>Its QR code stops opening the menu until you put the table back in service. Orders already placed are not affected.</p>
            </>
          ) : (
            <>
              <h2 id="qt-confirm-title">Put {confirmation.table.label} back in service?</h2>
              <p>Guests can scan its QR code again. The printed code still works.</p>
            </>
          )}
          {confirmState === "error" && (
            <p className="qt-notice qt-notice--alert" role="alert">That didn&apos;t work. Try again.</p>
          )}
          <div className="qt-dialog__actions">
            <button className="qt-button qt-button--mint qd-focusable" type="button" data-dialog-initial-focus onClick={() => setConfirmation(undefined)}>
              Keep as it is
            </button>
            <button
              className={`qt-button qd-focusable ${confirmation.kind === "regenerate" || confirmation.table.active ? "qt-button--danger" : "qt-button--primary"}`}
              type="button"
              disabled={confirmState === "pending"}
              onClick={() => void runConfirmation()}
            >
              {confirmState === "pending"
                ? "Working…"
                : confirmation.kind === "regenerate"
                  ? "Regenerate QR code"
                  : confirmation.table.active
                    ? "Take out of service"
                    : "Return to service"}
            </button>
          </div>
        </AccessibleDialog>
      )}

      {printCards && printCards.length > 0 && (
        <PrintSheet restaurant={restaurant} cards={printCards} onClose={closePrintSheet} />
      )}
    </section>
  );
}
