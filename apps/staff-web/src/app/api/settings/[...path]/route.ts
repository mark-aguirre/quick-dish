import { NextResponse } from "next/server";
import { backendProxy } from "../../../../lib/backend-proxy";
import type { StaffOperation } from "../../../../lib/backend-proxy";
import { safeRequestId } from "../../../../lib/request-guards";

type RouteContext = { params: Promise<{ path: string[] }> };

function notFound(request: Request): Response {
  return NextResponse.json(
    { type: "urn:quickdish:problem:not-found", title: "Resource not found.", status: 404, requestId: safeRequestId(request) },
    { status: 404, headers: { "Cache-Control": "no-store" } },
  );
}

/**
 * The restaurant's own settings. Four shapes are dispatched explicitly; anything else is this app's own 404,
 * so a path from the browser can never choose a backend operation the console has no screen for.
 */
async function handle(request: Request, context: RouteContext, method: string): Promise<Response> {
  const { path } = await context.params;
  let operation: StaffOperation | undefined;

  if (path.length === 1 && path[0] === "current" && method === "GET") operation = "getRestaurantSettings";
  else if (path.length === 1 && path[0] === "current" && method === "PUT") operation = "updateRestaurantSettings";
  else if (path.length === 2 && path[0] === "ordering" && path[1] === "pause" && method === "POST") operation = "pauseOrdering";
  else if (path.length === 2 && path[0] === "ordering" && path[1] === "resume" && method === "POST") operation = "resumeOrdering";

  return operation ? backendProxy(request, operation) : notFound(request);
}

export const GET = (request: Request, context: RouteContext) => handle(request, context, "GET");
export const PUT = (request: Request, context: RouteContext) => handle(request, context, "PUT");
export const POST = (request: Request, context: RouteContext) => handle(request, context, "POST");
