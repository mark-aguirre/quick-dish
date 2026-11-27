import type { KitchenOrder } from "./kitchen-schema";

export type KitchenStage = "new" | "preparing" | "ready";
export type FulfillmentFilter = "all" | "dine-in" | "takeaway";

export function stageFor(order: KitchenOrder): KitchenStage {
  if (order.status === "NEW") return "new";
  if (order.status === "READY") return "ready";
  return "preparing";
}

export function isTakeaway(order: KitchenOrder): boolean {
  return /take[ -]?away|pickup|pick-up/i.test(order.tableNumber);
}

export function fulfillmentLabel(order: KitchenOrder): string {
  return isTakeaway(order) ? "Takeaway" : "Dine-in";
}

export function matchesKitchenOrder(
  order: KitchenOrder,
  query: string,
  fulfillment: FulfillmentFilter,
): boolean {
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
  const ready = order.status === "READY";
  const minutes = elapsedMinutes(ready ? order.statusChangedAt : order.releasedAt, now);
  if (minutes === null) return ready ? "Ready time unavailable" : "Received time unavailable";
  const value = minutes < 1 ? "just now" : `${minutes} min ago`;
  return ready ? `Ready ${value}` : value;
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
