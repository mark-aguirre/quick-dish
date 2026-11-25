import { createHash } from "node:crypto";
import { refreshWithBackend } from "./staff-auth";
import type { RefreshOutcome } from "./staff-auth";

/**
 * How long a finished refresh is remembered, in milliseconds. A browser fires several BFF calls at once;
 * calls that started before the first response set the new cookies still carry the old refresh token, and
 * sending that token again would look like replay to the API (it revokes the whole session family).
 */
export const REFRESH_REUSE_WINDOW_MS = 5_000;
const MAX_REMEMBERED = 500;

interface Remembered {
  outcome: RefreshOutcome;
  forgetAt: number;
}

/**
 * Singleflight state. It is process-local on purpose: V1 runs one staff-web replica. With more replicas, a
 * request routed to another replica would not see this map, so scale-out needs sticky sessions or a shared
 * lock keyed the same way.
 */
const inFlight = new Map<string, Promise<RefreshOutcome>>();
const remembered = new Map<string, Remembered>();

function sessionKey(restaurantSlug: string, refreshToken: string): string {
  return createHash("sha256").update(restaurantSlug).update("\0").update(refreshToken).digest("hex");
}

function forgetExpired(now: number): void {
  for (const [key, entry] of remembered) {
    if (entry.forgetAt <= now) remembered.delete(key);
  }
  while (remembered.size > MAX_REMEMBERED) {
    const oldest = remembered.keys().next().value;
    if (oldest === undefined) break;
    remembered.delete(oldest);
  }
}

/**
 * Refreshes a session at most once per refresh token. Callers that arrive while the refresh runs, or within
 * `REFRESH_REUSE_WINDOW_MS` after it, share its outcome instead of presenting the token again. Only definite
 * answers are remembered: a backend that could not answer is retried by the next call.
 */
export function refreshSession(restaurantSlug: string, refreshToken: string, requestId: string): Promise<RefreshOutcome> {
  const key = sessionKey(restaurantSlug, refreshToken);
  const now = Date.now();
  forgetExpired(now);

  const done = remembered.get(key);
  if (done) return Promise.resolve(done.outcome);
  const running = inFlight.get(key);
  if (running) return running;

  const attempt = refreshWithBackend(restaurantSlug, refreshToken, requestId)
    .then((outcome) => {
      if (outcome.kind !== "unavailable") remembered.set(key, { outcome, forgetAt: Date.now() + REFRESH_REUSE_WINDOW_MS });
      return outcome;
    })
    .finally(() => inFlight.delete(key));
  inFlight.set(key, attempt);
  return attempt;
}
