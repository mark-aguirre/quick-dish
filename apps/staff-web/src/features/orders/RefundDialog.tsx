"use client";

import type { components } from "@quickdish/api-client";
import { Copy, Minus, Plus, X } from "lucide-react";
import { useEffect, useState } from "react";
import { useReceiptPrinter } from "../printing/useReceiptPrinter";
import { AdminApiError, adminRequest, adminRequestWithStatus } from "../shared/admin-api";
import { orderRefundSchema, staffOrderDetailSchema, subjectSettlementSchema } from "../shared/admin-schemas";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { ManagerOverrideDialog } from "../shared/ManagerOverrideDialog";
import { formatPhp, pesosToCentavos } from "../shared/format";
import {
  MODE_LABELS,
  PROVIDER_MINIMUM_CENTAVOS,
  REASON_OPTIONS,
  establishedRefundMode,
  isRefundWaiting,
  lineRefundCentavos,
  overridePermission,
  owedRefundSentence,
  refundableCentavos,
  refusalSentence,
} from "./refund-view";
import type { OrderActionReason, RefundMode } from "./refund-view";

type Detail = components["schemas"]["StaffOrderDetail"];
type Refund = components["schemas"]["OrderRefund"];
type PaymentAllocation = components["schemas"]["PaymentAllocation"];

/** The rails a tender may arrive on, by the words a cashier reads rather than the provider's own. */
const TENDER_LABELS: Readonly<Record<string, string>> = { cash: "Cash", card: "Card", gcash: "GCash", paymaya: "Maya", qrph: "QR Ph" };

export type RefundIntent = "refund" | "cancel";

interface RefundDialogProps {
  detail: Detail;
  intent: RefundIntent;
  /** The mode to open on when the order has established none. A cancel refunds in full and has no chooser. */
  initialMode?: RefundMode;
  onClose(): void;
  /** Called once the act succeeded, so the order and the list are read again from the server. */
  onSettled(): void;
}

type Phase =
  | { kind: "editing" }
  | { kind: "sending" }
  | { kind: "override" }
  | { kind: "refused"; message: string }
  | { kind: "done"; headline: string; refund?: Refund };

const MODES: readonly RefundMode[] = ["FULL", "AMOUNT", "LINES"];
const MODE_CONFLICT_HINT = "This order already has item refunds, so amounts aren't available.";
const AMOUNT_CONFLICT_HINT = "This order already has amount refunds, so items aren't available.";

/**
 * The one dialog behind "Cancel order" and "Refund…". It sends a single `clientRequestId` generated when it
 * opened, so a double-tapped confirm is the replay the API defines and never a second act, and it branches on
 * the response status as well as on the body: 201 is a decision the provider made, 202 is a decision nobody has
 * heard yet, and 200 is the act that had already happened.
 */
export function RefundDialog({ detail, intent, initialMode, onClose, onSettled }: Readonly<RefundDialogProps>) {
  const [clientRequestId] = useState(() => crypto.randomUUID());
  const established = establishedRefundMode(detail.refunds);
  // A full refund is legal in both modes, so the caller may ask for it; otherwise the order's own mode is preselected.
  const [mode, setMode] = useState<RefundMode>(initialMode ?? established ?? "FULL");
  const [reasonCode, setReasonCode] = useState<OrderActionReason | "">("");
  const [note, setNote] = useState("");
  const [amount, setAmount] = useState("");
  const [quantities, setQuantities] = useState<Readonly<Record<string, number>>>({});
  const [phase, setPhase] = useState<Phase>({ kind: "editing" });
  const [copied, setCopied] = useState(false);
  const printer = useReceiptPrinter();
  const [tenders, setTenders] = useState<readonly PaymentAllocation[]>([]);
  const [paymentId, setPaymentId] = useState("");

  // Which tenders settled this bill. A refund has always targeted one payment; a bill settled by several has to
  // say which. A bill that predates the settlement ledger answers nothing, and the picker stays hidden, which is
  // every sale this console refunded before mixed tender existed.
  useEffect(() => {
    let live = true;
    void adminRequest(`/api/settlements/orders/${detail.id}`, subjectSettlementSchema)
      .then((settlement) => {
        if (!live) return;
        const settled = settlement.allocations.filter((allocation) => allocation.status === "PAID");
        setTenders(settled);
        if (settled.length === 1) setPaymentId(settled[0]!.paymentId);
      })
      .catch(() => undefined);
    return () => { live = false; };
  }, [detail.id]);

  const splitBill = tenders.length > 1;
  const refundable = refundableCentavos(detail);
  const cancelling = intent === "cancel";
  const refundableLines = detail.items.filter((item) => item.refundableQuantity > 0);
  const lines = refundableLines
    .map((item) => ({ item, quantity: quantities[item.orderItemId] ?? 0 }))
    .filter(({ quantity }) => quantity > 0);
  const linesCentavos = lines.reduce((total, { item, quantity }) => total + lineRefundCentavos(item.lineTotalCentavos, item.quantity, quantity), 0);
  const amountCentavos = pesosToCentavos(amount);
  const noteRequired = reasonCode === "OTHER";
  const inFlight = phase.kind === "sending";

  const stated = cancelling || mode === "FULL" ? refundable : mode === "AMOUNT" ? amountCentavos ?? 0 : linesCentavos;
  const amountInvalid = mode === "AMOUNT" && !cancelling
    && (amountCentavos === undefined || amountCentavos < PROVIDER_MINIMUM_CENTAVOS || amountCentavos > refundable);
  const incomplete = reasonCode === ""
    || (noteRequired && note.trim() === "")
    || (splitBill && !cancelling && paymentId === "")
    || amountInvalid
    || (!cancelling && mode === "LINES" && lines.length === 0)
    || (!cancelling && mode === "FULL" && refundable <= 0);

  const title = cancelling ? "Cancel this order" : "Refund this order";
  const confirmLabel = cancelling
    ? refundable > 0 ? `Cancel order and refund ${formatPhp(refundable)}` : "Cancel order"
    : `Refund ${formatPhp(stated)}`;

  function setQuantity(orderItemId: string, next: number) {
    setQuantities((current) => ({ ...current, [orderItemId]: next }));
  }

  async function copyClaimLink(link: string) {
    try {
      await navigator.clipboard.writeText(link);
      setCopied(true);
    } catch {
      setCopied(false);
    }
  }

  /**
   * Sends the act, once, with the manager's grant when one was obtained. A cashier reaches the server without a
   * token first: only the server knows whether this order was paid, so only the server can say that this act
   * needs a manager, and the prompt opens on that answer alone.
   */
  async function confirm(managerOverrideToken?: string) {
    if (inFlight || reasonCode === "" || incomplete) return;
    setPhase({ kind: "sending" });
    const body: Record<string, unknown> = { clientRequestId, expectedVersion: detail.version, reasonCode };
    // A cash refund leaves a drawer, and with two registers trading the server will not guess which. The terminal
    // sends the one it is working; a refund of a provider tender ignores it, because no drawer is opened for one.
    if (printer.registerId) body.registerId = printer.registerId;
    if (managerOverrideToken) body.managerOverrideToken = managerOverrideToken;
    if (note.trim()) body.note = note.trim();
    if (!cancelling) {
      body.mode = mode;
      // Only when the bill was settled by several tenders. A bill with one needs no `paymentId`, and sending
      // one would make this request differ from the one every undivided sale has always sent.
      if (splitBill) body.paymentId = paymentId;
      if (mode === "AMOUNT") body.amountCentavos = amountCentavos;
      if (mode === "LINES") body.lines = lines.map(({ item, quantity }) => ({ orderItemId: item.orderItemId, quantity }));
    }
    try {
      if (cancelling) {
        const { status, data } = await adminRequestWithStatus(`/api/orders/${detail.id}/cancel`, staffOrderDetailSchema, { method: "POST", body: JSON.stringify(body) });
        const owed = refundableCentavos(data);
        const waiting = data.refunds.some(isRefundWaiting);
        const headline = status === 202
          ? waiting ? "Order cancelled. We're confirming this refund with PayMongo." : `Order cancelled. ${owedRefundSentence(owed)}`
          : "Order cancelled.";
        setPhase({ kind: "done", headline, refund: data.refunds[0] });
      } else {
        const { status, data } = await adminRequestWithStatus(`/api/orders/${detail.id}/refunds`, orderRefundSchema, { method: "POST", body: JSON.stringify(body) });
        const headline = status === 202
          ? "We're confirming this refund with PayMongo."
          : status === 200 ? "This refund was already sent." : "Refund sent.";
        setPhase({ kind: "done", headline, refund: data });
      }
      onSettled();
    } catch (error) {
      const code = error instanceof AdminApiError ? error.code : undefined;
      if (code === "override-required") {
        setPhase({ kind: "override" });
        return;
      }
      setPhase({ kind: "refused", message: refusalSentence(code, detail) });
    }
  }

  if (phase.kind === "override") {
    return (
      <ManagerOverrideDialog
        permission={overridePermission(detail.paymentMethod, cancelling)}
        action={`${detail.orderNumber} · ${confirmLabel}`}
        onGranted={(token) => void confirm(token)}
        onClose={() => setPhase({ kind: "editing" })}
      />
    );
  }

  if (phase.kind === "done") {
    const claimLink = phase.refund?.claimLink;
    return (
      <AccessibleDialog className="qo-refund" labelledBy="refund-dialog-title" onClose={onClose}>
        <header className="qo-detail__header">
          <h2 id="refund-dialog-title">{title}</h2>
          <button className="qo-detail__close qd-focusable" type="button" aria-label="Close" onClick={onClose}><X aria-hidden="true" /></button>
        </header>
        <div className="qo-detail__section">
          <p className="qo-refund__result" role="status">{phase.headline}</p>
          {phase.refund ? <p className="qo-refund__amount qo-money">{formatPhp(phase.refund.amountCentavos)}</p> : null}
          {claimLink ? (
            <div className="qo-refund__claim">
              <a className="qd-focusable" href={claimLink} target="_blank" rel="noreferrer noopener">Open the claim link</a>
              <button type="button" className="qd-focusable" data-dialog-initial-focus onClick={() => void copyClaimLink(claimLink)}><Copy aria-hidden="true" />{copied ? "Link copied" : "Copy link"}</button>
              <p>Send this link to the diner so they can claim {formatPhp(phase.refund?.amountCentavos ?? 0)}. It works for 3 days.</p>
            </div>
          ) : null}
          <button type="button" className="qo-refund__confirm qd-focusable" onClick={onClose}>Done</button>
        </div>
      </AccessibleDialog>
    );
  }

  return (
    <AccessibleDialog className="qo-refund" labelledBy="refund-dialog-title" onClose={onClose}>
      <header className="qo-detail__header">
        <div>
          <h2 id="refund-dialog-title">{title}</h2>
          <p className="qo-detail__eyebrow">Order {detail.orderNumber}</p>
        </div>
        <button className="qo-detail__close qd-focusable" type="button" aria-label="Close" onClick={onClose}><X aria-hidden="true" /></button>
      </header>

      <div className="qo-detail__section">
        {phase.kind === "refused" ? <p className="qo-refund__error" role="alert">{phase.message}</p> : null}

        {splitBill && !cancelling ? (
          <fieldset className="qo-refund__modes" data-testid="refund-tenders">
            <legend>Which tender to refund</legend>
            {tenders.map((tender) => (
              <label key={tender.paymentId} className="qo-refund__mode">
                <input
                  type="radio"
                  name="refund-tender"
                  value={tender.paymentId}
                  checked={paymentId === tender.paymentId}
                  disabled={inFlight}
                  onChange={() => setPaymentId(tender.paymentId)}
                />
                <span>{`${TENDER_LABELS[tender.method ?? ""] ?? "Online"} · ${formatPhp(tender.amountCentavos)}`}</span>
              </label>
            ))}
          </fieldset>
        ) : null}

        {cancelling ? null : (
          <fieldset className="qo-refund__modes">
            <legend>How to refund</legend>
            {MODES.map((option) => {
              const blocked = established !== undefined && option !== "FULL" && option !== established;
              return (
                <label key={option} className="qo-refund__mode">
                  <input
                    type="radio"
                    name="refund-mode"
                    value={option}
                    checked={mode === option}
                    disabled={blocked || inFlight}
                    onChange={() => setMode(option)}
                  />
                  <span>{MODE_LABELS[option]}</span>
                  {blocked ? <small>{established === "LINES" ? MODE_CONFLICT_HINT : AMOUNT_CONFLICT_HINT}</small> : null}
                </label>
              );
            })}
          </fieldset>
        )}

        {!cancelling && mode === "LINES" ? (
          <section className="qo-refund__lines" aria-labelledby="refund-lines-title">
            <h3 id="refund-lines-title">Items to refund</h3>
            {refundableLines.length === 0 ? <p>No item on this order can be refunded.</p> : (
              <ul>
                {refundableLines.map((item) => {
                  const quantity = quantities[item.orderItemId] ?? 0;
                  return (
                    <li key={item.orderItemId}>
                      <span>{item.name}</span>
                      <span className="qo-refund__stepper">
                        <button type="button" className="qd-focusable" aria-label={`One less ${item.name}`} disabled={quantity === 0 || inFlight} onClick={() => setQuantity(item.orderItemId, quantity - 1)}><Minus aria-hidden="true" /></button>
                        <output aria-label={`${item.name} units to refund`}>{quantity}</output>
                        <button type="button" className="qd-focusable" aria-label={`One more ${item.name}`} disabled={quantity >= item.refundableQuantity || inFlight} onClick={() => setQuantity(item.orderItemId, quantity + 1)}><Plus aria-hidden="true" /></button>
                      </span>
                      <span className="qo-money">{formatPhp(lineRefundCentavos(item.lineTotalCentavos, item.quantity, quantity))}</span>
                    </li>
                  );
                })}
              </ul>
            )}
            <p className="qo-refund__total"><span>Refund total</span><strong className="qo-money">{formatPhp(linesCentavos)}</strong></p>
          </section>
        ) : null}

        {!cancelling && mode === "AMOUNT" ? (
          <label className="qo-refund__amount-field">
            <span>Amount to refund</span>
            <input
              type="text"
              inputMode="decimal"
              value={amount}
              disabled={inFlight}
              aria-describedby="refund-amount-hint"
              onChange={(event) => setAmount(event.target.value)}
            />
            <small id="refund-amount-hint">
              {amountInvalid && amount !== ""
                ? `Enter an amount between ${formatPhp(PROVIDER_MINIMUM_CENTAVOS)} and ${formatPhp(refundable)}.`
                : `You can refund up to ${formatPhp(refundable)}.`}
            </small>
          </label>
        ) : null}

        {!cancelling && mode === "FULL" ? (
          <p className="qo-refund__total"><span>Refund total</span><strong className="qo-money">{formatPhp(refundable)}</strong></p>
        ) : null}

        <label className="qo-refund__reason">
          <span>Reason</span>
          <select value={reasonCode} disabled={inFlight} onChange={(event) => setReasonCode(event.target.value as OrderActionReason | "")}>
            <option value="">Choose a reason</option>
            {REASON_OPTIONS.map(([value, label]) => <option key={value} value={value}>{label}</option>)}
          </select>
        </label>

        <label className="qo-refund__note">
          <span>{noteRequired ? "Add a note (required)" : "Add a note"}</span>
          <textarea value={note} maxLength={280} disabled={inFlight} onChange={(event) => setNote(event.target.value)} />
        </label>

        <button type="button" className="qo-refund__confirm qd-focusable" disabled={incomplete || inFlight} aria-busy={inFlight} onClick={() => void confirm()}>
          {inFlight ? "Sending…" : confirmLabel}
        </button>
      </div>
    </AccessibleDialog>
  );
}
