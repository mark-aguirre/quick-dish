import { NextResponse } from "next/server";
import { clientAddress, isSameOriginMutation, problemResponse, readBoundedBody, safeRequestId } from "../../../../lib/request-guards";
import { loginInputSchema, loginWithBackend, logoutWithBackend, normalizeSlug } from "../../../../lib/staff-auth";
import { StaffConfigError, assertStaffConfig } from "../../../../lib/staff-env";
import { setSessionCookies } from "../../../../lib/staff-session";

export const dynamic = "force-dynamic";

const MAX_BODY_BYTES = 4096;

/**
 * Same-origin staff sign-in. It calls only the generated login operation, answers `204` with the three
 * HttpOnly session cookies, and never returns a token or backend text to the browser: every failure is one
 * of a few fixed problems.
 */
export async function POST(request: Request): Promise<Response> {
  const requestId = safeRequestId(request);
  if (!isSameOriginMutation(request)) return problemResponse(403, "origin-not-allowed", "This request didn't come from the QuickDish console.", requestId);
  try {
    assertStaffConfig();
  } catch (error) {
    if (error instanceof StaffConfigError) return problemResponse(503, "staff-unavailable", "Sign-in is unavailable right now.", requestId);
    throw error;
  }

  const body = await readBoundedBody(request, MAX_BODY_BYTES);
  if (body.kind === "too-large") return problemResponse(413, "payload-too-large", "That request is too large.", requestId);
  if (body.kind === "invalid") return problemResponse(400, "invalid-request", "Enter your restaurant code, email and password.", requestId);

  let json: unknown;
  try {
    json = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(body.bytes));
  } catch {
    json = undefined;
  }
  const input = loginInputSchema.safeParse(json);
  if (!input.success) return problemResponse(400, "invalid-request", "Enter your restaurant code, email and password.", requestId);

  const restaurantSlug = normalizeSlug(input.data.restaurantSlug);
  const clientIp = clientAddress(request);
  const outcome = await loginWithBackend({ ...input.data, restaurantSlug }, requestId, clientIp);
  switch (outcome.kind) {
    case "invalid-credentials":
      return problemResponse(401, "invalid-credentials", "The restaurant code, email or password is incorrect.", requestId);
    case "rate-limited":
      return problemResponse(429, "too-many-attempts", "Too many sign-in attempts. Try again later.", requestId, { retryAfterSeconds: outcome.retryAfterSeconds });
    case "unavailable":
      return problemResponse(502, "staff-unavailable", "Sign-in is unavailable right now.", requestId);
    case "signed-in": {
      const { credentials } = outcome;
      if (credentials.profile.roles.length === 0) {
        await logoutWithBackend(restaurantSlug, credentials.refreshToken, requestId, clientIp);
        return problemResponse(403, "no-console-access", "This account can't use the staff console.", requestId);
      }
      const response = new NextResponse(null, { status: 204, headers: { "Cache-Control": "no-store", "X-Request-ID": requestId } });
      setSessionCookies(response, credentials, restaurantSlug);
      return response;
    }
  }
}
