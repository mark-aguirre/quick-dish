import { NextResponse } from "next/server";
import { backendProxy } from "../../../../lib/backend-proxy";
import { safeRequestId } from "../../../../lib/request-guards";
type RouteContext = { params: Promise<{ path: string[] }> };
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
function notFound(request: Request): Response {
  return NextResponse.json({ type: "urn:quickdish:problem:not-found", title: "Resource not found.", status: 404, requestId: safeRequestId(request) }, { status: 404, headers: { "Cache-Control": "no-store" } });
}
export async function GET(request: Request, context: RouteContext): Promise<Response> {
  const { path } = await context.params;
  if (path.length === 1 && path[0] === "list") return backendProxy(request, "listStaffOrders");
  if (path.length === 1 && UUID.test(path[0])) return backendProxy(request, "getStaffOrder", { pathParams: { orderId: path[0] } });
  if (path.length === 2 && UUID.test(path[0]) && path[1] === "receipt") return backendProxy(request, "getStaffOrderReceipt", { pathParams: { orderId: path[0] } });
  return notFound(request);
}
/**
 * Entering an order at the counter, the three money acts on one order — cancel, refund, take cash — and the
 * print the receipt records before it is printed. Every shape is dispatched explicitly; anything else is this
 * app's own 404, so a path from the browser can never choose a backend operation the console has no screen for.
 */
export async function POST(request: Request, context: RouteContext): Promise<Response> {
  const { path } = await context.params;
  if (path.length === 1 && path[0] === "create") return backendProxy(request, "createStaffOrder");
  if (path.length === 3 && UUID.test(path[0]) && path[1] === "receipt" && path[2] === "prints") {
    return backendProxy(request, "recordReceiptPrint", { pathParams: { orderId: path[0] } });
  }
  if (path.length !== 2 || !UUID.test(path[0])) return notFound(request);
  if (path[1] === "cancel") return backendProxy(request, "cancelStaffOrder", { pathParams: { orderId: path[0] } });
  if (path[1] === "refunds") return backendProxy(request, "createOrderRefund", { pathParams: { orderId: path[0] } });
  if (path[1] === "cash-payment") return backendProxy(request, "collectOrderCash", { pathParams: { orderId: path[0] } });
  if (path[1] === "correction") return backendProxy(request, "correctStaffOrder", { pathParams: { orderId: path[0] } });
  return notFound(request);
}
