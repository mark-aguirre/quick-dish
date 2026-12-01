import { z } from "zod";
import type { components } from "@quickdish/api-client";
import { MAX_NOTE_LENGTH, MAX_QUANTITY, MIN_QUANTITY } from "../cart/cart-reducer";
import type { CartItem } from "../cart/cart-reducer";

/** The contract's limit of lines per order. */
export const MAX_CHECKOUT_LINES = 50;
const MAX_MODIFIERS_PER_LINE = 100;

/** The contract's idempotency key: a lowercase canonical UUID. */
export const CLIENT_REQUEST_ID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const UUID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export type CheckoutRequest = components["schemas"]["CheckoutRequest"];
export type StatutoryClaimInput = NonNullable<CheckoutRequest["statutoryClaim"]>;

const evidence = (max: number) => z.string().trim().min(1).max(max).refine((value) => !/[\u0000-\u001f\u007f]/.test(value));
const statutoryClaimSchema = z.strictObject({
  type: z.enum(["SENIOR_CITIZEN", "PWD"]),
  customerName: evidence(120),
  idType: evidence(40),
  idReference: evidence(100),
});

const uuid = z.string().regex(UUID_PATTERN);

/** The contract's limit for one entered promotion code. */
export const MAX_PROMO_CODE_LENGTH = 64;

/** One requested line, shared by the checkout body and the quote body: ids, counts and a note only. */
export const checkoutItemSchema = z.strictObject({
  productId: uuid,
  quantity: z.number().int().min(MIN_QUANTITY).max(MAX_QUANTITY),
  note: z.string().max(MAX_NOTE_LENGTH).optional(),
  modifierOptionIds: z
    .array(uuid)
    .max(MAX_MODIFIERS_PER_LINE)
    .refine((ids) => new Set(ids).size === ids.length)
    .optional(),
});

/** The browser-to-BFF body. It is strict: a price, a total or any other field is rejected, not ignored. */
export const checkoutRequestSchema: z.ZodType<CheckoutRequest> = z.strictObject({
  clientRequestId: z.string().regex(CLIENT_REQUEST_ID_PATTERN),
  items: z.array(checkoutItemSchema).min(1).max(MAX_CHECKOUT_LINES),
  statutoryClaim: statutoryClaimSchema.optional(),
  promoCode: z
    .string()
    .min(1)
    .max(MAX_PROMO_CODE_LENGTH)
    .refine((value) => !/[\u0000-\u001f\u007f]/.test(value))
    .optional(),
});

/**
 * Builds the checkout body from the cart: product ids, quantities, notes, modifier option ids and at most
 * one already normalized promotion code. Prices, names, discounts and totals are never sent; the server
 * prices the order and decides what the code is worth.
 */
export function buildCheckoutRequest(items: readonly CartItem[], clientRequestId: string,
  statutoryClaim?: StatutoryClaimInput | null, promoCode?: string | null): CheckoutRequest {
  const claim = statutoryClaim ? statutoryClaimSchema.parse(statutoryClaim) : undefined;
  const code = promoCode === undefined || promoCode === null ? "" : promoCode;
  return {
    clientRequestId,
    items: toRequestItems(items),
    ...(claim ? { statutoryClaim: claim } : {}),
    ...(code === "" ? {} : { promoCode: code }),
  };
}

/** The requested lines of a cart, in the shape both the checkout and the quote routes accept. */
export function toRequestItems(items: readonly CartItem[]): CheckoutRequest["items"] {
  return items.map(toRequestItem);
}

function toRequestItem(line: CartItem): CheckoutRequest["items"][number] {
  const note = line.note.trim();
  const optionIds = [...new Set(line.selectedModifiers.map((modifier) => modifier.optionId))].sort();
  return {
    productId: line.productId,
    quantity: line.quantity,
    ...(note === "" ? {} : { note }),
    ...(optionIds.length === 0 ? {} : { modifierOptionIds: optionIds }),
  };
}

/**
 * A stable description of what would be ordered: the same lines in any order and the same modifiers in any
 * order give the same text. Prices and names are left out because the server decides them. A claim and an
 * entered code are part of it, so changing either asks for a new order instead of reusing the request id of
 * an order the server already created with the other value.
 */
export function checkoutFingerprint(items: readonly CartItem[], statutoryClaim?: StatutoryClaimInput | null,
  promoCode?: string | null): string {
  const itemFingerprint = fingerprintOfRequestItems(toRequestItems(items));
  const code = promoCode === undefined || promoCode === null ? "" : promoCode;
  if (!statutoryClaim && code === "") return itemFingerprint;
  return JSON.stringify([itemFingerprint, statutoryClaim ? statutoryClaimSchema.parse(statutoryClaim) : null, code]);
}

/** The fingerprint of an already built request, so a stored order can be compared with the current cart. */
export function fingerprintOfRequestItems(items: readonly CheckoutRequest["items"][number][]): string {
  const lines = items.map((item) => JSON.stringify([item.productId, item.quantity, item.note ?? "", [...(item.modifierOptionIds ?? [])].sort()]));
  return JSON.stringify(lines.sort());
}

/**
 * A random lowercase v4 UUID. It uses `getRandomValues`, which exists on insecure origins too
 * (`randomUUID` does not), so a diner on a plain-http local network can still order.
 */
export function newClientRequestId(): string {
  const bytes = globalThis.crypto.getRandomValues(new Uint8Array(16));
  bytes[6] = (bytes[6]! & 0x0f) | 0x40;
  bytes[8] = (bytes[8]! & 0x3f) | 0x80;
  const hex = Array.from(bytes, (byte) => byte.toString(16).padStart(2, "0")).join("");
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}
