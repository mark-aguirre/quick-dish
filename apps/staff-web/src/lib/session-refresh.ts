import { createHash } from "node:crypto";
import { logoutWithBackend, refreshWithBackend } from "./staff-auth";
import type { RefreshOutcome } from "./staff-auth";

/**
 * How long a finished refresh is remembered, in milliseconds. A browser fires several BFF calls at once;
 * calls that started before the first response set the new cookies still carry the old refresh token, and
 * sending that token again would look like replay to the API (it revokes the whole session family).
 */
export const REFRESH_REUSE_WINDOW_MS = 5_000;
const LOGOUT_INVALIDATION_WINDOW_MS = 30_000;
const MAX_REMEMBERED = 500;

interface Remembered {
  outcome: RefreshOutcome;
  forgetAt: number;
}

export type SessionRefreshOutcome = RefreshOutcome | { kind: "logged-out" };

/**
 * Singleflight state. It is process-local on purpose: V1 runs one staff-web replica. With more replicas, a
 * request routed to another replica would not see this map, so scale-out needs sticky sessions or a shared
 * lock keyed the same way.
 */
const inFlight = new Map<string, Promise<RefreshOutcome>>();
const remembered = new Map<string, Remembered>();
const loggedOut = new Map<string, number>();

function sessionKey(restaurantSlug: string, refreshToken: string): string {
  return createHash("sha256").update(restaurantSlug).update("\0").update(refreshToken).digest("hex");
}

function forgetExpired(now: number): void {
  for (const [key, entry] of remembered) {
    if (entry.forgetAt <= now) remembered.delete(key);
  }
  for (const [key, forgetAt] of loggedOut) {
    if (forgetAt <= now) loggedOut.delete(key);
  }
  while (remembered.size > MAX_REMEMBERED) {
    const oldest = remembered.keys().next().value;
    if (oldest === undefined) break;
    remembered.delete(oldest);
  }
  while (loggedOut.size > MAX_REMEMBERED) {
    const oldest = loggedOut.keys().next().value;
    if (oldest === undefined) break;
    loggedOut.delete(oldest);
  }
}

function isLoggedOut(key: string): boolean {
  const forgetAt = loggedOut.get(key);
  if (forgetAt === undefined) return false;
  if (forgetAt > Date.now()) return true;
  loggedOut.delete(key);
  return false;
}

/**
 * Refreshes a session at most once per refresh token. Callers that arrive while the refresh runs, or within
 * `REFRESH_REUSE_WINDOW_MS` after it, share its outcome instead of presenting the token again. Only definite
 * answers are remembered: a backend that could not answer is retried by the next call. Logout invalidates
 * both pending and remembered outcomes before callers can set replacement cookies.
 */
export async function refreshSession(restaurantSlug: string, refreshToken: string, requestId: string): Promise<SessionRefreshOutcome> {
  const key = sessionKey(restaurantSlug, refreshToken);
  forgetExpired(Date.now());
  if (isLoggedOut(key)) return { kind: "logged-out" };

  let attempt: Promise<RefreshOutcome>;
  const done = remembered.get(key);
  if (done) {
    attempt = Promise.resolve(done.outcome);
  } else {
    const running = inFlight.get(key);
    if (running) {
      attempt = running;
    } else {
      attempt = refreshWithBackend(restaurantSlug, refreshToken, requestId)
        .then((outcome) => {
          if (outcome.kind !== "unavailable" && !isLoggedOut(key)) {
            remembered.set(key, { outcome, forgetAt: Date.now() + REFRESH_REUSE_WINDOW_MS });
          }
          return outcome;
        })
        .finally(() => inFlight.delete(key));
      inFlight.set(key, attempt);
    }
  }

  const outcome = await attempt;
  return isLoggedOut(key) ? { kind: "logged-out" } : outcome;
}

/**
 * Invalidates this browser session before revocation starts. If refresh rotation overlaps logout, the
 * rotated refresh token is revoked too and every waiter receives `logged-out` instead of setting cookies.
 */
export async function logoutSession(restaurantSlug: string, refreshToken: string, requestId: string): Promise<void> {
  const key = sessionKey(restaurantSlug, refreshToken);
  forgetExpired(Date.now());
  loggedOut.set(key, Date.now() + LOGOUT_INVALIDATION_WINDOW_MS);

  const pendingOutcome = inFlight.get(key) ?? Promise.resolve(remembered.get(key)?.outcome);
  remembered.delete(key);
  const [, outcome] = await Promise.all([logoutWithBackend(restaurantSlug, refreshToken, requestId), pendingOutcome]);
  if (outcome?.kind === "refreshed" && outcome.credentials.refreshToken !== refreshToken) {
    await logoutWithBackend(restaurantSlug, outcome.credentials.refreshToken, requestId);
  }
}
