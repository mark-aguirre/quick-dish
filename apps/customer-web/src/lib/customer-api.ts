import { ApiClientError, ApiHttpError, createApiClient } from "@quickdish/api-client";
import type { components } from "@quickdish/api-client";
import { z } from "zod";

export type PublicMenu = components["schemas"]["PublicMenu"];

/** The contract's scene token: 32 URL-safe Base64 characters. */
export const sceneSchema = z.string().regex(/^[A-Za-z0-9_-]{32}$/);

/** The contract's ETag shape: the menu version and a short digest. */
const ETAG = /^"[0-9]+-[0-9a-f]{8}"$/;
const MAX_RETRY_AFTER_SECONDS = 3600;
const LOCAL_API_BASE_URL = "http://localhost:8080";

export type MenuResult =
  | { kind: "menu"; menu: PublicMenu; etag: string; requestId: string }
  | { kind: "not-modified"; etag: string; requestId: string }
  | { kind: "not-found"; requestId: string | undefined }
  | { kind: "rate-limited"; retryAfterSeconds: number | undefined; requestId: string }
  | { kind: "unavailable"; requestId: string | undefined };

export interface MenuRequest {
  requestId?: string;
  /** A previously returned ETag. Anything that is not one is ignored. */
  ifNoneMatch?: string | null;
  signal?: AbortSignal;
}

/** True when the value is an ETag this contract could have produced. */
export function isMenuEtag(value: string | null | undefined): value is string {
  return typeof value === "string" && ETAG.test(value);
}

/** The runtime API origin. Production never falls back to a local default. */
function apiBaseUrl(): string {
  const configured = process.env.QUICKDISH_API_BASE_URL;
  if (configured) return configured;
  if (process.env.NODE_ENV === "production") throw new Error("QUICKDISH_API_BASE_URL must be set.");
  return LOCAL_API_BASE_URL;
}

/**
 * Reads the menu of the table behind a scene token. This is the only backend operation the customer app
 * calls here: the path is fixed by the generated contract, the base URL comes from server configuration
 * and the scene is validated first. Backend problems are reduced to a kind; their text is never passed on.
 */
export async function fetchPublicMenu(scene: string, request: MenuRequest = {}): Promise<MenuResult> {
  if (!sceneSchema.safeParse(scene).success) return { kind: "not-found", requestId: undefined };
  const client = createApiClient({
    baseUrl: apiBaseUrl(),
    fetchImpl: noStoreFetch,
  });
  try {
    const result = await client.request("get", "/api/public/v1/tables/{scene}/menu", {
      pathParams: { scene },
      headers: isMenuEtag(request.ifNoneMatch) ? { "If-None-Match": request.ifNoneMatch } : undefined,
      requestId: request.requestId,
      signal: request.signal,
    });
    const etag = result.headers.get("ETag");
    if (!isMenuEtag(etag)) return { kind: "unavailable", requestId: result.requestId };
    if (result.status === 304) return { kind: "not-modified", etag, requestId: result.requestId };
    if (!result.data) return { kind: "unavailable", requestId: result.requestId };
    return { kind: "menu", menu: result.data, etag, requestId: result.requestId };
  } catch (error) {
    if (error instanceof ApiHttpError) {
      if (error.status === 404) return { kind: "not-found", requestId: error.requestId };
      if (error.status === 429) return { kind: "rate-limited", retryAfterSeconds: parseRetryAfter(error.headers.get("Retry-After")), requestId: error.requestId };
      return { kind: "unavailable", requestId: error.requestId };
    }
    if (error instanceof ApiClientError) return { kind: "unavailable", requestId: error.requestId };
    throw error;
  }
}

const noStoreFetch: typeof fetch = (input, init) => fetch(input, { ...init, cache: "no-store" });

/** The contract's image id: a lowercase UUID. */
export const imageIdSchema = z.string().regex(/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/);

const IMAGE_CONTENT_TYPES = new Set(["image/jpeg", "image/png", "image/webp"]);

export type ImageResult =
  | { kind: "image"; body: ReadableStream<Uint8Array>; contentType: string; requestId: string }
  | { kind: "not-found"; requestId: string | undefined }
  | { kind: "rate-limited"; retryAfterSeconds: number | undefined; requestId: string }
  | { kind: "unavailable"; requestId: string | undefined };

/**
 * Reads one dish photo of the table's restaurant. The API origin is read from server configuration on
 * every call; a missing or invalid value in production is reported as `unavailable` (never a local
 * default). Only a 200 with a JPEG, PNG or WebP content type yields bytes; every other backend answer is
 * reduced to a kind and its body is discarded.
 */
export async function fetchPublicProductImage(scene: string, imageId: string, request: Pick<MenuRequest, "requestId" | "signal"> = {}): Promise<ImageResult> {
  if (!sceneSchema.safeParse(scene).success || !imageIdSchema.safeParse(imageId).success) return { kind: "not-found", requestId: undefined };
  try {
    const client = createApiClient({ baseUrl: apiBaseUrl(), fetchImpl: noStoreFetch });
    const result = await client.requestRaw("get", "/api/public/v1/tables/{scene}/product-images/{imageId}", {
      pathParams: { scene, imageId },
      accept: "image/jpeg, image/png, image/webp",
      requestId: request.requestId,
      signal: request.signal,
    });
    const contentType = result.headers.get("Content-Type")?.split(";")[0]?.trim().toLowerCase() ?? "";
    if (result.status !== 200 || !result.response.body || !IMAGE_CONTENT_TYPES.has(contentType)) {
      await result.response.body?.cancel();
      return { kind: "unavailable", requestId: result.requestId };
    }
    return { kind: "image", body: result.response.body, contentType, requestId: result.requestId };
  } catch (error) {
    if (error instanceof ApiHttpError) {
      if (error.status === 404) return { kind: "not-found", requestId: error.requestId };
      if (error.status === 429) return { kind: "rate-limited", retryAfterSeconds: parseRetryAfter(error.headers.get("Retry-After")), requestId: error.requestId };
      return { kind: "unavailable", requestId: error.requestId };
    }
    if (error instanceof ApiClientError) return { kind: "unavailable", requestId: error.requestId };
    if (error instanceof Error && error.name === "AbortError") throw error;
    return { kind: "unavailable", requestId: undefined };
  }
}

function parseRetryAfter(value: string | null): number | undefined {
  if (value === null || !/^\d{1,5}$/.test(value)) return undefined;
  const seconds = Number(value);
  return seconds >= 1 ? Math.min(seconds, MAX_RETRY_AFTER_SECONDS) : undefined;
}
