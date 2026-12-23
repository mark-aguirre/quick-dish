import { DEMO_READ_ONLY_CODE, DEMO_READ_ONLY_MESSAGE } from "../../lib/staff-access";
import type { components } from "@quickdish/api-client";
import { formatPhp } from "../shared/format";

export type StaffTabSummary = components["schemas"]["StaffTabSummary"];
export type StaffTabDetail = components["schemas"]["StaffTabDetail"];
export type StaffTabRound = components["schemas"]["StaffTabRound"];
export type StaffTabShare = components["schemas"]["StaffTabShare"];
export type TabStatus = components["schemas"]["TabStatus"];
export type TabCloseReason = components["schemas"]["TabCloseReason"];
export type TabShareStatus = components["schemas"]["TabShareStatus"];
export type TabSplitMode = components["schemas"]["TabSplitMode"];

/** The reasons staff may give for closing a tab, in the order the dialog lists them. `PAID` is not one. */
export const CLOSE_REASONS: readonly (readonly [Exclude<TabCloseReason, "PAID">, string])[] = [
  ["STAFF_CLOSED", "Closing it by hand"],
  ["WALKOUT", "The table left without paying"],
  ["SETTLED_OFFLINE", "Paid outside QuickDish"],
  ["VOIDED", "Opened by mistake"],
];

const STATUS_LABELS: Readonly<Record<TabStatus, string>> = {
  OPEN: "Open",
  SETTLING: "Settling",
  CLOSED: "Closed",
};

const CLOSE_REASON_LABELS: Readonly<Record<TabCloseReason, string>> = {
  PAID: "Paid in full",
  STAFF_CLOSED: "Closed by staff",
  WALKOUT: "Walkout",
  SETTLED_OFFLINE: "Settled offline",
  VOIDED: "Voided",
};

const SHARE_STATUS_LABELS: Readonly<Record<TabShareStatus, string>> = {
  PLANNED: "Not paid",
  PAYING: "Paying",
  PAID: "Paid",
  VOID: "Void",
};

const SPLIT_MODE_LABELS: Readonly<Record<TabSplitMode, string>> = {
  FULL: "Whole bill",
  EVEN: "Split evenly",
  ITEMS: "Split by item",
  SEATS: "Split by seat",
};

export function tabStatusLabel(status: TabStatus): string {
  return STATUS_LABELS[status];
}

export function closeReasonLabel(reason: TabCloseReason): string {
  return CLOSE_REASON_LABELS[reason];
}

export function shareStatusLabel(status: TabShareStatus): string {
  return SHARE_STATUS_LABELS[status];
}

export function splitModeLabel(mode: TabSplitMode): string {
  return SPLIT_MODE_LABELS[mode];
}

/** What a tab still owes right now: a closed tab states its unpaid remainder, a live one its balance. */
export function balanceCentavos(tab: Pick<StaffTabSummary, "status" | "amountDueCentavos" | "paidCentavos" | "unpaidCentavos">): number {
  return tab.status === "CLOSED" ? tab.unpaidCentavos : Math.max(0, tab.amountDueCentavos - tab.paidCentavos);
}

/**
 * The statutory benefit the live plan gave away, summed from its shares. A Senior or PWD claim belongs to one
 * share rather than to the tab, so the figures only read down from the menu value with it named.
 */
export function statutoryDiscountCentavos(detail: Pick<StaffTabDetail, "shares">): number {
  return detail.shares.reduce((total, share) => total + share.statutoryDiscountCentavos, 0);
}

/** The tabs still in front of the staff: open and settling ones first, newest first inside each band. */
export function isLive(tab: Pick<StaffTabSummary, "status">): boolean {
  return tab.status === "OPEN" || tab.status === "SETTLING";
}

/**
 * The sentence the close dialog shows before anything is written. It names the money, because closing a
 * settling tab records what was never paid and a staff member must read that number before agreeing to it.
 */
export function closeConsequence(detail: Pick<StaffTabDetail, "status" | "amountDueCentavos" | "paidCentavos" | "shares">): string {
  const unpaid = detail.shares.filter((share) => share.status === "PLANNED" || share.status === "PAYING").length;
  const owed = Math.max(0, detail.amountDueCentavos - detail.paidCentavos);
  if (unpaid === 0) return owed === 0 ? "Everything on this tab is paid." : `Closing records ${formatPhp(owed)} as unpaid.`;
  const shares = unpaid === 1 ? "One share has not been paid." : `${unpaid} shares have not been paid.`;
  return `${shares} Closing records ${formatPhp(owed)} as unpaid.`;
}

/** True when a share has money to give back. */
export function canRefundShare(share: Pick<StaffTabShare, "status">): boolean {
  return share.status === "PAID";
}

/**
 * What is left to refund on a paid share: what it was charged, less every refund of it that has not failed.
 * Pending refunds count, because the money is already on its way and refunding it twice is the one mistake a
 * refund screen must not make possible.
 */
export function refundableShareCentavos(share: Pick<StaffTabShare, "amountDueCentavos" | "refunds">): number {
  const taken = share.refunds
    .filter((refund) => refund.status !== "FAILED")
    .reduce((total, refund) => total + refund.amountCentavos, 0);
  return Math.max(0, share.amountDueCentavos - taken);
}

/** What staff read when a share refund is refused. Backend wording is never shown. */
export function shareRefundRefusal(code: string | undefined): string {
  if (code === DEMO_READ_ONLY_CODE) return DEMO_READ_ONLY_MESSAGE;
  switch (code) {
    case "override-required":
      return "A manager has to approve this one.";
    case "override-invalid":
      return "That manager approval didn't work. Ask a manager to approve again.";
    case "tab-line-shared":
      return "Those items were split between diners. Refund an amount from one share instead.";
    case "refund-exceeds-refundable":
      return "That is more than this share has left to refund. Check the amount and try again.";
    case "refund-mode-conflict":
      return "This share already has a refund of another kind. Use the same kind again.";
    case "refund-window-closed":
      return "This payment method can no longer be refunded through QuickDish. Refund it in PayMongo.";
    case "refund-calculation-unavailable":
      return "QuickDish can't price this refund. Refund an amount instead.";
    case "request-key-reused":
      return "That refund was already recorded with different details. Refresh and try again.";
    default:
      return "We couldn't send this refund. Refresh and try again.";
  }
}

/**
 * True when a share can still be settled with cash: it is waiting to be paid and has something to pay. A share
 * whose diner started paying online is included, because closing that session is what the API does first.
 */
export function canTakeCashForShare(share: Pick<StaffTabShare, "status" | "amountDueCentavos">): boolean {
  return (share.status === "PLANNED" || share.status === "PAYING") && share.amountDueCentavos > 0;
}

/** True when a share can still be voided: money that arrived is unmade by a refund, not by a status. */
export function canVoidShare(share: Pick<StaffTabShare, "status">): boolean {
  return share.status === "PLANNED" || share.status === "PAYING";
}

/** What staff read when an act on a tab is refused. Backend wording is never shown. */
export function tabRefusalSentence(code: string | undefined): string {
  if (code === DEMO_READ_ONLY_CODE) return DEMO_READ_ONLY_MESSAGE;
  switch (code) {
    case "override-required":
      return "A manager has to approve this one.";
    case "override-invalid":
      return "That manager approval didn't work. Ask a manager to approve again.";
    case "tab-closed":
      return "This tab is already closed. Refresh to see where it stands.";
    case "tab-not-open":
      return "This tab is no longer open.";
    case "tab-round-settled":
      return "A share covering this round is paid, so refund the share instead of cancelling the round.";
    case "tab-share-not-payable":
      return "This share can no longer be changed.";
    case "tab-line-shared":
      return "Those items were split between diners. Refund an amount from one share instead.";
    case "request-key-reused":
      return "That act was already recorded with different details. Refresh and try again.";
    case "forbidden":
      return "Your account can't do this.";
    case "not-found":
      return "This tab was not found. Refresh the list.";
    default:
      return "Something went wrong. Refresh and try again.";
  }
}
