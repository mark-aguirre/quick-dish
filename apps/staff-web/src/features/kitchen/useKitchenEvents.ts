"use client";

import { useEffect, useState } from "react";
import { kitchenEventSchema } from "./kitchen-schema";
import type { KitchenEventHint } from "./kitchen-schema";

export type KitchenConnection = "connecting" | "connected" | "reconnecting";

export function useKitchenEvents(
  onSnapshot: () => void,
  onChanged: (event: KitchenEventHint) => void,
): KitchenConnection {
  const [state, setState] = useState<KitchenConnection>("connecting");

  useEffect(() => {
    if (typeof EventSource === "undefined") return;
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
        // A malformed hint is ignored; the next snapshot recovers.
      }
    };
    source.addEventListener("snapshot-required", snapshot);
    source.addEventListener("order-released", snapshot);
    source.addEventListener("order-status-changed", changed);
    source.onerror = () => setState("reconnecting");
    return () => source.close();
  }, [onChanged, onSnapshot]);

  return state;
}
