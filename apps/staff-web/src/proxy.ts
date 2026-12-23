import { NextResponse } from "next/server";
import type { NextRequest } from "next/server";
import { problemResponse } from "./lib/request-guards";
import { REFRESH_COOKIE, SESSION_COOKIE } from "./lib/staff-cookie-names";

/**
 * First gate for every console route: a request needs the profile and refresh cookies to get past it. This
 * only checks that the cookies exist. The protected layout and pages verify the signed profile and its
 * expiry, and the BFF verifies it again on every call, so a forged cookie gets no further than this check.
 */
const PUBLIC_PATHS: ReadonlySet<string> = new Set([
  "/login",
  "/signup",
  "/invite",
  "/forgot-password",
  "/reset-password",
]);

export function proxy(request: NextRequest): NextResponse {
  const { pathname } = request.nextUrl;
  // The pages a person can reach without a session: signing in, creating a restaurant, and the three
  // credential pages a mailed link opens. /api/auth/** is their BFF and is passed through too.
  if (PUBLIC_PATHS.has(pathname) || pathname.startsWith("/api/auth/")) return NextResponse.next();
  if (request.cookies.get(SESSION_COOKIE)?.value && request.cookies.get(REFRESH_COOKIE)?.value) return NextResponse.next();

  if (pathname.startsWith("/api/")) {
    return problemResponse(401, "session-expired", "Your session has ended. Sign in again.", crypto.randomUUID());
  }
  const login = request.nextUrl.clone();
  login.pathname = "/login";
  login.search = "";
  return NextResponse.redirect(login);
}

export const config = {
  // `auth/*.png` is the sign-in page's artwork. It is public by design and is requested by a visitor who has
  // no session yet, so the images are exempt by file name rather than by prefix: a future `/auth/...` route
  // would still meet the gate above.
  matcher: ["/((?!_next/static|_next/image|assets/|auth/[^/]+\\.png|favicon.ico).*)"],
};