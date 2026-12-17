import { ApiClientError, ApiHttpError, createApiClient } from "@quickdish/api-client";
import { receiptSchema } from "../features/receipt/receipt-schema";
import type { Receipt } from "../features/receipt/receipt-schema";
import { TAB_TOKEN_PATTERN, tabIdSchema, tabRoundSchema, tabSchema, tabSessionSchema, tabShareCheckoutStartSchema, tabSplitSchema } from "../features/tab/tab-schema";
import type { Tab, TabRound, TabShareCheckoutStart, TabSplit } from "../features/tab/tab-schema";
import type { CreateSplitRequest } from "../features/tab/tab-request";
import { apiBaseUrl, isOrderingPaused, noStoreFetch, parseRetryAfter, sceneSchema } from "./customer-api";
import type { CheckoutRequestBody } from "./customer-api";
import { safePauseMessage } from "./ordering-paused";

/** The contract's share id and split id: a lowercase UUID, exactly as the tab returned it. */
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
/** The problem slugs the tab routes answer. Anything else is read as a plain refusal. */
const PROBLEM_CODE = /^urn:quickdish:problem:([a-z0-9-]{1,64})$/;

export interface TabCall {
  requestId?: string;
  /**
   * The diner's own address, as the ingress put it on the request. It is forwarded so the API's rate limits
   * count this diner rather than this app's container.
   */
  clientIp?: string;
  signal?: AbortSignal;
}

/**
 * Why a tab call was refused. `code` is the API's own problem slug (`tab-settling`, `tab-closed`,
 * `tab-split-paid`, `tab-share-not-payable`, `product-sold-out`), kept because each one names a different
 * thing the diner can do next; the backend's prose is never passed on.
 */
export type TabFailure =
  | { kind: "invalid-request"; requestId: string | undefined }
  | { kind: "not-found"; requestId: string | undefined }
  | { kind: "conflict"; code: string | undefined; requestId: string | undefined }
  | { kind: "unprocessable"; code: string | undefined; requestId: string | undefined }
  /** The restaurant paused new orders. Nothing was created; an open tab is still readable. */
  | { kind: "ordering-paused"; message: string | null; requestId: string | undefined }
  | { kind: "rate-limited"; retryAfterSeconds: number | undefined; requestId: string | undefined }
  | { kind: "busy"; retryAfterSeconds: number | undefined; requestId: string | undefined }
  | { kind: "unavailable"; requestId: string | undefined };

/** The tab a diner just opened or joined, with the capability that reads it. */
export type TabSessionResult = { kind: "session"; tab: Tab; tabToken: string; requestId: string } | TabFailure;
/** A placed round. `replayed` is true when the API answered 200, which means nothing was created. */
export type TabRoundResult = { kind: "round"; round: TabRound; replayed: boolean; requestId: string } | TabFailure;
export type TabResult = { kind: "tab"; tab: Tab; requestId: string } | TabFailure;
export type TabSplitResult = { kind: "split"; split: TabSplit; replayed: boolean; requestId: string } | TabFailure;
export type TabCancelResult = { kind: "cancelled"; requestId: string } | TabFailure;
export type SharePaymentResult = { kind: "started"; checkout: TabShareCheckoutStart; requestId: string } | TabFailure;
export type ShareReceiptResult = { kind: "receipt"; receipt: Receipt; requestId: string } | TabFailure;

function client() {
  return createApiClient({ baseUrl: apiBaseUrl(), fetchImpl: noStoreFetch });
}

function problemCode(error: ApiHttpError): string | undefined {
  const match = PROBLEM_CODE.exec(error.problem?.type ?? "");
  return match?.[1];
}

/** Every backend refusal on the tab path, reduced to a kind. No backend text is ever passed on. */
function failure(error: unknown): TabFailure {
  if (error instanceof ApiHttpError) {
    const requestId = error.requestId;
    const retryAfterSeconds = parseRetryAfter(error.headers.get("Retry-After"));
    if (isOrderingPaused(error)) return { kind: "ordering-paused", message: safePauseMessage(error.problem?.detail), requestId };
    switch (error.status) {
      case 400:
        return { kind: "invalid-request", requestId };
      case 404:
        return { kind: "not-found", requestId };
      case 409:
        return { kind: "conflict", code: problemCode(error), requestId };
      case 422:
        return { kind: "unprocessable", code: problemCode(error), requestId };
      case 429:
        return { kind: "rate-limited", retryAfterSeconds, requestId };
      case 503:
        return { kind: "busy", retryAfterSeconds, requestId };
      default:
        return { kind: "unavailable", requestId };
    }
  }
  if (error instanceof ApiClientError) return { kind: "unavailable", requestId: error.requestId };
  if (error instanceof Error && error.name === "AbortError") throw error;
  return { kind: "unavailable", requestId: undefined };
}

const notFound: TabFailure = { kind: "not-found", requestId: undefined };

/**
 * Opens this table's tab, or joins the one already open. Physical presence at the table is the authorisation
 * model and the chair's scene token is the proof of it, so there is no other credential. The answer carries
 * `tabToken`, which the calling route puts in an HttpOnly cookie and never in browser JSON.
 */
export async function openOrJoinTab(scene: string, call: TabCall = {}): Promise<TabSessionResult> {
  if (!sceneSchema.safeParse(scene).success) return notFound;
  try {
    const result = await client().request("post", "/api/public/v1/tables/{scene}/tab", {
      pathParams: { scene },
      requestId: call.requestId,
      clientIp: call.clientIp,
      signal: call.signal,
    });
    const parsed = tabSessionSchema.safeParse(result.data);
    if (!parsed.success) return { kind: "unavailable", requestId: result.requestId };
    return { kind: "session", tab: parsed.data.tab, tabToken: parsed.data.tabToken, requestId: result.requestId };
  } catch (error) {
    return failure(error);
  }
}

/**
 * Places a round on the table's tab. The body is the ordinary checkout body and carries no price. The tab
 * token is absent on the first round, which opens the tab itself; from the second round on it is required.
 */
export async function addRound(scene: string, body: CheckoutRequestBody, tabToken: string | undefined, call: TabCall = {}): Promise<TabRoundResult> {
  if (!sceneSchema.safeParse(scene).success) return notFound;
  if (tabToken !== undefined && !TAB_TOKEN_PATTERN.test(tabToken)) return notFound;
  try {
    const result = await client().request("post", "/api/public/v1/tables/{scene}/rounds", {
      pathParams: { scene },
      headers: tabToken === undefined ? undefined : { "X-Tab-Token": tabToken },
      body,
      requestId: call.requestId,
      clientIp: call.clientIp,
      signal: call.signal,
    });
    const parsed = tabRoundSchema.safeParse(result.data);
    if (!parsed.success) return { kind: "unavailable", requestId: result.requestId };
    return { kind: "round", round: parsed.data, replayed: result.status === 200, requestId: result.requestId };
  } catch (error) {
    return failure(error);
  }
}

/** Reads the whole tab: its rounds, its running total and its live split plan. */
export async function fetchTab(tabId: string, tabToken: string, call: TabCall = {}): Promise<TabResult> {
  if (!tabIdSchema.safeParse(tabId).success || !TAB_TOKEN_PATTERN.test(tabToken)) return notFound;
  try {
    const result = await client().request("get", "/api/public/v1/tabs/{publicId}", {
      pathParams: { publicId: tabId.toLowerCase() },
      headers: { "X-Tab-Token": tabToken },
      requestId: call.requestId,
      clientIp: call.clientIp,
      signal: call.signal,
    });
    const parsed = tabSchema.safeParse(result.data);
    if (!parsed.success) return { kind: "unavailable", requestId: result.requestId };
    return { kind: "tab", tab: parsed.data, requestId: result.requestId };
  } catch (error) {
    return failure(error);
  }
}

/** Splits the tab into shares and freezes what each one owes. The body carries no amount. */
export async function createSplit(tabId: string, tabToken: string, body: CreateSplitRequest, call: TabCall = {}): Promise<TabSplitResult> {
  if (!tabIdSchema.safeParse(tabId).success || !TAB_TOKEN_PATTERN.test(tabToken)) return notFound;
  try {
    const result = await client().request("post", "/api/public/v1/tabs/{publicId}/splits", {
      pathParams: { publicId: tabId.toLowerCase() },
      headers: { "X-Tab-Token": tabToken },
      body,
      requestId: call.requestId,
      clientIp: call.clientIp,
      signal: call.signal,
    });
    const parsed = tabSplitSchema.safeParse(result.data);
    if (!parsed.success) return { kind: "unavailable", requestId: result.requestId };
    return { kind: "split", split: parsed.data, replayed: result.status === 200, requestId: result.requestId };
  } catch (error) {
    return failure(error);
  }
}

/** Cancels the split plan and reopens the tab for more rounds. Refused once any share is paying or paid. */
export async function cancelSplit(tabId: string, splitId: string, tabToken: string, call: TabCall = {}): Promise<TabCancelResult> {
  if (!tabIdSchema.safeParse(tabId).success || !UUID.test(splitId) || !TAB_TOKEN_PATTERN.test(tabToken)) return notFound;
  try {
    const result = await client().request("post", "/api/public/v1/tabs/{publicId}/splits/{splitId}/cancel", {
      pathParams: { publicId: tabId.toLowerCase(), splitId: splitId.toLowerCase() },
      headers: { "X-Tab-Token": tabToken },
      requestId: call.requestId,
      clientIp: call.clientIp,
      signal: call.signal,
    });
    return { kind: "cancelled", requestId: result.requestId };
  } catch (error) {
    return failure(error);
  }
}

/** Opens the hosted checkout for one share. Nothing about the tab changes until a verified webhook arrives. */
export async function startSharePayment(tabId: string, shareId: string, tabToken: string, call: TabCall = {}): Promise<SharePaymentResult> {
  if (!tabIdSchema.safeParse(tabId).success || !UUID.test(shareId) || !TAB_TOKEN_PATTERN.test(tabToken)) return notFound;
  try {
    const result = await client().request("post", "/api/public/v1/tabs/{publicId}/shares/{shareId}/payment", {
      pathParams: { publicId: tabId.toLowerCase(), shareId: shareId.toLowerCase() },
      headers: { "X-Tab-Token": tabToken },
      requestId: call.requestId,
      clientIp: call.clientIp,
      signal: call.signal,
    });
    const parsed = tabShareCheckoutStartSchema.safeParse(result.data);
    if (!parsed.success) return { kind: "unavailable", requestId: result.requestId };
    return { kind: "started", checkout: parsed.data, requestId: result.requestId };
  } catch (error) {
    return failure(error);
  }
}

/** Reads one paid share's receipt. A share with no confirmed payment is a conflict, not a missing document. */
export async function fetchShareReceipt(tabId: string, shareId: string, tabToken: string, call: TabCall = {}): Promise<ShareReceiptResult> {
  if (!tabIdSchema.safeParse(tabId).success || !UUID.test(shareId) || !TAB_TOKEN_PATTERN.test(tabToken)) return notFound;
  try {
    const result = await client().request("get", "/api/public/v1/tabs/{publicId}/shares/{shareId}/receipt", {
      pathParams: { publicId: tabId.toLowerCase(), shareId: shareId.toLowerCase() },
      headers: { "X-Tab-Token": tabToken },
      requestId: call.requestId,
      clientIp: call.clientIp,
      signal: call.signal,
    });
    const parsed = receiptSchema.safeParse(result.data);
    if (!parsed.success) return { kind: "unavailable", requestId: result.requestId };
    return { kind: "receipt", receipt: parsed.data, requestId: result.requestId };
  } catch (error) {
    return failure(error);
  }
}
