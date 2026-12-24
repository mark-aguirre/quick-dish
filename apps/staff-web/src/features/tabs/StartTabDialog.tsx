"use client";

import { useEffect, useState } from "react";
import { X } from "lucide-react";
import { AdminApiError, adminRequest } from "../shared/admin-api";
import { staffTabDetailSchema, tablePageSchema } from "../shared/admin-schemas";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { tabRefusalSentence } from "./tabs-view";
import type { StaffTabDetail, StaffTabSummary } from "./tabs-view";

interface StartTabDialogProps {
  /** The tabs the screen has already listed, so a table that is mid-dinner is not offered twice. */
  tabs: readonly StaffTabSummary[];
  onClose(): void;
  /** Called with the tab the API answered with, opened or joined. */
  onOpened(detail: StaffTabDetail): void;
}

type Phase = { kind: "choosing" } | { kind: "sending" } | { kind: "refused"; message: string };

type TableOption = { id: string; label: string };

/**
 * Starting a table's tab at the counter, for the diner who does not or cannot scan the chair's code.
 *
 * <p>It sends one `clientRequestId` generated when the dialog opened, so a double-tapped confirm is the replay
 * the API defines and never a second bill. Only tables with no live tab are offered: joining is the same act as
 * opening, so a table that already has one is reached by opening that tab from the list instead.
 */
export function StartTabDialog({ tabs, onClose, onOpened }: Readonly<StartTabDialogProps>) {
  const [clientRequestId] = useState(() => crypto.randomUUID());
  const [tables, setTables] = useState<readonly TableOption[]>([]);
  const [tableId, setTableId] = useState("");
  const [phase, setPhase] = useState<Phase>({ kind: "choosing" });

  useEffect(() => {
    const controller = new AbortController();
    const busy = new Set(tabs.filter((tab) => tab.status !== "CLOSED").map((tab) => tab.tableLabel));
    void (async () => {
      try {
        const page = await adminRequest("/api/tables/list?size=100", tablePageSchema, { signal: controller.signal });
        if (controller.signal.aborted) return;
        setTables(page.items.filter((table) => table.active && !busy.has(table.label)).map((table) => ({ id: table.id, label: table.label })));
      } catch {
        if (!controller.signal.aborted) setTables([]);
      }
    })();
    return () => controller.abort();
  }, [tabs]);

  const inFlight = phase.kind === "sending";

  async function start() {
    if (inFlight || tableId === "") return;
    setPhase({ kind: "sending" });
    try {
      const opened = await adminRequest("/api/tabs/open", staffTabDetailSchema, {
        method: "POST",
        body: JSON.stringify({ clientRequestId, tableId }),
      });
      onOpened(opened);
      onClose();
    } catch (error) {
      setPhase({ kind: "refused", message: tabRefusalSentence(error instanceof AdminApiError ? error.code : undefined) });
    }
  }

  return (
    <AccessibleDialog className="qtb-dialog" labelledBy="start-tab-title" onClose={onClose}>
      <header className="qo-detail__header">
        <div>
          <h2 id="start-tab-title">Start a tab</h2>
          <p className="qo-detail__eyebrow">The table orders now and pays at the end.</p>
        </div>
        <button className="qo-detail__close qd-focusable" type="button" aria-label="Close" onClick={onClose}><X aria-hidden="true" /></button>
      </header>

      <div className="qo-detail__section">
        {phase.kind === "refused" ? <p className="qtb-error" role="alert">{phase.message}</p> : null}

        <label className="qtb-field">
          <span>Which table?</span>
          <select value={tableId} disabled={inFlight} onChange={(event) => setTableId(event.target.value)}>
            <option value="">Choose a table</option>
            {tables.map((table) => <option key={table.id} value={table.id}>{table.label}</option>)}
          </select>
        </label>
        {tables.length === 0 ? <p className="qtb-hint">Every active table already has a tab. Open it from the list instead.</p> : null}

        <div className="qtb-dialog__actions">
          <button className="qst-button" type="button" disabled={inFlight} onClick={onClose}>Cancel</button>
          <button className="qst-button qst-button--primary" type="button" disabled={tableId === "" || inFlight} aria-busy={inFlight} onClick={() => void start()}>
            {inFlight ? "Starting…" : "Start tab"}
          </button>
        </div>
      </div>
    </AccessibleDialog>
  );
}
