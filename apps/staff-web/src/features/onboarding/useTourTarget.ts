"use client";

import { useCallback, useSyncExternalStore } from "react";

/** How often the selector is re-checked while a step is open. */
const POLL_MS = 150;

/**
 * The element a step points at, or `null` when the selector matches nothing. The lookup repeats while the
 * step is open, so a page that is still rendering, a client-side navigation or a sidebar that was collapsed
 * and shown again all resolve on their own without restarting the tour. `querySelector` returns the same
 * node on every call, so an unchanged target never re-renders the popover.
 */
export function useTourTarget(selector: string | undefined): HTMLElement | null {
  const subscribe = useCallback(
    (onStoreChange: () => void) => {
      if (!selector) return () => undefined;
      const timer = window.setInterval(onStoreChange, POLL_MS);
      return () => window.clearInterval(timer);
    },
    [selector],
  );
  const snapshot = useCallback(() => (selector ? document.querySelector<HTMLElement>(selector) : null), [selector]);
  return useSyncExternalStore(subscribe, snapshot, () => null);
}
