"use client";

import { Banknote, CircleSlash, RotateCcw } from "lucide-react";
import Link from "next/link";
import { useState } from "react";
import { AdminApiError, adminRequest } from "../shared/admin-api";
import { paymentAttentionOutcomeSchema } from "../shared/admin-schemas";
import { useDemoControlProps } from "../shared/demo";
import { formatPhp, pesosToCentavos } from "../shared/format";
import { changeCentavos, tenderHint, tenderIsAcceptable } from "../shared/cash-tender";
import { attentionActionLabel, attentionReasonLabel, attentionRefusal } from "./payment-view";
import type { PaymentAttentionAction, PaymentAttentionRow } from "./payment-view";

interface PaymentAttentionActionsProps {
  row: PaymentAttentionRow;
  /** Reads the queue and the payments list again once an act has committed. */
  onActed: () => void;
}

/** Why an act this row does not allow is out of reach, said once rather than discovered by pressing it. */
function blockedReason(action: PaymentAttentionAction, row: PaymentAttentionRow): string {
  if (action === "COLLECT_CASH") return "This bill can no longer take cash at the counter.";
  if (action === "CANCEL_UNPAID_ORDER") {
    return row.subjectKind === "TAB_SHARE"
      ? "A share of a tab is voided from the tab, not cancelled here."
      : "This order has moved on, so it is no longer cancelled but refunded.";
  }
  return row.subjectKind === "TAB_SHARE"
    ? "A share of a tab is re-keyed as a round on its tab."
    : "This order's lines can't be re-keyed here. Key the sale again from the menu.";
}

/**
 * What a cashier can actually do about a payment that is stuck: take the money at the counter, cancel the unpaid
 * order, or park its lines as a cart to be keyed again. Each one goes through the shipped path for that act, so
 * taking cash still closes the live hosted session at the provider first and cancelling still releases the stock.
 *
 * There is deliberately no "mark paid". Whether a provider payment succeeded is the provider's answer, carried by
 * its verified webhook; a figure this screen invented would sit in the reports and on a receipt with nothing to
 * reconcile it against. Which of the three acts is available is the server's decision, carried on the row, and a
 * refusal is explained with the API's own problem slug rather than with what this screen last believed.
 */
export function PaymentAttentionActions({ row, onActed }: Readonly<PaymentAttentionActionsProps>) {
  const [tender, setTender] = useState("");
  const [tendering, setTendering] = useState(false);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState("");
  const [cartHeld, setCartHeld] = useState(false);
  const demo = useDemoControlProps();

  const tendered = tender === "" ? undefined : pesosToCentavos(tender);
  const acceptable = tenderIsAcceptable(row.amountCentavos, tendered);
  const change = acceptable && tendered !== undefined ? changeCentavos(row.amountCentavos, tendered) : 0;
  const allows = (action: PaymentAttentionAction) => row.availableActions.includes(action);

  async function act(action: PaymentAttentionAction, body: Record<string, unknown> = {}) {
    if (busy) return;
    setBusy(true);
    setMessage("");
    try {
      const outcome = await adminRequest(`/api/payments/${row.paymentId}/attention-action`, paymentAttentionOutcomeSchema, {
        method: "POST",
        body: JSON.stringify({ clientRequestId: crypto.randomUUID(), action, ...body }),
      });
      if (outcome.action === "RECREATE_ORDER") setCartHeld(true);
      if (outcome.action === "COLLECT_CASH") {
        setMessage(`Cash taken. Change ${formatPhp(outcome.changeCentavos ?? 0)}.`);
        setTendering(false);
        setTender("");
      }
      if (outcome.action === "CANCEL_UNPAID_ORDER") setMessage("The unpaid order is cancelled.");
      onActed();
    } catch (error) {
      setMessage(attentionRefusal(error instanceof AdminApiError ? error.code : undefined));
    } finally {
      setBusy(false);
    }
  }

  return (
    <section className="qp-attention" aria-labelledby="payment-attention-title">
      <h3 id="payment-attention-title">Needs attention</h3>
      <p className="qp-attention__why">{attentionReasonLabel(row.reason)}</p>
      {row.lastFailureCode ? <p className="qp-attention__code">Last provider failure: {row.lastFailureCode}</p> : null}
      {row.reconciliationCode ? <p className="qp-attention__code">Last check: {row.reconciliationCode}</p> : null}

      {tendering && allows("COLLECT_CASH") ? (
        <div className="qp-attention__tender">
          <label>
            <span>Cash received</span>
            <input
              type="text"
              inputMode="decimal"
              autoComplete="off"
              value={tender}
              disabled={busy}
              onChange={(event) => setTender(event.target.value.replace(/[^0-9.]/g, ""))}
            />
          </label>
          <small>{tenderHint(row.amountCentavos, tendered, tender !== "")}</small>
          <p className="qp-attention__change" aria-live="polite"><span>Change to give</span><strong className="qo-money">{formatPhp(change)}</strong></p>
          <div className="qp-attention__confirm">
            <button type="button" className="qp-print qd-focusable" disabled={busy} onClick={() => { setTendering(false); setTender(""); }}>Cancel</button>
            <button
              type="button"
              className="qp-print qd-focusable"
              disabled={busy || !acceptable}
              aria-busy={busy}
              {...demo}
              onClick={() => void act("COLLECT_CASH", { tenderedCentavos: tendered })}
            >
              {busy ? "Taking cash…" : `Confirm ${formatPhp(row.amountCentavos)}`}
            </button>
          </div>
        </div>
      ) : null}

      <div className="qp-attention__actions">
        <button
          type="button"
          className="qp-print qd-focusable"
          disabled={busy || !allows("COLLECT_CASH")}
          title={allows("COLLECT_CASH") ? undefined : blockedReason("COLLECT_CASH", row)}
          {...demo}
          onClick={() => setTendering(true)}
        >
          <Banknote aria-hidden="true" />{attentionActionLabel("COLLECT_CASH")}
        </button>
        <button
          type="button"
          className="qp-print qd-focusable"
          disabled={busy || !allows("CANCEL_UNPAID_ORDER")}
          title={allows("CANCEL_UNPAID_ORDER") ? undefined : blockedReason("CANCEL_UNPAID_ORDER", row)}
          {...demo}
          onClick={() => void act("CANCEL_UNPAID_ORDER", { reasonCode: "CUSTOMER_CANCELLED" })}
        >
          <CircleSlash aria-hidden="true" />{attentionActionLabel("CANCEL_UNPAID_ORDER")}
        </button>
        <button
          type="button"
          className="qp-print qd-focusable"
          disabled={busy || !allows("RECREATE_ORDER")}
          title={allows("RECREATE_ORDER") ? undefined : blockedReason("RECREATE_ORDER", row)}
          {...demo}
          onClick={() => void act("RECREATE_ORDER")}
        >
          <RotateCcw aria-hidden="true" />{attentionActionLabel("RECREATE_ORDER")}
        </button>
      </div>

      {/* Each act that is out of reach says so in full, not only in a tooltip a touch screen never shows. */}
      <ul className="qp-attention__blocked">
        {(["COLLECT_CASH", "CANCEL_UNPAID_ORDER", "RECREATE_ORDER"] as const)
          .filter((action) => !allows(action))
          .map((action) => <li key={action}>{attentionActionLabel(action)}: {blockedReason(action, row)}</li>)}
      </ul>

      {cartHeld ? (
        <p className="qp-attention__held" role="status">
          The lines are parked as a held cart. <Link className="qd-focusable" href="/order-entry?held=1">Open Held orders</Link> to review and place the sale.
        </p>
      ) : null}
      <p className="qp-attention__message" role="status">{message}</p>
    </section>
  );
}
