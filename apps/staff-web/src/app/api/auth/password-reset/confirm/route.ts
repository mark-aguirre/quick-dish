import { NextResponse } from "next/server";
import { clientAddress, isSameOriginMutation, problemResponse, readBoundedBody, safeRequestId } from "../../../../../lib/request-guards";
import { confirmPasswordResetWithBackend, normalizeSlug, passwordResetConfirmInputSchema } from "../../../../../lib/staff-auth";
import { StaffConfigError, assertStaffConfig } from "../../../../../lib/staff-env";

export const dynamic = "force-dynamic";

const MAX_BODY_BYTES = 4096;
const PRIVATE_HEADERS = { "Cache-Control": "no-store", "Referrer-Policy": "no-referrer", "X-Robots-Tag": "noindex" };

/**
 * Same-origin completion of a staff password reset. It answers `204` and sets no cookies; the backend revokes
 * every earlier session of that account, so the person signs in again with the password they just chose.
 */
export async function POST(request: Request): Promise<Response> {
  const requestId = safeRequestId(request);
  if (!isSameOriginMutation(request)) return problemResponse(403, "origin-not-allowed", "This request didn't come from the QuickDish console.", requestId);
  try {
    assertStaffConfig();
  } catch (error) {
    if (error instanceof StaffConfigError) return problemResponse(503, "staff-unavailable", "Password reset is unavailable right now.", requestId);
    throw error;
  }

  const body = await readBoundedBody(request, MAX_BODY_BYTES);
  if (body.kind === "too-large") return problemResponse(413, "payload-too-large", "That request is too large.", requestId);
  if (body.kind === "invalid") return problemResponse(400, "invalid-request", "Use a password of at least 12 characters.", requestId);

  let json: unknown;
  try {
    json = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(body.bytes));
  } catch {
    json = undefined;
  }
  const input = passwordResetConfirmInputSchema.safeParse(json);
  if (!input.success) return problemResponse(400, "invalid-request", "Use a password of at least 12 characters.", requestId);

  const outcome = await confirmPasswordResetWithBackend(
    { ...input.data, restaurantSlug: normalizeSlug(input.data.restaurantSlug) },
    requestId,
    clientAddress(request),
  );
  switch (outcome.kind) {
    case "invalid-link":
      return problemResponse(401, "staff-reset-invalid", "This reset link is invalid or has expired. Ask for a new one.", requestId);
    case "invalid-password":
      return problemResponse(400, "invalid-request", "Use a password of at least 12 characters.", requestId);
    case "rate-limited":
      return problemResponse(429, "too-many-attempts", "Too many attempts. Try again later.", requestId, { retryAfterSeconds: outcome.retryAfterSeconds });
    case "unavailable":
      return problemResponse(502, "staff-unavailable", "Password reset is unavailable right now.", requestId);
    case "done":
      return new NextResponse(null, { status: 204, headers: { ...PRIVATE_HEADERS, "X-Request-ID": requestId } });
  }
}
