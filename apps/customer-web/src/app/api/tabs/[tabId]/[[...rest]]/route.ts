import { clientAddressFromForwardedFor } from "@quickdish/api-client";
import { createSplitRequestSchema } from "../../../../../features/tab/tab-request";
import { tabIdSchema } from "../../../../../features/tab/tab-schema";
import { isApprovedCheckoutUrl, readCheckoutPolicy } from "../../../../../lib/checkout-policy";
import { problemResponse } from "../../../../../lib/problem";
import { cancelSplit, createSplit, fetchShareReceipt, fetchTab, startSharePayment } from "../../../../../lib/tab-api";
import { readTabToken, sameOrigin, tabFailureResponse } from "../../../../../lib/tab-bff";

export const dynamic = "force-dynamic";

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
/** A split of 20 shares over 200 assignments stays far below this. */
const MAX_BODY_CHARACTERS = 64_000;

interface RouteContext {
  params: Promise<{ tabId: string; rest?: string[] }>;
}

const JSON_HEADERS = { "Content-Type": "application/json", "Cache-Control": "no-store", Vary: "Cookie" } as const;

/**
 * Everything the diner's tab page reads: the tab itself and one paid share's receipt. The tab token is read
 * only from the HttpOnly cookie named after this tab and goes to the API only as `X-Tab-Token`. A missing,
 * malformed or wrong cookie, an unknown tab and a malformed id all get the same 404, which names no cookie
 * and shows no value.
 */
export async function GET(request: Request, context: RouteContext): Promise<Response> {
  const { tabId, rest = [] } = await context.params;
  const requestId = request.headers.get("x-request-id") ?? undefined;
  const token = authorize(request, tabId);
  if (token === undefined) return notFound(requestId);
  const clientIp = clientAddressFromForwardedFor(request.headers.get("x-forwarded-for"));
  const call = { requestId, clientIp, signal: request.signal };

  if (rest.length === 0) {
    const result = await fetchTab(tabId, token, call);
    if (result.kind !== "tab") return tabFailureResponse(result, requestId);
    return new Response(JSON.stringify(result.tab), { status: 200, headers: { ...JSON_HEADERS, "X-Request-ID": result.requestId } });
  }
  if (rest.length === 3 && rest[0] === "shares" && UUID.test(rest[1]!) && rest[2] === "receipt") {
    const result = await fetchShareReceipt(tabId, rest[1]!, token, call);
    if (result.kind !== "receipt") return tabFailureResponse(result, requestId);
    return new Response(JSON.stringify(result.receipt), { status: 200, headers: { ...JSON_HEADERS, "X-Request-ID": result.requestId } });
  }
  return notFound(requestId);
}

/**
 * The three acts a diner takes on a tab: split the bill, cancel the plan, and open the hosted checkout for
 * one share. Every shape is dispatched explicitly, so a path from the browser can never choose an operation
 * this app has no screen for.
 */
export async function POST(request: Request, context: RouteContext): Promise<Response> {
  const { tabId, rest = [] } = await context.params;
  const requestId = request.headers.get("x-request-id") ?? undefined;
  if (!sameOrigin(request)) return problemResponse(403, "cross-site-request", "This request is not allowed.", requestId);
  const token = authorize(request, tabId);
  if (token === undefined) return notFound(requestId);
  const clientIp = clientAddressFromForwardedFor(request.headers.get("x-forwarded-for"));
  const call = { requestId, clientIp, signal: request.signal };

  if (rest.length === 1 && rest[0] === "splits") {
    if (!/^application\/json\b/i.test(request.headers.get("content-type") ?? "")) {
      return problemResponse(415, "unsupported-media-type", "Send the split as JSON.", requestId);
    }
    const parsed = createSplitRequestSchema.safeParse(await readBody(request));
    if (!parsed.success) return problemResponse(400, "invalid-request", "The split could not be read.", requestId);
    const result = await createSplit(tabId, token, parsed.data, call);
    if (result.kind !== "split") return tabFailureResponse(result, requestId);
    return new Response(JSON.stringify(result.split), { status: result.replayed ? 200 : 201, headers: { ...JSON_HEADERS, "X-Request-ID": result.requestId } });
  }
  if (rest.length === 3 && rest[0] === "splits" && UUID.test(rest[1]!) && rest[2] === "cancel") {
    const result = await cancelSplit(tabId, rest[1]!, token, call);
    if (result.kind !== "cancelled") return tabFailureResponse(result, requestId);
    return new Response(null, { status: 204, headers: { "Cache-Control": "no-store", Vary: "Cookie", "X-Request-ID": result.requestId } });
  }
  if (rest.length === 3 && rest[0] === "shares" && UUID.test(rest[1]!) && rest[2] === "payment") {
    const result = await startSharePayment(tabId, rest[1]!, token, call);
    if (result.kind !== "started") return tabFailureResponse(result, requestId);
    const { checkout } = result;
    // Only an approved PayMongo host may be handed to a phone. A READY_FOR_PAYMENT share without one, or any
    // other state carrying a URL, is a broken answer rather than a page to send a diner to.
    const urlAllowed = checkout.state === "READY_FOR_PAYMENT"
      ? checkout.checkoutUrl !== null && isApprovedCheckoutUrl(checkout.checkoutUrl, readCheckoutPolicy(process.env))
      : checkout.checkoutUrl === null;
    if (!urlAllowed) return problemResponse(502, "tab-unavailable", "Payment is unavailable right now.", result.requestId);
    return new Response(JSON.stringify(checkout), { status: 200, headers: { ...JSON_HEADERS, "X-Request-ID": result.requestId } });
  }
  return notFound(requestId);
}

/** The tab's own token, or undefined when the id is not one or no cookie proves this browser holds it. */
function authorize(request: Request, tabId: string): string | undefined {
  if (!tabIdSchema.safeParse(tabId).success) return undefined;
  return readTabToken(request.headers.get("cookie"), tabId.toLowerCase());
}

function notFound(requestId: string | undefined): Response {
  return problemResponse(404, "tab-not-found", "This tab was not found.", requestId);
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
