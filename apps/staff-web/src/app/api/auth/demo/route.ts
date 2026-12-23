import { NextResponse } from "next/server";
import { recordDemoSignIn } from "../../../../lib/demo-throttle";
import { clientAddress, isSameOriginMutation, problemResponse, safeRequestId } from "../../../../lib/request-guards";
import { loginWithBackend, logoutWithBackend } from "../../../../lib/staff-auth";
import { demoLoginSettings } from "../../../../lib/staff-demo";
import { StaffConfigError, assertStaffConfig } from "../../../../lib/staff-env";
import { setSessionCookies } from "../../../../lib/staff-session";

export const dynamic = "force-dynamic";

const UNAVAILABLE = "The demo isn't available right now.";

/**
 * Starts the public read-only demo session. It takes **no input at all**: the restaurant, the account and its
 * password come from server configuration, so the browser never sees a credential and cannot ask for a demo
 * session in a live tenant. On success it answers `204` with the same three HttpOnly cookies as a real
 * sign-in, because it is a real sign-in — under the `DEMO` role, which the API refuses every write to.
 *
 * When the demo is off the answer is `404`: a feature nobody turned on must not advertise itself.
 */
export async function POST(request: Request): Promise<Response> {
  const requestId = safeRequestId(request);
  if (!isSameOriginMutation(request)) {
    return problemResponse(403, "origin-not-allowed", "This request didn't come from the QuickDish console.", requestId);
  }

  const settings = demoLoginSettings();
  if (!settings) return problemResponse(404, "not-found", "That page isn't available.", requestId);

  try {
    assertStaffConfig();
  } catch (error) {
    if (error instanceof StaffConfigError) return problemResponse(503, "demo-unavailable", UNAVAILABLE, requestId);
    throw error;
  }

  const clientIp = clientAddress(request);
  const throttle = recordDemoSignIn(clientIp);
  if (!throttle.allowed) {
    console.info(`[staff-web] Demo sign-in refused by the per-address window client=${throttle.key} requestId=${requestId}`);
    return problemResponse(429, "too-many-attempts", "Too many demo sessions from here. Try again later.", requestId, {
      retryAfterSeconds: throttle.retryAfterSeconds,
    });
  }

  const { restaurantSlug, email, password } = settings;
  const outcome = await loginWithBackend({ restaurantSlug, email, password }, requestId, clientIp);
  switch (outcome.kind) {
    case "invalid-credentials":
      // Operator fault, not the visitor's: the seed never ran here, or the password was rotated on one side.
      console.error(`[staff-web] The demo visitor account cannot sign in; check the seed and QUICKDISH_DEMO_VISITOR_PASSWORD. requestId=${requestId}`);
      return problemResponse(503, "demo-unavailable", UNAVAILABLE, requestId);
    case "rate-limited":
    case "unavailable":
      console.warn(`[staff-web] The demo sign-in could not be served by the API outcome=${outcome.kind} requestId=${requestId}`);
      return problemResponse(503, "demo-unavailable", UNAVAILABLE, requestId);
    case "signed-in": {
      const { credentials } = outcome;
      // The invariant that stops a mistyped visitor email from handing an anonymous visitor a real session.
      // This route is the only layer that knows the session was minted for nobody in particular.
      if (credentials.profile.roles.length !== 1 || credentials.profile.roles[0] !== "DEMO") {
        console.error(`[staff-web] The configured demo account is not read-only; QUICKDISH_DEMO_VISITOR_EMAIL must name a DEMO account. requestId=${requestId}`);
        await logoutWithBackend(restaurantSlug, credentials.refreshToken, requestId, clientIp);
        return problemResponse(503, "demo-unavailable", UNAVAILABLE, requestId);
      }
      const response = new NextResponse(null, { status: 204, headers: { "Cache-Control": "no-store", "X-Request-ID": requestId } });
      setSessionCookies(response, credentials, restaurantSlug);
      return response;
    }
  }
}
