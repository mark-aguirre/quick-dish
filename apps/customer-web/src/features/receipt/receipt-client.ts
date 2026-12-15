import { receiptSchema } from "./receipt-schema";
import type { Receipt } from "./receipt-schema";

export type ReceiptFetchResult =
  | { kind: "receipt"; receipt: Receipt }
  | { kind: "not-found" }
  /** The payment is not confirmed yet, so there is nothing to print. */
  | { kind: "not-available" }
  | { kind: "unavailable" };

/**
 * Reads the receipt through the same-origin receipt route. The order token is an HttpOnly cookie that the
 * browser attaches and this code can never see, so nothing secret is handled here.
 */
export async function fetchOrderReceipt(orderId: string, signal: AbortSignal): Promise<ReceiptFetchResult> {
  let response: Response;
  try {
    response = await fetch(`/api/orders/${encodeURIComponent(orderId)}/receipt`, {
      headers: { Accept: "application/json" },
      cache: "no-store",
      credentials: "same-origin",
      signal,
    });
  } catch (error) {
    if (signal.aborted) throw error;
    return { kind: "unavailable" };
  }
  if (response.status === 404) return { kind: "not-found" };
  if (response.status === 409) return { kind: "not-available" };
  if (response.status !== 200) return { kind: "unavailable" };
  try {
    const parsed = receiptSchema.safeParse(await response.json());
    return parsed.success ? { kind: "receipt", receipt: parsed.data } : { kind: "unavailable" };
  } catch {
    return { kind: "unavailable" };
  }
}
