"use client";

import { useCallback, useEffect, useMemo, useState } from "react";
import { ORDERING_PAUSED_TYPE, safePauseMessage } from "../../lib/ordering-paused";
import type { CartBundle, CartItem } from "../cart/cart-reducer";
import { buildQuoteRequest, promotionQuoteSchema } from "./promotion-schema";
import type { PromotionQuote, StatutoryClaimIntent } from "./promotion-schema";

export type QuoteState =
  /** Nothing to price yet. */
  | { kind: "idle" }
  | { kind: "loading" }
  | { kind: "ready"; quote: PromotionQuote }
  /**
   * `retryAfterSeconds` is the server's own wait, present only when it sent one with a refusal.
   * `message` is the restaurant's own note, present only when it paused ordering.
   */
  | { kind: "failed"; reason: QuoteFailureReason; retryAfterSeconds?: number; message?: string };

export type QuoteFailureReason = "stale-cart" | "rate-limited" | "ordering-paused" | "unavailable";

interface Options {
  scene: string;
  items: readonly CartItem[];
  /** The code the diner applied, already normalized, or null. */
  promoCode: string | null;
  /** The bundles the diner filled; the server prices each one from the revision it names. */
  bundles?: readonly CartBundle[];
  /**
   * The statutory claim type the diner says they hold, which makes the answer carry the comparison between
   * the two lawful options. Type only: no name and no ID number are ever sent to a quote, and no claim is
   * created. Null asks for the merchant price alone, exactly as before.
   */
  statutoryClaimIntent?: StatutoryClaimIntent | null;
}

/**
 * Keeps the server's price for the current cart. The browser sends ids, counts, notes, option ids and at
 * most one code; every amount in the answer is the server's. A quote holds no deal and creates no order, so
 * it is only what the diner is shown before paying: checkout prices and evaluates again.
 */
export function useCartQuote({ scene, items, promoCode, bundles = [], statutoryClaimIntent = null }: Options) {
  const [attempt, setAttempt] = useState(0);
  const [answer, setAnswer] = useState<{ request: string; state: QuoteState } | null>(null);
  const body = useMemo(
    () => (items.length === 0 && bundles.length === 0 ? null : JSON.stringify(buildQuoteRequest(items, promoCode, bundles, statutoryClaimIntent))),
    [items, promoCode, bundles, statutoryClaimIntent],
  );
  // One request is identified by the cart, the code, the claim intent, the table and the attempt, so an
  // answer that arrives after the diner changed any of them is not the current one and is never shown.
  const request = body === null ? "" : JSON.stringify([attempt, scene, body]);
  const state: QuoteState = body === null ? { kind: "idle" } : answer?.request === request ? answer.state : { kind: "loading" };

  useEffect(() => {
    if (body === null) return;
    const controller = new AbortController();
    void (async () => {
      const next = await requestQuote(scene, body, controller.signal);
      if (next !== null) setAnswer({ request, state: next });
    })();
    return () => controller.abort();
  }, [scene, body, request]);

  /** Asks again for the same cart, for the diner's Try again control. */
  const retry = useCallback(() => setAttempt((previous) => previous + 1), []);

  return { state, retry };
}

/** The quote for one request, or `null` when the request was replaced and its answer must be dropped. */
async function requestQuote(scene: string, body: string, signal: AbortSignal): Promise<QuoteState | null> {
  let response: Response;
  try {
    response = await fetch(`/api/quote/${encodeURIComponent(scene)}`, {
      method: "POST",
      headers: { "Content-Type": "application/json", Accept: "application/json" },
      body,
      cache: "no-store",
      credentials: "same-origin",
      signal,
    });
  } catch {
    return signal.aborted ? null : { kind: "failed", reason: "unavailable" };
  }
  if (response.status === 200) {
    try {
      const parsed = promotionQuoteSchema.safeParse(await response.json());
      if (parsed.success) return { kind: "ready", quote: parsed.data };
    } catch {
      /* the fixed failure below */
    }
    return { kind: "failed", reason: "unavailable" };
  }
  // A refused quote is the one failure the diner can clear by waiting, so it keeps its own reason and the
  // server's wait rather than reading as a generic pricing outage.
  if (response.status === 429) {
    const retryAfterSeconds = parseRetryAfter(response.headers.get("Retry-After"));
    return { kind: "failed", reason: "rate-limited", ...(retryAfterSeconds === undefined ? {} : { retryAfterSeconds }) };
  }
  // A paused restaurant prices nothing, and waiting is not what clears it, so the refusal keeps its own
  // reason and carries the restaurant's message instead of reading as a pricing outage.
  if (response.status === 423) {
    let message: string | null = null;
    try {
      const problem = (await response.json()) as { type?: unknown; detail?: unknown };
      if (problem.type !== ORDERING_PAUSED_TYPE) return { kind: "failed", reason: "unavailable" };
      message = safePauseMessage(typeof problem.detail === "string" ? problem.detail : null);
    } catch {
      return { kind: "failed", reason: "unavailable" };
    }
    return { kind: "failed", reason: "ordering-paused", ...(message === null ? {} : { message }) };
  }
  return { kind: "failed", reason: response.status === 409 ? "stale-cart" : "unavailable" };
}

/** Whole seconds from a `Retry-After` the route passed on, or nothing when it is absent or not a plain delay. */
function parseRetryAfter(value: string | null): number | undefined {
  if (value === null || !/^\d{1,5}$/.test(value)) return undefined;
  const seconds = Number(value);
  return seconds >= 1 ? seconds : undefined;
}
