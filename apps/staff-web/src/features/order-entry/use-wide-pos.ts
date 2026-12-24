"use client";

import { useSyncExternalStore } from "react";

/** The width at which the counter screen shows the receipt beside the menu instead of behind a bar. */
const WIDE_POS_QUERY = "(min-width: 900px)";

function matchWidePos(): MediaQueryList | undefined {
  return typeof window === "undefined" ? undefined : window.matchMedia?.(WIDE_POS_QUERY);
}

function subscribe(onChange: () => void): () => void {
  const query = matchWidePos();
  if (typeof query?.addEventListener !== "function") return () => {};
  query.addEventListener("change", onChange);
  return () => query.removeEventListener("change", onChange);
}

function isWide(): boolean {
  return matchWidePos()?.matches ?? false;
}

/**
 * True when there is room for the POS split: the receipt pinned on the left and the product workspace beside it.
 * False on the server, during hydration and wherever `matchMedia` is missing, so the narrow order bar and its
 * sheet are the fallback — which is what keeps exactly one cart mounted, rather than hiding one with CSS and
 * leaving its controls in the tab order.
 */
export function useWidePos(): boolean {
  return useSyncExternalStore(subscribe, isWide, () => false);
}
