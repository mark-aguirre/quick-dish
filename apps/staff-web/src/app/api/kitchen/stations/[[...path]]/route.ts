import { NextResponse } from "next/server";
import { backendProxy } from "../../../../../lib/backend-proxy";
import { safeRequestId } from "../../../../../lib/request-guards";

type RouteContext = { params: Promise<{ path?: string[] }> };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

function notFound(request: Request): Response {
  return NextResponse.json(
    { type: "urn:quickdish:problem:not-found", title: "Resource not found.", status: 404, requestId: safeRequestId(request) },
    { status: 404, headers: { "Cache-Control": "no-store" } },
  );
}

/**
 * Kitchen stations. The collection is readable by the kitchen, because the board filter and the ticket header
 * print a station name; every write is an administrator's, which backend-proxy enforces per operation.
 */
export async function GET(request: Request, context: RouteContext): Promise<Response> {
  const { path } = await context.params;
  if (path && path.length > 0) return notFound(request);
  return backendProxy(request, "listKitchenStations");
}

export async function POST(request: Request, context: RouteContext): Promise<Response> {
  const { path } = await context.params;
  if (path && path.length > 0) return notFound(request);
  return backendProxy(request, "createKitchenStation");
}

export async function PUT(request: Request, context: RouteContext): Promise<Response> {
  const { path } = await context.params;
  const stationId = path?.length === 1 ? path[0] : undefined;
  if (!stationId || !UUID.test(stationId)) return notFound(request);
  return backendProxy(request, "updateKitchenStation", { pathParams: { stationId } });
}

export async function DELETE(request: Request, context: RouteContext): Promise<Response> {
  const { path } = await context.params;
  const stationId = path?.length === 1 ? path[0] : undefined;
  if (!stationId || !UUID.test(stationId)) return notFound(request);
  return backendProxy(request, "deleteKitchenStation", { pathParams: { stationId } });
}
