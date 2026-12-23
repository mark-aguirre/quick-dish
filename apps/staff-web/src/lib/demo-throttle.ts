import { createHash } from "node:crypto";

/**
 * A per-address window on the demo sign-in route. The API's own login throttle counts *failures*, and every
 * demo click is a success with the same slug and email, so without this one address could mint sessions in a
 * loop. Ten sign-ins per address per fifteen minutes is far above what exploring the console needs and far
 * below what is worth scripting.
 *
 * The same shape and the same caveat as the API's `LoginThrottle`: the counters live in this process, so a
 * second staff-web replica would allow the limit again. V1 runs one replica (session refresh is serialized in
 * memory per process for the same reason).
 */
const WINDOW_MS = 15 * 60 * 1000;
const MAX_PER_WINDOW = 10;
/** Bounded so a flood of distinct addresses cannot grow this map without limit. */
const MAX_KEYS = 10_000;

interface Window {
  /** Sign-ins served in this window. */
  count: number;
  /** Epoch milliseconds the window ends at. */
  endsAt: number;
}

const windows = new Map<string, Window>();

/**
 * Addresses are kept as a digest, so a heap dump or a log of this map is not a list of who looked at the
 * demo. Truncation to 128 bits keeps the keys small and stays far past any collision that matters here.
 */
function keyFor(address: string | undefined): string {
  // No forwarded address means the ingress did not name exactly one, so every such request shares a window.
  // Counting them together is the safe direction for a public route that spends a credential.
  return createHash("sha256").update(address ?? "unknown").digest("hex").slice(0, 32);
}

/** Frees one slot: the quietest window that is not currently blocked, or else the one that ends soonest. */
function evictOne(nowMs: number): void {
  let victim: string | undefined;
  let victimCount = Number.POSITIVE_INFINITY;
  let victimEndsAt = Number.POSITIVE_INFINITY;
  for (const [key, window] of windows) {
    if (window.endsAt <= nowMs) {
      windows.delete(key);
      return;
    }
    const blocked = window.count >= MAX_PER_WINDOW;
    // An unblocked window always outranks a blocked one as a victim: dropping a blocked one hands its
    // address a fresh allowance, which is exactly what the limit is for.
    const better = blocked
      ? victim === undefined && window.endsAt < victimEndsAt
      : victimCount === Number.POSITIVE_INFINITY || window.count < victimCount;
    if (better) {
      victim = key;
      if (!blocked) victimCount = window.count;
      victimEndsAt = window.endsAt;
    }
  }
  if (victim !== undefined) windows.delete(victim);
}

export interface DemoThrottleDecision {
  allowed: boolean;
  /** Whole seconds until the window ends, for `Retry-After`. At least 1 when refused. */
  retryAfterSeconds: number;
  /** The digest of the address, safe to log. Never the address itself. */
  key: string;
}

/**
 * Counts one demo sign-in attempt and says whether to serve it. Call once per request, before signing in:
 * a refused call is not counted again, so a blocked address cannot extend its own block by retrying.
 */
export function recordDemoSignIn(address: string | undefined, nowMs: number = Date.now()): DemoThrottleDecision {
  const key = keyFor(address);
  const current = windows.get(key);

  if (!current || current.endsAt <= nowMs) {
    if (!current && windows.size >= MAX_KEYS) evictOne(nowMs);
    windows.set(key, { count: 1, endsAt: nowMs + WINDOW_MS });
    return { allowed: true, retryAfterSeconds: 0, key };
  }

  if (current.count >= MAX_PER_WINDOW) {
    return { allowed: false, retryAfterSeconds: Math.max(1, Math.ceil((current.endsAt - nowMs) / 1000)), key };
  }

  current.count += 1;
  return { allowed: true, retryAfterSeconds: 0, key };
}

/** Test seam: empties every window. */
export function resetDemoThrottle(): void {
  windows.clear();
}
