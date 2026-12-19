import { NextResponse } from "next/server";
import { backendProxy } from "../../../../lib/backend-proxy";
import type { StaffOperation } from "../../../../lib/backend-proxy";
import { safeRequestId } from "../../../../lib/request-guards";

type RouteContext = { params: Promise<{ path?: string[] }> };

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

function notFound(request: Request): Response {
  return NextResponse.json(
    { type: "urn:quickdish:problem:not-found", title: "Resource not found.", status: 404, requestId: safeRequestId(request) },
    { status: 404, headers: { "Cache-Control": "no-store" } },
  );
}

/** The operation one path and method name, and the request id it applies to. */
function resolve(path: readonly string[], method: string): { operation: StaffOperation; requestId?: string } | undefined {
  if (path.length === 1 && path[0] === "notice" && method === "GET") return { operation: "getPrivacyNotice" };
  if (path.length === 2 && path[0] === "notice" && path[1] === "publish" && method === "POST") return { operation: "publishPrivacyNotice" };
  if (path.length === 1 && path[0] === "claim-search" && method === "GET") return { operation: "searchClaimsForRequest" };
  if (path.length === 1 && path[0] === "requests") {
    if (method === "GET") return { operation: "listDataSubjectRequests" };
    if (method === "POST") return { operation: "createDataSubjectRequest" };
    return undefined;
  }
  if (path.length < 2 || path[0] !== "requests" || !UUID.test(path[1] ?? "")) return undefined;
  const requestId = (path[1] as string).toLowerCase();
  if (path.length === 2 && method === "GET") return { operation: "getDataSubjectRequest", requestId };
  if (path.length === 3 && method === "GET" && path[2] === "access-pack") return { operation: "getSubjectAccessPack", requestId };
  if (path.length === 3 && method === "POST") {
    const step = { identity: "verifyRequesterIdentity", claims: "linkRequestClaims", fulfilment: "fulfilDataSubjectRequest", closure: "closeDataSubjectRequest" } as const;
    const operation = step[path[2] as keyof typeof step];
    if (operation) return { operation, requestId };
  }
  return undefined;
}

/**
 * The data-subject request register and the privacy notice. Every shape is dispatched explicitly and the
 * request id is checked as a UUID before it reaches a path parameter, so nothing a browser sends can choose a
 * backend operation this console has no screen for.
 */
async function handle(request: Request, context: RouteContext, method: string): Promise<Response> {
  const { path } = await context.params;
  const match = resolve(path ?? [], method);
  if (!match) return notFound(request);
  return backendProxy(request, match.operation, match.requestId ? { pathParams: { requestId: match.requestId } } : {});
}

export const GET = (request: Request, context: RouteContext) => handle(request, context, "GET");
export const POST = (request: Request, context: RouteContext) => handle(request, context, "POST");
