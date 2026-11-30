"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import { kitchenBoardSchema } from "../features/kitchen/kitchen-schema";
import { useKitchenEvents } from "../features/kitchen/useKitchenEvents";
import { adminRequest } from "../features/shared/admin-api";
import { discountClaimPageSchema, staffOrderPageSchema } from "../features/shared/admin-schemas";

export type NavigationCountId = "orders" | "discounts" | "kitchen";
export type NavigationCounts = Partial<Record<NavigationCountId, number>>;

const REFRESH_INTERVAL_MS = 15_000;

export function useNavigationCounts(visibleIds: ReadonlySet<string>): NavigationCounts {
  const [counts, setCounts] = useState<NavigationCounts>({});
  const requestVersion = useRef(0);
  const needsOrders = visibleIds.has("orders");
  const needsDiscounts = visibleIds.has("discounts");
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
    if (needsDiscounts) {
      requests.push(
        adminRequest("/api/discount-claims/list?status=PENDING&page=0&size=1", discountClaimPageSchema)
          .then((page) => ["discounts", page.totalElements]),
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
  }, [needsDiscounts, needsKitchen, needsOrders]);

  useEffect(() => {
    const timer = window.setTimeout(() => void refresh(), 0);
    const interval = window.setInterval(() => void refresh(), REFRESH_INTERVAL_MS);
    return () => { window.clearTimeout(timer); window.clearInterval(interval); };
  }, [refresh]);

  const refreshFromSnapshot = useCallback(() => { void refresh(); }, [refresh]);
  const refreshFromChange = useCallback(() => { void refresh(); }, [refresh]);
  useKitchenEvents(refreshFromSnapshot, refreshFromChange);

  return counts;
}
