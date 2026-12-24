import { NextResponse } from "next/server";
import { backendProxy } from "../../../../lib/backend-proxy";
import { safeRequestId } from "../../../../lib/request-guards";
type RouteContext = { params: Promise<{ path: string[] }> };
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
function notFound(request: Request): Response {
  return NextResponse.json({ type: "urn:quickdish:problem:not-found", title: "Resource not found.", status: 404, requestId: safeRequestId(request) }, { status: 404, headers: { "Cache-Control": "no-store" } });
}
/** The payments list, and the queue of payments nobody has resolved. */
export async function GET(request: Request, context: RouteContext): Promise<Response> {
  const { path } = await context.params;
  if (path.length === 1 && path[0] === "list") return backendProxy(request, "listStaffPayments");
  if (path.length === 1 && path[0] === "attention") return backendProxy(request, "listPaymentAttention");
  return notFound(request);
}
/**
 * One of the three safe acts on a stuck payment. The shape is dispatched explicitly; anything else is this app's
 * own 404, so a path from the browser can never choose a backend operation the console has no screen for.
 */
export async function POST(request: Request, context: RouteContext): Promise<Response> {
  const { path } = await context.params;
  if (path.length === 2 && UUID.test(path[0]!) && path[1] === "attention-action") {
    return backendProxy(request, "actOnPaymentAttention", { pathParams: { paymentId: path[0]! } });
  }
  return notFound(request);
}
