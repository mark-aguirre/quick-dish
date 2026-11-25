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
 * True when a request may change state: it is a GET or HEAD (never state-changing here), or it comes from
 * this origin. A mutation needs an `Origin` header whose host is the host the request was sent to, and a
 * `Sec-Fetch-Site` of `same-origin` whenever the browser sends one. Cookies are SameSite=Strict as well;
 * this is the second layer.
 */
export function isSameOriginMutation(request: Request): boolean {
  if (SAFE_METHODS.has(request.method.toUpperCase())) return true;
  const fetchSite = request.headers.get("sec-fetch-site");
  if (fetchSite !== null && fetchSite !== "same-origin") return false;
  const origin = request.headers.get("origin");
  if (origin === null) return false;
  let originHost: string;
  try {
    originHost = new URL(origin).host;
  } catch {
    return false;
  }
  const expectedHost = request.headers.get("host") ?? new URL(request.url).host;
  return originHost === expectedHost;
}

export interface ProblemOptions {
  retryAfterSeconds?: number;
  errors?: ReadonlyArray<{ field: string; message: string }>;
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
