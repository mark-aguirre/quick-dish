import { clientAddressFromForwardedFor } from "@quickdish/api-client";
import { NextResponse } from "next/server";

const SAFE_REQUEST_ID = /^[A-Za-z0-9._-]{1,64}$/;
const PROBLEM_TYPE_PREFIX = "urn:quickdish:problem:";
const SAFE_METHODS = new Set(["GET", "HEAD"]);
const MAX_RETRY_AFTER_SECONDS = 3600;

/** The caller's `X-Request-ID` when it is well formed, otherwise a fresh one. */
export function safeRequestId(request: Request): string {
  const supplied = request.headers.get("x-request-id");
  return supplied !== null && SAFE_REQUEST_ID.test(supplied) ? supplied : crypto.randomUUID();
}

/**
 * The staff member's own address, as the ingress put it on the request, or `undefined` when the header does
 * not name exactly one. Forwarding it is what makes the API's limits and login throttle count this browser
 * rather than this app's container. One spelling for every handler here.
 */
export function clientAddress(request: Request): string | undefined {
  return clientAddressFromForwardedFor(request.headers.get("x-forwarded-for"));
}

/**
 * True when a request may change state: it is a GET or HEAD (never state-changing here), or it comes from
 * this origin. A mutation needs an `Origin` header whose scheme and host match the request, and a
 * `Sec-Fetch-Site` of `same-origin` whenever the browser sends one. Cookies are SameSite=Strict as well;
 * this is the second layer.
 */
export function isSameOriginMutation(request: Request): boolean {
  if (SAFE_METHODS.has(request.method.toUpperCase())) return true;
  const fetchSite = request.headers.get("sec-fetch-site");
  if (fetchSite !== null && fetchSite !== "same-origin") return false;
  const origin = request.headers.get("origin");
  if (origin === null) return false;
  const expectedHost = request.headers.get("x-forwarded-host") ?? request.headers.get("host") ?? new URL(request.url).host;
  const forwardedProtocol = request.headers.get("x-forwarded-proto");
  const expectedProtocol = forwardedProtocol === "http" || forwardedProtocol === "https"
    ? `${forwardedProtocol}:`
    : new URL(request.url).protocol;
  try {
    return new URL(origin).origin === new URL(`${expectedProtocol}//${expectedHost}`).origin;
  } catch {
    return false;
  }
}

export interface ProblemOptions {
  retryAfterSeconds?: number;
  errors?: ReadonlyArray<{ field: string; message: string }>;
}

export type BoundedBodyResult = { kind: "read"; bytes: ArrayBuffer } | { kind: "too-large" } | { kind: "invalid" };

const CONTENT_LENGTH = /^(0|[1-9]\d*)$/;

/** Reads at most `maxBytes`, rejecting malformed length metadata and any mismatch with the bytes received. */
export async function readBoundedBody(request: Request, maxBytes: number): Promise<BoundedBodyResult> {
  const contentLength = request.headers.get("content-length");
  let declaredLength: number | undefined;
  if (contentLength !== null) {
    if (!CONTENT_LENGTH.test(contentLength)) return { kind: "invalid" };
    declaredLength = Number(contentLength);
    if (!Number.isSafeInteger(declaredLength)) return { kind: "invalid" };
    if (declaredLength > maxBytes) return { kind: "too-large" };
  }

  if (request.body === null) {
    return declaredLength === undefined || declaredLength === 0 ? { kind: "read", bytes: new ArrayBuffer(0) } : { kind: "invalid" };
  }

  const reader = request.body.getReader();
  const chunks: Uint8Array[] = [];
  let received = 0;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      received += value.byteLength;
      if (received > maxBytes) {
        await reader.cancel();
        return { kind: "too-large" };
      }
      chunks.push(value);
    }
  } catch {
    return { kind: "invalid" };
  }

  if (declaredLength !== undefined && declaredLength !== received) return { kind: "invalid" };
  const bytes = new Uint8Array(received);
  let offset = 0;
  for (const chunk of chunks) {
    bytes.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return { kind: "read", bytes: bytes.buffer };
}

/** A fixed, safe problem document: it carries only the text written here, never backend text. */
export function problemResponse(status: number, code: string, title: string, requestId: string, options: ProblemOptions = {}): NextResponse {
  const body: Record<string, unknown> = { type: `${PROBLEM_TYPE_PREFIX}${code}`, title, status, requestId };
  if (options.errors && options.errors.length > 0) body.errors = options.errors;
  const headers: Record<string, string> = { "Content-Type": "application/problem+json", "Cache-Control": "no-store", "X-Request-ID": requestId };
  if (options.retryAfterSeconds !== undefined) headers["Retry-After"] = String(options.retryAfterSeconds);
  return new NextResponse(JSON.stringify(body), { status, headers });
}

/** A `Retry-After` value in whole seconds, bounded, or `undefined` when it is absent or not a plain number. */
export function parseRetryAfter(value: string | null): number | undefined {
  if (value === null || !/^\d{1,5}$/.test(value)) return undefined;
  const seconds = Number(value);
  return seconds >= 1 ? Math.min(seconds, MAX_RETRY_AFTER_SECONDS) : undefined;
}
