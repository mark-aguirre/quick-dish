import type { components } from "@quickdish/api-client";

type Payment = components["schemas"]["StaffPayment"];
type PaymentSummary = components["schemas"]["StaffPaymentSummary"];
type PaymentStatus = Payment["status"];
export type PaymentOutcome = "successful" | "pending" | "failed";
export type PaymentGroup = "" | "SUCCESSFUL" | "PENDING" | "FAILED";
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
    payment.orderNumber,
    payment.tableNumber,
    paymentMethodLabel(payment.paymentMethod),
    (payment.amountCentavos / 100).toFixed(2),
    paymentStatusLabel(payment.status),
    paymentReference(payment),
    payment.paidAt ?? payment.updatedAt,
  ]);
  return [header, ...rows].map((row) => row.map((value) => csvCell(String(value))).join(",")).join("\r\n");
}
