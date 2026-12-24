import { NextResponse } from "next/server";
import { backendProxy } from "../../../../lib/backend-proxy";
import { safeRequestId } from "../../../../lib/request-guards";

type RouteContext = { params: Promise<{ path?: string[] }> };
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

function notFound(request: Request): Response {
  return NextResponse.json(
    { type: "urn:quickdish:problem:not-found", title: "Resource not found.", status: 404, requestId: safeRequestId(request) },
    { status: 404, headers: { "Cache-Control": "no-store" } },
  );
}

/** The carts parked at this restaurant's counters, newest first. */
export async function GET(request: Request, context: RouteContext): Promise<Response> {
  const { path } = await context.params;
  if (path === undefined || path.length === 0) return backendProxy(request, "listHeldCarts");
  return notFound(request);
}

/**
 * The three acts on a parked cart: park this one, pick that one back up, throw it away. Every shape is
 * dispatched explicitly; anything else is this app's own 404, so a path from the browser can never choose a
 * backend operation the console has no screen for.
 */
export async function POST(request: Request, context: RouteContext): Promise<Response> {
  const { path } = await context.params;
  if (path === undefined || path.length === 0) return backendProxy(request, "holdCart");
  if (path.length === 2 && UUID.test(path[0]!)) {
    const pathParams = { cartId: path[0]! };
    if (path[1] === "recall") return backendProxy(request, "recallCart", { pathParams });
    if (path[1] === "discard") return backendProxy(request, "discardHeldCart", { pathParams });
  }
  return notFound(request);
}
