import { NextResponse } from "next/server";
import { clientAddress, isSameOriginMutation, problemResponse, readBoundedBody, safeRequestId } from "../../../../../lib/request-guards";
import { acceptInvitationWithBackend, invitationAcceptInputSchema, normalizeSlug } from "../../../../../lib/staff-auth";
import { StaffConfigError, assertStaffConfig } from "../../../../../lib/staff-env";

export const dynamic = "force-dynamic";

const MAX_BODY_BYTES = 4096;
/** The page must not be indexed and the link must not travel on in a referrer. */
const PRIVATE_HEADERS = { "Cache-Control": "no-store", "Referrer-Policy": "no-referrer", "X-Robots-Tag": "noindex" };

/**
 * Same-origin acceptance of a staff invitation. It calls only the declared accept operation, answers `204` with
 * no body, and sets no cookies: the person signs in afterwards, which also proves the password they just typed
 * works. Every failure is one of a few fixed problems, and the token never appears in a response.
 */
export async function POST(request: Request): Promise<Response> {
  const requestId = safeRequestId(request);
  if (!isSameOriginMutation(request)) return problemResponse(403, "origin-not-allowed", "This request didn't come from the QuickDish console.", requestId);
  try {
    assertStaffConfig();
  } catch (error) {
    if (error instanceof StaffConfigError) return problemResponse(503, "staff-unavailable", "Setting your password is unavailable right now.", requestId);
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
  const input = invitationAcceptInputSchema.safeParse(json);
  if (!input.success) return problemResponse(400, "invalid-request", "Use a password of at least 12 characters.", requestId);

  const outcome = await acceptInvitationWithBackend(
    { ...input.data, restaurantSlug: normalizeSlug(input.data.restaurantSlug) },
    requestId,
    clientAddress(request),
  );
  switch (outcome.kind) {
    case "invalid-link":
      return problemResponse(401, "staff-invitation-invalid", "This invitation link is invalid or has expired. Ask an administrator to send a new one.", requestId);
    case "invalid-password":
      return problemResponse(400, "invalid-request", "Use a password of at least 12 characters.", requestId);
    case "rate-limited":
      return problemResponse(429, "too-many-attempts", "Too many attempts. Try again later.", requestId, { retryAfterSeconds: outcome.retryAfterSeconds });
    case "unavailable":
      return problemResponse(502, "staff-unavailable", "Setting your password is unavailable right now.", requestId);
    case "done":
      return new NextResponse(null, { status: 204, headers: { ...PRIVATE_HEADERS, "X-Request-ID": requestId } });
  }
}
