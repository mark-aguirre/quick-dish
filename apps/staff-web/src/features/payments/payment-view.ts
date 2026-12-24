import type { components } from "@quickdish/api-client";

type Payment = components["schemas"]["StaffPayment"];
type PaymentSummary = components["schemas"]["StaffPaymentSummary"];
type PaymentStatus = Payment["status"];
export type PaymentOutcome = "successful" | "pending" | "failed";
/**
 * The filters above the list. `ATTENTION` is not a provider status: it is the queue of payments somebody has to
 * act on, which the API decides and this screen only shows, so it is never sent to the list as a `group`.
 */
export type PaymentGroup = "" | "SUCCESSFUL" | "PENDING" | "FAILED" | "ATTENTION";
export type DatePreset = "today" | "7-days" | "30-days" | "custom";

export function paymentOutcome(status: PaymentStatus): PaymentOutcome {
  if (status === "PAID") return "successful";
  if (status === "CREATING" || status === "PENDING") return "pending";
  return "failed";
}

export function paymentStatusLabel(status: PaymentStatus): "Successful" | "Pending" | "Failed" {
  const outcome = paymentOutcome(status);
  if (outcome === "successful") return "Successful";
  if (outcome === "pending") return "Pending";
  return "Failed";
}

export function paymentMethodLabel(method: string | null | undefined): string {
  const labels: Record<string, string> = { card: "Card", gcash: "GCash", paymaya: "Maya", qrph: "QR Ph", cash: "Cash" };
  return method ? labels[method] ?? "Unavailable" : "Unavailable";
}

/** True when this payment is money taken at the counter, which reached no provider at all. */
export function isCashPayment(payment: Pick<Payment, "provider">): boolean {
  return payment.provider === "CASH";
}

/**
 * The reference a payment is traced by. Cash has none to show — no session, no provider payment — and saying so
 * is the truthful answer: "Unavailable" would read as a provider reference that failed to arrive.
 */
export function paymentReference(payment: Payment): string {
  if (isCashPayment(payment)) return "Cash at the counter";
  return payment.providerPaymentId ?? payment.providerSessionId ?? "Unavailable";
}

export function filterCounts(summary: PaymentSummary) {
  return {
    all: summary.totalCount,
    successful: summary.successfulCount,
    pending: summary.pendingCount,
    failed: summary.failedCount,
  } as const;
}

export type PaymentAttentionRow = components["schemas"]["PaymentAttentionRow"];
export type PaymentAttentionAction = components["schemas"]["PaymentAttentionAction"];

/**
 * What a payment is identified by on the screen. A share of a tab names no order — it is an ordinary payment of a
 * bill rather than of one round — so it is read back as the table and the share it paid for.
 */
export function paymentSubjectLabel(payment: Pick<Payment, "orderNumber" | "tableNumber" | "chairNumber">): string {
  if (payment.orderNumber) return `#${payment.orderNumber} · ${payment.tableNumber}`;
  return payment.chairNumber ? `${payment.tableNumber} · ${payment.chairNumber}` : payment.tableNumber;
}

/** Why a payment is in the Needs-attention queue, in the restaurant's own words. */
export function attentionReasonLabel(reason: PaymentAttentionRow["reason"]): string {
  const labels: Record<PaymentAttentionRow["reason"], string> = {
    STALE_CREATING: "Reserved, but the provider never answered",
    STALE_PENDING: "Still waiting for the customer",
    FAILED_UNSETTLED: "The attempt failed and nothing has been paid",
    EXPIRED_UNSETTLED: "The attempt closed unpaid and nothing has been paid",
  };
  return labels[reason];
}

/** What the three acts are called where they are pressed. */
export function attentionActionLabel(action: PaymentAttentionAction): string {
  const labels: Record<PaymentAttentionAction, string> = {
    COLLECT_CASH: "Take cash",
    CANCEL_UNPAID_ORDER: "Cancel unpaid order",
    RECREATE_ORDER: "Recreate order",
  };
  return labels[action];
}

/**
 * What staff read when one of the three acts is refused. It is keyed on the API's own problem slug rather than on
 * what the screen last believed, because the whole point of these refusals is that something moved underneath it.
 */
export function attentionRefusal(code: string | undefined): string {
  switch (code) {
    case "payment-already-settled":
      return "This has been paid since the screen was drawn. Refresh before doing anything else.";
    case "payment-in-progress":
      return "Someone may still be paying for this online. Try again in a moment.";
    case "cash-not-collectable":
      return "This can no longer take cash. Refresh and read it again.";
    case "shift-not-open":
      return "Open your shift before taking cash.";
    case "order-not-cancellable":
      return "This order moved on and can no longer be cancelled.";
    case "order-not-recreatable":
      return "This order's lines can't be re-keyed here. Key the sale again from the menu.";
    case "cash-tender-invalid":
      return "That tender can't be taken. Check the amount and try again.";
    case "request-key-reused":
      return "That was already done. Refresh the queue.";
    case "forbidden":
      return "Your account can't do this.";
    default:
      return "We couldn't do that. Nothing was changed. Try again.";
  }
}

function manilaDateParts(value: Date): { year: number; month: number; day: number } {
  const parts = new Intl.DateTimeFormat("en-US", {
    timeZone: "Asia/Manila",
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
  }).formatToParts(value);
  const part = (type: Intl.DateTimeFormatPartTypes) => Number(parts.find((item) => item.type === type)?.value);
  return { year: part("year"), month: part("month"), day: part("day") };
}

function isoDate(year: number, month: number, day: number): string {
  return `${year.toString().padStart(4, "0")}-${month.toString().padStart(2, "0")}-${day.toString().padStart(2, "0")}`;
}

function shiftDate(parts: { year: number; month: number; day: number }, days: number): string {
  const value = new Date(Date.UTC(parts.year, parts.month - 1, parts.day + days));
  return isoDate(value.getUTCFullYear(), value.getUTCMonth() + 1, value.getUTCDate());
}

export function dateRangeForPreset(preset: Exclude<DatePreset, "custom">, now = new Date()): { from: string; to: string } {
  const today = manilaDateParts(now);
  const to = isoDate(today.year, today.month, today.day);
  const span = preset === "today" ? 0 : preset === "7-days" ? 6 : 29;
  return { from: shiftDate(today, -span), to };
}

function csvCell(value: string): string {
  const neutral = /^[=+\-@\t\r]/.test(value) ? `'${value}` : value;
  return /[",\r\n]/.test(neutral) ? `"${neutral.replaceAll('"', '""')}"` : neutral;
}

export function buildPaymentCsv(payments: readonly Payment[]): string {
  const header = ["Order number", "Table", "Payment method", "Amount", "Status", "Transaction reference", "Payment timestamp"];
  const rows = payments.map((payment) => [
    // A share of a tab has no order number. The cell is left empty rather than filled with a stand-in that would
    // read as an order number in a spreadsheet.
    payment.orderNumber ?? "",
    payment.tableNumber,
    paymentMethodLabel(payment.paymentMethod),
    (payment.amountCentavos / 100).toFixed(2),
    paymentStatusLabel(payment.status),
    paymentReference(payment),
    payment.paidAt ?? payment.updatedAt,
  ]);
  return [header, ...rows].map((row) => row.map((value) => csvCell(String(value))).join(",")).join("\r\n");
}
