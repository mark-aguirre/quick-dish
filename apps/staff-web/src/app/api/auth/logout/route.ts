import { NextResponse } from "next/server";
import { clientAddress, isSameOriginMutation, problemResponse, safeRequestId } from "../../../../lib/request-guards";
import { logoutSession } from "../../../../lib/session-refresh";
import { REFRESH_COOKIE, clearSessionCookies, readCookie, readRequestSession } from "../../../../lib/staff-session";

export const dynamic = "force-dynamic";

/**
 * Same-origin sign-out. It asks the backend to revoke the session family when it can, and always clears all
 * three cookies, so a backend outage, a missing session or a broken configuration never leaves a browser
 * signed in.
 */
export async function POST(request: Request): Promise<Response> {
  const requestId = safeRequestId(request);
  if (!isSameOriginMutation(request)) return problemResponse(403, "origin-not-allowed", "This request didn't come from the QuickDish console.", requestId);

  const refreshToken = readCookie(request, REFRESH_COOKIE);
  if (refreshToken) {
    try {
      const session = readRequestSession(request);
      if (session) await logoutSession(session.restaurantSlug, refreshToken, requestId, clientAddress(request));
    } catch {
      // A broken configuration cannot identify the session; the cookies are cleared below regardless.
    }
  }
  const response = new NextResponse(null, { status: 204, headers: { "Cache-Control": "no-store", "X-Request-ID": requestId } });
  clearSessionCookies(response);
  return response;
}
