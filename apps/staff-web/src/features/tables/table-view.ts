import type { components } from "@quickdish/api-client";

type Table = components["schemas"]["Table"];
type StaffOrderSummary = components["schemas"]["StaffOrderPage"]["items"][number];

/** The states a table can be in on the Tables & QR screen. */
export type TableStatusId = "available" | "occupied" | "reserved" | "offline";
export type TableFilterId = "all" | TableStatusId;

export interface TableStatusDesign {
  id: TableStatusId;
  /** Wording on the card, the badge and the summary chip. Always rendered as text, never colour alone. */
  label: string;
  /** Wording on the filter chip. */
  filterLabel: string;
  /** Short sentence for live announcements and icon-only controls. */
  note: string;
  /** Heading when a filter matches no table. */
  emptyTitle: string;
  /** Sentence under that heading. */
  emptyNote: string;
}

export const TABLE_STATUSES: Readonly<Record<TableStatusId, TableStatusDesign>> = {
  available: {
    id: "available",
    label: "Available",
    filterLabel: "Available",
    note: "Free for the next guests.",
    emptyTitle: "No table is free right now",
    emptyNote: "Every table is in use. Check the occupied tables to see which one frees up first.",
  },
  occupied: {
    id: "occupied",
    label: "Occupied",
    filterLabel: "Occupied",
    note: "Guests are ordering at this table.",
    emptyTitle: "No table is occupied",
    emptyNote: "No table has an open order at the moment.",
  },
  reserved: {
    id: "reserved",
    label: "Reserved",
    filterLabel: "Reserved",
    note: "Held for a booking.",
    emptyTitle: "No table is reserved",
    emptyNote: "Reservations are not connected yet, so no table is held for a booking.",
  },
  offline: {
    id: "offline",
    label: "Out of service",
    filterLabel: "Out of service",
    note: "Its QR code does not open the menu.",
    emptyTitle: "No table is out of service",
    emptyNote: "Every table can take orders.",
  },
};

/** Filter order on screen. `offline` is appended only while a table is actually out of service. */
export const BASE_TABLE_FILTERS: readonly TableFilterId[] = ["all", "available", "occupied", "reserved"];

/** One table as this screen shows it. */
export interface TableView {
  id: string;
  label: string;
  /**
   * Seating capacity, or `null` when it is unknown. The staff API does not carry a seat count yet, so the
   * live screen leaves it out instead of guessing; the card and QR panel render it as soon as it arrives.
   */
  seats: number | null;
  status: TableStatusId;
  active: boolean;
  tokenIssuedAt: string;
}

/** Order states that mean guests are sitting at the table right now. */
const SEATED_ORDER_STATUSES: ReadonlySet<string> = new Set<StaffOrderSummary["status"]>([
  "NEW",
  "ACCEPTED",
  "PREPARING",
  "READY",
]);

/** Table labels are compared the way the backend compares them: trimmed and case-insensitive. */
export function labelKey(label: string): string {
  return label.trim().toLocaleLowerCase();
}

/** The labels of tables with an open order, from the kitchen board or the staff order list. */
export function occupiedLabelsOf(orders: readonly { tableNumber: string; status: string }[]): ReadonlySet<string> {
  const labels = new Set<string>();
  for (const order of orders) {
    if (SEATED_ORDER_STATUSES.has(order.status)) labels.add(labelKey(order.tableNumber));
  }
  return labels;
}

/** "Table 2" sorts before "Table 10": digits inside a label compare as numbers. */
export function byTableLabel(left: TableView, right: TableView): number {
  return left.label.localeCompare(right.label, undefined, { numeric: true, sensitivity: "base" });
}

export interface TableFacts {
  /** Labels of tables with an open order. */
  occupied?: ReadonlySet<string>;
  /** Labels of tables held for a booking. Empty until a reservation workflow exists. */
  reserved?: ReadonlySet<string>;
  /** Seat counts by label, for as long as the staff API does not carry them. */
  seats?: ReadonlyMap<string, number>;
}

/**
 * Turns the API's tables into what the screen shows. Status is derived, never toggled by hand here: an
 * inactive table is out of service, a table with an open order is occupied, a booked table is reserved,
 * and anything else is available.
 */
export function toTableViews(tables: readonly Table[], facts: TableFacts = {}): TableView[] {
  const views = tables.map((table) => {
    const key = labelKey(table.label);
    const status: TableStatusId = !table.active
      ? "offline"
      : facts.occupied?.has(key)
        ? "occupied"
        : facts.reserved?.has(key)
          ? "reserved"
          : "available";
    return {
      id: table.id,
      label: table.label,
      seats: facts.seats?.get(key) ?? null,
      status,
      active: table.active,
      tokenIssuedAt: table.tokenIssuedAt,
    };
  });
  return views.sort(byTableLabel);
}

export interface TableSummary {
  total: number;
  available: number;
  occupied: number;
  reserved: number;
  offline: number;
}

export function summarizeTables(views: readonly TableView[]): TableSummary {
  const summary: TableSummary = { total: views.length, available: 0, occupied: 0, reserved: 0, offline: 0 };
  for (const view of views) summary[view.status] += 1;
  return summary;
}

/** The filter chips to show: the four core states, plus out of service while one exists. */
export function filtersFor(views: readonly TableView[]): TableFilterId[] {
  const filters = [...BASE_TABLE_FILTERS];
  if (views.some((view) => view.status === "offline")) filters.push("offline");
  return filters;
}

export function filterChipLabel(filter: TableFilterId): string {
  return filter === "all" ? "All tables" : TABLE_STATUSES[filter].filterLabel;
}

/** Search matches the table name; the filter narrows by status. The two combine. */
export function filterTables(views: readonly TableView[], query: string, filter: TableFilterId): TableView[] {
  const needle = query.trim().toLocaleLowerCase();
  return views.filter((view) => {
    const matchesStatus = filter === "all" || view.status === filter;
    const matchesQuery = !needle || view.label.toLocaleLowerCase().includes(needle);
    return matchesStatus && matchesQuery;
  });
}

export function seatsLabel(seats: number | null): string | null {
  if (seats === null) return null;
  return `${seats} ${seats === 1 ? "seat" : "seats"}`;
}

export function tableCountLabel(count: number): string {
  return `${count} ${count === 1 ? "table" : "tables"}`;
}

/** A file name staff can recognise in a downloads folder: `quickdish-table-02-qr`. */
export function qrFileBase(label: string): string {
  const slug = label
    .toLocaleLowerCase()
    .normalize("NFKD")
    .replace(/[^a-z0-9]+/g, "-")
    .replace(/^-|-$/g, "")
    .slice(0, 60);
  return `quickdish-${slug || "table"}-qr`;
}

/** What assistive technology hears when a table becomes the selected one. */
export function selectionAnnouncement(view: TableView): string {
  const seats = seatsLabel(view.seats);
  return [`${view.label} selected.`, seats, TABLE_STATUSES[view.status].label, "Its QR code is shown."]
    .filter(Boolean)
    .join(" ");
}
