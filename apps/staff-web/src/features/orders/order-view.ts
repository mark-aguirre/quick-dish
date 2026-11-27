import type { components } from "@quickdish/api-client";
import type { KitchenConnection } from "../kitchen/useKitchenEvents";

type OrderSummary = components["schemas"]["StaffOrderSummary"];

export function sortOrdersNewestFirst(items: readonly OrderSummary[]): OrderSummary[] {
  return [...items].sort((left, right) => {
    const byCreatedAt = Date.parse(right.createdAt) - Date.parse(left.createdAt);
    return byCreatedAt || right.id.localeCompare(left.id);
  });
}

export function summarizeOrders(items: readonly OrderSummary[]) {
  return {
    shown: items.length,
    awaitingPayment: items.filter((order) => order.status === "AWAITING_PAYMENT").length,
    completed: items.filter((order) => order.status === "COMPLETED").length,
  };
}

export function validateDateRange(from: string, to: string): string | undefined {
  if (from && to && from > to) return "From date must be on or before To date.";
  return undefined;
}

export function orderRangeLabel(page: number, size: number, total: number, shown: number): string {
  if (total === 0 || shown === 0) return "0 orders shown";
  const start = page * size + 1;
  const end = start + shown - 1;
  return `${start}–${end} of ${total} orders`;
}

const CONNECTIONS: Record<KitchenConnection, { label: string; tone: "live" | "waiting" | "offline" }> = {
  connected: { label: "Live updates on", tone: "live" },
  reconnecting: { label: "Reconnecting", tone: "waiting" },
  connecting: { label: "Updates paused", tone: "waiting" },
  offline: { label: "Offline", tone: "offline" },
};

export function connectionPresentation(connection: KitchenConnection) {
  return CONNECTIONS[connection];
}
