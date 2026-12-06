import { clientAddressFromForwardedFor } from "@quickdish/api-client";
import { fetchPublicOrder, orderIdSchema, ORDER_TOKEN_PATTERN } from "../../../../lib/customer-api";
import { problemResponse, retryAfterHeader } from "../../../../lib/problem";

export const dynamic = "force-dynamic";

interface RouteContext {
  params: Promise<{ orderId: string }>;
}

/**
 * The order's status for the browser that placed it. The access token is read only from the HttpOnly cookie
 * named after this order and goes to the API only as `X-Order-Token`. A missing, malformed or wrong cookie, an
 * unknown order and a malformed id all get the same 404, which names no cookie and shows no value.
 */
export async function GET(request: Request, context: RouteContext): Promise<Response> {
  const { orderId } = await context.params;
  const requestId = request.headers.get("x-request-id") ?? undefined;
  if (!orderIdSchema.safeParse(orderId).success) return notFound(requestId);
  const token = readOrderToken(request.headers.get("cookie"), orderId.toLowerCase());
  if (token === undefined) return notFound(requestId);
  const clientIp = clientAddressFromForwardedFor(request.headers.get("x-forwarded-for"));
  const result = await fetchPublicOrder(orderId, token, { requestId, clientIp, signal: request.signal });
  switch (result.kind) {
    case "order":
      return new Response(JSON.stringify(result.order), {
        status: 200,
        headers: { "Content-Type": "application/json", "Cache-Control": "no-store", Vary: "Cookie", "X-Request-ID": result.requestId },
      });
    case "not-found":
      return notFound(result.requestId);
    case "rate-limited":
      return problemResponse(429, "too-many-requests", "Too many attempts. Try again shortly.", result.requestId, retryAfterHeader(result.retryAfterSeconds));
    case "unavailable":
      return problemResponse(502, "order-unavailable", "The order status is unavailable right now.", result.requestId);
  }
}

function notFound(requestId: string | undefined): Response {
  return problemResponse(404, "order-not-found", "This order was not found.", requestId);
}

/** The value of `qd_order_{orderId}` when it is present exactly once and shaped like a token. */
export function readOrderToken(cookieHeader: string | null, orderId: string): string | undefined {
  if (!cookieHeader) return undefined;
  const wanted = `qd_order_${orderId}`;
  const values: string[] = [];
  for (const part of cookieHeader.split(";")) {
    const separator = part.indexOf("=");
    if (separator === -1) continue;
    if (part.slice(0, separator).trim() === wanted) values.push(part.slice(separator + 1).trim());
  }
  const [value] = values;
  return values.length === 1 && value !== undefined && ORDER_TOKEN_PATTERN.test(value) ? value : undefined;
}
