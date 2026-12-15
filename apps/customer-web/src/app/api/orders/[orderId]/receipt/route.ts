import { clientAddressFromForwardedFor } from "@quickdish/api-client";
import { fetchPublicOrderReceipt, orderIdSchema } from "../../../../../lib/customer-api";
import { problemResponse, retryAfterHeader } from "../../../../../lib/problem";
import { readOrderToken } from "../route";

export const dynamic = "force-dynamic";

interface RouteContext {
  params: Promise<{ orderId: string }>;
}

/**
 * The receipt of the order this browser placed. The access token is read only from the HttpOnly cookie named
 * after this order and goes to the API only as `X-Order-Token`. A missing, malformed or wrong cookie, an
 * unknown order and a malformed id all get the same 404; an order whose payment is not confirmed gets the
 * 409 the contract defines, because the diner can see the order exists.
 */
export async function GET(request: Request, context: RouteContext): Promise<Response> {
  const { orderId } = await context.params;
  const requestId = request.headers.get("x-request-id") ?? undefined;
  if (!orderIdSchema.safeParse(orderId).success) return notFound(requestId);
  const token = readOrderToken(request.headers.get("cookie"), orderId.toLowerCase());
  if (token === undefined) return notFound(requestId);
  const clientIp = clientAddressFromForwardedFor(request.headers.get("x-forwarded-for"));
  const result = await fetchPublicOrderReceipt(orderId, token, { requestId, clientIp, signal: request.signal });
  switch (result.kind) {
    case "receipt":
      return new Response(JSON.stringify(result.receipt), {
        status: 200,
        headers: { "Content-Type": "application/json", "Cache-Control": "no-store", Vary: "Cookie", "X-Request-ID": result.requestId },
      });
    case "not-found":
      return notFound(result.requestId);
    case "not-available":
      return problemResponse(409, "receipt-not-available", "This receipt is ready once the payment is confirmed.", result.requestId);
    case "rate-limited":
      return problemResponse(429, "too-many-requests", "Too many attempts. Try again shortly.", result.requestId, retryAfterHeader(result.retryAfterSeconds));
    case "unavailable":
      return problemResponse(502, "receipt-unavailable", "The receipt is unavailable right now.", result.requestId);
  }
}

function notFound(requestId: string | undefined): Response {
  return problemResponse(404, "order-not-found", "This order was not found.", requestId);
}
