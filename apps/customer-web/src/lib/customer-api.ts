import { Buffer } from "node:buffer";
import { ApiClientError, ApiHttpError, createApiClient } from "@quickdish/api-client";
import type { components } from "@quickdish/api-client";
import { z } from "zod";
import { publicOrderSchema } from "../features/order/order-schema";
import type { PublicOrder } from "../features/order/order-schema";
import { promotionQuoteSchema } from "../features/promotions/promotion-schema";
import type { PromotionQuote } from "../features/promotions/promotion-schema";
import { receiptSchema } from "../features/receipt/receipt-schema";
import type { Receipt } from "../features/receipt/receipt-schema";
import { ORDERING_PAUSED_TYPE, safePauseMessage } from "./ordering-paused";

export type PublicMenu = components["schemas"]["PublicMenu"];

/** The contract's scene token: 32 URL-safe Base64 characters. */
export const sceneSchema = z.string().regex(/^[A-Za-z0-9_-]{32}$/);

/** The contract's ETag shape: the menu version and a short digest. */
const ETAG = /^"[0-9]+-[0-9a-f]{8}"$/;
const MAX_RETRY_AFTER_SECONDS = 3600;
const LOCAL_API_BASE_URL = "http://localhost:8080";

export type { PublicOrder };
export type MenuResult =
  | { kind: "menu"; menu: PublicMenu; etag: string; requestId: string }
  | { kind: "not-modified"; etag: string; requestId: string }
  | { kind: "not-found"; requestId: string | undefined }
  | { kind: "ordering-unavailable"; tableLabel: string; chairLabel: string; requestId: string }
  | { kind: "rate-limited"; retryAfterSeconds: number | undefined; requestId: string }
  | { kind: "unavailable"; requestId: string | undefined };

export interface MenuRequest {
  requestId?: string;
  /** A previously returned ETag. Anything that is not one is ignored. */
  ifNoneMatch?: string | null;
  /**
   * The diner's own address, as the ingress put it on the request. It is forwarded so the API's rate limits
   * count this diner rather than this app's container. An absent or malformed value is not forwarded.
   */
  clientIp?: string;
  signal?: AbortSignal;
}

/** True when the value is an ETag this contract could have produced. */
export function isMenuEtag(value: string | null | undefined): value is string {
  return typeof value === "string" && ETAG.test(value);
}

function decodePublicLabel(value: string | null): string | undefined {
  if (!value || !/^[A-Za-z0-9_-]{1,80}$/.test(value)) return undefined;
  try {
    const label = Buffer.from(value, "base64url").toString("utf8");
    return label.length >= 1 && label.length <= 40 && !/[\u0000-\u001f\u007f]/.test(label) ? label : undefined;
  } catch {
    return undefined;
  }
}

/**
 * The runtime API origin. Production never falls back to a local default. The tab operations live in their
 * own module and read the origin the same way, so this is exported rather than copied: one place decides
 * where the API is.
 */
export function apiBaseUrl(): string {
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
      clientIp: request.clientIp,
      signal: request.signal,
    });
    const etag = result.headers.get("ETag");
    if (!isMenuEtag(etag)) return { kind: "unavailable", requestId: result.requestId };
    if (result.status === 304) return { kind: "not-modified", etag, requestId: result.requestId };
    if (!result.data) return { kind: "unavailable", requestId: result.requestId };
    return { kind: "menu", menu: result.data, etag, requestId: result.requestId };
  } catch (error) {
    if (error instanceof ApiHttpError) {
      if (error.status === 423) {
        const tableLabel = decodePublicLabel(error.headers.get("X-QuickDish-Table-Label"));
        const chairLabel = decodePublicLabel(error.headers.get("X-QuickDish-Chair-Label"));
        if (tableLabel && chairLabel) return { kind: "ordering-unavailable", tableLabel, chairLabel, requestId: error.requestId };
        return { kind: "unavailable", requestId: error.requestId };
      }
      if (error.status === 404) return { kind: "not-found", requestId: error.requestId };
      if (error.status === 429) return { kind: "rate-limited", retryAfterSeconds: parseRetryAfter(error.headers.get("Retry-After")), requestId: error.requestId };
      return { kind: "unavailable", requestId: error.requestId };
    }
    if (error instanceof ApiClientError) return { kind: "unavailable", requestId: error.requestId };
    throw error;
  }
}

/** Every backend read on this path is live: a diner's bill must never be served from a cache. */
export const noStoreFetch: typeof fetch = (input, init) => fetch(input, { ...init, cache: "no-store" });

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
export async function fetchPublicProductImage(scene: string, imageId: string, request: Pick<MenuRequest, "requestId" | "clientIp" | "signal"> = {}): Promise<ImageResult> {
  if (!sceneSchema.safeParse(scene).success || !imageIdSchema.safeParse(imageId).success) return { kind: "not-found", requestId: undefined };
  try {
    const client = createApiClient({ baseUrl: apiBaseUrl(), fetchImpl: noStoreFetch });
    const result = await client.requestRaw("get", "/api/public/v1/tables/{scene}/product-images/{imageId}", {
      pathParams: { scene, imageId },
      accept: "image/jpeg, image/png, image/webp",
      requestId: request.requestId,
      clientIp: request.clientIp,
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

export type CheckoutRequestBody = components["schemas"]["CheckoutRequest"];

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
/** The contract's order token: 43 URL-safe Base64 characters. */
export const ORDER_TOKEN_PATTERN = /^[A-Za-z0-9_-]{43}$/;
export const orderIdSchema = z.string().regex(UUID);

/**
 * The recorded choice between the merchant and the statutory option. Zod strips unknown keys and this schema
 * carries no `z.ZodType` annotation, so every field the browser needs has to be listed here: the BFF is the
 * hop that would otherwise discard the selection before `checkout-client.ts` could see it.
 */
const discountSelectionSchema = z.object({
  selectionVersion: z.string().max(100),
  selectedOption: z.enum(["MERCHANT", "STATUTORY"]),
  reason: z.enum([
    "MERCHANT_LOWER_PAYABLE",
    "STATUTORY_LOWER_PAYABLE",
    "EQUAL_PAYABLE_STATUTORY_PREFERRED",
    "NO_STATUTORY_BENEFIT",
    "CLAIM_REJECTED",
    "CUSTOMER_SELECTED_STATUTORY",
    "CUSTOMER_SELECTED_MERCHANT",
  ]),
  merchantPayableCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  statutoryPayableCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  merchantDiscountForgoneCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  statutoryBenefitForgoneCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  excludedRewardLineCount: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  provisional: z.boolean(),
  customerPreference: z.enum(["BEST", "STATUTORY", "MERCHANT"]).nullable(),
});
/**
 * The contract's `CheckoutCalculation`, in full. The same stripping rule as the selection above applies, so
 * the service charge trio has to be listed too: `checkout-client.ts` requires all three to show the diner the
 * service charge line before payment (design D6), and a field missing here is dropped by this hop and read in
 * the browser as a checkout that cannot start.
 */
const checkoutCalculationSchema = z.object({
  grossCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  merchantDiscountCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  postPromotionGrossCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  eligibleGrossCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  eligibleBaseCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  vatExemptCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  discountCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  nonEligibleCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  payableCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  serviceChargeRateBasisPoints: z.number().int().min(0).max(2000),
  serviceChargeCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  amountDueCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  selection: discountSelectionSchema.nullable(),
});
const checkoutStartSchema = z.object({
  state: z.enum(["READY_FOR_PAYMENT", "AWAITING_VERIFICATION", "ORDER_CONFIRMED"]),
  orderPublicId: z.string().regex(UUID),
  orderAccessToken: z.string().regex(ORDER_TOKEN_PATTERN),
  checkoutUrl: z.string().min(1).max(2048).nullable(),
  amountCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  currency: z.literal("PHP"),
  calculation: checkoutCalculationSchema,
});
export type CheckoutStart = z.infer<typeof checkoutStartSchema>;

export type CheckoutResult =
  | { kind: "started"; checkout: CheckoutStart; requestId: string }
  | { kind: "invalid-request"; requestId: string | undefined }
  | { kind: "not-found"; requestId: string | undefined }
  | { kind: "conflict"; requestId: string | undefined }
  /**
   * The restaurant has paused new orders, so nothing was created or changed. `message` is the restaurant's
   * own note when it set one; the caller supplies the default sentence otherwise.
   */
  | { kind: "ordering-paused"; message: string | null; requestId: string | undefined }
  | { kind: "payment-unavailable"; requestId: string | undefined }
  | { kind: "rate-limited"; retryAfterSeconds: number | undefined; requestId: string | undefined }
  | { kind: "busy"; retryAfterSeconds: number | undefined; requestId: string | undefined }
  | { kind: "unavailable"; requestId: string | undefined };

/**
 * What starting a checkout can answer. It carries one outcome a payment start cannot: the diner asked to keep
 * today's deal while it costs more than the statutory discount they qualify for, which is the only `422` the
 * checkout operation raises (design 18). A payment start takes no preference, so it keeps `CheckoutResult`.
 */
export type StartCheckoutResult =
  | CheckoutResult
  | { kind: "discount-choice-refused"; requestId: string | undefined };

/**
 * Places the payment-pending order and opens its hosted checkout, through the generated checkout operation
 * only. The body carries no price. A repeat with the same `clientRequestId` returns the same order, token and
 * checkout URL. Backend text is never passed on; failures are reduced to a kind.
 */
export async function startCheckout(scene: string, body: CheckoutRequestBody, request: Pick<MenuRequest, "requestId" | "clientIp" | "signal"> = {}): Promise<StartCheckoutResult> {
  if (!sceneSchema.safeParse(scene).success) return { kind: "not-found", requestId: undefined };
  try {
    const client = createApiClient({ baseUrl: apiBaseUrl(), fetchImpl: noStoreFetch });
    const result = await client.request("post", "/api/public/v1/tables/{scene}/checkout", {
      pathParams: { scene },
      body,
      requestId: request.requestId,
      clientIp: request.clientIp,
      signal: request.signal,
    });
    const parsed = checkoutStartSchema.safeParse(result.data);
    if (!parsed.success) return { kind: "unavailable", requestId: result.requestId };
    return { kind: "started", checkout: parsed.data, requestId: result.requestId };
  } catch (error) {
    // The checkout operation raises exactly one 422: the diner asked to keep today's deal while it costs
    // more than the statutory discount they qualify for (design 18). It is theirs to act on, so it does not
    // become the generic payment-unavailable outcome of every other status.
    if (error instanceof ApiHttpError && error.status === 422) {
      return { kind: "discount-choice-refused", requestId: error.requestId };
    }
    if (error instanceof ApiHttpError) return checkoutFailure(error);
    if (error instanceof ApiClientError) return { kind: "unavailable", requestId: error.requestId };
    if (error instanceof Error && error.name === "AbortError") throw error;
    return { kind: "unavailable", requestId: undefined };
  }
}

export async function startExistingOrderPayment(orderId: string, token: string,
  request: Pick<MenuRequest, "requestId" | "clientIp" | "signal"> = {}): Promise<CheckoutResult> {
  if (!orderIdSchema.safeParse(orderId).success || !ORDER_TOKEN_PATTERN.test(token)) {
    return { kind: "not-found", requestId: undefined };
  }
  try {
    const client = createApiClient({ baseUrl: apiBaseUrl(), fetchImpl: noStoreFetch });
    const result = await client.request("post", "/api/public/v1/orders/{publicId}/payment", {
      pathParams: { publicId: orderId.toLowerCase() },
      headers: { "X-Order-Token": token },
      requestId: request.requestId,
      clientIp: request.clientIp,
      signal: request.signal,
    });
    const parsed = checkoutStartSchema.safeParse(result.data);
    if (!parsed.success || parsed.data.state !== "READY_FOR_PAYMENT" || !parsed.data.checkoutUrl) {
      return { kind: "unavailable", requestId: result.requestId };
    }
    return { kind: "started", checkout: parsed.data, requestId: result.requestId };
  } catch (error) {
    if (error instanceof ApiHttpError) return checkoutFailure(error);
    if (error instanceof ApiClientError) return { kind: "unavailable", requestId: error.requestId };
    if (error instanceof Error && error.name === "AbortError") throw error;
    return { kind: "unavailable", requestId: undefined };
  }
}

/**
 * True for the one 423 the money path answers while a restaurant is paused. The menu route has a 423 of its
 * own meaning (this chair's ordering switch is off), so the problem type is checked and never the status
 * alone.
 */
export function isOrderingPaused(error: ApiHttpError): boolean {
  return error.status === 423 && error.problem?.type === ORDERING_PAUSED_TYPE;
}

function checkoutFailure(error: ApiHttpError): CheckoutResult {
  const requestId = error.requestId;
  const retryAfterSeconds = parseRetryAfter(error.headers.get("Retry-After"));
  if (isOrderingPaused(error)) return { kind: "ordering-paused", message: safePauseMessage(error.problem?.detail), requestId };
  switch (error.status) {
    case 400:
      return { kind: "invalid-request", requestId };
    case 404:
      return { kind: "not-found", requestId };
    case 409:
      return { kind: "conflict", requestId };
    case 422:
      return { kind: "payment-unavailable", requestId };
    case 429:
      return { kind: "rate-limited", retryAfterSeconds, requestId };
    case 503:
      return { kind: "busy", retryAfterSeconds, requestId };
    default:
      return { kind: "unavailable", requestId };
  }
}

export type QuoteRequestBody = components["schemas"]["PromotionQuoteRequest"];

export type QuoteResult =
  | { kind: "quote"; quote: PromotionQuote; requestId: string }
  | { kind: "invalid-request"; requestId: string | undefined }
  | { kind: "not-found"; requestId: string | undefined }
  /** An item or option the menu no longer offers; the diner must review the cart. */
  | { kind: "stale-cart"; requestId: string | undefined }
  /** The restaurant has paused new orders. Nothing was priced and nothing was created. */
  | { kind: "ordering-paused"; message: string | null; requestId: string | undefined }
  | { kind: "rate-limited"; retryAfterSeconds: number | undefined; requestId: string | undefined }
  | { kind: "unavailable"; requestId: string | undefined };

/**
 * Prices a cart with the restaurant's live promotions, through the generated quote operation only. The body
 * carries no price and at most one normalized code. A quote creates no order, payment or reservation, holds
 * no deal, and never returns an order token. Backend text is never passed on; failures become a kind.
 */
export async function quoteCart(scene: string, body: QuoteRequestBody,
  request: Pick<MenuRequest, "requestId" | "clientIp" | "signal"> = {}): Promise<QuoteResult> {
  if (!sceneSchema.safeParse(scene).success) return { kind: "not-found", requestId: undefined };
  try {
    const client = createApiClient({ baseUrl: apiBaseUrl(), fetchImpl: noStoreFetch });
    const result = await client.request("post", "/api/public/v1/tables/{scene}/quote", {
      pathParams: { scene },
      body,
      requestId: request.requestId,
      clientIp: request.clientIp,
      signal: request.signal,
    });
    const parsed = promotionQuoteSchema.safeParse(result.data);
    if (!parsed.success) return { kind: "unavailable", requestId: result.requestId };
    return { kind: "quote", quote: parsed.data, requestId: result.requestId };
  } catch (error) {
    if (error instanceof ApiHttpError) {
      if (isOrderingPaused(error)) return { kind: "ordering-paused", message: safePauseMessage(error.problem?.detail), requestId: error.requestId };
      if (error.status === 400) return { kind: "invalid-request", requestId: error.requestId };
      if (error.status === 404) return { kind: "not-found", requestId: error.requestId };
      if (error.status === 409) return { kind: "stale-cart", requestId: error.requestId };
      if (error.status === 429) return { kind: "rate-limited", retryAfterSeconds: parseRetryAfter(error.headers.get("Retry-After")), requestId: error.requestId };
      return { kind: "unavailable", requestId: error.requestId };
    }
    if (error instanceof ApiClientError) return { kind: "unavailable", requestId: error.requestId };
    if (error instanceof Error && error.name === "AbortError") throw error;
    return { kind: "unavailable", requestId: undefined };
  }
}

export type OrderResult =
  | { kind: "order"; order: PublicOrder; requestId: string }
  | { kind: "not-found"; requestId: string | undefined }
  | { kind: "rate-limited"; retryAfterSeconds: number | undefined; requestId: string | undefined }
  | { kind: "unavailable"; requestId: string | undefined };

/**
 * Reads one order with its access token, through the generated public order operation only. The token goes
 * out as the `X-Order-Token` header and nowhere else. The answer is cut down to the contract's public
 * fields; an unknown order and a wrong token are the same `not-found`.
 */
export async function fetchPublicOrder(orderId: string, token: string, request: Pick<MenuRequest, "requestId" | "clientIp" | "signal"> = {}): Promise<OrderResult> {
  if (!orderIdSchema.safeParse(orderId).success || !ORDER_TOKEN_PATTERN.test(token)) return { kind: "not-found", requestId: undefined };
  try {
    const client = createApiClient({ baseUrl: apiBaseUrl(), fetchImpl: noStoreFetch });
    const result = await client.request("get", "/api/public/v1/orders/{publicId}", {
      pathParams: { publicId: orderId.toLowerCase() },
      headers: { "X-Order-Token": token },
      requestId: request.requestId,
      clientIp: request.clientIp,
      signal: request.signal,
    });
    const parsed = publicOrderSchema.safeParse(result.data);
    if (!parsed.success) return { kind: "unavailable", requestId: result.requestId };
    return { kind: "order", order: parsed.data, requestId: result.requestId };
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
export type ReceiptResult =
  | { kind: "receipt"; receipt: Receipt; requestId: string }
  | { kind: "not-found"; requestId: string | undefined }
  /** The order has no confirmed payment yet, so no receipt exists to read. */
  | { kind: "not-available"; requestId: string | undefined }
  | { kind: "rate-limited"; retryAfterSeconds: number | undefined; requestId: string | undefined }
  | { kind: "unavailable"; requestId: string | undefined };

/**
 * Reads one order's receipt with its access token, through the generated public receipt operation only. The
 * token goes out as the `X-Order-Token` header and nowhere else. The answer is cut down to the contract's
 * receipt fields; an unknown order and a wrong token are the same `not-found`, and an order whose payment is
 * not confirmed is `not-available`.
 */
export async function fetchPublicOrderReceipt(orderId: string, token: string, request: Pick<MenuRequest, "requestId" | "clientIp" | "signal"> = {}): Promise<ReceiptResult> {
  if (!orderIdSchema.safeParse(orderId).success || !ORDER_TOKEN_PATTERN.test(token)) return { kind: "not-found", requestId: undefined };
  try {
    const client = createApiClient({ baseUrl: apiBaseUrl(), fetchImpl: noStoreFetch });
    const result = await client.request("get", "/api/public/v1/orders/{publicId}/receipt", {
      pathParams: { publicId: orderId.toLowerCase() },
      headers: { "X-Order-Token": token },
      requestId: request.requestId,
      clientIp: request.clientIp,
      signal: request.signal,
    });
    const parsed = receiptSchema.safeParse(result.data);
    if (!parsed.success) return { kind: "unavailable", requestId: result.requestId };
    return { kind: "receipt", receipt: parsed.data, requestId: result.requestId };
  } catch (error) {
    if (error instanceof ApiHttpError) {
      if (error.status === 404) return { kind: "not-found", requestId: error.requestId };
      if (error.status === 409) return { kind: "not-available", requestId: error.requestId };
      if (error.status === 429) return { kind: "rate-limited", retryAfterSeconds: parseRetryAfter(error.headers.get("Retry-After")), requestId: error.requestId };
      return { kind: "unavailable", requestId: error.requestId };
    }
    if (error instanceof ApiClientError) return { kind: "unavailable", requestId: error.requestId };
    if (error instanceof Error && error.name === "AbortError") throw error;
    return { kind: "unavailable", requestId: undefined };
  }
}

/** `Retry-After` as bounded whole seconds, or undefined when the header is not one. */
export function parseRetryAfter(value: string | null): number | undefined {
  if (value === null || !/^\d{1,5}$/.test(value)) return undefined;
  const seconds = Number(value);
  return seconds >= 1 ? Math.min(seconds, MAX_RETRY_AFTER_SECONDS) : undefined;
}
