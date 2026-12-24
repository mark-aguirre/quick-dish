import { backendProxy } from "../../../../lib/backend-proxy";

export const dynamic = "force-dynamic";

/**
 * Reopening a locked terminal. It is the one route under `/api/auth` that goes through the backend proxy rather
 * than handling tokens itself: locking the screen kept the session, so this request carries the same cookies
 * every other console request does and the answer is the profile that session already held.
 *
 * A wrong code is relayed as the `401` it is and does not end the session, which is what lets the lock screen
 * say "that code is wrong" and ask again instead of signing the cashier out mid-shift.
 */
export async function POST(request: Request): Promise<Response> {
  return backendProxy(request, "unlockTerminal");
}
