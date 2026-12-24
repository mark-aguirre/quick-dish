import { NextResponse } from "next/server";
import { backendProxy } from "../../../../lib/backend-proxy";
import { safeRequestId } from "../../../../lib/request-guards";

type RouteContext = { params: Promise<{ path?: string[] }> };

function notFound(request: Request): Response {
  return NextResponse.json(
    { type: "urn:quickdish:problem:not-found", title: "Resource not found.", status: 404, requestId: safeRequestId(request) },
    { status: 404, headers: { "Cache-Control": "no-store" } },
  );
}

/**
 * The stored catalog a terminal trades from while the network is down, and the acts the server refused when it
 * came back. Each shape is dispatched explicitly, so a path from the browser can never choose a backend operation
 * this console has no screen for.
 */
export async function GET(request: Request, context: RouteContext): Promise<Response> {
  const { path } = await context.params;
  const segments = path ?? [];
  if (segments.length === 1 && segments[0] === "catalog-snapshot") return backendProxy(request, "getCatalogSnapshot");
  if (segments.length === 1 && segments[0] === "conflicts") return backendProxy(request, "listOfflineConflicts");
  return notFound(request);
}

/** Replaying the cash acts one terminal queued. There is no other write: nothing else is representable offline. */
export async function POST(request: Request, context: RouteContext): Promise<Response> {
  const { path } = await context.params;
  const segments = path ?? [];
  if (segments.length === 1 && segments[0] === "commands") return backendProxy(request, "syncOfflineCommands");
  return notFound(request);
}
