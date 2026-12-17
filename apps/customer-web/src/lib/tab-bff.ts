import { TAB_TOKEN_PATTERN } from "../features/tab/tab-schema";
import { DEFAULT_ORDERING_PAUSED_MESSAGE, ORDERING_PAUSED_CODE } from "./ordering-paused";
import { problemResponse, retryAfterHeader } from "./problem";
import type { TabFailure } from "./tab-api";

/** The tab token cookie lives for one dinner service; a tab older than that has been closed by staff. */
export const TAB_COOKIE_MAX_AGE_SECONDS = 43_200;

/** The cookie that holds one tab's capability, named after the tab exactly as `qd_order_{orderId}` is. */
export function tabCookieName(tabId: string): string {
  return `qd_tab_${tabId.toLowerCase()}`;
}

/**
 * The value of `qd_tab_{tabId}` when it is present exactly once and shaped like a tab token. A missing,
 * duplicated or malformed cookie reads as no token at all, which every route answers as a plain 404.
 */
export function readTabToken(cookieHeader: string | null, tabId: string): string | undefined {
  if (!cookieHeader) return undefined;
  const wanted = tabCookieName(tabId);
  const values: string[] = [];
  for (const part of cookieHeader.split(";")) {
    const separator = part.indexOf("=");
    if (separator === -1) continue;
    if (part.slice(0, separator).trim() === wanted) values.push(part.slice(separator + 1).trim());
  }
  const [value] = values;
  return values.length === 1 && value !== undefined && TAB_TOKEN_PATTERN.test(value) ? value : undefined;
}

/** The Set-Cookie line that keeps a tab token out of the browser's reach. */
export function tabCookie(tabId: string, tabToken: string): string {
  return `${tabCookieName(tabId)}=${tabToken}; HttpOnly; Secure; SameSite=Lax; Path=/; Max-Age=${TAB_COOKIE_MAX_AGE_SECONDS}`;
}

/**
 * What each refusal the tab routes can answer says to the diner. Every sentence is written here, in sentence
 * case and the active voice, so no backend prose reaches a phone and a code this app does not know still
 * gets a sentence a diner can act on.
 */
const CONFLICT_TITLES: Readonly<Record<string, string>> = {
  "tab-settling": "Your table is settling its bill. Pay the shares first, or cancel the split to order again.",
  "tab-closed": "This tab is closed. Order again to open a new one.",
  "tab-not-open": "This tab is no longer open.",
  "tab-split-exists": "This tab already has a split. Cancel it before splitting again.",
  "tab-split-paid": "Someone has already paid a share, so this split can't be cancelled.",
  "tab-share-not-payable": "This share can't be paid.",
  "tab-overpayment": "This tab is already paid in full.",
  "product-sold-out": "One of these dishes just sold out. Change your round and send it again.",
  "request-key-reused": "That request was already used for something else. Try again.",
};

const CONFLICT_FALLBACK = "Your tab has changed. Refresh to see where it stands.";

/** The one response each tab failure becomes. Nothing here is taken from the backend except the pause note. */
export function tabFailureResponse(failure: TabFailure, requestId: string | undefined): Response {
  switch (failure.kind) {
    case "invalid-request":
      return problemResponse(400, "invalid-request", "That request could not be read.", failure.requestId ?? requestId);
    case "not-found":
      return problemResponse(404, "tab-not-found", "This tab was not found.", failure.requestId ?? requestId);
    case "conflict": {
      const code = failure.code !== undefined && Object.hasOwn(CONFLICT_TITLES, failure.code) ? failure.code : "tab-conflict";
      return problemResponse(409, code, CONFLICT_TITLES[code] ?? CONFLICT_FALLBACK, failure.requestId ?? requestId);
    }
    case "unprocessable":
      return problemResponse(422, "tab-unprocessable", "This split can't be priced as asked.", failure.requestId ?? requestId);
    case "ordering-paused":
      return problemResponse(423, ORDERING_PAUSED_CODE, "Ordering is paused.", failure.requestId ?? requestId, {}, failure.message ?? DEFAULT_ORDERING_PAUSED_MESSAGE);
    case "rate-limited":
      return problemResponse(429, "too-many-requests", "Too many attempts. Try again shortly.", failure.requestId ?? requestId, retryAfterHeader(failure.retryAfterSeconds));
    case "busy":
      return problemResponse(503, "tab-busy", "Payment is busy. Try again shortly.", failure.requestId ?? requestId, retryAfterHeader(failure.retryAfterSeconds));
    case "unavailable":
      return problemResponse(502, "tab-unavailable", "Your tab is unavailable right now.", failure.requestId ?? requestId);
  }
}

/** True when the browser request came from this app, which every tab mutation requires. */
export function sameOrigin(request: Request): boolean {
  const site = request.headers.get("sec-fetch-site");
  return site === null || site === "same-origin";
}
