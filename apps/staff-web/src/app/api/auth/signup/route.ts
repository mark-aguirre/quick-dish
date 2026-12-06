import { NextResponse } from "next/server";
import { clientAddress, isSameOriginMutation, problemResponse, readBoundedBody, safeRequestId } from "../../../../lib/request-guards";
import { logoutWithBackend, normalizeSlug, signupBrowserInputSchema, signupWithBackend } from "../../../../lib/staff-auth";
import { StaffConfigError, assertStaffConfig } from "../../../../lib/staff-env";
import { setSessionCookies } from "../../../../lib/staff-session";

export const dynamic = "force-dynamic";

const MAX_BODY_BYTES = 8192;

/** Creates a restaurant through the backend and keeps the returned session in HttpOnly cookies. */
export async function POST(request: Request): Promise<Response> {
  const requestId = safeRequestId(request);
  if (!isSameOriginMutation(request)) {
    return problemResponse(403, "origin-not-allowed", "This request didn't come from the QuickDish console.", requestId);
  }
  try {
    assertStaffConfig();
  } catch (error) {
    if (error instanceof StaffConfigError) {
      return problemResponse(503, "staff-unavailable", "Signup is unavailable right now.", requestId);
    }
    throw error;
  }

  const body = await readBoundedBody(request, MAX_BODY_BYTES);
  if (body.kind === "too-large") {
    return problemResponse(413, "payload-too-large", "That request is too large.", requestId);
  }
  if (body.kind === "invalid") {
    return problemResponse(400, "invalid-signup", "Check the details and try again.", requestId);
  }

  let json: unknown;
  try {
    json = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(body.bytes));
  } catch {
    json = undefined;
  }
  const input = signupBrowserInputSchema.safeParse(json);
  if (!input.success) {
    return problemResponse(400, "invalid-signup", "Check the details and try again.", requestId);
  }

  const { idempotencyKey, ...signup } = input.data;
  const restaurantSlug = normalizeSlug(signup.restaurantSlug);
  const clientIp = clientAddress(request);
  const outcome = await signupWithBackend(
    { ...signup, restaurantSlug },
    idempotencyKey,
    requestId,
    clientIp,
  );
  switch (outcome.kind) {
    case "invalid-signup":
      return problemResponse(400, "invalid-signup", "Check the details and try again.", requestId);
    case "conflict":
      return problemResponse(409, "restaurant-code-unavailable", "That restaurant code is already in use.", requestId);
    case "rate-limited":
      return problemResponse(429, "too-many-attempts", "Too many signup attempts. Try again later.", requestId, {
        retryAfterSeconds: outcome.retryAfterSeconds,
      });
    case "unavailable":
      return problemResponse(502, "staff-unavailable", "Signup is unavailable right now.", requestId);
    case "signed-in": {
      const { credentials } = outcome;
      if (!credentials.profile.roles.includes("ADMIN")) {
        await logoutWithBackend(restaurantSlug, credentials.refreshToken, requestId, clientIp);
        return problemResponse(502, "staff-unavailable", "Signup is unavailable right now.", requestId);
      }
      const response = new NextResponse(null, {
        status: 204,
        headers: { "Cache-Control": "no-store", "X-Request-ID": requestId },
      });
      setSessionCookies(response, credentials, restaurantSlug);
      return response;
    }
  }
}
