"use client";

import { useEffect, useState } from "react";
import { X } from "lucide-react";
import { AdminApiError, adminRequest } from "../shared/admin-api";
import { staffTabDetailSchema, tablePageSchema } from "../shared/admin-schemas";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { ManagerOverrideDialog } from "../shared/ManagerOverrideDialog";
import { REASON_OPTIONS } from "../orders/refund-view";
import type { OrderActionReason } from "../orders/refund-view";
import { CLOSE_REASONS, closeConsequence, tabRefusalSentence } from "./tabs-view";
import type { StaffTabDetail, StaffTabShare, TabCloseReason } from "./tabs-view";

export type TabAction = "close" | "move" | "void";

interface TabActionDialogProps {
  action: TabAction;
  detail: StaffTabDetail;
  /** The share being voided. Present for the void action only. */
  share?: StaffTabShare;
  onClose(): void;
  /** Called with the tab the API answered with, so the list and the panel read the same state. */
  onDone(detail: StaffTabDetail): void;
}

type Phase = { kind: "editing" } | { kind: "sending" } | { kind: "override" } | { kind: "refused"; message: string };

type TableOption = { id: string; label: string };

/**
 * One confirm dialog for closing a tab, moving it to another table and voiding an unpaid share. It sends a
 * single `clientRequestId` generated when it opened, so a double-tapped confirm is the replay the API defines
 * and never a second act, and it says what the act will record before anything is written.
 */
export function TabActionDialog({ action, detail, share, onClose, onDone }: Readonly<TabActionDialogProps>) {
  const [clientRequestId] = useState(() => crypto.randomUUID());
  const [reason, setReason] = useState<Exclude<TabCloseReason, "PAID"> | "">("");
  const [reasonCode, setReasonCode] = useState<OrderActionReason | "">("");
  const [note, setNote] = useState("");
  const [tableId, setTableId] = useState("");
  const [tables, setTables] = useState<readonly TableOption[]>([]);
  const [phase, setPhase] = useState<Phase>({ kind: "editing" });

  useEffect(() => {
    if (action !== "move") return;
    const controller = new AbortController();
    void (async () => {
      try {
        const page = await adminRequest("/api/tables/list?size=100", tablePageSchema, { signal: controller.signal });
        if (controller.signal.aborted) return;
        setTables(page.items.filter((table) => table.active && table.label !== detail.tableLabel).map((table) => ({ id: table.id, label: table.label })));
      } catch {
        if (!controller.signal.aborted) setTables([]);
      }
    })();
    return () => controller.abort();
  }, [action, detail.tableLabel]);

  const noteRequired = action === "void" && reasonCode === "OTHER";
  const inFlight = phase.kind === "sending";
  const incomplete = action === "close"
    ? reason === ""
    : action === "move"
      ? tableId === ""
      : reasonCode === "" || (noteRequired && note.trim() === "");

  const title = action === "close" ? "Close this tab" : action === "move" ? "Move this tab" : "Void this share";
  const confirmLabel = action === "close" ? "Close tab" : action === "move" ? "Move tab" : "Void share";

  async function confirm(managerOverrideToken?: string) {
    if (inFlight || incomplete) return;
    setPhase({ kind: "sending" });
    const body: Record<string, unknown> = { clientRequestId };
    if (managerOverrideToken) body.managerOverrideToken = managerOverrideToken;
    if (note.trim()) body.note = note.trim();
    let path = "";
    if (action === "close") {
      body.reason = reason;
      path = `/api/tabs/${detail.id}/close`;
    } else if (action === "move") {
      body.tableId = tableId;
      path = `/api/tabs/${detail.id}/move`;
    } else {
      body.reasonCode = reasonCode;
      path = `/api/tabs/${detail.id}/shares/${share?.id ?? ""}/void`;
    }
    try {
      const updated = await adminRequest(path, staffTabDetailSchema, { method: "POST", body: JSON.stringify(body) });
      onDone(updated);
      onClose();
    } catch (error) {
      const code = error instanceof AdminApiError ? error.code : undefined;
      if (code === "override-required") {
        setPhase({ kind: "override" });
        return;
      }
      setPhase({ kind: "refused", message: tabRefusalSentence(code) });
    }
  }

  if (phase.kind === "override") {
    return (
      <ManagerOverrideDialog
        permission="TAB_SHARE_VOID"
        action={`Tab ${detail.tabNumber} · ${share?.label ?? "share"} · Void share`}
        onGranted={(token) => void confirm(token)}
        onClose={() => setPhase({ kind: "editing" })}
      />
    );
  }

  return (
    <AccessibleDialog className="qtb-dialog" labelledBy="tab-action-title" onClose={onClose}>
      <header className="qo-detail__header">
        <div>
          <h2 id="tab-action-title">{title}</h2>
          <p className="qo-detail__eyebrow">Tab {detail.tabNumber} · {detail.tableLabel}</p>
        </div>
        <button className="qo-detail__close qd-focusable" type="button" aria-label="Close" onClick={onClose}><X aria-hidden="true" /></button>
      </header>

      <div className="qo-detail__section">
        {phase.kind === "refused" ? <p className="qtb-error" role="alert">{phase.message}</p> : null}

        {action === "close" ? (
          <>
            <p className="qtb-consequence">{closeConsequence(detail)}</p>
            <label className="qtb-field">
              <span>Why are you closing it?</span>
              <select value={reason} disabled={inFlight} onChange={(event) => setReason(event.target.value as Exclude<TabCloseReason, "PAID"> | "")}>
                <option value="">Choose a reason</option>
                {CLOSE_REASONS.map(([value, label]) => <option key={value} value={value}>{label}</option>)}
              </select>
            </label>
            {reason === "SETTLED_OFFLINE" ? (
              <p className="qtb-hint">QuickDish records no money for this tab and leaves it out of net sales.</p>
            ) : null}
          </>
        ) : null}

        {action === "move" ? (
          <>
            <p className="qtb-consequence">The kitchen tickets for this tab will move with it.</p>
            <label className="qtb-field">
              <span>Move it to</span>
              <select value={tableId} disabled={inFlight} onChange={(event) => setTableId(event.target.value)}>
                <option value="">Choose a table</option>
                {tables.map((table) => <option key={table.id} value={table.id}>{table.label}</option>)}
              </select>
            </label>
            {tables.length === 0 ? <p className="qtb-hint">No other active table is free right now.</p> : null}
          </>
        ) : null}

        {action === "void" ? (
          <>
            <p className="qtb-consequence">{share?.label} is cancelled and the diners can split the bill again. A paid share is refunded instead.</p>
            <label className="qtb-field">
              <span>Reason</span>
              <select value={reasonCode} disabled={inFlight} onChange={(event) => setReasonCode(event.target.value as OrderActionReason | "")}>
                <option value="">Choose a reason</option>
                {REASON_OPTIONS.map(([value, label]) => <option key={value} value={value}>{label}</option>)}
              </select>
            </label>
          </>
        ) : null}

        {action === "move" ? null : (
          <label className="qtb-field">
            <span>{noteRequired ? "Add a note (required)" : "Add a note"}</span>
            <textarea value={note} maxLength={500} disabled={inFlight} onChange={(event) => setNote(event.target.value)} />
          </label>
        )}

        <div className="qtb-dialog__actions">
          <button className="qst-button" type="button" disabled={inFlight} onClick={onClose}>Keep as it is</button>
          <button className="qst-button qst-button--primary" type="button" disabled={incomplete || inFlight} aria-busy={inFlight} onClick={() => void confirm()}>
            {inFlight ? "Sending…" : confirmLabel}
          </button>
        </div>
      </div>
    </AccessibleDialog>
  );
}
