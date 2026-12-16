import { NextResponse } from "next/server";
import { backendProxy } from "../../../../lib/backend-proxy";
import { safeRequestId } from "../../../../lib/request-guards";
import type { StaffOperation } from "../../../../lib/backend-proxy";

type RouteContext = { params: Promise<{ path: string[] }> };

/** The console's own path for each report and each export, mapped to the one backend operation it may reach. */
const OPERATIONS: Readonly<Record<string, StaffOperation>> = {
  sales: "getSalesReport",
  "sales/export.csv": "exportSalesReport",
  breakdown: "getSalesBreakdown",
  "breakdown/export.csv": "exportSalesBreakdown",
  payments: "getPaymentReport",
  "payments/export.csv": "exportPaymentReport",
  "statutory-discounts": "getStatutoryReport",
  "statutory-discounts/export.csv": "exportStatutoryReport",
};

export async function GET(request: Request, context: RouteContext): Promise<Response> {
  const { path } = await context.params;
  const operation = Object.hasOwn(OPERATIONS, path.join("/")) ? OPERATIONS[path.join("/")] : undefined;
  if (operation) return backendProxy(request, operation);
  return NextResponse.json({ type: "urn:quickdish:problem:not-found", title: "Resource not found.", status: 404, requestId: safeRequestId(request) }, { status: 404, headers: { "Cache-Control": "no-store" } });
}
