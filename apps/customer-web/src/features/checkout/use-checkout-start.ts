"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import { isApprovedCheckoutUrl } from "../../lib/checkout-policy";
import type { CheckoutPolicy } from "../../lib/checkout-policy";
import { requestCheckout } from "./checkout-client";
import type { CheckoutFailure, StartedCheckout } from "./checkout-client";
import { fingerprintOfRequestItems } from "./checkout-request";
import type { CheckoutRequest } from "./checkout-request";
import { getSessionStorage, saveOrderRecord, savePendingClaimPointer } from "./checkout-storage";

export type StartPhase =
  | { kind: "idle" }
  | { kind: "starting" }
  | { kind: "awaiting-verification"; started: Extract<StartedCheckout, { state: "AWAITING_VERIFICATION" }> }
  /** Nothing is payable, so the order is already with the restaurant and no payment page was opened. */
  | { kind: "order-confirmed"; started: Extract<StartedCheckout, { state: "ORDER_CONFIRMED" }> }
  /** The server priced the order differently from what the diner saw; nothing happens until they confirm. */
  | { kind: "confirm-total"; started: Extract<StartedCheckout, { state: "READY_FOR_PAYMENT" }>; displayedCentavos: number }
  | { kind: "redirecting"; checkoutUrl: string }
  | { kind: "failed"; failure: CheckoutFailure; retryAfterSeconds?: number; pausedMessage?: string };

interface Options {
  scene: string;
  menuVersion: number;
  policy: CheckoutPolicy;
}

/**
 * Starts (or recovers) a hosted checkout and decides what the diner must do next. Only one request runs at a
 * time, so repeated taps cannot send a second one. The cart is never touched here: only the order status
 * decides when it is cleared.
 */
export function useCheckoutStart({ scene, menuVersion, policy }: Options) {
  const [phase, setPhase] = useState<StartPhase>({ kind: "idle" });
  const running = useRef(false);

  const start = useCallback(
    async (request: CheckoutRequest, displayedCentavos: number) => {
      if (running.current) return;
      running.current = true;
      setPhase({ kind: "starting" });
      try {
        const outcome = await requestCheckout(scene, request);
        if (!outcome.ok) {
          setPhase({
            kind: "failed",
            failure: outcome.failure,
            ...(outcome.retryAfterSeconds === undefined ? {} : { retryAfterSeconds: outcome.retryAfterSeconds }),
            ...(outcome.pausedMessage === undefined ? {} : { pausedMessage: outcome.pausedMessage }),
          });
          return;
        }
        const { started } = outcome;
        const storage = getSessionStorage();
        const storedRequest: CheckoutRequest = request.statutoryClaim
          ? { clientRequestId: request.clientRequestId, items: request.items }
          : request;
        if (storage) saveOrderRecord(storage, started.orderId, { scene, menuVersion, request: storedRequest });
        if (started.state === "AWAITING_VERIFICATION") {
          if (storage) savePendingClaimPointer(storage, { orderId: started.orderId, scene, menuVersion,
            cartFingerprint: fingerprintOfRequestItems(request.items) });
          setPhase({ kind: "awaiting-verification", started });
          return;
        }
        if (started.state === "ORDER_CONFIRMED") {
          setPhase({ kind: "order-confirmed", started });
          return;
        }
        if (!isApprovedCheckoutUrl(started.checkoutUrl, policy)) {
          setPhase({ kind: "failed", failure: "unsafe-url" });
          return;
        }
        setPhase(started.amountCentavos === displayedCentavos ? { kind: "redirecting", checkoutUrl: started.checkoutUrl } : { kind: "confirm-total", started, displayedCentavos });
      } finally {
        running.current = false;
      }
    },
    [scene, menuVersion, policy],
  );

  // Coming back from the hosted checkout with the browser's Back button can restore this page as it was left, so give the diner their Pay button again.
  useEffect(() => {
    function restore(event: PageTransitionEvent) {
      if (event.persisted) setPhase((current) => (current.kind === "redirecting" ? { kind: "idle" } : current));
    }
    window.addEventListener("pageshow", restore);
    return () => window.removeEventListener("pageshow", restore);
  }, []);

  /** The diner accepted the server's total. */
  const confirm = useCallback(() => {
    setPhase((current) => (current.kind === "confirm-total" ? { kind: "redirecting", checkoutUrl: current.started.checkoutUrl } : current));
  }, []);

  return { phase, start, confirm };
}
