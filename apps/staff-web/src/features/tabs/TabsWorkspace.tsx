"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import { adminRequest } from "../shared/admin-api";
import { staffTabDetailSchema, staffTabPageSchema } from "../shared/admin-schemas";
import { formatManilaDateTime, formatPhp } from "../shared/format";
import { CashTenderDialog } from "../shared/CashTenderDialog";
import type { SubjectSettlement } from "../shared/CashTenderDialog";
import { subjectSettlementSchema } from "../shared/admin-schemas";
import { ReceiptDialog } from "../orders/ReceiptDialog";
import { ShareRefundDialog } from "./ShareRefundDialog";
import { SplitPlanDialog } from "./SplitPlanDialog";
import { StartTabDialog } from "./StartTabDialog";
import { TabActionDialog } from "./TabActionDialog";
import type { TabAction } from "./TabActionDialog";
import { TabDetailPanel } from "./TabDetailPanel";
import { useDemoControlProps } from "../shared/demo";
import { balanceCentavos, closeReasonLabel, tabStatusLabel } from "./tabs-view";
import type { StaffTabDetail, StaffTabShare, StaffTabSummary } from "./tabs-view";

type ViewState = "loading" | "ready" | "error";

/** A tab moves while staff watch it, so the list is read again on this cadence. */
const REFRESH_INTERVAL_MS = 15_000;

interface TabsWorkspaceProps {
  /** A tab to open as soon as the screen loads, which is how "Back to tab" returns from the counter screen. */
  initialTabId?: string;
}

/**
 * The tabs a restaurant is running: what each table owes, what it has paid, and what staff do about it — start a
 * table's tab, add a round to it, prepare its bill, take cash for a share, void or refund one, move the tab or
 * close it. Every figure here is the server's; nothing on this screen recomputes a bill.
 */
export function TabsWorkspace({ initialTabId }: Readonly<TabsWorkspaceProps> = {}) {
  const [tabs, setTabs] = useState<readonly StaffTabSummary[]>([]);
  const [state, setState] = useState<ViewState>("loading");
  const [detail, setDetail] = useState<StaffTabDetail>();
  const [action, setAction] = useState<{ action: TabAction; share?: StaffTabShare }>();
  const [refunding, setRefunding] = useState<StaffTabShare>();
  const [tendering, setTendering] = useState<StaffTabShare>();
  const [receiptShare, setReceiptShare] = useState<StaffTabShare>();
  const [tenderingBill, setTenderingBill] = useState<SubjectSettlement>();
  const [shareBalances, setShareBalances] = useState<Readonly<Record<string, number>>>({});
  const [splitting, setSplitting] = useState(false);
  const [starting, setStarting] = useState(false);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<string>();
  const openId = useRef<string>(undefined);
  const demo = useDemoControlProps();

  const load = useCallback(async (signal?: AbortSignal) => {
    try {
      const page = await adminRequest("/api/tabs/list?size=50", staffTabPageSchema, signal ? { signal } : {});
      if (signal?.aborted) return;
      setTabs(page.items);
      setState("ready");
    } catch (error) {
      if (!(error instanceof Error && error.name === "AbortError")) setState((current) => (current === "ready" ? current : "error"));
    }
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    const first = window.setTimeout(() => void load(controller.signal), 0);
    const interval = window.setInterval(() => void load(controller.signal), REFRESH_INTERVAL_MS);
    return () => {
      window.clearTimeout(first);
      window.clearInterval(interval);
      controller.abort();
    };
  }, [load]);

  /** One share's bill as the API states it: what it owes, what has been tendered, and what is left. */
  const readBill = useCallback(async (shareId: string): Promise<SubjectSettlement | undefined> => {
    try {
      return await adminRequest(`/api/settlements/shares/${shareId}`, subjectSettlementSchema);
    } catch {
      // A share that predates the settlement ledger has no bill to read. The whole-amount tender still works,
      // which is what the dialog falls back to when it is given no settlement.
      return undefined;
    }
  }, []);

  /** Reads one tab and shows it, answering what was read so a caller can look inside it as well. */
  const reread = useCallback(async (id: string): Promise<StaffTabDetail | undefined> => {
    try {
      const loaded = await adminRequest(`/api/tabs/${id}`, staffTabDetailSchema);
      if (openId.current === id) {
        setDetail(loaded);
        // What each payable share still owes, so a part-paid share says so on the panel rather than showing its
        // whole amount as though nothing had been taken.
        const payable = loaded.shares.filter((share) => share.status === "PLANNED" || share.status === "PAYING");
        const bills = await Promise.all(payable.map((share) => readBill(share.id)));
        if (openId.current === id) {
          setShareBalances(Object.fromEntries(bills
            .filter((bill): bill is SubjectSettlement => bill !== undefined)
            .map((bill) => [bill.subjectId, bill.remainingCentavos])));
        }
      }
      return loaded;
    } catch {
      setNotice("That tab could not be opened. Refresh and try again.");
      return undefined;
    }
  }, [readBill]);

  const open = useCallback(async (id: string) => {
    openId.current = id;
    setBusy(true);
    setNotice(undefined);
    try {
      await reread(id);
    } finally {
      setBusy(false);
    }
  }, [reread]);

  useEffect(() => {
    if (!initialTabId) return undefined;
    // Started after this effect, the way the list read above is, so the first state update is not a cascading
    // render inside the effect body.
    const timer = window.setTimeout(() => void open(initialTabId), 0);
    return () => window.clearTimeout(timer);
  }, [initialTabId, open]);

  function applyUpdate(updated: StaffTabDetail) {
    setDetail(updated);
    void load();
  }

  const live = tabs.filter((tab) => tab.status !== "CLOSED");
  const closed = tabs.filter((tab) => tab.status === "CLOSED");

  return (
    <section className="qtb-workspace" aria-labelledby="tabs-page-title">
      <header className="qst-header">
        <div>
          <h1 id="tabs-page-title" className="qd-title-accent">Tabs</h1>
          <p>Every table bill that is open, settling or recently closed, with what it owes and what it has paid.</p>
        </div>
        <button className="qst-button qst-button--primary" type="button" disabled={busy} {...demo} data-testid="start-tab" onClick={() => setStarting(true)}>Start tab</button>
      </header>

      {notice ? <p className="qst-notice qst-notice--alert" role="alert">{notice}</p> : null}
      {state === "loading" ? <p className="qst-state" role="status">Loading tabs…</p> : null}
      {state === "error" ? (
        <div className="qst-state" role="alert">
          <h2>Tabs could not load</h2>
          <p>Check your connection and try again.</p>
          <button className="qst-button qst-button--primary" type="button" onClick={() => { setState("loading"); void load(); }}>Try again</button>
        </div>
      ) : null}

      {state === "ready" ? (
        <>
          <p className="qtb-count">{live.length === 1 ? "1 tab is open" : `${live.length} tabs are open`}</p>
          {tabs.length === 0 ? (
            <p className="qst-state">No table has a tab yet. A diner opens one by scanning their chair&apos;s code, or you start one here.</p>
          ) : (
            <table className="qtb-table">
              <caption className="qd-sr-only">Tabs, newest first</caption>
              <thead>
                <tr>
                  <th scope="col">Tab</th>
                  <th scope="col">Table</th>
                  <th scope="col">Opened</th>
                  <th scope="col">Rounds</th>
                  <th scope="col">Amount due</th>
                  <th scope="col">Paid</th>
                  <th scope="col">Balance</th>
                  <th scope="col">Status</th>
                  <th scope="col"><span className="qd-sr-only">Open</span></th>
                </tr>
              </thead>
              <tbody>
                {[...live, ...closed].map((tab) => (
                  <tr key={tab.id}>
                    <th scope="row">{tab.tabNumber}</th>
                    <td>{tab.tableLabel}</td>
                    <td>{formatManilaDateTime(tab.openedAt)}</td>
                    <td>{tab.roundCount}</td>
                    <td className="qo-money">{formatPhp(tab.amountDueCentavos)}</td>
                    <td className="qo-money">{formatPhp(tab.paidCentavos)}</td>
                    <td className="qo-money">{formatPhp(balanceCentavos(tab))}</td>
                    <td>
                      {tabStatusLabel(tab.status)}
                      {tab.closedReason ? ` · ${closeReasonLabel(tab.closedReason)}` : ""}
                      {tab.flaggedAt ? <span className="qtb-badge">No activity</span> : null}
                    </td>
                    <td>
                      <button className="qst-button" type="button" disabled={busy} onClick={() => void open(tab.id)}>Open tab {tab.tabNumber}</button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </>
      ) : null}

      {detail ? (
        <TabDetailPanel
          detail={detail}
          busy={busy}
          onClose={() => { openId.current = undefined; setDetail(undefined); }}
          onCloseTab={() => setAction({ action: "close" })}
          onMoveTab={() => setAction({ action: "move" })}
          onPrepareBill={() => setSplitting(true)}
          onVoidShare={(share) => setAction({ action: "void", share })}
          onTakeCash={(share) => {
            setTendering(share);
            // The bill is read before the dialog opens, so the balance it draws is the server's own figure and
            // never this screen's subtraction. A share with no bill opens the whole-amount tender instead.
            void readBill(share.id).then((bill) => setTenderingBill(bill));
          }}
          onRefundShare={setRefunding}
          onViewReceipt={setReceiptShare}
          shareBalances={shareBalances}
        />
      ) : null}

      {detail && tendering ? (
        <CashTenderDialog
          amountDueCentavos={tendering.amountDueCentavos}
          tenderPath={`/api/tabs/${detail.id}/shares/${tendering.id}/cash-payment`}
          subject={`Tab ${detail.tabNumber} · ${tendering.label}`}
          receiptPaths={{ document: `/api/tabs/${detail.id}/shares/${tendering.id}/receipt`, prints: `/api/tabs/${detail.id}/shares/${tendering.id}/receipt/prints` }}
          // One share, settled in full, is a cash act a terminal may record offline. A share the server is still
          // dividing is not: the dialog says so rather than taking money against a figure that may have moved.
          offlineTender={{ kind: "COLLECT_SHARE_CASH", tabId: detail.id, shareId: tendering.id }}
          {...(tenderingBill ? { settlement: tenderingBill } : {})}
          onAmountChanged={async () => {
            if (!openId.current) return undefined;
            const current = await reread(openId.current);
            return current?.shares.find((share) => share.id === tendering.id)?.amountDueCentavos;
          }}
          onCollected={() => { if (openId.current) void open(openId.current); }}
          onAllocated={() => { if (openId.current) void open(openId.current); }}
          onClose={() => { setTendering(undefined); setTenderingBill(undefined); }}
        />
      ) : null}

      {detail && action ? (
        <TabActionDialog
          action={action.action}
          detail={detail}
          {...(action.share ? { share: action.share } : {})}
          onClose={() => setAction(undefined)}
          onDone={applyUpdate}
        />
      ) : null}

      {starting ? (
        <StartTabDialog
          tabs={tabs}
          onClose={() => setStarting(false)}
          onOpened={(opened) => { openId.current = opened.id; setDetail(opened); void load(); }}
        />
      ) : null}

      {detail && splitting ? (
        <SplitPlanDialog
          detail={detail}
          onClose={() => setSplitting(false)}
          onDone={applyUpdate}
        />
      ) : null}

      {detail && refunding ? (
        <ShareRefundDialog
          detail={detail}
          share={refunding}
          onClose={() => setRefunding(undefined)}
          onSettled={() => { if (openId.current) void open(openId.current); }}
        />
      ) : null}

      {detail && receiptShare ? (
        <ReceiptDialog
          orderNumber={receiptShare.paymentReference}
          receiptPath={`/api/tabs/${detail.id}/shares/${receiptShare.id}/receipt`}
          printsPath={`/api/tabs/${detail.id}/shares/${receiptShare.id}/receipt/prints`}
          eyebrow={`Tab ${detail.tabNumber} · ${receiptShare.label}`}
          onClose={() => setReceiptShare(undefined)}
        />
      ) : null}
    </section>
  );
}
