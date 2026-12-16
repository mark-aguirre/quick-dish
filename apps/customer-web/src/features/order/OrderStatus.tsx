"use client";

import { useEffect, useMemo, useState, useSyncExternalStore } from "react";
import Link from "next/link";
import { Button, Money, serviceChargeLabel } from "@quickdish/ui";
import { isApprovedCheckoutUrl } from "../../lib/checkout-policy";
import type { CheckoutPolicy } from "../../lib/checkout-policy";
import { CalculationBreakdown } from "../checkout/CalculationBreakdown";
import { checkoutFailureMessage } from "../checkout/checkout-messages";
import { requestExistingOrderPayment } from "../checkout/checkout-client";
import { getSessionStorage, orderRecordKey, parseOrderRecord, releaseFailedOrder, settlePaidOrder } from "../checkout/checkout-storage";
import type { OrderRecord } from "../checkout/checkout-storage";
import { PaymentRedirect } from "../checkout/PaymentRedirect";
import { useCheckoutStart } from "../checkout/use-checkout-start";
import { isPaidStatus, merchantDiscountCentavos, statutoryClaimLabel, STATUS_COPY } from "./order-model";
import type { PublicOrder } from "./order-schema";
import { OrderTimeline } from "./OrderTimeline";
import { useOrderStatus } from "./use-order-status";

interface OrderStatusProps {
  orderId: string;
  /** `return` is the page the hosted checkout sends the diner back to; it decides nothing from the URL. */
  variant: "status" | "return";
  policy: CheckoutPolicy;
  /** Opens the hosted checkout when the diner resumes payment; tests replace it. */
  navigate?: (url: string) => void;
}

const noSubscription = () => () => undefined;

/** The order's own page: the real status from the status API, the way forward for each status, and the items. */
export function OrderStatus({ orderId, variant, policy, navigate }: OrderStatusProps) {
  const { state, refresh } = useOrderStatus(orderId);
  const recordText = useSyncExternalStore(
    noSubscription,
    () => getSessionStorage()?.getItem(orderRecordKey(orderId)) ?? null,
    () => null,
  );
  const record = useMemo(() => parseOrderRecord(recordText), [recordText]);
  const status = state.kind === "ready" ? state.order.status : undefined;

  // The status API is the only thing that clears the cart (paid) or frees the request id (failed).
  useEffect(() => {
    const storage = getSessionStorage();
    if (!storage || !record || status === undefined) return;
    if (isPaidStatus(status)) settlePaidOrder(storage, record);
    else if (status === "PAYMENT_FAILED") releaseFailedOrder(storage, record);
  }, [record, status]);

  if (state.kind === "loading") {
    return (
      <main className="cm-order">
        <div className="cm-order__card cm-order__loading" role="status" aria-busy="true">
          <div className="cm-skeleton cm-skeleton--title" aria-hidden="true" />
          <div className="cm-skeleton cm-skeleton--line" aria-hidden="true" />
          <p>{variant === "return" ? "Checking your payment…" : "Checking your order…"}</p>
        </div>
      </main>
    );
  }
  if (state.kind === "not-found") {
    return (
      <main className="cm-order">
        <section className="cm-order__card" aria-labelledby="cm-order-title">
          <h1 id="cm-order-title" className="cm-order__headline">
            We can’t open this order
          </h1>
          <p>Orders open only in the same browser that placed them, for 24 hours. If you just paid, ask your server to check your order.</p>
        </section>
      </main>
    );
  }
  if (state.kind === "error") {
    return (
      <main className="cm-order">
        <section className="cm-order__card" aria-labelledby="cm-order-title">
          <h1 id="cm-order-title" className="cm-order__headline">
            Order status unavailable
          </h1>
          <p role="alert">We can’t check your order right now. Your payment is not affected. Check your connection and try again.</p>
          <Button onClick={refresh}>Try again</Button>
        </section>
      </main>
    );
  }

  const { order } = state;
  const copy = STATUS_COPY[order.status];
  return (
    <main className="cm-order">
      <header className="cm-order__top">
        <p className="cm-order__where">
          {order.restaurant.name} · {order.table.label}{order.chair ? ` · ${order.chair.label}` : " · Legacy table order"}
        </p>
        <p className="cm-order__number">Order {order.orderNumber}</p>
      </header>
      <section className={`cm-order__card cm-order__card--${copy.tone}`} aria-labelledby="cm-order-title">
        <div role="status" aria-live="polite" aria-atomic="true">
          <h1 id="cm-order-title" className="cm-order__headline">
            {copy.headline}
          </h1>
          <p className="cm-order__body">{copy.body}</p>
        </div>
        {variant === "return" && order.status === "AWAITING_PAYMENT" ? (
          <p className="cm-order__body">You’re back from the payment page. We only count a payment when PayMongo confirms it to us, so this page keeps checking.</p>
        ) : null}
        {state.refreshFailed ? <p className="cm-order__stale">We couldn’t refresh just now. Showing the last update. We’ll keep trying.</p> : null}
        <OrderActions order={order} record={record} policy={policy} navigate={navigate} refresh={refresh} />
        {order.receiptAvailable ? (
          <Link className="qd-button qd-button--secondary qd-focusable cm-order__action" href={`/order/${order.id}/receipt`} prefetch={false} data-testid="order-receipt-link">
            View receipt
          </Link>
        ) : null}
      </section>
      <StatutoryDiscountStatus order={order} />
      <RefundCard order={order} />
      <section className="cm-order__card" aria-labelledby="cm-progress-title">
        <h2 id="cm-progress-title" className="cm-order__subhead">
          Progress
        </h2>
        <OrderTimeline status={order.status} timeline={order.timeline} />
      </section>
      <section className="cm-order__card" aria-labelledby="cm-items-title">
        <h2 id="cm-items-title" className="cm-order__subhead">
          Your order
        </h2>
        <ul className="cm-co__lines">
          {order.items.map((item, index) => (
            <li key={`${index}:${item.name}`} className="cm-co__line">
              <span className="cm-co__qty">{item.quantity} ×</span>
              <div className="cm-co__copy">
                <p className="cm-line__name">{item.name}</p>
                {item.promotionLabel ? <p className="cm-line__detail">Added by {item.promotionLabel}</p> : null}
                {item.bundleLabel ? <p className="cm-line__detail">Part of {item.bundleLabel}</p> : null}
                {item.modifiers.length > 0 ? <p className="cm-line__detail">{item.modifiers.map((modifier) => modifier.name).join(", ")}</p> : null}
                {item.cancelledQuantity > 0 ? <p className="cm-line__detail">{item.cancelledQuantity} cancelled</p> : null}
                {item.note ? <p className="cm-line__detail">Note: {item.note}</p> : null}
              </div>
              <Money centavos={item.lineTotalCentavos} className="cm-co__price" />
            </li>
          ))}
        </ul>
        {order.promotions.length > 0 || merchantDiscountCentavos(order) > 0 ? (
          <MerchantSavings order={order} />
        ) : (
          <>
            {order.serviceChargeCentavos > 0 && order.calculation ? (
              <>
                <p className="cm-cart__total">
                  <span>Food and drink</span>
                  <Money centavos={order.calculation.payableCentavos} />
                </p>
                <p className="cm-cart__total">
                  <span>{serviceChargeLabel(order.calculation.serviceChargeRateBasisPoints)}</span>
                  <Money centavos={order.serviceChargeCentavos} />
                </p>
              </>
            ) : null}
            <p className="cm-cart__total">
              <span>Total</span>
              <Money centavos={order.totalCentavos} />
            </p>
          </>
        )}
      </section>
    </main>
  );
}

/**
 * The deals this order received, named as the restaurant published them. They are the snapshot taken at
 * checkout, so a campaign changed afterwards does not change what is shown here. The amount due is left to
 * the statutory card when a claim exists, because that card carries the whole calculation.
 *
 * A deal the statutory benefit bettered is still listed, because the breakdown names it, but it is struck
 * through and tagged rather than priced, so the listed amounts add up to the stated total.
 */
function MerchantSavings({ order }: Readonly<{ order: PublicOrder }>) {
  const saved = merchantDiscountCentavos(order);
  return (
    <dl className="cm-order__breakdown">
      <div>
        <dt>Menu subtotal</dt>
        <dd>
          <Money centavos={order.calculation?.grossCentavos ?? order.totalCentavos} />
        </dd>
      </div>
      {order.promotions.map((promotion, index) => (
        <div key={`${index}:${promotion.name}`} className={promotion.granted ? undefined : "cm-order__deal--not-applied"}>
          <dt>
            {promotion.name}
            {promotion.granted ? null : <span className="cm-order__tag"> Not applied</span>}
          </dt>
          <dd>
            {promotion.granted ? <>-<Money centavos={promotion.discountCentavos} /></> : <s><Money centavos={promotion.discountCentavos} /></s>}
          </dd>
        </div>
      ))}
      <div>
        <dt>Merchant savings</dt>
        <dd>
          -<Money centavos={saved} />
        </dd>
      </div>
      {order.serviceChargeCentavos > 0 && order.calculation ? (
        <div>
          <dt>{serviceChargeLabel(order.calculation.serviceChargeRateBasisPoints)}</dt>
          <dd>
            <Money centavos={order.serviceChargeCentavos} />
          </dd>
        </div>
      ) : null}
      {order.calculation && order.statutoryClaim === null ? (
        <div className="cm-order__amount-due">
          <dt>Amount due</dt>
          <dd>
            <Money centavos={order.calculation.amountDueCentavos} />
          </dd>
        </div>
      ) : null}
    </dl>
  );
}

/**
 * What is coming back, in the diner's own terms. The in-flight amount is the pending total and not the refunded
 * one, because a refund that has not landed yet counts for nothing in the refunded figure, and a QR Ph refund
 * stays pending until the diner claims it. When a claim link exists the card leads with it: for QR Ph nothing at
 * all happens until the diner opens it, and it stops working after three days.
 */
function RefundCard({ order }: Readonly<{ order: PublicOrder }>) {
  const refund = order.refund;
  if (refund.state === "NONE") return null;
  const pending = refund.refundPendingCentavos;
  const title = refund.state === "FULLY_REFUNDED"
    ? <>Refunded <Money centavos={refund.refundedCentavos} /></>
    : refund.state === "PARTIALLY_REFUNDED"
      ? <>Partly refunded: <Money centavos={refund.refundedCentavos} /> of <Money centavos={order.totalCentavos} /></>
      : <>Refund on its way</>;

  return (
    <section className="cm-order__card" aria-labelledby="cm-refund-title">
      <h2 id="cm-refund-title" className="cm-order__subhead">{title}</h2>
      {refund.claimLink ? (
        <>
          <a className="qd-button qd-button--primary qd-focusable cm-order__action" href={refund.claimLink} target="_blank" rel="noreferrer noopener">
            Claim your <Money centavos={pending} /> refund
          </a>
          <p className="cm-order__body">Open this link and fill in where to send the money. The link works for 3 days.</p>
        </>
      ) : null}
      {pending > 0 && !refund.claimLink ? (
        <p className="cm-order__body">We’re returning <Money centavos={pending} /> to the way you paid. Banks and e-wallets can take a few days.</p>
      ) : null}
      {refund.reason ? <p className="cm-line__detail">{refund.reason}</p> : null}
    </section>
  );
}

function StatutoryDiscountStatus({ order }: Readonly<{ order: PublicOrder }>) {
  const claim = order.statutoryClaim;
  const calculation = order.calculation;
  if (!claim || !calculation) return null;

  const label = statutoryClaimLabel(claim.type);
  const title = claim.status === "PENDING"
    ? `${label} discount verification pending`
    : claim.status === "VERIFIED"
      ? `${label} discount verified`
      : claim.status === "REJECTED"
        ? `${label} discount not applied`
        : `${label} discount claim cancelled`;
  const explanation = claim.status === "PENDING"
    ? "Restaurant staff must verify your claim before payment can start."
    : claim.status === "VERIFIED"
      ? "Your statutory VAT exemption and discount are included in the amount due."
      : claim.status === "REJECTED"
        ? claim.rejectionReason ?? "The restaurant could not verify this claim."
        : "This order uses the regular price.";

  return (
    <section className="cm-order__card" aria-labelledby="cm-discount-title">
      <h2 id="cm-discount-title" className="cm-order__subhead">{title}</h2>
      <p className="cm-order__body">{explanation}</p>
      <p className="cm-line__detail">Identification reference {claim.maskedIdReference}</p>
      <div className="cm-order__calculation">
        <CalculationBreakdown
          calculation={{ ...calculation, discountCentavos: calculation.statutoryDiscountCentavos }}
          claimType={claim.type}
          selection={calculation.selection}
          provisional={calculation.provisional}
        />
      </div>
    </section>
  );
}

interface OrderActionsProps {
  order: PublicOrder;
  record: OrderRecord | null;
  policy: CheckoutPolicy;
  navigate?: (url: string) => void;
  refresh: () => void;
}

/** The one next step for the order's status. */
function OrderActions({ order, record, policy, navigate, refresh }: OrderActionsProps) {
  switch (order.status) {
    case "AWAITING_PAYMENT":
      if (order.statutoryClaim?.status === "PENDING") {
        return <p className="cm-order__body">Payment becomes available after restaurant staff verify this claim.</p>;
      }
      if (order.statutoryClaim?.status === "VERIFIED" || order.statutoryClaim?.status === "REJECTED") {
        return <ExistingOrderPayment order={order} policy={policy} navigate={navigate} refresh={refresh} />;
      }
      return record ? (
        <ResumePayment orderTotalCentavos={order.totalCentavos} record={record} policy={policy} navigate={navigate} refresh={refresh} />
      ) : (
        <p className="cm-order__body">To continue paying, open this page in the browser you ordered with, or ask your server for help.</p>
      );
    case "PAYMENT_FAILED":
      return record ? (
        <Link className="qd-button qd-button--primary qd-focusable cm-order__action" href={`/t/${record.scene}/checkout`} prefetch={false}>
          Back to your order
        </Link>
      ) : (
        <p className="cm-order__body">Scan the QR code on your table to order again.</p>
      );
    case "COMPLETED":
      return record ? (
        <Link className="qd-button qd-button--secondary qd-focusable cm-order__action" href={`/t/${record.scene}`} prefetch={false}>
          Order again
        </Link>
      ) : null;
    case "CANCELLED":
      return record ? (
        <Link className="qd-button qd-button--secondary qd-focusable cm-order__action" href={`/t/${record.scene}`} prefetch={false}>
          Order again
        </Link>
      ) : (
        <p className="cm-order__body">Scan the QR code on your table to order again.</p>
      );
    default:
      return null;
  }
}

function ExistingOrderPayment({ order, policy, navigate, refresh }: Readonly<{
  order: PublicOrder;
  policy: CheckoutPolicy;
  navigate?: (url: string) => void;
  refresh: () => void;
}>) {
  const [phase, setPhase] = useState<{ kind: "idle" | "starting" } | { kind: "redirecting"; url: string } | { kind: "failed"; message: string }>({ kind: "idle" });

  async function startPayment() {
    if (phase.kind === "starting" || phase.kind === "redirecting") return;
    setPhase({ kind: "starting" });
    const outcome = await requestExistingOrderPayment(order.id);
    if (!outcome.ok) {
      setPhase({ kind: "failed", message: checkoutFailureMessage(outcome.failure, { retryAfterSeconds: outcome.retryAfterSeconds, context: "resume", pausedMessage: outcome.pausedMessage }) });
      if (outcome.failure === "conflict") refresh();
      return;
    }
    if (outcome.started.state !== "READY_FOR_PAYMENT" || !isApprovedCheckoutUrl(outcome.started.checkoutUrl, policy)) {
      setPhase({ kind: "failed", message: "We couldn’t open the payment page. Try again." });
      return;
    }
    setPhase({ kind: "redirecting", url: outcome.started.checkoutUrl });
  }

  return (
    <div className="cm-order__resume">
      {phase.kind === "failed" ? <p className="cm-notice-card cm-notice-card--danger" role="alert">{phase.message}</p> : null}
      {phase.kind === "redirecting" ? <PaymentRedirect checkoutUrl={phase.url} policy={policy} navigate={navigate} /> : (
        <>
          <p className="cm-order__body">The calculation is final. Continue when you’re ready to open the payment page.</p>
          <Button className="cm-order__action" loading={phase.kind === "starting"} onClick={() => void startPayment()}>
            {phase.kind === "starting" ? "Starting payment…" : "Continue to payment"}
          </Button>
        </>
      )}
    </div>
  );
}

interface ResumePaymentProps {
  orderTotalCentavos: number;
  record: OrderRecord;
  policy: CheckoutPolicy;
  navigate?: (url: string) => void;
  refresh: () => void;
}

/**
 * Continues paying for this same order. It repeats the exact request that created the order (same
 * clientRequestId and content), so the server answers with the existing order and checkout URL and never
 * creates a second order.
 */
function ResumePayment({ orderTotalCentavos, record, policy, navigate, refresh }: ResumePaymentProps) {
  const { phase, start, confirm } = useCheckoutStart({ scene: record.scene, menuVersion: record.menuVersion, policy });
  const conflict = phase.kind === "failed" && phase.failure === "conflict";

  useEffect(() => {
    if (conflict) refresh();
  }, [conflict, refresh]);

  return (
    <div className="cm-order__resume">
      {phase.kind === "failed" ? (
        <p className="cm-notice-card cm-notice-card--danger" role="alert">
          {checkoutFailureMessage(phase.failure, { retryAfterSeconds: phase.retryAfterSeconds, context: "resume", pausedMessage: phase.pausedMessage })}
        </p>
      ) : null}
      {phase.kind === "confirm-total" ? (
        <p className="cm-notice-card cm-notice-card--warning" role="alert">
          The total changed. This order now comes to <Money centavos={phase.started.amountCentavos} className="cm-co__strong" />. You saw <Money centavos={phase.displayedCentavos} />.
        </p>
      ) : null}
      {phase.kind === "redirecting" ? <PaymentRedirect checkoutUrl={phase.checkoutUrl} policy={policy} navigate={navigate} /> : null}
      {phase.kind === "confirm-total" ? (
        <Button className="cm-order__action" onClick={confirm}>
          Continue to payment
        </Button>
      ) : phase.kind === "redirecting" ? null : (
        <>
          <p className="cm-order__body">Left the payment page? Resume payment to continue with this same order.</p>
          <Button className="cm-order__action" loading={phase.kind === "starting"} onClick={() => void start(record.request, orderTotalCentavos)}>
            {phase.kind === "starting" ? "Starting payment…" : "Resume payment"}
          </Button>
        </>
      )}
    </div>
  );
}
