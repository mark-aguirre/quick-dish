import { NextResponse } from "next/server";
import { backendProxy } from "../../../../lib/backend-proxy";
import { safeRequestId } from "../../../../lib/request-guards";

type RouteContext = { params: Promise<{ path: string[] }> };
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
/** The two kinds of bill this product asks anybody to pay for, in the spelling the URL uses. */
const SUBJECT_KINDS = new Set(["orders", "shares"]);

function notFound(request: Request): Response {
  return NextResponse.json(
    { type: "urn:quickdish:problem:not-found", title: "Resource not found.", status: 404, requestId: safeRequestId(request) },
    { status: 404, headers: { "Cache-Control": "no-store" } },
  );
}

/** Whether this path names one bill of a kind the console has a screen for. */
function subject(path: string[]): { subjectKind: string; subjectId: string } | undefined {
  if (!SUBJECT_KINDS.has(path[0] ?? "") || !UUID.test(path[1] ?? "")) return undefined;
  return { subjectKind: path[0]!, subjectId: path[1]! };
}

/** What one bill owes, what has been tendered against it and every tender that got it there. */
export async function GET(request: Request, context: RouteContext): Promise<Response> {
  const { path } = await context.params;
  const pathParams = path.length === 2 ? subject(path) : undefined;
  if (pathParams) return backendProxy(request, "getSubjectSettlement", { pathParams });
  return notFound(request);
}

/**
 * The two ways to settle part of a bill: cash into the drawer, or a hosted checkout for the allocated amount.
 * Each shape is dispatched explicitly; anything else is this app's own 404, so a path from the browser can never
 * choose a backend operation the console has no screen for.
 */
export async function POST(request: Request, context: RouteContext): Promise<Response> {
  const { path } = await context.params;
  const pathParams = path.length === 3 ? subject(path) : undefined;
  if (pathParams) {
    if (path[2] === "cash-allocations") return backendProxy(request, "addCashAllocation", { pathParams });
    if (path[2] === "online-allocations") return backendProxy(request, "startOnlineAllocation", { pathParams });
  }
  return notFound(request);
}
