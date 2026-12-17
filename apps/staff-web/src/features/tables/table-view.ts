import type { components } from "@quickdish/api-client";

type Table = components["schemas"]["Table"];
export type Chair = components["schemas"]["Chair"];
type StaffOrderSummary = components["schemas"]["StaffOrderPage"]["items"][number];

export type TableStatusId = "available" | "occupied" | "reserved" | "offline";
export type TableFilterId = "all" | TableStatusId;

export interface TableStatusDesign {
  id: TableStatusId;
  label: string;
  filterLabel: string;
  note: string;
  emptyTitle: string;
  emptyNote: string;
}

export const TABLE_STATUSES: Readonly<Record<TableStatusId, TableStatusDesign>> = {
  available: { id: "available", label: "Available", filterLabel: "Available", note: "Free for the next guests.", emptyTitle: "No table is free right now", emptyNote: "Every table is in use. Check occupied tables to see which frees up first." },
  occupied: { id: "occupied", label: "Occupied", filterLabel: "Occupied", note: "Guests are ordering at this table.", emptyTitle: "No table is occupied", emptyNote: "No table has an open order at the moment." },
  reserved: { id: "reserved", label: "Reserved", filterLabel: "Reserved", note: "Held for a booking.", emptyTitle: "No table is reserved", emptyNote: "Reservations are not connected yet, so no table is held for a booking." },
  offline: { id: "offline", label: "Out of service", filterLabel: "Out of service", note: "Its chair QR codes do not open the menu.", emptyTitle: "No table is out of service", emptyNote: "Every table can take orders." },
};

// Reservations are not connected in V1, so the console offers no "reserved" filter. The reserved status,
// summary field and facts branch stay as latent scaffolding for when reservations arrive.
export const BASE_TABLE_FILTERS: readonly TableFilterId[] = ["all", "available", "occupied"];

export interface TableView {
  id: string;
  label: string;
  chairs: Chair[];
  chairCount: number;
  enabledChairCount: number;
  status: TableStatusId;
  active: boolean;
  tokenIssuedAt: string;
}

const SEATED_ORDER_STATUSES: ReadonlySet<string> = new Set<StaffOrderSummary["status"]>(["NEW", "ACCEPTED", "PREPARING", "READY"]);

export function labelKey(label: string): string {
  return label.trim().toLocaleLowerCase();
}

export function occupiedLabelsOf(orders: readonly { tableNumber: string; status: string }[]): ReadonlySet<string> {
  const labels = new Set<string>();
  for (const order of orders) if (SEATED_ORDER_STATUSES.has(order.status)) labels.add(labelKey(order.tableNumber));
  return labels;
}

export function byTableLabel(left: TableView, right: TableView): number {
  return left.label.localeCompare(right.label, undefined, { numeric: true, sensitivity: "base" });
}

export interface TableFacts {
  occupied?: ReadonlySet<string>;
  reserved?: ReadonlySet<string>;
}

export function toTableViews(tables: readonly Table[], facts: TableFacts = {}): TableView[] {
  return tables.map((table) => {
    const key = labelKey(table.label);
    const status: TableStatusId = !table.active ? "offline" : facts.occupied?.has(key) ? "occupied" : facts.reserved?.has(key) ? "reserved" : "available";
    return {
      id: table.id,
      label: table.label,
      chairs: [...table.chairs].sort((a, b) => a.displayOrder - b.displayOrder),
      chairCount: table.chairCount,
      enabledChairCount: table.enabledChairCount,
      status,
      active: table.active,
      tokenIssuedAt: table.tokenIssuedAt,
    };
  }).sort(byTableLabel);
}

export interface TableSummary { total: number; available: number; occupied: number; reserved: number; offline: number }

export function summarizeTables(views: readonly TableView[]): TableSummary {
  const summary: TableSummary = { total: views.length, available: 0, occupied: 0, reserved: 0, offline: 0 };
  for (const view of views) summary[view.status] += 1;
  return summary;
}

export function filtersFor(views: readonly TableView[]): TableFilterId[] {
  const filters = [...BASE_TABLE_FILTERS];
  if (views.some((view) => view.status === "offline")) filters.push("offline");
  return filters;
}

export function filterChipLabel(filter: TableFilterId): string {
  return filter === "all" ? "All tables" : TABLE_STATUSES[filter].filterLabel;
}

export function filterTables(views: readonly TableView[], query: string, filter: TableFilterId): TableView[] {
  const needle = query.trim().toLocaleLowerCase();
  return views.filter((view) => (filter === "all" || view.status === filter) && (!needle || view.label.toLocaleLowerCase().includes(needle)));
}

export function chairCountLabel(count: number): string {
  return `${count} ${count === 1 ? "chair" : "chairs"}`;
}

export function chairSummary(view: Pick<TableView, "chairCount" | "enabledChairCount">): string {
  return `${chairCountLabel(view.chairCount)} · ${view.enabledChairCount} enabled`;
}

export function tableCountLabel(count: number): string {
  return `${count} ${count === 1 ? "table" : "tables"}`;
}

function slug(value: string): string {
  return value.toLocaleLowerCase().normalize("NFKD").replace(/[^a-z0-9]+/g, "-").replace(/^-|-$/g, "").slice(0, 48);
}

export function qrFileBase(tableLabel: string, chairLabel?: string): string {
  return `quickdish-${slug(tableLabel) || "table"}${chairLabel ? `-${slug(chairLabel) || "chair"}` : ""}-qr`;
}

export function selectionAnnouncement(view: TableView): string {
  return `${view.label} selected. ${chairSummary(view)}. ${TABLE_STATUSES[view.status].label}. Manage its chairs and ordering QR codes.`;
}

export function chairSelectionAnnouncement(table: TableView, chair: Chair): string {
  return `${table.label}, ${chair.label} selected. Ordering ${chair.orderingEnabled ? "enabled" : "disabled"}. Its QR code is shown.`;
}
