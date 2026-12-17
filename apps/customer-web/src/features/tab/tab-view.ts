import type { Tab, TabRound, TabShare, TabSplit } from "./tab-schema";
import type { CreateSplitRequest } from "./tab-request";

export type SplitMode = CreateSplitRequest["mode"];

/** The split options the diners are offered, in the order the sheet shows them. */
export const SPLIT_MODES: readonly SplitMode[] = ["FULL", "EVEN", "ITEMS", "SEATS"];

const SPLIT_MODE_LABELS: Readonly<Record<SplitMode, string>> = {
  FULL: "Whole bill",
  EVEN: "Split evenly",
  ITEMS: "Split by item",
  SEATS: "Split by seat",
};

const SPLIT_MODE_HINTS: Readonly<Record<SplitMode, string>> = {
  FULL: "One person pays everything on this tab.",
  EVEN: "Each person pays their own share of the whole bill.",
  ITEMS: "Each person pays for the dishes they ordered.",
  SEATS: "Each seat pays for what was ordered from it.",
};

const SHARE_STATUS_LABELS: Readonly<Record<TabShare["status"], string>> = {
  PLANNED: "Not paid",
  PAYING: "Paying",
  PAID: "Paid",
  VOID: "Cancelled",
};

const TAB_STATUS_LABELS: Readonly<Record<Tab["status"], string>> = {
  OPEN: "Open",
  SETTLING: "Settling",
  CLOSED: "Closed",
};

export function splitModeLabel(mode: SplitMode): string {
  return SPLIT_MODE_LABELS[mode];
}

export function splitModeHint(mode: SplitMode): string {
  return SPLIT_MODE_HINTS[mode];
}

export function shareStatusLabel(status: TabShare["status"]): string {
  return SHARE_STATUS_LABELS[status];
}

export function tabStatusLabel(status: Tab["status"]): string {
  return TAB_STATUS_LABELS[status];
}

/** "Tab 7", as the diners and the staff both call this bill. */
export function tabLabel(tab: Pick<Tab, "tabNumber">): string {
  return `Tab ${tab.tabNumber}`;
}

/** "Round 2", the round's place on this tab. */
export function roundLabel(round: Pick<TabRound, "roundSequence">): string {
  return `Round ${round.roundSequence}`;
}

/** What is still owed on the tab. It is never negative: the database refuses to take more than the total. */
export function outstandingCentavos(tab: Pick<Tab, "amountDueCentavos" | "paidCentavos">): number {
  return Math.max(0, tab.amountDueCentavos - tab.paidCentavos);
}

/** A cancelled round is still on the bill's history and contributes nothing to it. */
export function isCancelled(round: Pick<TabRound, "status">): boolean {
  return round.status === "CANCELLED";
}

/** The rounds that are still being cooked, served or eaten: everything the table actually owes for. */
export function liveRounds(tab: Pick<Tab, "rounds">): TabRound[] {
  return tab.rounds.filter((round) => !isCancelled(round));
}

/** True while the table may still add another round, which a live split plan stops. */
export function canAddRound(tab: Pick<Tab, "status">): boolean {
  return tab.status === "OPEN";
}

/** True while the plan can still be cancelled: nobody has started paying a share of it. */
export function canCancelSplit(split: Pick<TabSplit, "shares">): boolean {
  return split.shares.every((share) => share.status === "PLANNED" || share.status === "VOID");
}

/** The shares still waiting for someone to pay them, in the plan's own order. */
export function unpaidShares(split: Pick<TabSplit, "shares">): TabShare[] {
  return split.shares.filter((share) => share.status === "PLANNED" || share.status === "PAYING");
}

/** True once every share of the plan is paid or void, which is when the tab closes itself. */
export function isSettled(tab: Pick<Tab, "amountDueCentavos" | "paidCentavos">): boolean {
  return tab.amountDueCentavos > 0 && tab.paidCentavos >= tab.amountDueCentavos;
}

/**
 * What the share card says the diner is getting. Only one of the two discounts can be on a share, so the
 * sentence names the one they were given and never both.
 */
export function shareDiscountNote(share: Pick<TabShare, "merchantDiscountCentavos" | "statutoryDiscountCentavos">): string | undefined {
  if (share.statutoryDiscountCentavos > 0) return "Senior or PWD discount applied";
  if (share.merchantDiscountCentavos > 0) return "Restaurant discount applied";
  return undefined;
}
