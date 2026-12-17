"use client";

import { useCallback, useRef, useState } from "react";
import type { CheckoutRequest } from "../checkout/checkout-request";
import { joinTab, sendRound, tabFailureMessage } from "./tab-client";

export type RoundPhase =
  | { kind: "idle" }
  | { kind: "sending" }
  /** The kitchen has the round. The tab it joined is where the table now watches and settles the bill. */
  | { kind: "sent"; tabId: string }
  | { kind: "failed"; message: string };

/**
 * Sends one round of a tab-mode restaurant to the kitchen: it opens or joins the table's tab, then places the
 * round on it. Both calls are safe to repeat, and only one run happens at a time, so a double-tapped button
 * cannot order twice. Nothing is paid here.
 */
export function useRoundSend(scene: string) {
  const [phase, setPhase] = useState<RoundPhase>({ kind: "idle" });
  const running = useRef(false);

  const send = useCallback(async (order: CheckoutRequest) => {
    if (running.current) return;
    running.current = true;
    setPhase({ kind: "sending" });
    try {
      const joined = await joinTab(scene);
      if (!joined.ok) {
        setPhase({ kind: "failed", message: tabFailureMessage(joined) });
        return;
      }
      const tabId = joined.tab.publicId.toLowerCase();
      const placed = await sendRound(scene, tabId, order);
      setPhase(placed.ok ? { kind: "sent", tabId } : { kind: "failed", message: tabFailureMessage(placed) });
    } finally {
      running.current = false;
    }
  }, [scene]);

  return { phase, send };
}
