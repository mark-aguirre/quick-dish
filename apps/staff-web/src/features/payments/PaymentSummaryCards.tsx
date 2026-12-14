import type { components } from "@quickdish/api-client";
import { CircleX, Clock3, Undo2, WalletCards } from "lucide-react";
import { formatPhp } from "../shared/format";

type Summary = components["schemas"]["StaffPaymentSummary"];

export function PaymentSummaryCards({ summary, today }: Readonly<{ summary: Summary; today: boolean }>) {
  const period = today ? "today" : "in range";
  return (
    <section className="qp-summary" aria-label="Payment summary" tabIndex={0}>
      <article className="qp-summary-card qp-summary-card--collected">
        <span className="qp-summary-card__icon"><WalletCards aria-hidden="true" /></span>
        <div><p>Collected {period}</p><strong>{formatPhp(summary.collectedCentavos)}</strong><span>{summary.successfulCount} successful {summary.successfulCount === 1 ? "payment" : "payments"}</span></div>
      </article>
      <article className="qp-summary-card qp-summary-card--pending">
        <span className="qp-summary-card__icon"><Clock3 aria-hidden="true" /></span>
        <div><p>Pending</p><strong>{formatPhp(summary.pendingCentavos)}</strong><span>{summary.pendingCount} awaiting confirmation</span></div>
      </article>
      <article className="qp-summary-card qp-summary-card--failed">
        <span className="qp-summary-card__icon"><CircleX aria-hidden="true" /></span>
        <div><p>Failed</p><strong>{summary.failedCount}</strong><span>Payment {summary.failedCount === 1 ? "attempt" : "attempts"}</span></div>
      </article>
      <article className="qp-summary-card qp-summary-card--refunded">
        <span className="qp-summary-card__icon"><Undo2 aria-hidden="true" /></span>
        <div><p>Refunded {period}</p><strong>{formatPhp(summary.refundedCentavos)}</strong><span>Net collected {formatPhp(summary.netCollectedCentavos)}</span></div>
      </article>
    </section>
  );
}
