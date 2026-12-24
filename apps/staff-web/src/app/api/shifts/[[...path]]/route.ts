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

/**
 * The shift list, the open shift the counter screen draws itself from, one shift by its id, and the restaurant's
 * named drawers — which live here rather than on a route of their own because every screen that reads them is a
 * shift screen choosing which drawer it is working.
 */
export async function GET(request: Request, context: RouteContext): Promise<Response> {
  const { path } = await context.params;
  const segments = path ?? [];
  if (segments.length === 0) return backendProxy(request, "listShifts");
  if (segments.length === 1 && segments[0] === "registers") return backendProxy(request, "listRegisters");
  if (segments.length === 1 && segments[0] === "current") return backendProxy(request, "getCurrentShift");
  if (segments.length === 1 && UUID.test(segments[0])) return backendProxy(request, "getShift", { pathParams: { shiftId: segments[0] } });
  return notFound(request);
}

/**
 * Opening a drawer, saving a register, and the four acts against an open shift: a cash movement, the blind count
 * that closes it, a manager's approval of the variance it recorded, and an X-read. Every shape is dispatched
 * explicitly, so a path from the browser can never choose a backend operation this console has no screen for.
 */
export async function POST(request: Request, context: RouteContext): Promise<Response> {
  const { path } = await context.params;
  const segments = path ?? [];
  if (segments.length === 0) return backendProxy(request, "openShift");
  // Adding a drawer, renaming one and retiring one are the same operation, told apart by the body.
  if (segments.length === 1 && segments[0] === "registers") return backendProxy(request, "saveRegister");
  if (segments.length !== 2 || !UUID.test(segments[0])) return notFound(request);
  const pathParams = { shiftId: segments[0] };
  if (segments[1] === "close") return backendProxy(request, "closeShift", { pathParams });
  if (segments[1] === "cash-movements") return backendProxy(request, "recordCashMovement", { pathParams });
  if (segments[1] === "variance-approval") return backendProxy(request, "approveShiftVariance", { pathParams });
  if (segments[1] === "x-reads") return backendProxy(request, "takeXRead", { pathParams });
  return notFound(request);
}
