import { NextResponse } from "next/server";
import { backendProxy } from "../../../../lib/backend-proxy";
import { safeRequestId } from "../../../../lib/request-guards";

type RouteContext = { params: Promise<{ path?: string[] }> };

/**
 * The audit log. The collection has no path segment of its own, so the catch-all is optional and only the empty
 * path is dispatched; anything deeper is this app's own 404 rather than a guess at another operation.
 */
export async function GET(request: Request, context: RouteContext): Promise<Response> {
  const { path } = await context.params;
  if ((path ?? []).length === 0) return backendProxy(request, "listAuditEvents");
  return NextResponse.json(
    { type: "urn:quickdish:problem:not-found", title: "Resource not found.", status: 404, requestId: safeRequestId(request) },
    { status: 404, headers: { "Cache-Control": "no-store" } },
  );
}
