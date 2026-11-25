import { publicOrderSchema } from "./order-schema";
import type { PublicOrder } from "./order-schema";

export type OrderFetchResult = { kind: "order"; order: PublicOrder } | { kind: "not-found" } | { kind: "unavailable" };

/**
 * Reads the order through the same-origin status route. The order token is an HttpOnly cookie that the
 * browser attaches and this code can never see, so nothing secret is handled here.
 */
export async function fetchOrderStatus(orderId: string, signal: AbortSignal): Promise<OrderFetchResult> {
  let response: Response;
  try {
    response = await fetch(`/api/orders/${encodeURIComponent(orderId)}`, {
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
  if (response.status !== 200) return { kind: "unavailable" };
  try {
    const parsed = publicOrderSchema.safeParse(await response.json());
    return parsed.success ? { kind: "order", order: parsed.data } : { kind: "unavailable" };
  } catch {
    return { kind: "unavailable" };
  }
}
