import { createHash } from "node:crypto";
import { logoutWithBackend, refreshWithBackend } from "./staff-auth";
import type { RefreshOutcome } from "./staff-auth";
import type { StaffCredentials } from "./staff-session";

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

interface SessionGeneration {
  invalidated: boolean;
  holds: number;
  forgetAt: number;
}

/** An opaque generation held from a successful refresh until its caller commits replacement cookies. */
export interface SessionRefreshLease {
  readonly key: string;
  readonly generation: SessionGeneration;
  consumed: boolean;
}

export type SessionRefreshOutcome =
  | Exclude<RefreshOutcome, { kind: "refreshed" }>
  | { kind: "refreshed"; credentials: StaffCredentials; lease: SessionRefreshLease }
  | { kind: "logged-out" };

/**
 * Singleflight state. It is process-local on purpose: V1 runs one staff-web replica. With more replicas, a
 * request routed to another replica would not see these maps, so scale-out needs sticky sessions or shared
 * coordination keyed the same way.
 */
const inFlight = new Map<string, Promise<RefreshOutcome>>();
const remembered = new Map<string, Remembered>();
const loggedOut = new Map<string, number>();
const generations = new Map<string, SessionGeneration>();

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
  for (const [key, generation] of generations) {
    if (generation.holds === 0 && generation.forgetAt <= now) generations.delete(key);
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
  while (generations.size > MAX_REMEMBERED) {
    const removable = [...generations].find(([, generation]) => generation.holds === 0);
    if (!removable) break;
    generations.delete(removable[0]);
  }
}

function isLoggedOut(key: string): boolean {
  const forgetAt = loggedOut.get(key);
  if (forgetAt === undefined) return false;
  if (forgetAt > Date.now()) return true;
  loggedOut.delete(key);
  return false;
}

function holdGeneration(key: string): SessionGeneration {
  let generation = generations.get(key);
  if (!generation) {
    generation = { invalidated: false, holds: 0, forgetAt: Date.now() + LOGOUT_INVALIDATION_WINDOW_MS };
    generations.set(key, generation);
  }
  generation.holds += 1;
  return generation;
}

function releaseGeneration(key: string, generation: SessionGeneration): void {
  generation.holds -= 1;
  if (generation.holds === 0 && generation.forgetAt <= Date.now() && generations.get(key) === generation) {
    generations.delete(key);
  }
}

/**
 * Runs a replacement-cookie write only while the refresh generation is still current. The check and action
 * are synchronous, so logout cannot invalidate the generation between them. A lease can be consumed once.
 */
export function withValidSessionRefreshLease(lease: SessionRefreshLease, action: () => void): boolean {
  if (lease.consumed) return false;
  lease.consumed = true;
  const valid = generations.get(lease.key) === lease.generation && !lease.generation.invalidated && !isLoggedOut(lease.key);
  try {
    if (valid) action();
    return valid;
  } finally {
    releaseGeneration(lease.key, lease.generation);
  }
}

/**
 * Refreshes a session at most once per refresh token. Callers that arrive while the refresh runs, or within
 * `REFRESH_REUSE_WINDOW_MS` after it, share its outcome instead of presenting the token again. Only definite
 * answers are remembered: a backend that could not answer is retried by the next call. A refreshed outcome
 * carries a lease so logout can invalidate it until the caller atomically writes replacement cookies.
 */
export async function refreshSession(restaurantSlug: string, refreshToken: string, requestId: string, clientIp?: string): Promise<SessionRefreshOutcome> {
  const key = sessionKey(restaurantSlug, refreshToken);
  forgetExpired(Date.now());
  if (isLoggedOut(key)) return { kind: "logged-out" };

  const generation = holdGeneration(key);
  let leaseCreated = false;
  try {
    let attempt: Promise<RefreshOutcome>;
    const done = remembered.get(key);
    if (done) {
      attempt = Promise.resolve(done.outcome);
    } else {
      const running = inFlight.get(key);
      if (running) {
        attempt = running;
      } else {
        attempt = refreshWithBackend(restaurantSlug, refreshToken, requestId, clientIp)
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
    if (generation.invalidated || generations.get(key) !== generation || isLoggedOut(key)) return { kind: "logged-out" };
    if (outcome.kind !== "refreshed") return outcome;

    const rotatedKey = sessionKey(restaurantSlug, outcome.credentials.refreshToken);
    generations.set(rotatedKey, generation);
    leaseCreated = true;
    return { ...outcome, lease: { key, generation, consumed: false } };
  } finally {
    if (!leaseCreated) releaseGeneration(key, generation);
  }
}

/**
 * Invalidates this browser session before revocation starts. If refresh rotation overlaps logout, the
 * rotated refresh token is revoked too and every waiter or post-refresh proxy receives `logged-out` instead
 * of setting replacement cookies.
 */
export async function logoutSession(restaurantSlug: string, refreshToken: string, requestId: string, clientIp?: string): Promise<void> {
  const key = sessionKey(restaurantSlug, refreshToken);
  const now = Date.now();
  forgetExpired(now);

  let generation = generations.get(key);
  if (!generation) {
    generation = { invalidated: true, holds: 0, forgetAt: now + LOGOUT_INVALIDATION_WINDOW_MS };
    generations.set(key, generation);
  } else {
    generation.invalidated = true;
    generation.forgetAt = now + LOGOUT_INVALIDATION_WINDOW_MS;
  }

  const pendingOutcome = inFlight.get(key) ?? Promise.resolve(remembered.get(key)?.outcome);
  for (const [alias, candidate] of generations) {
    if (candidate !== generation) continue;
    loggedOut.set(alias, now + LOGOUT_INVALIDATION_WINDOW_MS);
    remembered.delete(alias);
  }

  const [, outcome] = await Promise.all([logoutWithBackend(restaurantSlug, refreshToken, requestId, clientIp), pendingOutcome]);
  if (outcome?.kind === "refreshed" && outcome.credentials.refreshToken !== refreshToken) {
    await logoutWithBackend(restaurantSlug, outcome.credentials.refreshToken, requestId, clientIp);
  }
}
