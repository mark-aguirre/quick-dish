import { NextResponse } from "next/server";
import { backendProxy } from "../../../../lib/backend-proxy";
import { safeRequestId } from "../../../../lib/request-guards";
type RouteContext = { params: Promise<{ path: string[] }> };
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
export async function GET(request: Request, context: RouteContext): Promise<Response> {
  const { path } = await context.params;
  if (path.length === 1 && path[0] === "list") return backendProxy(request, "listStaffOrders");
  if (path.length === 1 && UUID.test(path[0])) return backendProxy(request, "getStaffOrder", { pathParams: { orderId: path[0] } });
  return NextResponse.json({ type: "urn:quickdish:problem:not-found", title: "Resource not found.", status: 404, requestId: safeRequestId(request) }, { status: 404, headers: { "Cache-Control": "no-store" } });
}
