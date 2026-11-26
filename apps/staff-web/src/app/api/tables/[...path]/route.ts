import { NextResponse } from "next/server";
import { backendProxy } from "../../../../lib/backend-proxy";
import type { StaffOperation } from "../../../../lib/backend-proxy";
import { safeRequestId } from "../../../../lib/request-guards";
type RouteContext = { params: Promise<{ path: string[] }> };
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
function notFound(request: Request): Response { return NextResponse.json({ type: "urn:quickdish:problem:not-found", title: "Resource not found.", status: 404, requestId: safeRequestId(request) }, { status: 404, headers: { "Cache-Control": "no-store" } }); }
async function handle(request: Request, context: RouteContext, method: string): Promise<Response> {
  const { path } = await context.params;
  let operation: StaffOperation | undefined;
  let pathParams: Record<string, string> | undefined;
  if (path.length === 1 && path[0] === "list" && method === "GET") operation = "listTables";
  else if (path.length === 1 && path[0] === "create" && method === "POST") operation = "createTable";
  else if (path.length === 1 && UUID.test(path[0]) && method === "PATCH") { operation = "updateTable"; pathParams = { tableId: path[0] }; }
  else if (path.length === 2 && UUID.test(path[0]) && path[1] === "regenerate-token" && method === "POST") { operation = "regenerateTableToken"; pathParams = { tableId: path[0] }; }
  else if (path.length === 2 && UUID.test(path[0]) && path[1] === "qr.svg" && method === "GET") { operation = "downloadTableQr"; pathParams = { tableId: path[0] }; }
  return operation ? backendProxy(request, operation, { pathParams }) : notFound(request);
}
export const GET = (request: Request, context: RouteContext) => handle(request, context, "GET");
export const POST = (request: Request, context: RouteContext) => handle(request, context, "POST");
export const PATCH = (request: Request, context: RouteContext) => handle(request, context, "PATCH");
