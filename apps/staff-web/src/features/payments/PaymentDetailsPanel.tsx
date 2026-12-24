"use client";

import type { components } from "@quickdish/api-client";
import { CircleCheck, Copy, FileText, LockKeyhole, Printer, ReceiptText, RefreshCw } from "lucide-react";
import Link from "next/link";
import { useState } from "react";
import { ReceiptDialog } from "../orders/ReceiptDialog";
import { formatManilaDateTime, formatPhp } from "../shared/format";
import { isCashPayment, paymentMethodLabel, paymentOutcome, paymentReference, paymentSubjectLabel } from "./payment-view";
import type { PaymentAttentionRow } from "./payment-view";
import { PaymentAttentionActions } from "./PaymentAttentionActions";
import { PaymentStatusBadge } from "./PaymentStatusBadge";

type Payment = components["schemas"]["StaffPayment"];
type Detail = components["schemas"]["StaffOrderDetail"];

function failureMessage(code: string | null): string {
  const messages: Record<string, string> = {
    PAYMENT_DECLINED: "Payment was declined.",
    TIMEOUT: "The payment provider did not respond in time.",
  };
  return code ? messages[code] ?? "The payment provider did not confirm this attempt." : "No provider reason was available.";
}

export function PaymentDetailsPanel({ payment, detail, detailLoading, detailError, attention, onCopy, onRefresh, onActed }: Readonly<{
  payment?: Payment;
  detail?: Detail;
  detailLoading: boolean;
  detailError: boolean;
  /** This payment's row in the Needs-attention queue, when it is in it. Absent for a payment nobody has to act on. */
  attention?: PaymentAttentionRow;
  onCopy: () => void;
  onRefresh: () => void;
  /** Reads the payments and the queue again once one of the three recovery acts has committed. */
  onActed: () => void;
}>) {
  // Declared before the empty state returns, because a hook may not be called conditionally.
  const [receiptOpen, setReceiptOpen] = useState(false);
  if (!payment) {
    return <aside className="qp-details qp-details--empty"><ReceiptText aria-hidden="true" /><p>Select a payment to review its details.</p></aside>;
  }
  const outcome = paymentOutcome(payment.status);
  const reference = paymentReference(payment);
  const cash = isCashPayment(payment);
  const heading = outcome === "successful" ? "Payment details" : outcome === "pending" ? "Payment pending" : "Payment failed";
  const supporting = outcome === "pending"
    ? "The guest started payment, but confirmation has not been received from the payment provider."
    : outcome === "failed" ? "No successful payment was recorded for this order." : undefined;
  const timestamp = outcome === "successful" ? payment.paidAt ?? payment.updatedAt : payment.createdAt;

  return (
    <aside className={`qp-details qp-details--${outcome}`} aria-labelledby="payment-details-title">
      <div className="qp-print-heading">
        <h1>{payment.restaurantName}</h1><p>Payment record</p>
      </div>
      <header className="qp-details__header">
        <div><h2 id="payment-details-title">{heading}</h2><p>{paymentSubjectLabel(payment)}</p></div>
        <PaymentStatusBadge status={payment.status} />
      </header>
      {supporting && <p className="qp-details__supporting">{supporting}</p>}

      <section className="qp-amount-card" aria-label={outcome === "successful" ? "Amount paid" : "Payment amount"}>
        <div><span>{outcome === "successful" ? "Amount paid" : "Amount"}</span><strong>{formatPhp(payment.amountCentavos)}</strong></div>
        <span className="qp-amount-card__mark"><ReceiptText aria-hidden="true" />{outcome === "successful" && <CircleCheck aria-hidden="true" />}</span>
      </section>

      {payment.refundState !== "NONE" && (
        <section className="qp-refund-block" aria-labelledby="payment-refund-title">
          <h3 id="payment-refund-title">Refunds</h3>
          <dl>
            <div><dt>Refunded</dt><dd className="qp-refund-block__amount">{formatPhp(payment.refundedCentavos)}</dd></div>
            {payment.refundPendingCentavos > 0 && <div><dt>On its way</dt><dd>{formatPhp(payment.refundPendingCentavos)}</dd></div>}
            <div><dt>Net collected</dt><dd>{formatPhp(payment.amountCentavos - payment.refundedCentavos)}</dd></div>
            <div><dt>Refunds</dt><dd>{payment.refundCount}</dd></div>
          </dl>
        </section>
      )}

      {payment.reconciliationCode === "EXTERNAL_REFUND" && (
        <p className="qp-refund-note" role="status">
          Refunded outside QuickDish. Check your PayMongo dashboard.
          {payment.orderId ? <> <Link className="qd-focusable" href={`/orders?order=${payment.orderId}`}>View order</Link></> : null}
        </p>
      )}

      <dl className="qp-transaction-info">
        <div><dt>Payment method</dt><dd>{paymentMethodLabel(payment.paymentMethod)}</dd></div>
        <div><dt>Transaction reference</dt><dd><span>{reference}</span>{!cash && reference !== "Unavailable" && <button type="button" className="qp-icon-button qd-focusable" aria-label="Copy transaction reference" onClick={onCopy}><Copy aria-hidden="true" /></button>}</dd></div>
        {/*
          A cash sale's own facts: what the customer handed over, what was given back, and who opened the
          drawer. Zero change is an exact tender and is shown as such, not left out.
        */}
        {cash && payment.tenderedCentavos !== null && payment.changeCentavos !== null && (
          <>
            <div><dt>Tendered</dt><dd data-testid="payment-tendered">{formatPhp(payment.tenderedCentavos)}</dd></div>
            <div><dt>Change</dt><dd data-testid="payment-change">{formatPhp(payment.changeCentavos)}</dd></div>
          </>
        )}
        {cash && payment.collectedBy && <div><dt>Collected by</dt><dd>{payment.collectedBy.displayName}</dd></div>}
        <div><dt>{outcome === "successful" ? "Paid at" : "Time started"}</dt><dd>{formatManilaDateTime(timestamp)}</dd></div>
        {outcome === "pending" && <div><dt>Current provider status</dt><dd>Awaiting confirmation</dd></div>}
        {outcome === "failed" && <div><dt>Failure information</dt><dd>{failureMessage(payment.lastFailureCode)}</dd></div>}
      </dl>

      {outcome === "successful" && (
        <section className="qp-order-items" aria-labelledby="payment-items-title">
          <h3 id="payment-items-title">Order items</h3>
          {detailLoading && <div className="qp-items-skeleton" role="status">Loading order items…</div>}
          {detailError && <p role="alert">Order items could not be loaded.</p>}
          {detail && <>
            <ul>{detail.items.map((item, index) => <li key={`${item.name}-${index}`}><span>{item.quantity} × {item.name}</span><strong>{formatPhp(item.lineTotalCentavos)}</strong></li>)}</ul>
            <p className="qp-order-total"><strong>Total paid</strong><strong>{formatPhp(payment.amountCentavos)}</strong></p>
          </>}
        </section>
      )}

      {/*
        * A payment that is stuck used to offer one button that read the same row again, which told the cashier
        * nothing they did not already know and left the customer waiting. It now carries the three acts that
        * actually resolve it, and the server decides which of them this payment allows.
        */}
      {attention ? <PaymentAttentionActions row={attention} onActed={onActed} /> : null}

      <div className="qp-detail-actions">
        {payment.orderId ? <Link className="qp-view-order qd-focusable" href={`/orders?order=${payment.orderId}`}><FileText aria-hidden="true" />View order <span aria-hidden="true">→</span></Link> : null}
        {/*
          * Print receipt opens the receipt itself. It used to call window.print() on this panel, which printed a
          * payment record that is not the receipt and recorded no print at all; the dialog records the print
          * first, marks a second copy a reprint and queues the job on the counter's printer.
          */}
        {outcome === "successful" && payment.orderId && (
          <button type="button" className="qp-print qd-focusable" onClick={() => setReceiptOpen(true)}><Printer aria-hidden="true" />Print receipt</button>
        )}
        {outcome === "pending" && !attention && <button type="button" className="qp-print qd-focusable" onClick={onRefresh}><RefreshCw aria-hidden="true" />Refresh status</button>}
      </div>

      {outcome === "successful" && (
        <p className="qp-checkout-note">
          <LockKeyhole aria-hidden="true" />
          {cash ? "Cash taken at the counter. No payment provider was involved." : "Payment completed during guest checkout."}
        </p>
      )}

      {receiptOpen && payment.orderId ? (
        <ReceiptDialog
          orderId={payment.orderId}
          orderNumber={paymentSubjectLabel(payment)}
          eyebrow={paymentSubjectLabel(payment)}
          onClose={() => setReceiptOpen(false)}
        />
      ) : null}
    </aside>
  );
}
