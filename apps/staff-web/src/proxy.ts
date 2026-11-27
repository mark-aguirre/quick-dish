import { NextResponse } from "next/server";
import type { NextRequest } from "next/server";
import { problemResponse } from "./lib/request-guards";
import { REFRESH_COOKIE, SESSION_COOKIE } from "./lib/staff-cookie-names";

/**
 * First gate for every console route: a request needs the profile and refresh cookies to get past it. This
 * only checks that the cookies exist. The protected layout and pages verify the signed profile and its
 * expiry, and the BFF verifies it again on every call, so a forged cookie gets no further than this check.
 */
export function proxy(request: NextRequest): NextResponse {
  const { pathname } = request.nextUrl;
  if (pathname === "/login" || pathname === "/signup" || pathname.startsWith("/api/auth/")) return NextResponse.next();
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
  matcher: ["/((?!_next/static|_next/image|assets/|favicon.ico).*)"],
};