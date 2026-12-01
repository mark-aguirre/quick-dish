import { NextResponse } from "next/server";
import { backendProxy } from "../../../../lib/backend-proxy";
import type { StaffOperation } from "../../../../lib/backend-proxy";
import { safeRequestId } from "../../../../lib/request-guards";

type RouteContext = { params: Promise<{ path: string[] }> };
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const ACTIONS: Readonly<Record<string, StaffOperation>> = {
  publish: "publishPromotion",
  pause: "pausePromotion",
  resume: "resumePromotion",
  archive: "archivePromotion",
};

function notFound(request: Request): Response {
  return NextResponse.json(
    { type: "urn:quickdish:problem:not-found", title: "Resource not found.", status: 404, requestId: safeRequestId(request) },
    { status: 404, headers: { "Cache-Control": "no-store" } },
  );
}

async function handle(request: Request, context: RouteContext, method: string): Promise<Response> {
  const { path } = await context.params;
  let operation: StaffOperation | undefined;
  let pathParams: Record<string, string> | undefined;

  if (path.length === 1 && path[0] === "list" && method === "GET") operation = "listPromotions";
  else if (path.length === 1 && path[0] === "create" && method === "POST") operation = "createPromotion";
  else if (path.length === 1 && UUID.test(path[0]!) && (method === "GET" || method === "PUT")) {
    operation = method === "GET" ? "getPromotion" : "updatePromotion";
    pathParams = { promotionId: path[0]! };
  } else if (path.length === 2 && UUID.test(path[0]!) && method === "POST") {
    operation = ACTIONS[path[1]!];
    pathParams = { promotionId: path[0]! };
  } else if (path.length === 2 && UUID.test(path[0]!) && path[1] === "analytics" && method === "GET") {
    operation = "getPromotionAnalytics";
    pathParams = { promotionId: path[0]! };
  }

  return operation ? (pathParams ? backendProxy(request, operation, { pathParams }) : backendProxy(request, operation)) : notFound(request);
}

export const GET = (request: Request, context: RouteContext) => handle(request, context, "GET");
export const POST = (request: Request, context: RouteContext) => handle(request, context, "POST");
export const PUT = (request: Request, context: RouteContext) => handle(request, context, "PUT");
