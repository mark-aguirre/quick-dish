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

/** The printers paired to one register, which every receipt path reads before it prints. */
export async function GET(request: Request, context: RouteContext): Promise<Response> {
  const { path } = await context.params;
  const segments = path ?? [];
  if (segments.length === 3 && segments[0] === "registers" && UUID.test(segments[1]!) && segments[2] === "printers") {
    return backendProxy(request, "listRegisterPrinters", { pathParams: { registerId: segments[1]! } });
  }
  return notFound(request);
}

/**
 * Pairing a printer to a register, and the three acts on a document sent to one: queue it, report what the device
 * did with it, and send a failed one again. Every shape is dispatched explicitly, so a path from the browser can
 * never choose a backend operation this console has no screen for.
 */
export async function POST(request: Request, context: RouteContext): Promise<Response> {
  const { path } = await context.params;
  const segments = path ?? [];
  if (segments.length === 3 && segments[0] === "registers" && UUID.test(segments[1]!) && segments[2] === "printers") {
    return backendProxy(request, "saveRegisterPrinter", { pathParams: { registerId: segments[1]! } });
  }
  if (segments.length === 1 && segments[0] === "jobs") return backendProxy(request, "queuePrintJob");
  if (segments.length === 3 && segments[0] === "jobs" && UUID.test(segments[1]!)) {
    const pathParams = { printJobId: segments[1]! };
    if (segments[2] === "result") return backendProxy(request, "reportPrintJobResult", { pathParams });
    if (segments[2] === "retry") return backendProxy(request, "retryPrintJob", { pathParams });
  }
  return notFound(request);
}
