"use client";

import type { components } from "@quickdish/api-client";
import { X } from "lucide-react";
import { useState } from "react";
import { OFFLINE_PAYMENT_REFUSAL, OFFLINE_QUEUE_UNAVAILABLE, OFFLINE_TENDER_QUEUED } from "../offline/offline-view";
import { useOfflineState } from "../offline/useOfflineState";
import { autoPrintReceipt } from "../printing/auto-print";
import { usePrintQueue } from "../printing/print-queue";
import { printStateLabel } from "../printing/print-view";
import type { PrintJobState } from "../printing/print-view";
import { useReceiptPrinter } from "../printing/useReceiptPrinter";
import { AdminApiError, adminRequest } from "./admin-api";
import { cashAllocationViewSchema, cashPaymentViewSchema } from "./admin-schemas";
import { AccessibleDialog } from "./AccessibleDialog";
import { TENDER_PRESET_CENTAVOS, allocationIsAcceptable, cashRefusalSentence, changeCentavos, tenderHint, tenderIsAcceptable } from "./cash-tender";
import { centavosToPesos, formatPhp, pesosToCentavos } from "./format";
import { NumberPad, applyPadKey } from "./NumberPad";
import { TenderAllocationPanel } from "./TenderAllocationPanel";

export type CashPaymentView = components["schemas"]["CashPaymentView"];
export type SubjectSettlement = components["schemas"]["SubjectSettlement"];
export type CashAllocationView = components["schemas"]["CashAllocationView"];

/** Where a bill's allocations are posted. The path segment is the kind in the spelling the URL uses. */
export function settlementPath(settlement: SubjectSettlement): string {
  return `/api/settlements/${settlement.subjectKind === "ORDER" ? "orders" : "shares"}/${settlement.subjectId}`;
}

function allocationPath(settlement: SubjectSettlement): string {
  return `${settlementPath(settlement)}/cash-allocations`;
}

interface CashTenderDialogProps {
  /** What the screen showed as owed. It is sent as `expectedAmountDueCentavos`, so money is never taken against a figure nobody saw. */
  amountDueCentavos: number;
  /** Where the tender is posted: an order's or one share's cash-payment route. */
  tenderPath: string;
  /** What this settles, in the words the cashier reads: an order number, or a tab and its share. */
  subject: string;
  /**
   * The bill as the API states it, when the caller has read it. With one the dialog takes part of the bill
   * against `/api/settlements/...`; without one it takes the whole of it against `tenderPath`, which is the
   * single-tender request every caller sent before mixed tender and is still what an undivided sale sends.
   */
  settlement?: SubjectSettlement;
  /**
   * Reads the subject again when the server says the amount moved, and answers its current amount due. Without
   * one the dialog says the amount changed and closes the tender rather than guessing a new figure.
   */
  onAmountChanged?: () => Promise<number | undefined>;
  /** Hands the collected tender to the caller, which refreshes what it shows and opens the receipt. */
  onCollected: (payment: CashPaymentView) => void;
  /**
   * Hands one allocation of a split bill to the caller, which refreshes the balance. It is called instead of
   * `onCollected` whenever a `settlement` is given, because an allocation answers with the bill rather than with
   * the subject's new status.
   */
  onAllocated?: (view: CashAllocationView) => void;
  /**
   * Where this sale's receipt and its print trail live, for a counter that prints receipts on a paired printer.
   * Given them, a settled sale prints itself; without them the cashier opens the receipt and prints it, which is
   * what every caller did before a printer could be paired.
   */
  receiptPaths?: { document: string; prints: string };
  /**
   * What this tender is, for a terminal that may have to queue it. Given it, a cashier keeps taking cash while
   * the network is down: the act is written to this device under its own key and replayed exactly once when the
   * line is back. Without it the dialog says the till has to be online, which is what a split bill's allocation
   * is told — a bill the server is still dividing cannot be settled from a stored figure.
   */
  offlineTender?:
    | { kind: "COLLECT_ORDER_CASH"; orderId: string }
    | { kind: "COLLECT_SHARE_CASH"; tabId: string; shareId: string };
  onClose: () => void;
}

/** What the confirm button says: taking the money, recording it on this terminal, or working. */
function confirmLabel(inFlight: boolean, online: boolean): string {
  if (inFlight) return online ? "Taking cash…" : "Recording cash…";
  return online ? "Confirm cash payment" : "Record cash offline";
}

/** What one tender settled, however it was taken, which is all the success screen needs. */
interface TakenTender {
  amountCentavos: number;
  tenderedCentavos: number;
  changeCentavos: number;
  remainingCentavos: number | undefined;
  /** True when the act was written to this terminal to be replayed, rather than taken by the server. */
  queued?: boolean;
}

type Phase =
  | { kind: "editing" }
  | { kind: "sending" }
  | { kind: "refused"; message: string }
  | { kind: "collected"; taken: TakenTender };

/**
 * The one dialog behind every "Take cash": the counter screen, an order still awaiting payment, and an unpaid
 * share of a tab. It shows the amount due, the tender a cashier was handed and the change to give back, and it
 * confirms nothing until the tender covers the amount.
 *
 * It sends one `clientRequestId` generated when it opened, so a double-tapped Confirm is the replay the API
 * answers from the payment it already wrote rather than a second tender. It sends the amount it rendered, and a
 * `cash-amount-changed` is surfaced by reading the subject again and drawing the new figure — never by retrying
 * against an amount the cashier has not been shown.
 */
export function CashTenderDialog({ amountDueCentavos, tenderPath, subject, settlement, onAmountChanged, onCollected, onAllocated, receiptPaths, offlineTender, onClose }: Readonly<CashTenderDialogProps>) {
  const [clientRequestId] = useState(() => crypto.randomUUID());
  const offline = useOfflineState();
  const printer = useReceiptPrinter();
  const device = printer.device;
  const { enqueue } = usePrintQueue(device ? (document) => device.send(document) : undefined);
  const [printState, setPrintState] = useState<PrintJobState>();
  const [amountDue, setAmountDue] = useState(settlement?.remainingCentavos ?? amountDueCentavos);
  const [tender, setTender] = useState("");
  const [allocation, setAllocation] = useState("");
  const [phase, setPhase] = useState<Phase>({ kind: "editing" });

  const tendered = tender === "" ? undefined : pesosToCentavos(tender);
  const inFlight = phase.kind === "sending";
  const splitting = settlement !== undefined && onAllocated !== undefined;
  // How much of the bill this tender settles: what the cashier typed, or the whole balance, which is what an
  // undivided sale always means and what the API reads an absent amount as.
  const allocated = !splitting || allocation === "" ? amountDue : pesosToCentavos(allocation);
  const allocationOk = !splitting || allocationIsAcceptable(amountDue, allocated);
  const due = allocated ?? amountDue;
  const acceptable = allocationOk && tenderIsAcceptable(due, tendered);
  const change = acceptable && tendered !== undefined ? changeCentavos(due, tendered) : 0;
  // What this dialog may do with no network: an undivided cash sale it was given the subject of, and nothing
  // else. A split bill's allocation and every provider payment wait for the line.
  const canQueue = offlineTender !== undefined && !splitting;

  async function confirm() {
    if (inFlight || !acceptable || tendered === undefined || allocated === undefined) return;
    if (!offline.online) {
      await queueTender(tendered, allocated);
      return;
    }
    setPhase({ kind: "sending" });
    try {
      if (splitting) {
        const view = await adminRequest(allocationPath(settlement), cashAllocationViewSchema, {
          method: "POST",
          // An amount equal to the whole balance is still sent, because the screen showed a figure and the
          // request has to name the one it showed. `expectedRemainingCentavos` is that balance.
          // The drawer this terminal is working goes with the money: the till the notes went into is what the
          // count at the end of the shift has to balance, and with two registers trading the server will not
          // guess. The terminal already knows which drawer it is, from the shift open on it.
          body: JSON.stringify({ clientRequestId, amountCentavos: allocated, tenderedCentavos: tendered, expectedRemainingCentavos: amountDue, ...(printer.registerId ? { registerId: printer.registerId } : {}) }),
        });
        setPhase({ kind: "collected", taken: {
          amountCentavos: view.allocation.amountCentavos,
          tenderedCentavos: view.allocation.tenderedCentavos ?? tendered,
          changeCentavos: view.allocation.changeCentavos ?? 0,
          remainingCentavos: view.settlement.remainingCentavos,
        } });
        onAllocated(view);
        return;
      }
      const payment = await adminRequest(tenderPath, cashPaymentViewSchema, {
        method: "POST",
        body: JSON.stringify({ clientRequestId, tenderedCentavos: tendered, expectedAmountDueCentavos: amountDue, ...(printer.registerId ? { registerId: printer.registerId } : {}) }),
      });
      setPhase({ kind: "collected", taken: {
        amountCentavos: payment.amountDueCentavos,
        tenderedCentavos: payment.tenderedCentavos,
        changeCentavos: payment.changeCentavos,
        remainingCentavos: undefined,
      } });
      onCollected(payment);
      // The sale is settled, so the receipt exists: a counter with a paired printer gets it without anyone
      // opening a dialog. A print that cannot be recorded is not made, which is why this runs after the tender
      // and never blocks the change the cashier is counting out.
      if (receiptPaths) {
        void autoPrintReceipt({ documentPath: receiptPaths.document, printsPath: receiptPaths.prints, printer, enqueue })
          .then(setPrintState)
          .catch(() => setPrintState("FAILED"));
      }
    } catch (error) {
      const code = error instanceof AdminApiError ? error.code : undefined;
      if (code === "cash-amount-changed") {
        const current = await onAmountChanged?.();
        if (current !== undefined) setAmountDue(current);
        setPhase({ kind: "refused", message: cashRefusalSentence(code) });
        return;
      }
      setPhase({ kind: "refused", message: cashRefusalSentence(code) });
    } finally {
      // The tender never survives a request: a figure left in the field after a refusal is the one a cashier
      // confirms a second time without reading it.
      setTender("");
    }
  }

  /**
   * Writes the tender to this terminal to be replayed, which is what a cashier does when the network is down and
   * the customer is holding out cash. It carries its own key, so the sync applies it exactly once however many
   * times the batch is resent, and the change is counted out from the figure on the screen — the server re-prices
   * the bill and refuses the act outright if it has moved.
   */
  async function queueTender(tenderedCentavos: number, allocatedCentavos: number) {
    if (!offlineTender || splitting) {
      // A split bill is divided by the server; there is no stored figure a share's allocation could be taken
      // against, so this one waits for the line to come back.
      setPhase({ kind: "refused", message: OFFLINE_PAYMENT_REFUSAL });
      return;
    }
    setPhase({ kind: "sending" });
    const payload = offlineTender.kind === "COLLECT_ORDER_CASH"
      ? { orderId: offlineTender.orderId, tenderedCentavos, expectedAmountDueCentavos: amountDue }
      : { tabId: offlineTender.tabId, shareId: offlineTender.shareId, tenderedCentavos, expectedAmountDueCentavos: amountDue };
    const queued = await offline.queue(offlineTender.kind, payload);
    if (queued === undefined) {
      setPhase({ kind: "refused", message: OFFLINE_QUEUE_UNAVAILABLE });
      setTender("");
      return;
    }
    setPhase({ kind: "collected", taken: {
      amountCentavos: allocatedCentavos,
      tenderedCentavos,
      changeCentavos: changeCentavos(allocatedCentavos, tenderedCentavos),
      remainingCentavos: undefined,
      queued: true,
    } });
  }

  if (phase.kind === "collected") {
    const { taken } = phase;
    return (
      <AccessibleDialog className="qct-dialog" labelledBy="cash-tender-title" onClose={onClose}>
        <header className="qo-detail__header">
          <div>
            <h2 id="cash-tender-title">{taken.queued ? "Cash recorded" : "Cash taken"}</h2>
            <p className="qo-detail__eyebrow">{subject}</p>
          </div>
          <button className="qo-detail__close qd-focusable" type="button" aria-label="Close" onClick={onClose}><X aria-hidden="true" /></button>
        </header>
        <div className="qo-detail__section">
          <p className="qct-change" data-testid="cash-change">
            <span>Change</span>
            <strong className="qo-money">{formatPhp(taken.changeCentavos)}</strong>
          </p>
          <dl className="qct-figures">
            <div><dt>Amount due</dt><dd className="qo-money">{formatPhp(taken.amountCentavos)}</dd></div>
            <div><dt>Tendered</dt><dd className="qo-money">{formatPhp(taken.tenderedCentavos)}</dd></div>
            {taken.remainingCentavos === undefined ? null : (
              <div><dt>Still to pay</dt><dd className="qo-money" data-testid="cash-remaining">{formatPhp(taken.remainingCentavos)}</dd></div>
            )}
          </dl>
          {taken.queued ? (
            <p className="qo-detail__eyebrow" role="status" data-testid="cash-queued">{OFFLINE_TENDER_QUEUED}</p>
          ) : null}
          {printState ? (
            <p className={printState === "PRINTED" ? "qo-detail__eyebrow" : "qct-error"} role="status" data-testid="cash-print-state">
              {printState === "PRINTED"
                ? "The receipt printed."
                : `${printStateLabel(printState)}. Open the receipt to print it again.`}
            </p>
          ) : null}
          <div className="qct-actions">
            <button type="button" className="qct-button qct-button--primary qd-focusable" data-dialog-initial-focus onClick={onClose}>Done</button>
          </div>
        </div>
      </AccessibleDialog>
    );
  }

  return (
    <AccessibleDialog className="qct-dialog" labelledBy="cash-tender-title" onClose={onClose}>
      <header className="qo-detail__header">
        <div>
          <h2 id="cash-tender-title">Take cash</h2>
          <p className="qo-detail__eyebrow">{subject}</p>
        </div>
        <button className="qo-detail__close qd-focusable" type="button" aria-label="Close" onClick={onClose}><X aria-hidden="true" /></button>
      </header>

      <div className="qo-detail__section qct-body">
        {phase.kind === "refused" ? <p className="qct-error qct-body__error" role="alert">{phase.message}</p> : null}
        {offline.online ? null : (
          <p className="qo-detail__eyebrow" role="status" data-testid="cash-offline-note">
            {canQueue
              ? "This terminal is offline. The cash is recorded here and syncs when the network returns."
              : OFFLINE_PAYMENT_REFUSAL}
          </p>
        )}

        <div className="qct-left">
          <p className="qct-due">
            <span>Amount due</span>
            <strong className="qo-money" data-testid="cash-amount-due">{formatPhp(due)}</strong>
          </p>

          {splitting ? (
            <TenderAllocationPanel
              amountDueCentavos={settlement.amountDueCentavos}
              remainingCentavos={amountDue}
              allocations={settlement.allocations}
              amount={allocation}
              allocatedCentavos={allocation === "" ? undefined : pesosToCentavos(allocation)}
              disabled={inFlight}
              onAmountChange={setAllocation}
            />
          ) : null}

          <label className="qct-field">
            <span>Cash received</span>
            <span className="qct-field__box">
              <span className="qct-field__prefix" aria-hidden="true">₱</span>
              <input
                type="text"
                inputMode="none"
                readOnly
                autoComplete="off"
                value={tender}
                disabled={inFlight}
                data-dialog-initial-focus
                aria-describedby="cash-tender-hint"
                onChange={(event) => setTender(event.target.value)}
                onKeyDown={(event) => {
                  if (event.ctrlKey || event.metaKey || event.altKey) return;
                  if (/^[0-9.]$/.test(event.key) || event.key === "Backspace") {
                    event.preventDefault();
                    setTender((current) => applyPadKey(current, event.key));
                  }
                }}
              />
            </span>
            <small id="cash-tender-hint">{tenderHint(due, tendered, tender !== "")}</small>
          </label>

          <div className="qct-quick" role="group" aria-label="Quick tender">
            <span className="qct-quick__title" aria-hidden="true">Quick amounts</span>
            <div className="qct-presets">
              <button
                type="button"
                className="qct-button qd-focusable"
                aria-pressed={tender === centavosToPesos(due)}
                disabled={inFlight}
                onClick={() => setTender(centavosToPesos(due))}
              >
                Exact
              </button>
              {TENDER_PRESET_CENTAVOS.filter((preset) => preset >= due).map((preset) => (
                <button
                  key={preset}
                  type="button"
                  className="qct-button qd-focusable"
                  aria-pressed={tender === centavosToPesos(preset)}
                  disabled={inFlight}
                  onClick={() => setTender(centavosToPesos(preset))}
                >
                  {formatPhp(preset)}
                </button>
              ))}
            </div>
          </div>

          <p className="qct-changebox" aria-live="polite">
            <span>Change to give</span>
            <strong className="qo-money" data-testid="cash-change-preview">{formatPhp(change)}</strong>
          </p>
        </div>

        <div className="qct-right">
          <p className="qct-right__title" aria-hidden="true">Enter amount</p>
          <NumberPad value={tender} onChange={setTender} disabled={inFlight} />
        </div>

        <div className="qct-actions qct-body__actions">
          <button type="button" className="qct-button qd-focusable" disabled={inFlight} onClick={onClose}>Cancel</button>
          <button
            type="button"
            className="qct-button qct-button--primary qd-focusable"
            disabled={!acceptable || inFlight || (!offline.online && !canQueue)}
            aria-busy={inFlight}
            onClick={() => void confirm()}
          >
            {confirmLabel(inFlight, offline.online)}
          </button>
        </div>
      </div>    </AccessibleDialog>
  );
}
