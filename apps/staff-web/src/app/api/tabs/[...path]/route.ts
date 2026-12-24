import { NextResponse } from "next/server";
import { backendProxy } from "../../../../lib/backend-proxy";
import { safeRequestId } from "../../../../lib/request-guards";

type RouteContext = { params: Promise<{ path: string[] }> };
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

function notFound(request: Request): Response {
  return NextResponse.json(
    { type: "urn:quickdish:problem:not-found", title: "Resource not found.", status: 404, requestId: safeRequestId(request) },
    { status: 404, headers: { "Cache-Control": "no-store" } },
  );
}

/** The tabs the console lists, one tab in full, and the staff copy of one paid share's receipt. */
export async function GET(request: Request, context: RouteContext): Promise<Response> {
  const { path } = await context.params;
  if (path.length === 1 && path[0] === "list") return backendProxy(request, "listStaffTabs");
  if (path.length === 1 && UUID.test(path[0]!)) return backendProxy(request, "getStaffTab", { pathParams: { tabId: path[0]! } });
  if (path.length === 4 && UUID.test(path[0]!) && path[1] === "shares" && UUID.test(path[2]!) && path[3] === "receipt") {
    return backendProxy(request, "getStaffShareReceipt", { pathParams: { tabId: path[0]!, shareId: path[2]! } });
  }
  return notFound(request);
}

/**
 * The nine acts staff take on a tab: open or join a table's, add a round to it, prepare its bill, close it,
 * move it to another table, void an unpaid share, take cash for one, refund a paid one and record a print of a
 * share's receipt. Every shape is
 * dispatched explicitly; anything else is this app's own 404, so a path from the browser can never choose a
 * backend operation the console has no screen for.
 */
export async function POST(request: Request, context: RouteContext): Promise<Response> {
  const { path } = await context.params;
  if (path.length === 1 && path[0] === "open") return backendProxy(request, "openStaffTab");
  if (path.length === 2 && UUID.test(path[0]!)) {
    if (path[1] === "close") return backendProxy(request, "closeTab", { pathParams: { tabId: path[0]! } });
    if (path[1] === "move") return backendProxy(request, "moveTab", { pathParams: { tabId: path[0]! } });
    if (path[1] === "rounds") return backendProxy(request, "addStaffTabRound", { pathParams: { tabId: path[0]! } });
    if (path[1] === "splits") return backendProxy(request, "createStaffTabSplit", { pathParams: { tabId: path[0]! } });
  }
  if (path.length === 4 && UUID.test(path[0]!) && path[1] === "shares" && UUID.test(path[2]!)) {
    const pathParams = { tabId: path[0]!, shareId: path[2]! };
    if (path[3] === "void") return backendProxy(request, "voidTabShare", { pathParams });
    if (path[3] === "refunds") return backendProxy(request, "refundTabShare", { pathParams });
    if (path[3] === "cash-payment") return backendProxy(request, "collectShareCash", { pathParams });
  }
  // Recording a print of a share's receipt, which the receipt dialog does before it prints anything.
  if (path.length === 5 && UUID.test(path[0]!) && path[1] === "shares" && UUID.test(path[2]!)
    && path[3] === "receipt" && path[4] === "prints") {
    return backendProxy(request, "recordShareReceiptPrint", { pathParams: { tabId: path[0]!, shareId: path[2]! } });
  }
  return notFound(request);
}
