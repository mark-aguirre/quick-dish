import { NextResponse } from "next/server";
import { backendProxy } from "../../../../lib/backend-proxy";
import type { StaffOperation, ProxyParams } from "../../../../lib/backend-proxy";
import { safeRequestId } from "../../../../lib/request-guards";

type RouteContext = { params: Promise<{ path: string[] }> };

function notFound(request: Request): Response {
  return NextResponse.json(
    { type: "urn:quickdish:problem:not-found", title: "Resource not found.", status: 404, requestId: safeRequestId(request) },
    { status: 404, headers: { "Cache-Control": "no-store" } },
  );
}

type Match = { operation: StaffOperation; params?: ProxyParams };

/** Eight shapes are dispatched explicitly; anything else is this app's own 404. */
function match(path: string[], method: string): Match | undefined {
  if (path.length === 1 && path[0] === "members") {
    if (method === "GET") return { operation: "listStaff" };
    if (method === "POST") return { operation: "inviteStaff" };
    return undefined;
  }
  if (path.length === 3 && path[0] === "members") {
    // The generated client refuses an id that is not a single path segment, so no browser path can reach
    // another operation through this placeholder.
    const params: ProxyParams = { pathParams: { staffId: path[1] } };
    // A terminal re-entry code. Any signed-in member may post their own; the API refuses anybody else's to
    // everyone but an administrator, which is a rule no path can express.
    if (path[2] === "terminal-pin" && method === "POST") return { operation: "setTerminalPin", params };
    if (path[2] === "invitation" && method === "POST") return { operation: "resendStaffInvitation", params };
    if (path[2] === "roles" && method === "PUT") return { operation: "setStaffRoles", params };
    if (path[2] === "deactivate" && method === "POST") return { operation: "deactivateStaff", params };
    if (path[2] === "reactivate" && method === "POST") return { operation: "reactivateStaff", params };
    if (path[2] === "password-reset" && method === "POST") return { operation: "sendStaffPasswordReset", params };
  }
  return undefined;
}

/**
 * The restaurant's own team. `getStaffMember` is deliberately absent from the table: the screen works from the
 * list, and an operation the console cannot reach is one less thing to guard.
 */
async function handle(request: Request, context: RouteContext, method: string): Promise<Response> {
  const { path } = await context.params;
  const matched = match(path, method);
  return matched ? backendProxy(request, matched.operation, matched.params) : notFound(request);
}

export const GET = (request: Request, context: RouteContext) => handle(request, context, "GET");
export const POST = (request: Request, context: RouteContext) => handle(request, context, "POST");
export const PUT = (request: Request, context: RouteContext) => handle(request, context, "PUT");
