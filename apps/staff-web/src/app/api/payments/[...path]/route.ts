import { NextResponse } from "next/server";
import { backendProxy } from "../../../../lib/backend-proxy";
import { safeRequestId } from "../../../../lib/request-guards";
type RouteContext = { params: Promise<{ path: string[] }> };
export async function GET(request: Request, context: RouteContext): Promise<Response> {
  const { path } = await context.params;
  if (path.length === 1 && path[0] === "list") return backendProxy(request, "listStaffPayments");
  return NextResponse.json({ type: "urn:quickdish:problem:not-found", title: "Resource not found.", status: 404, requestId: safeRequestId(request) }, { status: 404, headers: { "Cache-Control": "no-store" } });
}
