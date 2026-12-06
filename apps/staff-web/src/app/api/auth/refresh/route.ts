import { NextResponse } from "next/server";
import { clientAddress, isSameOriginMutation, problemResponse, safeRequestId } from "../../../../lib/request-guards";
import { refreshSession, withValidSessionRefreshLease } from "../../../../lib/session-refresh";
import { StaffConfigError, assertStaffConfig } from "../../../../lib/staff-env";
import { REFRESH_COOKIE, clearSessionCookies, readCookie, readRequestSession, setSessionCookies } from "../../../../lib/staff-session";

export const dynamic = "force-dynamic";

/**
 * Same-origin session refresh. It shares the per-session singleflight with the BFF proxy, so a browser
 * refresh that overlaps a proxy refresh still presents the refresh token only once. Answers `204` with the
 * replacement cookies, `401` (cookies cleared) when the session is over, or `502` when the backend is down.
 */
export async function POST(request: Request): Promise<Response> {
  const requestId = safeRequestId(request);
  if (!isSameOriginMutation(request)) return problemResponse(403, "origin-not-allowed", "This request didn't come from the QuickDish console.", requestId);

  let session;
  try {
    assertStaffConfig();
    session = readRequestSession(request);
  } catch (error) {
    if (error instanceof StaffConfigError) return problemResponse(503, "staff-unavailable", "The restaurant service is unavailable right now.", requestId);
    throw error;
  }
  const refreshToken = readCookie(request, REFRESH_COOKIE);
  if (!session || !refreshToken) return ended(requestId);

  const outcome = await refreshSession(session.restaurantSlug, refreshToken, requestId, clientAddress(request));
  switch (outcome.kind) {
    case "logged-out":
    case "rejected":
      return ended(requestId);
    case "unavailable":
      return problemResponse(502, "staff-unavailable", "The restaurant service is unavailable right now.", requestId);
    case "refreshed": {
      const response = new NextResponse(null, { status: 204, headers: { "Cache-Control": "no-store", "X-Request-ID": requestId } });
      if (!withValidSessionRefreshLease(outcome.lease, () => setSessionCookies(response, outcome.credentials, session.restaurantSlug))) {
        return ended(requestId);
      }
      return response;
    }
  }
}

function ended(requestId: string): NextResponse {
  const response = problemResponse(401, "session-expired", "Your session has ended. Sign in again.", requestId);
  clearSessionCookies(response);
  return response;
}
