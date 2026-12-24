import { NextResponse } from "next/server";
import { recordDemoSignIn } from "./demo-throttle";
import { clientAddress, isSameOriginMutation, problemResponse, safeRequestId } from "./request-guards";
import type { StaffRole } from "./staff-access";
import { loginWithBackend, logoutWithBackend } from "./staff-auth";
import { demoLoginSettings } from "./staff-demo";
import type { DemoExperience } from "./staff-demo";
import { StaffConfigError, assertStaffConfig } from "./staff-env";
import { setSessionCookies } from "./staff-session";

const UNAVAILABLE = "The demo isn't available right now.";

function sameRoles(held: readonly StaffRole[], expected: readonly StaffRole[]): boolean {
  // An exact set, not a superset: a mistyped address that happens to name a real administrator who also
  // holds DEMO must not become a demo session, even though the API would refuse its writes.
  const heldSet = new Set(held);
  return heldSet.size === expected.length && expected.every((role) => heldSet.has(role));
}

/**
 * Starts one public read-only demo session. It takes **no input at all** beyond the experience its route
 * names as a constant: the restaurant, the account and its password come from server configuration, so the
 * browser never sees a credential and cannot ask for a demo session in a live tenant, nor for an experience
 * this deployment did not configure. On success it answers `204` with the same three HttpOnly cookies as a
 * real sign-in, because it is a real sign-in — under the `DEMO` role, which the API refuses every write to.
 *
 * When this experience is not configured the answer is `404`: a feature nobody turned on must not advertise
 * itself, and the sign-in page drops the choice rather than leaving a control that cannot work.
 */
export async function startDemoSession(request: Request, experience: DemoExperience): Promise<Response> {
  const requestId = safeRequestId(request);
  if (!isSameOriginMutation(request)) {
    return problemResponse(403, "origin-not-allowed", "This request didn't come from the QuickDish console.", requestId);
  }

  const settings = demoLoginSettings(experience);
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

  const { restaurantSlug, email, password, expectedRoles } = settings;
  const outcome = await loginWithBackend({ restaurantSlug, email, password }, requestId, clientIp);
  switch (outcome.kind) {
    case "invalid-credentials":
      // Operator fault, not the visitor's: the seed never ran here, or the password was rotated on one side.
      console.error(`[staff-web] The ${experience} demo account cannot sign in; check the seed and its configured password. requestId=${requestId}`);
      return problemResponse(503, "demo-unavailable", UNAVAILABLE, requestId);
    case "rate-limited":
    case "unavailable":
      console.warn(`[staff-web] The demo sign-in could not be served by the API experience=${experience} outcome=${outcome.kind} requestId=${requestId}`);
      return problemResponse(503, "demo-unavailable", UNAVAILABLE, requestId);
    case "signed-in": {
      const { credentials } = outcome;
      // The invariant that stops a mistyped visitor email from handing an anonymous visitor a real session.
      // This route is the only layer that knows the session was minted for nobody in particular.
      if (!sameRoles(credentials.profile.roles, expectedRoles)) {
        console.error(`[staff-web] The configured ${experience} demo account does not hold exactly the expected read-only roles. requestId=${requestId}`);
        await logoutWithBackend(restaurantSlug, credentials.refreshToken, requestId, clientIp);
        return problemResponse(503, "demo-unavailable", UNAVAILABLE, requestId);
      }
      const response = new NextResponse(null, { status: 204, headers: { "Cache-Control": "no-store", "X-Request-ID": requestId } });
      setSessionCookies(response, credentials, restaurantSlug);
      return response;
    }
  }
}
