import { clientAddressFromForwardedFor } from "@quickdish/api-client";
import { isApprovedCheckoutUrl, readCheckoutPolicy } from "../../../../../lib/checkout-policy";
import { orderIdSchema, startExistingOrderPayment } from "../../../../../lib/customer-api";
import type { CheckoutResult } from "../../../../../lib/customer-api";
import { DEFAULT_ORDERING_PAUSED_MESSAGE, ORDERING_PAUSED_CODE } from "../../../../../lib/ordering-paused";
import { problemResponse, retryAfterHeader } from "../../../../../lib/problem";
import { readOrderToken } from "../route";

export const dynamic = "force-dynamic";

interface RouteContext { params: Promise<{ orderId: string }> }

export async function POST(request: Request, context: RouteContext): Promise<Response> {
  const { orderId } = await context.params;
  const requestId = request.headers.get("x-request-id") ?? undefined;
  if (!orderIdSchema.safeParse(orderId).success) return notFound(requestId);
  const token = readOrderToken(request.headers.get("cookie"), orderId.toLowerCase());
  if (!token) return notFound(requestId);
  const clientIp = clientAddressFromForwardedFor(request.headers.get("x-forwarded-for"));
  const result = await startExistingOrderPayment(orderId, token, { requestId, clientIp, signal: request.signal });
  return respond(result, token);
}

function respond(result: CheckoutResult, expectedToken: string): Response {
  switch (result.kind) {
    case "started": {
      const checkout = result.checkout;
      if (checkout.orderAccessToken !== expectedToken || checkout.state !== "READY_FOR_PAYMENT" || !checkout.checkoutUrl
          || !isApprovedCheckoutUrl(checkout.checkoutUrl, readCheckoutPolicy(process.env))) {
        return problemResponse(502, "payment-unavailable", "Payment cannot start right now.", result.requestId);
      }
      return new Response(JSON.stringify({ state: checkout.state, orderId: checkout.orderPublicId.toLowerCase(),
        checkoutUrl: checkout.checkoutUrl, amountCentavos: checkout.amountCentavos, currency: checkout.currency,
        calculation: checkout.calculation }), { status: 200, headers: { "Content-Type": "application/json", "Cache-Control": "no-store", Vary: "Cookie", "X-Request-ID": result.requestId } });
    }
    case "not-found": return notFound(result.requestId);
    // Only an order with no hosted checkout session yet is refused while ordering is paused; an order that
    // already has one keeps it and is started above.
    case "ordering-paused":
      return problemResponse(423, ORDERING_PAUSED_CODE, "Ordering is paused.", result.requestId, {}, result.message ?? DEFAULT_ORDERING_PAUSED_MESSAGE);
    case "conflict": return problemResponse(409, "payment-conflict", "Payment cannot start until the order is ready.", result.requestId);
    case "payment-unavailable": return problemResponse(422, "payment-unavailable", "Payment cannot start right now.", result.requestId);
    case "rate-limited": return problemResponse(429, "too-many-requests", "Too many attempts. Try again shortly.", result.requestId, retryAfterHeader(result.retryAfterSeconds));
    case "busy": return problemResponse(503, "payment-busy", "Payment is busy. Try again shortly.", result.requestId, retryAfterHeader(result.retryAfterSeconds));
    case "invalid-request":
    case "unavailable": return problemResponse(502, "payment-unavailable", "Payment cannot start right now.", result.requestId);
  }
}

function notFound(requestId: string | undefined): Response {
  return problemResponse(404, "order-not-found", "This order was not found.", requestId);
}
