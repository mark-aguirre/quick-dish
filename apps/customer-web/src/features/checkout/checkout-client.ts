import { z } from "zod";
import type { CheckoutRequest } from "./checkout-request";

const selectionSchema = z.object({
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

/** The recorded choice between the merchant and the statutory option, as both customer surfaces read it. */
export type DiscountSelection = z.infer<typeof selectionSchema>;

const calculationSchema = z.object({
  grossCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  merchantDiscountCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  postPromotionGrossCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  eligibleGrossCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  eligibleBaseCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  vatExemptCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  discountCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  nonEligibleCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  payableCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  selection: selectionSchema.nullable(),
});
const common = {
  orderId: z.string().regex(/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/),
  amountCentavos: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  currency: z.literal("PHP"),
  calculation: calculationSchema,
};
const startedSchema = z.discriminatedUnion("state", [
  z.object({ ...common, state: z.literal("READY_FOR_PAYMENT"), checkoutUrl: z.string().min(1).max(2048) }),
  z.object({ ...common, state: z.literal("AWAITING_VERIFICATION"), checkoutUrl: z.null() }),
  /** Deals covered the whole order: it is confirmed, there is nothing to pay and no payment page exists. */
  z.object({ ...common, state: z.literal("ORDER_CONFIRMED"), checkoutUrl: z.null() }),
]);

export type StartedCheckout = z.infer<typeof startedSchema>;
export type CheckoutFailure = "invalid" | "not-found" | "conflict" | "discount-choice-refused" | "payment-unavailable" | "rate-limited" | "busy" | "unavailable" | "network" | "unsafe-url";
export type CheckoutOutcome = { ok: true; started: StartedCheckout } | { ok: false; failure: CheckoutFailure; retryAfterSeconds?: number };

const FAILURE_BY_STATUS: Readonly<Record<number, CheckoutFailure>> = {
  400: "invalid", 404: "not-found", 409: "conflict", 422: "payment-unavailable", 429: "rate-limited", 503: "busy",
};

export async function requestCheckout(scene: string, request: CheckoutRequest): Promise<CheckoutOutcome> {
  let response: Response;
  try {
    response = await fetch(`/api/checkout/${encodeURIComponent(scene)}`, {
      method: "POST", headers: { "Content-Type": "application/json", Accept: "application/json" },
      body: JSON.stringify(request), cache: "no-store", credentials: "same-origin",
    });
  } catch {
    return { ok: false, failure: "network" };
  }
  if (response.status === 200) {
    try {
      const parsed = startedSchema.safeParse(await response.json());
      if (parsed.success) return { ok: true, started: parsed.data };
    } catch { /* fixed unavailable result below */ }
    return { ok: false, failure: "unavailable" };
  }
  const retryAfterSeconds = parseRetryAfter(response.headers.get("Retry-After"));
  const failure = response.status === 422
    ? await unprocessableFailure(response)
    : FAILURE_BY_STATUS[response.status] ?? "unavailable";
  return { ok: false, failure, ...(retryAfterSeconds === undefined ? {} : { retryAfterSeconds }) };
}

/**
 * Which of the two `422`s this is. The refused discount preference is the diner's to act on and names the
 * choice to change; anything else keeps the generic payment outcome, so an unreadable body is never read as
 * a refusal.
 */
async function unprocessableFailure(response: Response): Promise<CheckoutFailure> {
  try {
    const problem = (await response.json()) as { type?: unknown };
    return problem.type === "urn:quickdish:problem:discount-choice-refused" ? "discount-choice-refused" : "payment-unavailable";
  } catch {
    return "payment-unavailable";
  }
}

export async function requestExistingOrderPayment(orderId: string): Promise<CheckoutOutcome> {
  let response: Response;
  try {
    response = await fetch(`/api/orders/${encodeURIComponent(orderId)}/payment`, {
      method: "POST", headers: { Accept: "application/json" }, cache: "no-store", credentials: "same-origin",
    });
  } catch {
    return { ok: false, failure: "network" };
  }
  if (response.status === 200) {
    try {
      const parsed = startedSchema.safeParse(await response.json());
      if (parsed.success && parsed.data.state === "READY_FOR_PAYMENT") return { ok: true, started: parsed.data };
    } catch { /* fixed unavailable result below */ }
    return { ok: false, failure: "unavailable" };
  }
  const retryAfterSeconds = parseRetryAfter(response.headers.get("Retry-After"));
  return { ok: false, failure: FAILURE_BY_STATUS[response.status] ?? "unavailable", ...(retryAfterSeconds === undefined ? {} : { retryAfterSeconds }) };
}

function parseRetryAfter(value: string | null): number | undefined {
  if (value === null || !/^\d{1,5}$/.test(value)) return undefined;
  const seconds = Number(value);
  return seconds >= 1 ? seconds : undefined;
}
