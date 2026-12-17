import { clientAddressFromForwardedFor } from "@quickdish/api-client";
import { sceneSchema } from "../../../../lib/customer-api";
import { problemResponse } from "../../../../lib/problem";
import { openOrJoinTab } from "../../../../lib/tab-api";
import { sameOrigin, tabCookie, tabFailureResponse } from "../../../../lib/tab-bff";

export const dynamic = "force-dynamic";

interface RouteContext {
  params: Promise<{ scene: string }>;
}

/**
 * Opens this table's tab for the browser, or joins the one already open. The tab token is kept in an
 * HttpOnly cookie named after the tab and is never put in the body, a header other than Set-Cookie, a log
 * line or an error; the browser is sent the tab itself only.
 */
export async function POST(request: Request, context: RouteContext): Promise<Response> {
  const { scene } = await context.params;
  const requestId = request.headers.get("x-request-id") ?? undefined;
  if (!sceneSchema.safeParse(scene).success) return problemResponse(404, "scene-not-found", "This table link is not valid.", requestId);
  if (!sameOrigin(request)) return problemResponse(403, "cross-site-request", "This request is not allowed.", requestId);
  const clientIp = clientAddressFromForwardedFor(request.headers.get("x-forwarded-for"));
  const result = await openOrJoinTab(scene, { requestId, clientIp, signal: request.signal });
  if (result.kind !== "session") return tabFailureResponse(result, requestId);
  const tabId = result.tab.publicId.toLowerCase();
  const headers = new Headers({ "Content-Type": "application/json", "Cache-Control": "no-store", "X-Request-ID": result.requestId });
  headers.append("Set-Cookie", tabCookie(tabId, result.tabToken));
  return new Response(JSON.stringify({ tab: result.tab }), { status: 200, headers });
}
