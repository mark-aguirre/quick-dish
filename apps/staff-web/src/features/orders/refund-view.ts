import { DEMO_READ_ONLY_CODE, DEMO_READ_ONLY_MESSAGE } from "../../lib/staff-access";
import type { components } from "@quickdish/api-client";
import { formatPhp } from "../shared/format";

type Detail = components["schemas"]["StaffOrderDetail"];
type Refund = components["schemas"]["OrderRefund"];
export type RefundMode = components["schemas"]["RefundMode"];
export type OrderActionReason = components["schemas"]["OrderActionReason"];
type OverridablePermission = components["schemas"]["OverridablePermission"];

/** The provider's documented minimum: a refund below one peso could never have been sent. */
export const PROVIDER_MINIMUM_CENTAVOS = 100;

/** The reasons a staff member may give, in the order the dialog lists them. */
export const REASON_OPTIONS: readonly (readonly [OrderActionReason, string])[] = [
  ["CUSTOMER_CANCELLED", "The diner cancelled"],
  ["ITEM_UNAVAILABLE", "An item wasn't available"],
  ["WRONG_ORDER", "Wrong order"],
  ["KITCHEN_ERROR", "Kitchen error"],
  ["DUPLICATE_ORDER", "Duplicate order"],
  ["PRICE_DISPUTE", "Price dispute"],
  ["OTHER", "Other"],
];

export const MODE_LABELS: Readonly<Record<RefundMode, string>> = {
  FULL: "Refund in full",
  AMOUNT: "Refund an amount",
  LINES: "Refund items",
};

/**
 * Which act a manager is asked to approve, decided by the rail the order's money was taken on. Giving cash back
 * out of the drawer is its own act, with no provider behind it, so a cash sale needs `PAYMENT_CASH_VOID` whether
 * it is being refunded or cancelled; a provider sale needs `ORDER_REFUND` for a refund and `ORDER_CANCEL_PAID`
 * for a cancel. The server decides the same way from the payment row, and a grant minted for the wrong act is
 * refused, so asking for the wrong one leaves a cashier stuck with a manager standing beside them.
 *
 * <p>An order whose payment method is absent — a server that has not shipped the field, or a payload with no
 * payment row — is treated as the provider sale every order used to be.
 */
export function overridePermission(paymentMethod: Detail["paymentMethod"], cancelling: boolean): OverridablePermission {
  if (paymentMethod === "CASH") return "PAYMENT_CASH_VOID";
  return cancelling ? "ORDER_CANCEL_PAID" : "ORDER_REFUND";
}

/** Statuses of a refund that is committed here but has not finished moving. */
export function isRefundWaiting(refund: Refund): boolean {
  return refund.status === "REQUESTED" || refund.status === "PENDING";
}

/**
 * The mode this order has already established: the newest non-failed amount or line refund. A failed attempt
 * moved no money and establishes nothing, so a restaurant whose first line refund was rejected can still refund
 * an amount. A full refund is always allowed and establishes no mode.
 */
export function establishedRefundMode(refunds: readonly Refund[]): RefundMode | undefined {
  return refunds.find((refund) => refund.status !== "FAILED" && (refund.mode === "AMOUNT" || refund.mode === "LINES"))?.mode;
}

/** What one line's refund is worth, taken from the server's own numbers rather than recomputed from the price. */
export function lineRefundCentavos(lineTotalCentavos: number, soldQuantity: number, quantity: number): number {
  return soldQuantity > 0 ? Math.round(lineTotalCentavos / soldQuantity) * quantity : 0;
}

/**
 * Units of this line that left the ticket but whose money never moved, because their refund failed. The two
 * quantities differ by exactly that: `cancelledQuantity` counts what the kitchen must not make, and
 * `refundableQuantity` counts what is still owed.
 */
export function failedRefundUnits(item: Detail["items"][number]): number {
  return Math.max(0, item.refundableQuantity + item.cancelledQuantity - item.quantity);
}

/** What is still refundable on this order, as the server reports it; a kitchen payload carries no number at all. */
export function refundableCentavos(detail: Detail): number {
  return detail.refundableCentavos ?? 0;
}

/** True when a cancelled order still owes the diner money and nothing is in flight to settle it. */
export function owesRefund(detail: Detail): boolean {
  return detail.status === "CANCELLED" && refundableCentavos(detail) > 0 && !detail.refunds.some(isRefundWaiting);
}

/**
 * The sentence for an order that is cancelled with money still owed. Below the provider's minimum nothing can be
 * sent at all, so the restaurant is told to settle it with the diner instead of being offered a refund it cannot
 * make.
 */
export function owedRefundSentence(centavos: number): string {
  return centavos < PROVIDER_MINIMUM_CENTAVOS
    ? `This order is cancelled. ${formatPhp(centavos)} is left over, which is below PayMongo's ${formatPhp(PROVIDER_MINIMUM_CENTAVOS)} minimum, so settle it with the diner directly.`
    : `This order is cancelled, but ${formatPhp(centavos)} hasn't been refunded yet. Refund it once the earlier refund finishes.`;
}

/** Why this order's payment cannot be refunded through the product at all, as opposed to how much is left. */
export const REFUNDS_UNAVAILABLE_SENTENCES: Readonly<Record<NonNullable<Detail["refundsUnavailable"]>, string>> = {
  EXTERNAL_REFUND: "This payment was refunded in PayMongo, so QuickDish can't tell what is left. Check your dashboard.",
  NO_PROVIDER_PAYMENT_ID: "PayMongo didn't send a payment reference for this order, so it can't be refunded here. Contact PayMongo support.",
};

/** What a failed refund's stable code means, where the provider's answer has a sentence of its own. */
const FAILURE_SENTENCES: Readonly<Record<string, string>> = {
  BALANCE_INSUFFICIENT: "Your PayMongo balance is too low to send this refund. Try again once it's topped up.",
  METHOD_NEEDS_PAYMONGO: "PayMongo has to process refunds for card installments. Contact PayMongo support.",
  PAYMENT_DISPUTED: "This payment is being disputed, so it can't be refunded.",
};

export const FAILED_REFUND_SENTENCE = "This refund failed. The order stays cancelled and the diner hasn't been paid back.";

export function refundFailureSentence(failureCode: string | null): string | undefined {
  return failureCode ? FAILURE_SENTENCES[failureCode] : undefined;
}

/**
 * The console's own sentence for a refusal, chosen by the stable problem code. Backend prose is never rendered,
 * and a code this console does not recognise shows one honest fallback instead of a half-explained failure.
 */
export const REFUSAL_FALLBACK = "Something went wrong. Refresh and try again.";

export function refusalSentence(code: string | undefined, detail: Detail): string {
  if (code === DEMO_READ_ONLY_CODE) return DEMO_READ_ONLY_MESSAGE;
  switch (code) {
    case "override-required":
      return "A manager has to approve this one.";
    case "override-invalid":
      return "That manager approval didn't work. Ask a manager to approve again.";
    case "order-changed":
      return "The order changed. Refresh and try again.";
    case "order-payment-live":
      return "This order is still being paid. Try again in a moment.";
    case "order-already-paid":
      return "This order was paid just now, so it can't be cancelled without a refund. Refund it instead.";
    case "order-not-cancellable":
      return "This order can't be cancelled any more.";
    case "order-not-paid":
      return "This order has no confirmed payment. Cancel it instead.";
    case "refund-window-closed":
      return "This payment is too old to refund.";
    case "refund-not-supported-for-method":
      return "This payment method can't be refunded.";
    case "partial-refund-not-supported-for-method":
      return "This payment method allows full refunds only.";
    case "refund-exceeds-refundable":
      return `You can only refund up to ${formatPhp(refundableCentavos(detail))}.`;
    case "refund-in-progress":
      return "A refund for this order is still being processed. Wait for it to finish.";
    case "refund-below-provider-minimum":
      return `A refund has to be at least ${formatPhp(PROVIDER_MINIMUM_CENTAVOS)}. Refund more items or cancel the order.`;
    case "refund-provider-rejected":
      return "PayMongo refused this refund. Nothing was sent back to the diner.";
    case "refund-order-too-large":
      return "This order is too large to refund here. Ask your administrator to contact support.";
    case "refund-calculation-unavailable":
      return "We can't work out this order's refund. Ask your administrator to contact support.";
    case "request-key-reused":
      return "That request was already used. Refresh and try again.";
    case "refund-rate-limited":
      return "That's too many refunds for now. Try again later.";
    default:
      return REFUSAL_FALLBACK;
  }
}
