"use client";

import type { components } from "@quickdish/api-client";
import { ArrowRight, Armchair, Banknote, Clock3, ReceiptText, TriangleAlert, Undo2, X } from "lucide-react";
import { useState } from "react";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { adminRequest } from "../shared/admin-api";
import { subjectSettlementSchema } from "../shared/admin-schemas";
import { CashTenderDialog } from "../shared/CashTenderDialog";
import type { SubjectSettlement } from "../shared/CashTenderDialog";
import { useDemoControlProps } from "../shared/demo";
import { formatManilaDateTime, formatPhp } from "../shared/format";
import { OrderStatusBadge } from "./OrderStatusBadge";
import { ReceiptDialog } from "./ReceiptDialog";
import { receiptReadable } from "./receipt-view";
import { RefundDialog } from "./RefundDialog";
import type { RefundIntent } from "./RefundDialog";
import {
  FAILED_REFUND_SENTENCE,
  MODE_LABELS,
  REASON_OPTIONS,
  REFUNDS_UNAVAILABLE_SENTENCES,
  failedRefundUnits,
  owedRefundSentence,
  owesRefund,
  refundFailureSentence,
  refundableCentavos,
} from "./refund-view";

type Detail = components["schemas"]["StaffOrderDetail"];
type Refund = components["schemas"]["OrderRefund"];

const ACTIVITY_LABELS: Record<string, string> = {
  AWAITING_PAYMENT: "Order created",
  PAYMENT_FAILED: "Payment failed",
  NEW: "Payment confirmed",
  ACCEPTED: "Sent to kitchen",
  PREPARING: "Preparation started",
  READY: "Marked ready",
  COMPLETED: "Served or completed",
  CANCELLED: "Order cancelled",
};

const REFUND_STATUS_LABELS: Record<Refund["status"], string> = {
  REQUESTED: "Being confirmed",
  PENDING: "On its way",
  SUCCEEDED: "Sent",
  FAILED: "Failed",
};

/** Statuses an order can still be cancelled from: everything before it is finished, failed or already cancelled. */
const CANCELLABLE: ReadonlySet<Detail["status"]> = new Set(["AWAITING_PAYMENT", "NEW", "ACCEPTED", "PREPARING", "READY"]);

const REASON_LABELS: Readonly<Record<string, string>> = Object.fromEntries(REASON_OPTIONS);

export function OrderDetailsDialog({ detail, onClose, onRefreshed }: Readonly<{ detail: Detail; onClose(): void; onRefreshed?(): void }>) {
  const demo = useDemoControlProps();
  const [intent, setIntent] = useState<RefundIntent>();
  const [receiptOpen, setReceiptOpen] = useState(false);
  const [tendering, setTendering] = useState(false);
  const [bill, setBill] = useState<SubjectSettlement>();

  /**
   * Opens the tender with this order's bill: what it owes, what has been tendered and what is left. The balance
   * the dialog draws is the server's own figure, never this screen's subtraction. An order that predates the
   * settlement ledger answers nothing, and the whole-amount tender opens instead, which is what it always did.
   */
  function takeCash() {
    setTendering(true);
    void adminRequest(`/api/settlements/orders/${detail.id}`, subjectSettlementSchema)
      .then(setBill)
      .catch(() => setBill(undefined));
  }

  const refundable = refundableCentavos(detail);
  const canViewReceipt = receiptReadable(detail);
  const unavailable = detail.refundsUnavailable ?? undefined;
  const owed = owesRefund(detail);
  const canCancel = CANCELLABLE.has(detail.status);
  const canRefund = refundable > 0;
  // A diner who would not pay by phone pays here. `totalCentavos` is what the order owes, the service charge
  // included, which is the figure the API compares the tender against.
  const canTakeCash = detail.status === "AWAITING_PAYMENT" && detail.totalCentavos > 0;

  return (
    <>
      <AccessibleDialog className="qo-detail" labelledBy="order-detail-title" onClose={onClose}>
        <header className="qo-detail__header">
          <div>
            <h2 id="order-detail-title">Order {detail.orderNumber}</h2>
          </div>
          <button className="qo-detail__close qd-focusable" type="button" aria-label="Close order details" data-dialog-initial-focus onClick={onClose}><X aria-hidden="true" /></button>
        </header>

        {owed ? (
          <p className="qo-detail__notice qo-detail__notice--danger" role="alert">
            <TriangleAlert aria-hidden="true" />
            <span>{owedRefundSentence(refundable)}</span>
          </p>
        ) : null}

        {unavailable ? (
          <p className="qo-detail__notice qo-detail__notice--warning" role="status">
            <TriangleAlert aria-hidden="true" />
            <span>{REFUNDS_UNAVAILABLE_SENTENCES[unavailable]}</span>
          </p>
        ) : null}

        <dl className="qo-detail__summary">
          <div><dt>Table</dt><dd><Armchair aria-hidden="true" />{detail.tableNumber}</dd></div>
          {detail.tabNumber !== null && detail.roundSequence !== null ? (
            <div><dt>Tab</dt><dd>Tab {detail.tabNumber} · Round {detail.roundSequence}</dd></div>
          ) : null}
          <div><dt>Status</dt><dd><OrderStatusBadge status={detail.status} /></dd></div>
          <div><dt>Created · Manila</dt><dd><Clock3 aria-hidden="true" />{formatManilaDateTime(detail.createdAt)}</dd></div>
          {detail.serviceChargeCentavos > 0 ? (
            <div><dt>Service charge</dt><dd className="qo-money">{formatPhp(detail.serviceChargeCentavos)}</dd></div>
          ) : null}
          <div><dt>Total</dt><dd className="qo-money">{formatPhp(detail.totalCentavos)}</dd></div>
        </dl>

        <section className="qo-detail__section" aria-labelledby="purchased-items-title">
          <h3 id="purchased-items-title">Purchased items</h3>
          <ul className="qo-detail__items">
            {detail.items.map((item, index) => {
              const failedUnits = failedRefundUnits(item);
              return (
                <li key={`${item.name}-${index}`}>
                  <div className="qo-detail__item-heading">
                    <strong>{item.name}</strong>
                    <strong className="qo-money">{formatPhp(item.lineTotalCentavos)}</strong>
                  </div>
                  <p>{item.quantity} × {formatPhp(item.unitPriceCentavos)}</p>
                  {item.cancelledQuantity > 0 ? (
                    <p className="qo-detail__cancelled">{failedUnits > 0 ? `${failedUnits} cancelled, refund failed` : `${item.cancelledQuantity} cancelled`}</p>
                  ) : null}
                  {item.promotionLabel ? <p>Promotion item: {item.promotionLabel}</p> : null}
                  {item.bundleLabel ? <p>Bundle: {item.bundleLabel}</p> : null}
                  {item.merchantDiscountCentavos > 0 ? <p>Promotion discount: -{formatPhp(item.merchantDiscountCentavos)}</p> : null}
                  {item.modifiers.map((modifier, modifierIndex) => (
                    <p key={`${modifier.name}-${modifierIndex}`}>{modifier.group}: {modifier.name} +{formatPhp(modifier.priceDeltaCentavos)}</p>
                  ))}
                  {item.note ? <p className="qo-detail__note">Note: {item.note}</p> : null}
                </li>
              );
            })}
          </ul>
        </section>

        {detail.refunds.length > 0 ? (
          <section className="qo-detail__section" aria-labelledby="order-refunds-title">
            <h3 id="order-refunds-title">Refunds</h3>
            <ul className="qo-detail__refunds">
              {detail.refunds.map((refund) => {
                const failureSentence = refundFailureSentence(refund.failureCode);
                return (
                  <li key={refund.id}>
                    <div className="qo-detail__item-heading">
                      <strong className="qo-money">{formatPhp(refund.amountCentavos)}</strong>
                      <strong>{REFUND_STATUS_LABELS[refund.status]}</strong>
                    </div>
                    <p>{MODE_LABELS[refund.mode]} · {REASON_LABELS[refund.reasonCode] ?? refund.reasonCode}</p>
                    <p>{refund.requestedByName} · {formatManilaDateTime(refund.requestedAt)}</p>
                    {refund.note ? <p className="qo-detail__note">Note: {refund.note}</p> : null}
                    {refund.status === "FAILED" ? (
                      <div className="qo-detail__notice qo-detail__notice--danger" role="alert">
                        <TriangleAlert aria-hidden="true" />
                        <span>{failureSentence ? `${FAILED_REFUND_SENTENCE} ${failureSentence}` : FAILED_REFUND_SENTENCE}</span>
                        {canRefund && !unavailable ? <button type="button" className="qd-focusable" onClick={() => setIntent("refund")}>Try again</button> : null}
                      </div>
                    ) : null}
                  </li>
                );
              })}
            </ul>
          </section>
        ) : null}

        <section className="qo-detail__section" aria-labelledby="order-activity-title">
          <h3 id="order-activity-title">Order activity</h3>
          {detail.timeline.length ? (
            <ol className="qo-timeline">
              {detail.timeline.map((entry, index) => (
                <li key={`${entry.status}-${entry.at}-${index}`}>
                  <span className="qo-timeline__marker" aria-hidden="true"><ArrowRight /></span>
                  <div>
                    <strong>{ACTIVITY_LABELS[entry.status] ?? `Status changed to ${entry.status.toLocaleLowerCase().replaceAll("_", " ")}`}</strong>
                    <time dateTime={entry.at}>{formatManilaDateTime(entry.at)}</time>
                  </div>
                </li>
              ))}
            </ol>
          ) : <p className="qo-detail__unavailable">Activity information is unavailable.</p>}
        </section>

        {canCancel || canRefund || canViewReceipt || canTakeCash ? (
          <footer className="qo-detail__actions">
            {canTakeCash ? (
              <button type="button" className="qo-detail__action qo-detail__action--primary qd-focusable" data-testid="order-take-cash" {...demo} onClick={takeCash}>
                <Banknote aria-hidden="true" />Take cash
              </button>
            ) : null}
            {canViewReceipt ? (
              <button type="button" className="qo-detail__action qd-focusable" data-testid="staff-receipt-open" onClick={() => setReceiptOpen(true)}>
                <ReceiptText aria-hidden="true" />View receipt
              </button>
            ) : null}
            {canCancel ? <button type="button" className="qo-detail__action qd-focusable" {...demo} onClick={() => setIntent("cancel")}>Cancel order</button> : null}
            {canRefund ? (
              <button
                type="button"
                className="qo-detail__action qo-detail__action--primary qd-focusable"
                disabled={unavailable !== undefined}
                title={unavailable ? REFUNDS_UNAVAILABLE_SENTENCES[unavailable] : undefined}
                {...demo}
                onClick={() => setIntent("refund")}
              >
                <Undo2 aria-hidden="true" />Refund…
              </button>
            ) : null}
            {canRefund && unavailable ? <p className="qo-detail__unavailable">{REFUNDS_UNAVAILABLE_SENTENCES[unavailable]}</p> : null}
          </footer>
        ) : null}
      </AccessibleDialog>

      {receiptOpen ? <ReceiptDialog orderId={detail.id} orderNumber={detail.orderNumber} onClose={() => setReceiptOpen(false)} /> : null}

      {tendering ? (
        <CashTenderDialog
          amountDueCentavos={detail.totalCentavos}
          tenderPath={`/api/orders/${detail.id}/cash-payment`}
          subject={`Order ${detail.orderNumber}`}
          receiptPaths={{ document: `/api/orders/${detail.id}/receipt`, prints: `/api/orders/${detail.id}/receipt/prints` }}
          {...(bill ? { settlement: bill } : {})}
          onCollected={() => onRefreshed?.()}
          onAllocated={() => onRefreshed?.()}
          onClose={() => setTendering(false)}
        />
      ) : null}

      {intent ? (
        <RefundDialog
          detail={detail}
          intent={intent}
          initialMode={owed ? "FULL" : undefined}
          onClose={() => setIntent(undefined)}
          onSettled={() => onRefreshed?.()}
        />
      ) : null}
    </>
  );
}
