import { NextResponse } from "next/server";
import { backendProxy } from "../../../../../../lib/backend-proxy";
import { safeRequestId } from "../../../../../../lib/request-guards";
type Context = { params: Promise<{ orderId: string }> };
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
export async function POST(request: Request, context: Context): Promise<Response> {
  const { orderId } = await context.params;
  if (!UUID.test(orderId)) return NextResponse.json({ type: "urn:quickdish:problem:not-found", title: "Resource not found.", status: 404, requestId: safeRequestId(request) }, { status: 404, headers: { "Cache-Control": "no-store" } });
  return backendProxy(request, "transitionKitchenOrder", { pathParams: { orderId } });
}
