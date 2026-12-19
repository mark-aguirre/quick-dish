import { ALL_STATIONS, DEFAULT_STATION, type StationFilter } from "./kitchen-prefs";
import type { KitchenOrder } from "./kitchen-schema";

export type KitchenStage = "new" | "preparing";
export type FulfillmentFilter = "all" | "dine-in" | "takeaway";

export function stageFor(order: KitchenOrder): KitchenStage {
  return order.status === "NEW" ? "new" : "preparing";
}

/**
 * Whether this food is carried out. The order's own channel says so now that a counter sale records one; the
 * table-label reading stays beneath it for the restaurants that named a table after the counter before the
 * channel existed, and for a board read from a server that has not shipped the field yet.
 */
export function isTakeaway(order: Pick<KitchenOrder, "channel" | "tableNumber">): boolean {
  if (order.channel === "TAKEOUT") return true;
  return /take[ -]?away|pickup|pick-up/i.test(order.tableNumber);
}

export function fulfillmentLabel(order: KitchenOrder): string {
  return isTakeaway(order) ? "Takeaway" : "Dine-in";
}

/**
 * Whether any line of this order is made at the selected station. `all` matches everything, `default` matches
 * a line with no station of its own, and a station id matches that station. An order with lines for two
 * stations therefore stays visible on both boards, which is what the cooks need.
 */
export function servesStation(order: KitchenOrder, stationId: StationFilter): boolean {
  if (stationId === ALL_STATIONS) return true;
  if (stationId === DEFAULT_STATION) return order.items.some((item) => item.stationId === null);
  return order.items.some((item) => item.stationId === stationId);
}

export function matchesKitchenOrder(
  order: KitchenOrder,
  query: string,
  fulfillment: FulfillmentFilter,
  stationId: StationFilter = ALL_STATIONS,
): boolean {
  if (!servesStation(order, stationId)) return false;
  if (fulfillment === "takeaway" && !isTakeaway(order)) return false;
  if (fulfillment === "dine-in" && isTakeaway(order)) return false;

  const normalized = query.trim().toLocaleLowerCase();
  if (!normalized) return true;
  const searchText = [
    order.orderNumber,
    order.tableNumber,
    fulfillmentLabel(order),
    ...order.items.map((item) => item.name),
  ].join(" ").toLocaleLowerCase();
  return searchText.includes(normalized);
}

function elapsedMinutes(iso: string | null, now: number): number | null {
  if (!iso) return null;
  const timestamp = Date.parse(iso);
  if (!Number.isFinite(timestamp)) return null;
  return Math.max(0, Math.floor((now - timestamp) / 60_000));
}

export function orderRelativeTime(order: KitchenOrder, now: number): string {
  const minutes = elapsedMinutes(order.releasedAt, now);
  if (minutes === null) return "Received time unavailable";
  return minutes < 1 ? "just now" : `${minutes} min ago`;
}

export function lastUpdatedLabel(lastUpdatedAt: number | null, now: number): string {
  if (lastUpdatedAt === null) return "Not synced yet";
  const minutes = Math.max(0, Math.floor((now - lastUpdatedAt) / 60_000));
  if (minutes < 1) return "Updated just now";
  if (minutes === 1) return "Updated 1 min ago";
  if (minutes < 60) return `Updated ${minutes} min ago`;
  return `Last updated at ${new Intl.DateTimeFormat("en-PH", {
    hour: "numeric",
    minute: "2-digit",
  }).format(lastUpdatedAt)}`;
}
