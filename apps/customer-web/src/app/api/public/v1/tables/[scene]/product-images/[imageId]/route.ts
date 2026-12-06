import { clientAddressFromForwardedFor } from "@quickdish/api-client";
import { fetchPublicProductImage, imageIdSchema, sceneSchema } from "../../../../../../../../lib/customer-api";
import type { ImageResult } from "../../../../../../../../lib/customer-api";

export const dynamic = "force-dynamic";

const PROBLEM_TYPE_PREFIX = "urn:quickdish:problem:";
/** The cache policy the contract promises for image bytes: an image id never changes its bytes. */
const IMAGE_CACHE_CONTROL = "public,max-age=31536000,immutable";

interface RouteContext {
  params: Promise<{ scene: string; imageId: string }>;
}

/**
 * Same-origin dish photo for the browser, at the exact path the menu's `imageUrl` names. The scene and
 * image id are validated first; the API origin is read from the runtime environment on each request.
 * Only a successful JPEG, PNG or WebP answer is streamed; any other backend answer becomes a fixed
 * problem document that carries none of the backend's text.
 */
export async function GET(request: Request, context: RouteContext): Promise<Response> {
  const { scene, imageId } = await context.params;
  const requestId = request.headers.get("x-request-id") ?? undefined;
  if (!sceneSchema.safeParse(scene).success || !imageIdSchema.safeParse(imageId).success) return problem(404, "image-not-found", "This image was not found.", requestId);
  const clientIp = clientAddressFromForwardedFor(request.headers.get("x-forwarded-for"));
  const result = await fetchPublicProductImage(scene, imageId, { requestId, clientIp, signal: request.signal });
  return respond(result);
}

function respond(result: ImageResult): Response {
  switch (result.kind) {
    case "image":
      return new Response(result.body, {
        status: 200,
        headers: {
          "Content-Type": result.contentType,
          "Cache-Control": IMAGE_CACHE_CONTROL,
          "X-Content-Type-Options": "nosniff",
          "X-Request-ID": result.requestId,
        },
      });
    case "not-found":
      return problem(404, "image-not-found", "This image was not found.", result.requestId);
    case "rate-limited":
      return problem(429, "too-many-requests", "Too many attempts. Try again shortly.", result.requestId, result.retryAfterSeconds);
    case "unavailable":
      return problem(502, "image-unavailable", "The image is unavailable right now.", result.requestId);
  }
}

function problem(status: number, code: string, title: string, requestId: string | undefined, retryAfterSeconds?: number): Response {
  const id = requestId && /^[A-Za-z0-9._-]{1,64}$/.test(requestId) ? requestId : crypto.randomUUID();
  const headers: Record<string, string> = {
    "Content-Type": "application/problem+json",
    "Cache-Control": "no-store",
    "X-Content-Type-Options": "nosniff",
    "X-Request-ID": id,
  };
  if (retryAfterSeconds !== undefined) headers["Retry-After"] = String(retryAfterSeconds);
  return new Response(JSON.stringify({ type: `${PROBLEM_TYPE_PREFIX}${code}`, title, status, requestId: id }), { status, headers });
}
