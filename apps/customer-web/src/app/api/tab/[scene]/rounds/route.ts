import { clientAddressFromForwardedFor } from "@quickdish/api-client";
import { checkoutRequestSchema } from "../../../../../features/checkout/checkout-request";
import { roundRequestSchema } from "../../../../../features/tab/tab-request";
import { sceneSchema } from "../../../../../lib/customer-api";
import { problemResponse } from "../../../../../lib/problem";
import { addRound } from "../../../../../lib/tab-api";
import { readTabToken, sameOrigin, tabFailureResponse } from "../../../../../lib/tab-bff";

export const dynamic = "force-dynamic";

/** A 50-line round with 500-character notes and 100 modifiers per line stays far below this. */
const MAX_BODY_CHARACTERS = 64_000;

interface RouteContext {
  params: Promise<{ scene: string }>;
}

/**
 * Sends one round of food and drink to the kitchen on the table's tab. The round carries no payment: the
 * money hangs off the tab's shares, settled at the end. The tab's own token is read only from the HttpOnly
 * cookie named after it and goes to the API only as `X-Tab-Token`.
 */
export async function POST(request: Request, context: RouteContext): Promise<Response> {
  const { scene } = await context.params;
  const requestId = request.headers.get("x-request-id") ?? undefined;
  if (!sceneSchema.safeParse(scene).success) return problemResponse(404, "scene-not-found", "This table link is not valid.", requestId);
  if (!sameOrigin(request)) return problemResponse(403, "cross-site-request", "This request is not allowed.", requestId);
  if (!/^application\/json\b/i.test(request.headers.get("content-type") ?? "")) return problemResponse(415, "unsupported-media-type", "Send the round as JSON.", requestId);

  const envelope = roundRequestSchema.safeParse(await readBody(request));
  if (!envelope.success) return problemResponse(400, "invalid-request", "The round could not be read.", requestId);
  const order = checkoutRequestSchema.safeParse(envelope.data.order);
  if (!order.success) return problemResponse(400, "invalid-request", "The round could not be read.", requestId);
  // A claim belongs to the share its claimant pays, not to a round several diners share, so it is refused
  // here rather than sent on to be refused there.
  if (order.data.statutoryClaim) return problemResponse(400, "claim-not-on-round", "Add a Senior or PWD discount when you split the bill.", requestId);

  const tabId = envelope.data.tabId.toLowerCase();
  const tabToken = readTabToken(request.headers.get("cookie"), tabId);
  if (tabToken === undefined) return problemResponse(404, "tab-not-found", "This tab was not found.", requestId);

  const clientIp = clientAddressFromForwardedFor(request.headers.get("x-forwarded-for"));
  const result = await addRound(scene, order.data, tabToken, { requestId, clientIp, signal: request.signal });
  if (result.kind !== "round") return tabFailureResponse(result, requestId);
  return new Response(JSON.stringify({ round: result.round, replayed: result.replayed }), {
    status: result.replayed ? 200 : 201,
    headers: { "Content-Type": "application/json", "Cache-Control": "no-store", Vary: "Cookie", "X-Request-ID": result.requestId },
  });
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
