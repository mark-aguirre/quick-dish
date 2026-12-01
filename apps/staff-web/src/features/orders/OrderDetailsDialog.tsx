import type { components } from "@quickdish/api-client";
import { ArrowRight, Armchair, Clock3, X } from "lucide-react";
import { AccessibleDialog } from "../shared/AccessibleDialog";
import { formatManilaDateTime, formatPhp } from "../shared/format";
import { OrderStatusBadge } from "./OrderStatusBadge";

type Detail = components["schemas"]["StaffOrderDetail"];

const ACTIVITY_LABELS: Record<string, string> = {
  AWAITING_PAYMENT: "Order created",
  PAYMENT_FAILED: "Payment failed",
  NEW: "Payment confirmed",
  ACCEPTED: "Sent to kitchen",
  PREPARING: "Preparation started",
  READY: "Marked ready",
  COMPLETED: "Served or completed",
};

export function OrderDetailsDialog({ detail, onClose }: Readonly<{ detail: Detail; onClose(): void }>) {
  return (
    <AccessibleDialog className="qo-detail" labelledBy="order-detail-title" onClose={onClose}>
      <header className="qo-detail__header">
        <div>
          <h2 id="order-detail-title">Order {detail.orderNumber}</h2>
        </div>
        <button className="qo-detail__close qd-focusable" type="button" aria-label="Close order details" data-dialog-initial-focus onClick={onClose}><X aria-hidden="true" /></button>
      </header>

      <dl className="qo-detail__summary">
        <div><dt>Table</dt><dd><Armchair aria-hidden="true" />{detail.tableNumber}</dd></div>
        <div><dt>Status</dt><dd><OrderStatusBadge status={detail.status} /></dd></div>
        <div><dt>Created · Manila</dt><dd><Clock3 aria-hidden="true" />{formatManilaDateTime(detail.createdAt)}</dd></div>
        <div><dt>Total</dt><dd className="qo-money">{formatPhp(detail.totalCentavos)}</dd></div>
      </dl>

      <section className="qo-detail__section" aria-labelledby="purchased-items-title">
        <h3 id="purchased-items-title">Purchased items</h3>
        <ul className="qo-detail__items">
          {detail.items.map((item, index) => (
            <li key={`${item.name}-${index}`}>
              <div className="qo-detail__item-heading">
                <strong>{item.name}</strong>
                <strong className="qo-money">{formatPhp(item.lineTotalCentavos)}</strong>
              </div>
              <p>{item.quantity} × {formatPhp(item.unitPriceCentavos)}</p>
              {item.promotionLabel ? <p>Promotion item: {item.promotionLabel}</p> : null}
              {item.bundleLabel ? <p>Bundle: {item.bundleLabel}</p> : null}
              {item.merchantDiscountCentavos > 0 ? <p>Promotion discount: -{formatPhp(item.merchantDiscountCentavos)}</p> : null}
              {item.modifiers.map((modifier, modifierIndex) => (
                <p key={`${modifier.name}-${modifierIndex}`}>{modifier.group}: {modifier.name} +{formatPhp(modifier.priceDeltaCentavos)}</p>
              ))}
              {item.note ? <p className="qo-detail__note">Note: {item.note}</p> : null}
            </li>
          ))}
        </ul>
      </section>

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
    </AccessibleDialog>
  );
}
