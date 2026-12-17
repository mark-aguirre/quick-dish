import type { Tab, TabRound, TabShare, TabSplit } from "./tab-schema";
import type { CreateSplitRequest, TabSplitAssignment } from "./tab-request";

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

/**
 * What a round's own state is called on the bill. Every round says where it stands, so a cancelled or failed
 * round is read as words rather than inferred from a total of zero.
 */
const ROUND_STATUS_LABELS: Readonly<Record<TabRound["status"], string>> = {
  AWAITING_PAYMENT: "Awaiting payment",
  PAYMENT_FAILED: "Payment failed",
  NEW: "With the kitchen",
  ACCEPTED: "Accepted",
  PREPARING: "Preparing",
  READY: "Ready",
  COMPLETED: "Served",
  CANCELLED: "Cancelled",
};

export function roundStatusLabel(status: TabRound["status"]): string {
  return ROUND_STATUS_LABELS[status];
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

/**
 * The menu value of one round, before any promotion. The rounds are listed at menu value so they sum to the
 * tab's own "Food and drink" line, and the discounts are taken off once, in the totals.
 */
export function roundGrossCentavos(round: Pick<TabRound, "lines">): number {
  return round.lines.reduce((total, line) => total + line.lineTotalCentavos, 0);
}

/**
 * The statutory benefit the live plan gave away, summed from its shares. The tab itself carries no such total
 * because a Senior or PWD claim belongs to one share, but the totals on the bill only add up with it named.
 */
export function statutoryDiscountCentavos(tab: Pick<Tab, "split">): number {
  return tab.split?.shares.reduce((total, share) => total + share.statutoryDiscountCentavos, 0) ?? 0;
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

/** One unit of one line of one round: the smallest thing a split by item can hand to a share. */
export interface TabUnit {
  /** Stable within one tab: the line it belongs to and which unit of that line it is. */
  key: string;
  roundPublicId: string;
  orderItemId: string;
  roundSequence: number;
  chairLabel: string | null;
  name: string;
  /** Which unit of the line this is, counted from one, and how many the line has. */
  unit: number;
  unitCount: number;
  /** The line's amount divided by its units, shown so a diner can see what they are taking on. */
  unitAmountCentavos: number;
}

/**
 * Every unit the diners can assign, oldest round first. A cancelled round contributes nothing; a line's whole
 * sold quantity is expanded, including units a refund took back, because that is the quantity the server's own
 * assignment check counts and a split that covered fewer units would be refused.
 */
export function liveUnits(tab: Pick<Tab, "rounds">): TabUnit[] {
  const units: TabUnit[] = [];
  for (const round of liveRounds(tab)) {
    for (const line of round.lines) {
      for (let unit = 1; unit <= line.quantity; unit += 1) {
        units.push({
          key: `${line.orderItemId}:${unit}`,
          roundPublicId: round.publicId,
          orderItemId: line.orderItemId,
          roundSequence: round.roundSequence,
          chairLabel: round.chairLabel,
          name: line.name,
          unit,
          unitCount: line.quantity,
          unitAmountCentavos: Math.round(line.netLineTotalCentavos / line.quantity),
        });
      }
    }
  }
  return units;
}

/**
 * The seats a split by seat will make: the chairs that actually ordered, in the order their first round was
 * placed. It is the same set the server derives, so the sheet can name a share before the plan exists.
 */
export function seatLabels(tab: Pick<Tab, "rounds">): string[] {
  const seats: string[] = [];
  for (const round of liveRounds(tab)) {
    const label = round.chairLabel ?? "This table";
    if (!seats.includes(label)) seats.push(label);
  }
  return seats;
}

/** The assignment the server takes: whole units of one line, grouped by the share that pays for them. */
export function assignmentsFrom(units: readonly TabUnit[], shareOf: Readonly<Record<string, number>>): TabSplitAssignment[] {
  const grouped = new Map<string, TabSplitAssignment>();
  for (const unit of units) {
    const shareIndex = shareOf[unit.key];
    if (shareIndex === undefined) continue;
    const key = `${unit.orderItemId}:${shareIndex}`;
    const existing = grouped.get(key);
    if (existing) existing.quantity += 1;
    else grouped.set(key, { roundPublicId: unit.roundPublicId, orderItemId: unit.orderItemId, quantity: 1, shareIndex });
  }
  return [...grouped.values()];
}

/**
 * True when the assignment is one the server will accept: every unit belongs to exactly one share, and every
 * share pays for something. The sheet checks it before calling, because a refusal here is a sentence the diners
 * can act on and a refusal there is a round trip.
 */
export function assignmentComplete(units: readonly TabUnit[], shareOf: Readonly<Record<string, number>>, shareCount: number): boolean {
  if (units.length === 0) return false;
  if (units.some((unit) => shareOf[unit.key] === undefined)) return false;
  const used = new Set(units.map((unit) => shareOf[unit.key]));
  return Array.from({ length: shareCount }, (_, index) => index).every((index) => used.has(index));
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
