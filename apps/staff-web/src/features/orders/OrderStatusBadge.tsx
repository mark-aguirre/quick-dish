import { CircleCheck, CircleHelp, Clock3, CookingPot, ReceiptText, XCircle } from "lucide-react";
import type { LucideIcon } from "lucide-react";
import { statusPresentation } from "../../components/StaffStatusBadge";

const KNOWN_STATUSES = new Set([
  "AWAITING_PAYMENT",
  "PAYMENT_FAILED",
  "NEW",
  "ACCEPTED",
  "PREPARING",
  "READY",
  "COMPLETED",
  "CANCELLED",
]);
const reportedUnknownStatuses = new Set<string>();
const STATUS_ICONS: Record<string, LucideIcon> = {
  AWAITING_PAYMENT: Clock3,
  COMPLETED: CircleCheck,
  PAYMENT_FAILED: XCircle,
  CANCELLED: XCircle,
  PREPARING: CookingPot,
  NEW: ReceiptText,
  ACCEPTED: ReceiptText,
  READY: ReceiptText,
};

function statusTone(status: string): string {
  if (status === "AWAITING_PAYMENT" || status === "PREPARING") return "warning";
  if (status === "COMPLETED" || status === "READY") return "success";
  if (status === "PAYMENT_FAILED" || status === "CANCELLED") return "danger";
  if (status === "NEW" || status === "ACCEPTED") return "info";
  return "neutral";
}

export function OrderStatusBadge({ status, label = "Order status" }: Readonly<{ status: string; label?: string }>) {
  if (process.env.NODE_ENV !== "production" && !KNOWN_STATUSES.has(status) && !reportedUnknownStatuses.has(status)) {
    reportedUnknownStatuses.add(status);
    console.warn(`Unmapped order status: ${status}`);
  }
  const presentation = statusPresentation(status);
  const Icon = STATUS_ICONS[status] ?? CircleHelp;
  return (
    <span className={`qo-status qo-status--${statusTone(status)}`}>
      <Icon aria-hidden="true" />
      <span className="qa-sr-only">{label}: </span>
      <span>{presentation.text}</span>
    </span>
  );
}
