import { clientAddressFromForwardedFor } from "@quickdish/api-client";
import { checkoutRequestSchema } from "../../../../features/checkout/checkout-request";
import { isApprovedCheckoutUrl, readCheckoutPolicy } from "../../../../lib/checkout-policy";
import { DEFAULT_ORDERING_PAUSED_MESSAGE, ORDERING_PAUSED_CODE } from "../../../../lib/ordering-paused";
import { sceneSchema, startCheckout } from "../../../../lib/customer-api";
import type { StartCheckoutResult } from "../../../../lib/customer-api";
import { problemResponse, retryAfterHeader } from "../../../../lib/problem";

export const dynamic = "force-dynamic";

/** A 50-line order with 500-character notes and 100 modifiers per line stays far below this. */
const MAX_BODY_CHARACTERS = 64_000;
/** The order token cookie lives for one day, as long as the order is worth watching. */
const ORDER_COOKIE_MAX_AGE_SECONDS = 86_400;

interface RouteContext {
  params: Promise<{ scene: string }>;
}

/**
 * Starts a checkout for the browser. It validates the body, calls only the generated checkout operation,
 * keeps the order token in an HttpOnly cookie named after the order, and answers with the order id, the
 * approved hosted-checkout URL, the server's amount and the currency. The token is never put in the body,
 * a header other than Set-Cookie, a log line or an error.
 */
export async function POST(request: Request, context: RouteContext): Promise<Response> {
  const { scene } = await context.params;
  const requestId = request.headers.get("x-request-id") ?? undefined;
  if (!sceneSchema.safeParse(scene).success) return problemResponse(404, "scene-not-found", "This table link is not valid.", requestId);
  const site = request.headers.get("sec-fetch-site");
  if (site !== null && site !== "same-origin") return problemResponse(403, "cross-site-request", "This request is not allowed.", requestId);
  if (!/^application\/json\b/i.test(request.headers.get("content-type") ?? "")) return problemResponse(415, "unsupported-media-type", "Send the order as JSON.", requestId);
  const body = await readBody(request);
  const parsed = checkoutRequestSchema.safeParse(body);
  if (!parsed.success) return problemResponse(400, "invalid-request", "The order could not be read.", requestId);
  const clientIp = clientAddressFromForwardedFor(request.headers.get("x-forwarded-for"));
  const result = await startCheckout(scene, parsed.data, { requestId, clientIp, signal: request.signal });
  return respond(result, requestId);
}

async function readBody(request: Request): Promise<unknown> {
  try {
    const text = await request.text();
    if (text.length > MAX_BODY_CHARACTERS) return undefined;
    return JSON.parse(text) as unknown;
  } catch {
    return undefined;
  }
}

function respond(result: StartCheckoutResult, requestId: string | undefined): Response {
  switch (result.kind) {
    case "started":
      return started(result, requestId);
    // The refused discount preference keeps the 422 the API answered, under its own code: no order was
    // created and the same request will be refused again, so the browser must not read it as a payment
    // that might work in a moment.
    case "discount-choice-refused":
      return problemResponse(422, "discount-choice-refused", "Today's deal cannot be kept with this discount.", result.requestId);
    // The restaurant paused new orders: nothing was created, the menu still works, and the restaurant's own
    // message travels as the detail so the browser can show it instead of the default sentence.
    case "ordering-paused":
      return problemResponse(423, ORDERING_PAUSED_CODE, "Ordering is paused.", result.requestId, {}, result.message ?? DEFAULT_ORDERING_PAUSED_MESSAGE);
    case "invalid-request":
      return problemResponse(400, "invalid-request", "The order could not be read.", result.requestId);
    case "not-found":
      return problemResponse(404, "scene-not-found", "This table link is not valid.", result.requestId);
    case "conflict":
      return problemResponse(409, "checkout-conflict", "The order has changed or can no longer be paid.", result.requestId);
    case "payment-unavailable":
      return problemResponse(422, "payment-unavailable", "Payment cannot start for this order right now.", result.requestId);
    case "rate-limited":
      return problemResponse(429, "too-many-requests", "Too many attempts. Try again shortly.", result.requestId, retryAfterHeader(result.retryAfterSeconds));
    case "busy":
      return problemResponse(503, "checkout-busy", "Payment is busy. Try again shortly.", result.requestId, retryAfterHeader(result.retryAfterSeconds));
    case "unavailable":
      return problemResponse(502, "checkout-unavailable", "Checkout is unavailable right now.", result.requestId);
  }
}

function started(result: Extract<StartCheckoutResult, { kind: "started" }>, requestId: string | undefined): Response {
  const { checkout } = result;
  if (checkout.state === "READY_FOR_PAYMENT") {
    if (!checkout.checkoutUrl || !isApprovedCheckoutUrl(checkout.checkoutUrl, readCheckoutPolicy(process.env))) {
      return problemResponse(502, "checkout-unavailable", "Checkout is unavailable right now.", result.requestId ?? requestId);
    }
  } else if (checkout.checkoutUrl !== null) {
    return problemResponse(502, "checkout-unavailable", "Checkout is unavailable right now.", result.requestId ?? requestId);
  }
  const orderId = checkout.orderPublicId.toLowerCase();
  const headers = new Headers({ "Content-Type": "application/json", "Cache-Control": "no-store", "X-Request-ID": result.requestId });
  headers.append("Set-Cookie", `qd_order_${orderId}=${checkout.orderAccessToken}; HttpOnly; Secure; SameSite=Lax; Path=/; Max-Age=${ORDER_COOKIE_MAX_AGE_SECONDS}`);
  return new Response(JSON.stringify({ state: checkout.state, orderId, checkoutUrl: checkout.checkoutUrl,
    amountCentavos: checkout.amountCentavos, currency: checkout.currency, calculation: checkout.calculation }), { status: 200, headers });
}
