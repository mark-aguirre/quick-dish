import { clientAddressFromForwardedFor } from "@quickdish/api-client";
import { quoteRequestSchema } from "../../../../features/promotions/promotion-schema";
import { quoteCart, sceneSchema } from "../../../../lib/customer-api";
import { DEFAULT_ORDERING_PAUSED_MESSAGE, ORDERING_PAUSED_CODE } from "../../../../lib/ordering-paused";
import type { QuoteResult } from "../../../../lib/customer-api";
import { problemResponse, retryAfterHeader } from "../../../../lib/problem";

export const dynamic = "force-dynamic";

/** A 50-line cart with 500-character notes and 100 modifiers per line stays far below this. */
const MAX_BODY_CHARACTERS = 64_000;

interface RouteContext {
  params: Promise<{ scene: string }>;
}

/**
 * Prices the diner's current cart with the restaurant's live deals. It validates the body, forwards only the
 * scene and that body to the quote operation, and answers with the server's amounts. A quote creates
 * nothing: there is no order, no reservation and no order token here, so this route sets no cookie and the
 * answer is never cached.
 */
export async function POST(request: Request, context: RouteContext): Promise<Response> {
  const { scene } = await context.params;
  const requestId = request.headers.get("x-request-id") ?? undefined;
  if (!sceneSchema.safeParse(scene).success) return problemResponse(404, "scene-not-found", "This table link is not valid.", requestId);
  const site = request.headers.get("sec-fetch-site");
  if (site !== null && site !== "same-origin") return problemResponse(403, "cross-site-request", "This request is not allowed.", requestId);
  if (!/^application\/json\b/i.test(request.headers.get("content-type") ?? "")) return problemResponse(415, "unsupported-media-type", "Send the order as JSON.", requestId);
  const parsed = quoteRequestSchema.safeParse(await readBody(request));
  if (!parsed.success) return problemResponse(400, "invalid-request", "The order could not be read.", requestId);
  const clientIp = clientAddressFromForwardedFor(request.headers.get("x-forwarded-for"));
  return respond(await quoteCart(scene, parsed.data, { requestId, clientIp, signal: request.signal }), requestId);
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

function respond(result: QuoteResult, requestId: string | undefined): Response {
  switch (result.kind) {
    case "quote":
      return Response.json(result.quote, { headers: { "Cache-Control": "no-store", "X-Request-ID": result.requestId } });
    case "invalid-request":
      return problemResponse(400, "invalid-request", "The order could not be read.", result.requestId ?? requestId);
    case "not-found":
      return problemResponse(404, "scene-not-found", "This table link is not valid.", result.requestId ?? requestId);
    case "stale-cart":
      return problemResponse(409, "quote-conflict", "Something on the menu changed. Go back to the menu to review your order.", result.requestId ?? requestId);
    case "ordering-paused":
      return problemResponse(423, ORDERING_PAUSED_CODE, "Ordering is paused.", result.requestId ?? requestId, {}, result.message ?? DEFAULT_ORDERING_PAUSED_MESSAGE);
    case "rate-limited":
      return problemResponse(429, "too-many-requests", "Too many attempts. Try again shortly.", result.requestId ?? requestId, retryAfterHeader(result.retryAfterSeconds));
    case "unavailable":
      return problemResponse(502, "quote-unavailable", "Today’s deals are unavailable right now.", result.requestId ?? requestId);
  }
}
