import { StatusBadge } from "@quickdish/ui";
import type { StatusTone } from "@quickdish/ui";

const PRESENTATIONS: Record<string, { text: string; tone: StatusTone }> = {
  AWAITING_PAYMENT: { text: "Awaiting payment", tone: "warning" },
  PAYMENT_FAILED: { text: "Payment failed", tone: "danger" },
  NEW: { text: "New", tone: "info" },
  ACCEPTED: { text: "Accepted", tone: "info" },
  PREPARING: { text: "Preparing", tone: "warning" },
  READY: { text: "Ready", tone: "success" },
  COMPLETED: { text: "Completed", tone: "success" },
  CANCELLED: { text: "Cancelled", tone: "danger" },
  CREATING: { text: "Creating", tone: "neutral" },
  PENDING: { text: "Pending", tone: "warning" },
  PAID: { text: "Paid", tone: "success" },
  FAILED: { text: "Failed", tone: "danger" },
  EXPIRED: { text: "Expired", tone: "neutral" },
  AVAILABLE: { text: "Available", tone: "success" },
  UNAVAILABLE: { text: "Unavailable", tone: "warning" },
  HIDDEN: { text: "Hidden", tone: "warning" },
  ACTIVE: { text: "Active", tone: "success" },
  INACTIVE: { text: "Inactive", tone: "neutral" },
  INVITED: { text: "Invited", tone: "warning" },
  DEACTIVATED: { text: "Deactivated", tone: "neutral" },
};

function fallbackPresentation(status: string) {
  const text = status
    .toLocaleLowerCase()
    .replaceAll("_", " ")
    .replace(/^./, (character) => character.toLocaleUpperCase());
  return { text, tone: "neutral" as const };
}

export function statusPresentation(status: string) {
  return PRESENTATIONS[status] ?? fallbackPresentation(status);
}

export function StaffStatusBadge({ status, label = "Status" }: Readonly<{ status: string; label?: string }>) {
  const presentation = statusPresentation(status);
  return <StatusBadge tone={presentation.tone} label={label}>{presentation.text}</StatusBadge>;
}
