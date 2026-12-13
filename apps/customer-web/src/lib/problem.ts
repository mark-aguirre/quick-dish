const PROBLEM_TYPE_PREFIX = "urn:quickdish:problem:";
const SAFE_REQUEST_ID = /^[A-Za-z0-9._-]{1,64}$/;

/**
 * A fixed RFC 9457 problem response. The title is written by this app, never taken from a backend, and the
 * response is never cached. A well-formed caller request id is echoed; anything else is replaced. The
 * optional `detail` carries diner-safe text the caller has already bounded and cleaned: today that is only
 * the restaurant's own paused-ordering message, which is rendered as text and never as markup.
 */
export function problemResponse(status: number, code: string, title: string, requestId: string | undefined, extraHeaders: Record<string, string> = {}, detail?: string): Response {
  const id = requestId !== undefined && SAFE_REQUEST_ID.test(requestId) ? requestId : crypto.randomUUID();
  return new Response(JSON.stringify({ type: `${PROBLEM_TYPE_PREFIX}${code}`, title, status, detail, requestId: id }), {
    status,
    headers: { "Content-Type": "application/problem+json", "Cache-Control": "no-store", "X-Request-ID": id, ...extraHeaders },
  });
}

/** `Retry-After` as the bounded whole seconds a problem response may carry. */
export function retryAfterHeader(seconds: number | undefined): Record<string, string> {
  return seconds === undefined ? {} : { "Retry-After": String(seconds) };
}
