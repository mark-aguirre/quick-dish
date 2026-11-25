import { ApiHttpError, createApiClient } from "@quickdish/api-client";
import type { components } from "@quickdish/api-client";
import { z } from "zod";
import { parseRetryAfter } from "./request-guards";
import { staffApiBaseUrl } from "./staff-env";
import { staffCredentialsSchema } from "./staff-session";
import type { StaffCredentials } from "./staff-session";

export type StaffLoginRequest = components["schemas"]["StaffLoginRequest"];

const AUTH_TIMEOUT_MS = 10_000;
/** Restaurant codes are ASCII letters, digits and hyphens. Non-ASCII is refused so case folding cannot change identity. */
const SLUG_CHARACTERS = /^[A-Za-z0-9-]+$/;

/** The login form body the BFF accepts. Bounds mirror `StaffLoginRequest` in the contract. */
export const loginInputSchema = z.strictObject({
  restaurantSlug: z.string().trim().min(1).max(100).regex(SLUG_CHARACTERS),
  email: z.string().trim().min(1).max(300),
  password: z.string().min(1).max(512),
});

/** The slug exactly as the backend normalizes it (trim, lowercase). */
export function normalizeSlug(slug: string): string {
  return slug.trim().toLowerCase();
}

export type LoginOutcome =
  | { kind: "signed-in"; credentials: StaffCredentials }
  | { kind: "invalid-credentials" }
  | { kind: "rate-limited"; retryAfterSeconds: number | undefined }
  | { kind: "unavailable" };

export type RefreshOutcome =
  | { kind: "refreshed"; credentials: StaffCredentials }
  /** The backend no longer accepts the refresh token: the session is over. */
  | { kind: "rejected" }
  /** The backend could not answer; the token may still be good. */
  | { kind: "unavailable" };

function client() {
  return createApiClient({
    baseUrl: staffApiBaseUrl(),
    fetchImpl: (input, init) => fetch(input, { ...init, cache: "no-store" }),
  });
}

function parseCredentials(data: unknown): StaffCredentials | null {
  const parsed = staffCredentialsSchema.safeParse(data);
  return parsed.success ? parsed.data : null;
}

/** Signs in through the generated login operation. Backend text is reduced to a kind and dropped. */
export async function loginWithBackend(input: StaffLoginRequest, requestId: string): Promise<LoginOutcome> {
  try {
    const result = await client().request("post", "/api/staff/v1/auth/login", {
      body: input,
      requestId,
      signal: AbortSignal.timeout(AUTH_TIMEOUT_MS),
    });
    const credentials = parseCredentials(result.data);
    return credentials ? { kind: "signed-in", credentials } : { kind: "unavailable" };
  } catch (error) {
    if (error instanceof ApiHttpError) {
      if (error.status === 401) return { kind: "invalid-credentials" };
      if (error.status === 429) return { kind: "rate-limited", retryAfterSeconds: parseRetryAfter(error.headers.get("Retry-After")) };
    }
    return { kind: "unavailable" };
  }
}

/** Exchanges a refresh token. The caller must serialize calls per session; see `session-refresh.ts`. */
export async function refreshWithBackend(restaurantSlug: string, refreshToken: string, requestId: string): Promise<RefreshOutcome> {
  try {
    const result = await client().request("post", "/api/staff/v1/auth/refresh", {
      body: { restaurantSlug, refreshToken },
      requestId,
      signal: AbortSignal.timeout(AUTH_TIMEOUT_MS),
    });
    const credentials = parseCredentials(result.data);
    return credentials ? { kind: "refreshed", credentials } : { kind: "unavailable" };
  } catch (error) {
    if (error instanceof ApiHttpError && (error.status === 401 || error.status === 400)) return { kind: "rejected" };
    return { kind: "unavailable" };
  }
}

/** Revokes a session family. Best effort: failures are swallowed because the caller clears cookies anyway. */
export async function logoutWithBackend(restaurantSlug: string, refreshToken: string, requestId: string): Promise<void> {
  try {
    await client().request("post", "/api/staff/v1/auth/logout", {
      body: { restaurantSlug, refreshToken },
      requestId,
      signal: AbortSignal.timeout(AUTH_TIMEOUT_MS),
    });
  } catch {
    // Best effort: the session is over for this browser whether or not the backend heard about it.
  }
}
