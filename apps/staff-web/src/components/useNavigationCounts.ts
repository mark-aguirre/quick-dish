"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import { kitchenBoardSchema } from "../features/kitchen/kitchen-schema";
import { useKitchenEvents } from "../features/kitchen/useKitchenEvents";
import { adminRequest } from "../features/shared/admin-api";
import { staffOrderPageSchema } from "../features/shared/admin-schemas";

export type NavigationCountId = "orders" | "kitchen";
export type NavigationCounts = Partial<Record<NavigationCountId, number>>;

export function useNavigationCounts(visibleIds: ReadonlySet<string>): NavigationCounts {
  const [counts, setCounts] = useState<NavigationCounts>({});
  const requestVersion = useRef(0);
  const needsOrders = visibleIds.has("orders");
  const needsKitchen = visibleIds.has("kitchen");

  const refresh = useCallback(async () => {
    const version = ++requestVersion.current;
    const requests: Promise<[NavigationCountId, number]>[] = [];

    if (needsOrders) {
      requests.push(
        adminRequest("/api/orders/list?page=0&size=1&status=NEW", staffOrderPageSchema)
          .then((page) => ["orders", page.totalElements]),
      );
    }
    if (needsKitchen) {
      requests.push(
        adminRequest("/api/kitchen/orders", kitchenBoardSchema)
          .then((board) => ["kitchen", board.orders.length]),
      );
    }

    const settled = await Promise.allSettled(requests);
    if (requestVersion.current !== version) return;

    const next: NavigationCounts = {};
    for (const result of settled) {
      if (result.status === "fulfilled") next[result.value[0]] = result.value[1];
    }
    setCounts((current) => ({ ...current, ...next }));
  }, [needsKitchen, needsOrders]);

  useEffect(() => {
    const timer = window.setTimeout(() => void refresh(), 0);
    return () => window.clearTimeout(timer);
  }, [refresh]);

  const refreshFromSnapshot = useCallback(() => { void refresh(); }, [refresh]);
  const refreshFromChange = useCallback(() => { void refresh(); }, [refresh]);
  useKitchenEvents(refreshFromSnapshot, refreshFromChange);

  return counts;
}
