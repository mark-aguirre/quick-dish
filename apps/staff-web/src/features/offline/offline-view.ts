import type { components } from "@quickdish/api-client";

export type CatalogSnapshot = components["schemas"]["CatalogSnapshot"];
export type OfflineCommandKind = components["schemas"]["OfflineCommandKind"];
export type OfflineCommandState = components["schemas"]["OfflineCommandState"];
export type OfflineConflictCode = components["schemas"]["OfflineConflictCode"];
export type OfflineSyncResult = components["schemas"]["OfflineSyncResult"];
export type OfflineConflict = components["schemas"]["OfflineConflict"];

/**
 * The only four acts a terminal may perform while it cannot reach the API, all of them cash. The list is the
 * database's own CHECK and the contract's own enum: a card or e-wallet payment is not merely hidden by a screen,
 * it cannot be queued at all, because whether a provider payment succeeded is the provider's answer and the
 * provider cannot be reached without a network.
 */
export const OFFLINE_COMMAND_KINDS: readonly OfflineCommandKind[] = [
  "COLLECT_ORDER_CASH",
  "COLLECT_SHARE_CASH",
  "RECORD_DRAWER_MOVEMENT",
  "HOLD_CART",
];

/** What each queued act is called on a screen a cashier or a manager reads. */
export const OFFLINE_COMMAND_LABELS: Readonly<Record<OfflineCommandKind, string>> = {
  COLLECT_ORDER_CASH: "Cash for an order",
  COLLECT_SHARE_CASH: "Cash for a share",
  RECORD_DRAWER_MOVEMENT: "Drawer movement",
  HOLD_CART: "Held cart",
};

/**
 * What the counter may still do while the network is down, in the words the banner states them. Everything absent
 * from this list is refused until the terminal is back: an online payment above all, because QuickDish never
 * claims a provider payment arrived without the provider saying so.
 */
export const OFFLINE_AVAILABLE_ACTIONS: readonly string[] = [
  "Take cash for an order already on this terminal",
  "Take cash for a share of a tab",
  "Record money moved into or out of the drawer",
  "Hold a cart for later",
];

/** What is refused while the network is down, and the reason each one is. */
export const OFFLINE_REFUSED_ACTIONS: readonly string[] = [
  "Card and e-wallet payments, because only the provider can say a payment arrived",
  "Closing the shift and taking the Z-read, until everything queued has synced",
];

/** One sentence per conflict code, which is what the review screen shows instead of a backend message. */
export const OFFLINE_CONFLICT_SENTENCES: Readonly<Record<OfflineConflictCode, string>> = {
  STOCK_UNAVAILABLE: "The item is no longer available, so the sale could not be recorded.",
  PROMOTION_LAPSED: "The promotion it was priced with has ended or run out.",
  CLAIM_NEEDS_VERIFICATION: "The Senior Citizen or PWD claim still needs verification.",
  RECEIPT_ALREADY_ISSUED: "A receipt for this bill was already issued.",
  SHIFT_CLOSED_ELSEWHERE: "The drawer was counted and closed on another terminal.",
  SNAPSHOT_UNKNOWN: "This terminal's stored menu was not issued by this restaurant.",
  SNAPSHOT_RETIRED: "This terminal's stored menu is out of date.",
  SUBJECT_ALREADY_SETTLED: "The bill had already been paid.",
};

/**
 * What the counter is told when it tries to price a sale with no network. The server prices every sale against
 * the live catalog, so an offline terminal cannot be told what the customer owes; holding the cart keeps the
 * keystrokes and charges nobody.
 */
export const OFFLINE_SALE_REFUSAL =
  "This terminal is offline, so a new sale can't be priced. Hold the cart and place it once the network is back.";

/**
 * What a terminal is told when it has nothing to queue an act against: no drawer, because no shift has been
 * opened on it, or no stored catalog, because it has never loaded one. An act that named neither could never be
 * replayed, so it is refused rather than written.
 */
export const OFFLINE_QUEUE_UNAVAILABLE =
  "This terminal can't work offline yet. Open a shift and load the menu while the network is up.";

/** What a cashier is told when an online payment is reached for while the terminal cannot reach the provider. */
export const OFFLINE_PAYMENT_REFUSAL =
  "Card and e-wallet payments need the network, because only the provider can confirm one. Take cash, or wait until the terminal is back.";

/** What the cash dialog says once a tender has been queued rather than taken by the server. */
export const OFFLINE_TENDER_QUEUED =
  "Cash recorded on this terminal. It syncs when the network returns, and the receipt is issued then.";

/** The sentence for one conflict code, or a safe fallback for a code this console does not know yet. */
export function conflictSentence(code: OfflineConflictCode): string {
  return OFFLINE_CONFLICT_SENTENCES[code] ?? "The server could not apply this act.";
}

/** How the shell states what is still waiting, which is also the figure that holds the day close. */
export function unsyncedSentence(count: number): string {
  if (count === 0) return "Everything taken offline has synced.";
  if (count === 1) return "1 act taken offline is waiting to sync.";
  return `${count} acts taken offline are waiting to sync.`;
}
