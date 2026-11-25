"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import { fetchOrderStatus } from "./order-client";
import { isFinalStatus, pollDelay } from "./order-model";
import type { PublicOrder } from "./order-schema";

export type OrderState =
  | { kind: "loading" }
  /** `refreshFailed` is true when the latest check failed and `order` is the last known answer. */
  | { kind: "ready"; order: PublicOrder; refreshFailed: boolean }
  | { kind: "not-found" }
  /** The first check failed, so there is nothing to show yet. */
  | { kind: "error" };

/**
 * Follows one order. It checks right away, then every 5 seconds while the page is visible (every 15 seconds
 * after the first 2 minutes), checks again the moment the page becomes visible, and stops at a final status
 * or when the order cannot be read. Coming back to the page restarts the fast 5-second window. Its timer, its listener and any request in flight end with the page.
 */
export function useOrderStatus(orderId: string): { state: OrderState; refresh: () => void } {
  const [state, setState] = useState<OrderState>({ kind: "loading" });
  const refreshRef = useRef<() => void>(() => undefined);

  useEffect(() => {
    // The fast window starts when the page is first shown and again each time it comes back to the front.
    let windowStart = Date.now();
    let timer: ReturnType<typeof setTimeout> | undefined;
    let controller: AbortController | undefined;
    let running = false;
    let stopped = false;

    const isVisible = () => document.visibilityState !== "hidden";
    const clearTimer = () => {
      if (timer !== undefined) clearTimeout(timer);
      timer = undefined;
    };
    const schedule = () => {
      clearTimer();
      if (stopped || !isVisible()) return;
      timer = setTimeout(() => {
        timer = undefined;
        void check();
      }, pollDelay(Date.now() - windowStart));
    };

    async function check() {
      if (running || stopped) return;
      running = true;
      clearTimer();
      controller = new AbortController();
      try {
        const result = await fetchOrderStatus(orderId, controller.signal);
        if (stopped) return;
        if (result.kind === "order") {
          setState({ kind: "ready", order: result.order, refreshFailed: false });
          if (isFinalStatus(result.order.status)) stopped = true;
        } else if (result.kind === "not-found") {
          setState({ kind: "not-found" });
          stopped = true;
        } else {
          setState((current) => (current.kind === "ready" ? { ...current, refreshFailed: true } : { kind: "error" }));
        }
      } catch {
        // The request was aborted because the page went away.
        return;
      } finally {
        running = false;
      }
      schedule();
    }

    const onVisibility = () => {
      if (stopped) return;
      if (!isVisible()) {
        clearTimer();
        return;
      }
      windowStart = Date.now();
      if (!running) void check();
    };

    refreshRef.current = () => {
      if (!running) void check();
    };
    document.addEventListener("visibilitychange", onVisibility);
    void check();

    return () => {
      stopped = true;
      clearTimer();
      controller?.abort();
      document.removeEventListener("visibilitychange", onVisibility);
      refreshRef.current = () => undefined;
    };
  }, [orderId]);

  const refresh = useCallback(() => refreshRef.current(), []);
  return { state, refresh };
}
