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

/** The stored Z-reads: the list the day-close panel shows, and one document re-read for print. */
export async function GET(request: Request, context: RouteContext): Promise<Response> {
  const { path } = await context.params;
  const segments = path ?? [];
  if (segments.length === 0) return backendProxy(request, "listZReads");
  if (segments.length === 1 && UUID.test(segments[0])) return backendProxy(request, "getZRead", { pathParams: { zReadId: segments[0] } });
  return notFound(request);
}

/** Taking the Z-read that closes a business date. There is no path below the collection: a read is never edited. */
export async function POST(request: Request, context: RouteContext): Promise<Response> {
  const { path } = await context.params;
  if ((path ?? []).length === 0) return backendProxy(request, "takeZRead");
  return notFound(request);
}
