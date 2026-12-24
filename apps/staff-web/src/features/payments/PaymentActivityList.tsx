import type { components } from "@quickdish/api-client";
import { ChevronRight, Clock3, CreditCard, ReceiptText, Smartphone } from "lucide-react";
import { formatPhp } from "../shared/format";
import { paymentMethodLabel, paymentSubjectLabel } from "./payment-view";
import { PaymentStatusBadge } from "./PaymentStatusBadge";

type Payment = components["schemas"]["StaffPayment"];

/** What a payment's refund state means in the restaurant's own words; the internal name is never shown. */
const REFUND_STATE_LABELS: Record<Payment["refundState"], string> = {
  NONE: "No refunds",
  PENDING: "Refund pending",
  PARTIALLY_REFUNDED: "Partly refunded",
  FULLY_REFUNDED: "Refunded",
};

function manilaTime(value: string): string {
  return new Intl.DateTimeFormat("en-PH", { timeZone: "Asia/Manila", hour: "numeric", minute: "2-digit" }).format(new Date(value));
}

export function PaymentActivityList({ payments, selectedId, onSelect }: Readonly<{
  payments: readonly Payment[];
  selectedId?: string;
  onSelect: (payment: Payment) => void;
}>) {
  const pendingCount = payments.filter(({ status }) => status === "CREATING" || status === "PENDING").length;
  const delayed = payments.some(({ reconciliationCode }) => reconciliationCode === "STALE_UNPAID");
  return (
    <section className="qp-activity" aria-labelledby="payment-activity-title">
      <header className="qp-section-heading">
        <div><h2 id="payment-activity-title">Payment activity</h2><p>Latest first</p></div>
      </header>
      <div className="qp-list-heading" aria-hidden="true">
        <span>Order / table</span><span>Method</span><span>Amount</span><span>Refunded</span><span>Status</span><span />
      </div>
      <ul className="qp-list" aria-label="Payment transactions">
        {payments.map((payment) => {
          const selected = payment.id === selectedId;
          const MethodIcon = payment.paymentMethod === "gcash" || payment.paymentMethod === "paymaya" || payment.paymentMethod === "qrph" ? Smartphone : CreditCard;
          return (
            <li key={payment.id}>
              <button
                type="button"
                className="qp-row qd-focusable"
                aria-pressed={selected}
                aria-label={`${paymentSubjectLabel(payment)}, ${paymentMethodLabel(payment.paymentMethod)}, ${formatPhp(payment.amountCentavos)}, ${payment.status}`}
                onClick={() => onSelect(payment)}
              >
                <span className="qp-row__order">
                  <span className="qp-row__receipt"><ReceiptText aria-hidden="true" /></span>
                  {/* A share of a tab has no order number: it is read back as the table and the share it paid. */}
                  <span>
                    <strong>{payment.orderNumber ? `#${payment.orderNumber}` : payment.tableNumber}</strong>
                    <small>{(payment.orderNumber ? payment.tableNumber : payment.chairNumber ?? "Share")} · {manilaTime(payment.createdAt)}</small>
                  </span>
                </span>
                <span className="qp-row__method"><MethodIcon aria-hidden="true" /><span>{paymentMethodLabel(payment.paymentMethod)}</span></span>
                <strong className="qp-row__amount">{formatPhp(payment.amountCentavos)}</strong>
                <span className="qp-row__refunded">
                  {payment.refundState === "NONE" ? <small>No refunds</small> : <>
                    <strong>{formatPhp(payment.refundedCentavos)}</strong>
                    <span className={`qp-refund-state qp-refund-state--${payment.refundState.toLocaleLowerCase()}`}>{REFUND_STATE_LABELS[payment.refundState]}</span>
                  </>}
                </span>
                <PaymentStatusBadge status={payment.status} />
                <ChevronRight className="qp-row__chevron" aria-hidden="true" />
              </button>
            </li>
          );
        })}
      </ul>
      {pendingCount > 0 && (
        <div className={`qp-provider-notice ${delayed ? "qp-provider-notice--delayed" : ""}`} aria-live="polite">
          <Clock3 aria-hidden="true" />
          <span><strong>{delayed ? "Payment updates are delayed" : `${pendingCount} payment${pendingCount === 1 ? "" : "s"} awaiting confirmation`}</strong><small>{delayed ? "The payment provider has not returned the latest status yet." : "Statuses update when the payment provider confirms the result."}</small></span>
        </div>
      )}
    </section>
  );
}
