"use client";

import { useEffect, useState } from "react";
import { kitchenEventSchema } from "./kitchen-schema";
import type { KitchenEventHint } from "./kitchen-schema";

export type KitchenConnection = "connecting" | "connected" | "reconnecting" | "offline";

export function useKitchenEvents(
  onSnapshot: () => void,
  onChanged: (event: KitchenEventHint) => void,
): KitchenConnection {
  const [state, setState] = useState<KitchenConnection>("connecting");

  useEffect(() => {
    if (typeof EventSource === "undefined") {
      const timer = window.setTimeout(() => setState("offline"), 0);
      return () => window.clearTimeout(timer);
    }

    const source = new EventSource("/api/kitchen/events");
    const snapshot = () => {
      setState("connected");
      onSnapshot();
    };
    const changed = (message: Event) => {
      try {
        const parsed = kitchenEventSchema.safeParse(JSON.parse((message as MessageEvent).data));
        if (parsed.success) onChanged(parsed.data);
      } catch {
        // A malformed hint is ignored; the next authoritative snapshot recovers.
      }
    };
    const offline = () => setState("offline");
    const online = () => setState("reconnecting");

    source.addEventListener("snapshot-required", snapshot);
    source.addEventListener("order-released", snapshot);
    source.addEventListener("order-amended", snapshot);
    source.addEventListener("order-status-changed", changed);
    source.onerror = () => setState(navigator.onLine ? "reconnecting" : "offline");
    window.addEventListener("offline", offline);
    window.addEventListener("online", online);

    const initialOfflineTimer = !navigator.onLine
      ? window.setTimeout(() => setState("offline"), 0)
      : undefined;

    return () => {
      if (initialOfflineTimer !== undefined) window.clearTimeout(initialOfflineTimer);
      source.close();
      window.removeEventListener("offline", offline);
      window.removeEventListener("online", online);
    };
  }, [onChanged, onSnapshot]);

  return state;
}
