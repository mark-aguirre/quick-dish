import { NextResponse } from "next/server";
import { clientAddress, isSameOriginMutation, problemResponse, readBoundedBody, safeRequestId } from "../../../../lib/request-guards";
import { normalizeSlug, passwordResetInputSchema, requestPasswordResetWithBackend } from "../../../../lib/staff-auth";
import { StaffConfigError, assertStaffConfig } from "../../../../lib/staff-env";

export const dynamic = "force-dynamic";

const MAX_BODY_BYTES = 4096;
const PRIVATE_HEADERS = { "Cache-Control": "no-store", "Referrer-Policy": "no-referrer", "X-Robots-Tag": "noindex" };

/**
 * Same-origin request for a staff password-reset link. It answers `202` whether or not the restaurant code and
 * email name an account, exactly as the backend does, so neither this route nor the page behind it can be used to
 * find out which accounts exist.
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
  if (body.kind === "invalid") return problemResponse(400, "invalid-request", "Enter your restaurant code and email.", requestId);

  let json: unknown;
  try {
    json = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(body.bytes));
  } catch {
    json = undefined;
  }
  const input = passwordResetInputSchema.safeParse(json);
  if (!input.success) return problemResponse(400, "invalid-request", "Enter your restaurant code and email.", requestId);

  const outcome = await requestPasswordResetWithBackend(
    { ...input.data, restaurantSlug: normalizeSlug(input.data.restaurantSlug) },
    requestId,
    clientAddress(request),
  );
  switch (outcome.kind) {
    case "rate-limited":
      return problemResponse(429, "too-many-attempts", "Too many reset requests. Try again later.", requestId, { retryAfterSeconds: outcome.retryAfterSeconds });
    case "unavailable":
      return problemResponse(502, "staff-unavailable", "Password reset is unavailable right now.", requestId);
    default:
      // Including "invalid-link" and "invalid-password", which this operation cannot answer: one accepted status.
      return new NextResponse(null, { status: 202, headers: { ...PRIVATE_HEADERS, "X-Request-ID": requestId } });
  }
}
