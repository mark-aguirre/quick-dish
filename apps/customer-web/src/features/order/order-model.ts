import type { OrderStatusName, PublicOrder } from "./order-schema";

export type StatutoryClaimType = NonNullable<PublicOrder["statutoryClaim"]>["type"];
export type OrderPromotion = PublicOrder["promotions"][number];

export function statutoryClaimLabel(type: StatutoryClaimType): string {
  return type === "SENIOR_CITIZEN" ? "Senior Citizen" : "PWD";
}

/**
 * What the restaurant's deals took off this order, as the stored calculation recorded it. The applied
 * promotions are the fallback for a historical order created before calculations were stored, and only a
 * granted promotion counts: a deal the statutory benefit bettered reduced nothing. Historical behaviour is
 * unchanged, because every application that predates the selection rule is granted.
 */
export function merchantDiscountCentavos(order: PublicOrder): number {
  if (order.calculation) return order.calculation.merchantDiscountCentavos;
  return order.promotions.reduce((total, promotion) => total + (promotion.granted ? promotion.discountCentavos : 0), 0);
}

export type StatusTone = "neutral" | "info" | "success" | "warning" | "danger";

/** Statuses that exist only after a verified payment: the kitchen has the order. */
const PAID: ReadonlySet<OrderStatusName> = new Set(["NEW", "ACCEPTED", "PREPARING", "READY", "COMPLETED"]);

/** True once the status API says the order was paid and reached the kitchen. Nothing else counts as paid. */
export function isPaidStatus(status: OrderStatusName): boolean {
  return PAID.has(status);
}

/** Statuses that never change again, so polling can stop. */
export function isFinalStatus(status: OrderStatusName): boolean {
  return status === "COMPLETED" || status === "PAYMENT_FAILED" || status === "CANCELLED";
}

export interface StatusCopy {
  headline: string;
  /** What is happening and what the diner should do, in plain words. Never the internal status code. */
  body: string;
  tone: StatusTone;
}

const PREPARING_COPY: StatusCopy = {
  headline: "Being prepared",
  body: "Your food is being prepared. This page updates when the kitchen completes your order.",
  tone: "info",
};

export const STATUS_COPY: Readonly<Record<OrderStatusName, StatusCopy>> = {
  AWAITING_PAYMENT: {
    headline: "Payment pending",
    body: "We haven’t received your payment yet. This page updates by itself as soon as PayMongo confirms it.",
    tone: "warning",
  },
  PAYMENT_FAILED: {
    headline: "Payment didn’t go through",
    body: "Nothing was sent to the kitchen. Go back to your order to try again, or ask your server for help.",
    tone: "danger",
  },
  NEW: {
    headline: "Order received",
    body: "Payment confirmed. Your order is with the kitchen and waiting to be started.",
    tone: "success",
  },
  ACCEPTED: PREPARING_COPY,
  PREPARING: PREPARING_COPY,
  READY: PREPARING_COPY,
  COMPLETED: {
    headline: "Order completed",
    body: "The kitchen has completed your order. Enjoy your meal.",
    tone: "success",
  },
  CANCELLED: {
    headline: "Order cancelled",
    body: "The restaurant cancelled this order. Nothing more will be prepared.",
    tone: "danger",
  },
};

export function orderProgressStatus(status: OrderStatusName): OrderStatusName {
  return status === "ACCEPTED" || status === "READY" ? "PREPARING" : status;
}

export interface TimelineStep {
  status: OrderStatusName;
  label: string;
}

/** The visible path of a paid order. Historical active states are normalized to Being prepared. */
export const TIMELINE_STEPS: readonly TimelineStep[] = [
  { status: "AWAITING_PAYMENT", label: "Payment" },
  { status: "NEW", label: "Sent to the kitchen" },
  { status: "PREPARING", label: "Being prepared" },
  { status: "COMPLETED", label: "Completed" },
];

/** How long between checks while the page is in front: fast first, slower after the first two minutes. */
export const POLL_FAST_MS = 5_000;
export const POLL_BACKOFF_AFTER_MS = 120_000;
export const POLL_SLOW_MS = 15_000;

/** The wait before the next check, given how long this page has been polling. */
export function pollDelay(elapsedMs: number): number {
  return elapsedMs < POLL_BACKOFF_AFTER_MS ? POLL_FAST_MS : POLL_SLOW_MS;
}
