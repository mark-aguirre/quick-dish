import { z } from "zod";
import type { CheckoutRequest } from "./checkout-request";

/** What the same-origin checkout route returns on success: no token, only what the browser needs. */
const startedSchema = z.object({
  orderId: z.string().regex(/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/),
  checkoutUrl: z.string().min(1).max(2048),
  amountCentavos: z.number().int().min(1).max(Number.MAX_SAFE_INTEGER),
  currency: z.literal("PHP"),
});

export type StartedCheckout = z.infer<typeof startedSchema>;

/** Why a checkout did not start, in terms the diner can act on. */
export type CheckoutFailure = "invalid" | "not-found" | "conflict" | "payment-unavailable" | "rate-limited" | "busy" | "unavailable" | "network" | "unsafe-url";

export type CheckoutOutcome = { ok: true; started: StartedCheckout } | { ok: false; failure: CheckoutFailure; retryAfterSeconds?: number };

const FAILURE_BY_STATUS: Readonly<Record<number, CheckoutFailure>> = {
  400: "invalid",
  404: "not-found",
  409: "conflict",
  422: "payment-unavailable",
  429: "rate-limited",
  503: "busy",
};

/** Asks the same-origin checkout route to start (or, with the same request id, recover) an order. */
export async function requestCheckout(scene: string, request: CheckoutRequest): Promise<CheckoutOutcome> {
  let response: Response;
  try {
    response = await fetch(`/api/checkout/${encodeURIComponent(scene)}`, {
      method: "POST",
      headers: { "Content-Type": "application/json", Accept: "application/json" },
      body: JSON.stringify(request),
      cache: "no-store",
      credentials: "same-origin",
    });
  } catch {
    return { ok: false, failure: "network" };
  }
  if (response.status === 200) {
    try {
      const parsed = startedSchema.safeParse(await response.json());
      if (parsed.success) return { ok: true, started: parsed.data };
    } catch {
      // Falls through to the unavailable answer below.
    }
    return { ok: false, failure: "unavailable" };
  }
  const retryAfterSeconds = parseRetryAfter(response.headers.get("Retry-After"));
  return { ok: false, failure: FAILURE_BY_STATUS[response.status] ?? "unavailable", ...(retryAfterSeconds === undefined ? {} : { retryAfterSeconds }) };
}

function parseRetryAfter(value: string | null): number | undefined {
  if (value === null || !/^\d{1,5}$/.test(value)) return undefined;
  const seconds = Number(value);
  return seconds >= 1 ? seconds : undefined;
}
