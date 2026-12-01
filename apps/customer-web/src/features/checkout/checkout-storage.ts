import { z } from "zod";
import { loadCart, saveCart } from "../cart/cart-storage";
import {
  CLIENT_REQUEST_ID_PATTERN,
  checkoutFingerprint,
  checkoutRequestSchema,
  fingerprintOfRequestItems,
  newClientRequestId,
  toRequestBundles,
} from "./checkout-request";
import type { CheckoutRequest } from "./checkout-request";

// sessionStorage only: the values below are ids and a cart copy, never a token, a checkout URL or a price.
const REQUEST_ID_PREFIX = "quickdish.checkout.";
const ORDER_PREFIX = "quickdish.order.";
const PENDING_CLAIM_PREFIX = "quickdish.pending-discount.";

const requestIdRecordSchema = z.object({
  fingerprint: z.string().max(200_000),
  clientRequestId: z.string().regex(CLIENT_REQUEST_ID_PATTERN),
});

/** What the order page needs to resume or settle an order placed from this browser tab. */
export interface OrderRecord {
  scene: string;
  menuVersion: number;
  /** The exact request that created the order, so resuming repeats it and never creates a second order. */
  request: CheckoutRequest;
}

const orderRecordSchema: z.ZodType<OrderRecord> = z.object({
  scene: z.string().regex(/^[A-Za-z0-9_-]{32}$/),
  menuVersion: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  request: checkoutRequestSchema,
});

export interface PendingClaimPointer {
  orderId: string;
  scene: string;
  menuVersion: number;
  cartFingerprint: string;
}

const pendingClaimSchema: z.ZodType<PendingClaimPointer> = z.object({
  orderId: z.string().regex(/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i),
  scene: z.string().regex(/^[A-Za-z0-9_-]{32}$/),
  menuVersion: z.number().int().min(0).max(Number.MAX_SAFE_INTEGER),
  cartFingerprint: z.string().max(200_000),
});

const requestIdKey = (scene: string) => `${REQUEST_ID_PREFIX}${scene}`;
const orderKey = (orderId: string) => `${ORDER_PREFIX}${orderId.toLowerCase()}`;
const pendingClaimKey = (scene: string) => `${PENDING_CLAIM_PREFIX}${scene}`;

/** Stores only the non-sensitive pointer needed to restore a pending verification banner. */
export function savePendingClaimPointer(storage: Storage, pointer: PendingClaimPointer): void {
  try { storage.setItem(pendingClaimKey(pointer.scene), JSON.stringify(pointer)); } catch { /* unavailable */ }
}

export function loadPendingClaimPointer(storage: Storage, scene: string, menuVersion: number,
  cartFingerprint: string): PendingClaimPointer | null {
  try {
    const raw = storage.getItem(pendingClaimKey(scene));
    if (!raw) return null;
    const parsed = pendingClaimSchema.safeParse(JSON.parse(raw));
    return parsed.success && parsed.data.scene === scene && parsed.data.menuVersion === menuVersion
      && parsed.data.cartFingerprint === cartFingerprint ? parsed.data : null;
  } catch { return null; }
}

export function clearPendingClaimPointer(storage: Storage, scene: string): void {
  try { storage.removeItem(pendingClaimKey(scene)); } catch { /* unavailable */ }
}

/**
 * The one idempotency key for this scene and cart. The same cart always gets the same id (duplicate taps,
 * retries, a reopened page); a changed cart gets a new one. Saving can fail (private mode, full storage);
 * the id is then valid for this call only.
 */
export function getClientRequestId(storage: Storage, scene: string, fingerprint: string): string {
  try {
    const raw = storage.getItem(requestIdKey(scene));
    if (raw !== null) {
      const stored = requestIdRecordSchema.safeParse(JSON.parse(raw));
      if (stored.success && stored.data.fingerprint === fingerprint) return stored.data.clientRequestId;
    }
  } catch {
    // An unreadable record is replaced below.
  }
  const clientRequestId = newClientRequestId();
  try {
    storage.setItem(requestIdKey(scene), JSON.stringify({ fingerprint, clientRequestId }));
  } catch {
    // Storage is unavailable; this attempt still has an id.
  }
  return clientRequestId;
}

/** Remembers an order created from this tab. */
export function saveOrderRecord(storage: Storage, orderId: string, record: OrderRecord): void {
  try {
    storage.setItem(orderKey(orderId), JSON.stringify(record));
  } catch {
    // Storage is unavailable; the order page then cannot offer Resume payment.
  }
}

/** The storage key of an order's record, for components that subscribe to the raw value. */
export function orderRecordKey(orderId: string): string {
  return orderKey(orderId);
}

/** Parses a stored order record; anything unreadable or off-contract is `null`. */
export function parseOrderRecord(raw: string | null): OrderRecord | null {
  if (raw === null) return null;
  try {
    const parsed = orderRecordSchema.safeParse(JSON.parse(raw));
    return parsed.success ? parsed.data : null;
  } catch {
    return null;
  }
}

/** The tab's sessionStorage, or `undefined` when it does not exist or the browser refuses access. */
export function getSessionStorage(): Storage | undefined {
  try {
    return typeof window === "undefined" ? undefined : window.sessionStorage;
  } catch {
    return undefined;
  }
}

/**
 * The status API reported the order paid. The saved cart is removed only when it is still exactly what was
 * ordered (a cart the diner changed since is theirs to keep), and the request id is retired.
 */
export function settlePaidOrder(storage: Storage, record: OrderRecord): void {
  const current = loadCart(storage, record.scene, record.menuVersion);
  const saved = current.items.length > 0 || current.bundles.length > 0;
  const sameItems = checkoutFingerprint(current.items) === fingerprintOfRequestItems(record.request.items);
  const sameBundles = JSON.stringify(toRequestBundles(current.bundles)) === JSON.stringify(record.request.bundles ?? []);
  if (saved && sameItems && sameBundles) {
    saveCart(storage, record.scene, record.menuVersion, [], []);
  }
  retireRequestId(storage, record);
  clearPendingClaimPointer(storage, record.scene);
}

/** The payment failed for good: keep the cart, but make the next checkout a new order with a new request id. */
export function releaseFailedOrder(storage: Storage, record: OrderRecord): void {
  retireRequestId(storage, record);
  clearPendingClaimPointer(storage, record.scene);
}

function retireRequestId(storage: Storage, record: OrderRecord): void {
  try {
    const raw = storage.getItem(requestIdKey(record.scene));
    if (raw === null) return;
    const stored = requestIdRecordSchema.safeParse(JSON.parse(raw));
    if (!stored.success || stored.data.clientRequestId === record.request.clientRequestId) storage.removeItem(requestIdKey(record.scene));
  } catch {
    // Unreadable or unavailable; nothing else to retire.
  }
}
