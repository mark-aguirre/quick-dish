import { clientAddressFromForwardedFor } from "@quickdish/api-client";
import { fetchPublicMenu, sceneSchema } from "../../../../lib/customer-api";
import type { MenuResult } from "../../../../lib/customer-api";

export const dynamic = "force-dynamic";

const PROBLEM_TYPE_PREFIX = "urn:quickdish:problem:";

interface RouteContext {
  params: Promise<{ scene: string }>;
}

/**
 * Same-origin menu for the browser. It calls only the public menu operation, forwards the caller's
 * request id and `If-None-Match`, and answers with the menu, a 304, or a fixed safe problem document.
 */
export async function GET(request: Request, context: RouteContext): Promise<Response> {
  const { scene } = await context.params;
  const requestId = request.headers.get("x-request-id") ?? undefined;
  if (!sceneSchema.safeParse(scene).success) return problem(404, "scene-not-found", "This table link is not valid.", requestId);

  const result = await fetchPublicMenu(scene, {
    requestId,
    ifNoneMatch: request.headers.get("if-none-match"),
    clientIp: clientAddressFromForwardedFor(request.headers.get("x-forwarded-for")),
    signal: request.signal,
  });
  return respond(result);
}

function respond(result: MenuResult): Response {
  switch (result.kind) {
    case "menu":
      return Response.json(result.menu, { headers: { ETag: result.etag, "Cache-Control": "no-cache", "X-Request-ID": result.requestId } });
    case "not-modified":
      return new Response(null, { status: 304, headers: { ETag: result.etag, "Cache-Control": "no-cache", "X-Request-ID": result.requestId } });
    case "not-found":
      return problem(404, "scene-not-found", "This ordering code is not available.", result.requestId);
    case "ordering-unavailable":
      return Response.json({
        tableLabel: result.tableLabel,
        chairLabel: result.chairLabel,
        message: `Ordering is unavailable for ${result.tableLabel} · ${result.chairLabel}. Please ask a staff member for assistance.`,
      }, { status: 423, headers: { "Cache-Control": "no-store", "X-Request-ID": result.requestId } });
    case "rate-limited":
      return problem(429, "too-many-requests", "Too many attempts. Try again shortly.", result.requestId, result.retryAfterSeconds);
    case "unavailable":
      return problem(502, "menu-unavailable", "The menu is unavailable right now.", result.requestId);
  }
}

function problem(status: number, code: string, title: string, requestId: string | undefined, retryAfterSeconds?: number): Response {
  const id = requestId && /^[A-Za-z0-9._-]{1,64}$/.test(requestId) ? requestId : crypto.randomUUID();
  const headers: Record<string, string> = { "Content-Type": "application/problem+json", "Cache-Control": "no-store", "X-Request-ID": id };
  if (retryAfterSeconds !== undefined) headers["Retry-After"] = String(retryAfterSeconds);
  return new Response(JSON.stringify({ type: `${PROBLEM_TYPE_PREFIX}${code}`, title, status, requestId: id }), { status, headers });
}
