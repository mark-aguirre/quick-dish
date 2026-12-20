"use client";

import type { components } from "@quickdish/api-client";
import { X } from "lucide-react";
import { useState } from "react";
import { AdminApiError, adminRequest } from "./admin-api";
import { cashPaymentViewSchema } from "./admin-schemas";
import { AccessibleDialog } from "./AccessibleDialog";
import { TENDER_PRESET_CENTAVOS, cashRefusalSentence, changeCentavos, tenderHint, tenderIsAcceptable } from "./cash-tender";
import { centavosToPesos, formatPhp, pesosToCentavos } from "./format";
import { NumberPad, applyPadKey } from "./NumberPad";

export type CashPaymentView = components["schemas"]["CashPaymentView"];

interface CashTenderDialogProps {
  /** What the screen showed as owed. It is sent as `expectedAmountDueCentavos`, so money is never taken against a figure nobody saw. */
  amountDueCentavos: number;
  /** Where the tender is posted: an order's or one share's cash-payment route. */
  tenderPath: string;
  /** What this settles, in the words the cashier reads: an order number, or a tab and its share. */
  subject: string;
  /**
   * Reads the subject again when the server says the amount moved, and answers its current amount due. Without
   * one the dialog says the amount changed and closes the tender rather than guessing a new figure.
   */
  onAmountChanged?: () => Promise<number | undefined>;
  /** Hands the collected tender to the caller, which refreshes what it shows and opens the receipt. */
  onCollected: (payment: CashPaymentView) => void;
  onClose: () => void;
}

type Phase =
  | { kind: "editing" }
  | { kind: "sending" }
  | { kind: "refused"; message: string }
  | { kind: "collected"; payment: CashPaymentView };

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
export function CashTenderDialog({ amountDueCentavos, tenderPath, subject, onAmountChanged, onCollected, onClose }: Readonly<CashTenderDialogProps>) {
  const [clientRequestId] = useState(() => crypto.randomUUID());
  const [amountDue, setAmountDue] = useState(amountDueCentavos);
  const [tender, setTender] = useState("");
  const [phase, setPhase] = useState<Phase>({ kind: "editing" });

  const tendered = tender === "" ? undefined : pesosToCentavos(tender);
  const inFlight = phase.kind === "sending";
  const acceptable = tenderIsAcceptable(amountDue, tendered);
  const change = acceptable && tendered !== undefined ? changeCentavos(amountDue, tendered) : 0;

  async function confirm() {
    if (inFlight || !acceptable || tendered === undefined) return;
    setPhase({ kind: "sending" });
    try {
      const payment = await adminRequest(tenderPath, cashPaymentViewSchema, {
        method: "POST",
        body: JSON.stringify({ clientRequestId, tenderedCentavos: tendered, expectedAmountDueCentavos: amountDue }),
      });
      setPhase({ kind: "collected", payment });
      onCollected(payment);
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

  if (phase.kind === "collected") {
    const { payment } = phase;
    return (
      <AccessibleDialog className="qct-dialog" labelledBy="cash-tender-title" onClose={onClose}>
        <header className="qo-detail__header">
          <div>
            <h2 id="cash-tender-title">Cash taken</h2>
            <p className="qo-detail__eyebrow">{subject}</p>
          </div>
          <button className="qo-detail__close qd-focusable" type="button" aria-label="Close" onClick={onClose}><X aria-hidden="true" /></button>
        </header>
        <div className="qo-detail__section">
          <p className="qct-change" data-testid="cash-change">
            <span>Change</span>
            <strong className="qo-money">{formatPhp(payment.changeCentavos)}</strong>
          </p>
          <dl className="qct-figures">
            <div><dt>Amount due</dt><dd className="qo-money">{formatPhp(payment.amountDueCentavos)}</dd></div>
            <div><dt>Tendered</dt><dd className="qo-money">{formatPhp(payment.tenderedCentavos)}</dd></div>
          </dl>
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

        <div className="qct-left">
          <p className="qct-due">
            <span>Amount due</span>
            <strong className="qo-money" data-testid="cash-amount-due">{formatPhp(amountDue)}</strong>
          </p>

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
            <small id="cash-tender-hint">{tenderHint(amountDue, tendered, tender !== "")}</small>
          </label>

          <div className="qct-quick" role="group" aria-label="Quick tender">
            <span className="qct-quick__title" aria-hidden="true">Quick amounts</span>
            <div className="qct-presets">
              <button
                type="button"
                className="qct-button qd-focusable"
                aria-pressed={tender === centavosToPesos(amountDue)}
                disabled={inFlight}
                onClick={() => setTender(centavosToPesos(amountDue))}
              >
                Exact
              </button>
              {TENDER_PRESET_CENTAVOS.filter((preset) => preset >= amountDue).map((preset) => (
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
            disabled={!acceptable || inFlight}
            aria-busy={inFlight}
            onClick={() => void confirm()}
          >
            {inFlight ? "Taking cash…" : "Confirm cash payment"}
          </button>
        </div>
      </div>    </AccessibleDialog>
  );
}
