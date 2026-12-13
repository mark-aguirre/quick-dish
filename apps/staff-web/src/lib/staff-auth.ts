import { ApiHttpError, createApiClient } from "@quickdish/api-client";
import type { components } from "@quickdish/api-client";
import { z } from "zod";
import { parseRetryAfter } from "./request-guards";
import { staffApiBaseUrl } from "./staff-env";
import { staffCredentialsSchema } from "./staff-session";
import type { StaffCredentials } from "./staff-session";

export type StaffSignupRequest = components["schemas"]["StaffSignupRequest"];
export type StaffLoginRequest = components["schemas"]["StaffLoginRequest"];

const AUTH_TIMEOUT_MS = 10_000;
/** Restaurant codes are ASCII letters, digits and hyphens. Non-ASCII is refused so case folding cannot change identity. */
const SLUG_CHARACTERS = /^[A-Za-z0-9-]+$/;
const NEW_SLUG_CHARACTERS = /^[A-Za-z0-9]+(?:-[A-Za-z0-9]+)*$/;

/** The signup form body the BFF accepts. Bounds mirror `StaffSignupRequest` in the contract. */
export const signupInputSchema = z.strictObject({
  restaurantName: z.string().trim().min(1).max(120),
  restaurantSlug: z.string().trim().min(3).max(63).regex(NEW_SLUG_CHARACTERS),
  displayName: z.string().trim().min(1).max(120),
  email: z.string().trim().min(1).max(254),
  password: z.string().min(12).max(128),
});

/** Browser signup input includes a stable key that the BFF forwards as a header, never in the backend body. */
export const signupBrowserInputSchema = signupInputSchema.extend({
  idempotencyKey: z.string().uuid(),
});

/** The login form body the BFF accepts. Bounds mirror `StaffLoginRequest` in the contract. */
export const loginInputSchema = z.strictObject({
  restaurantSlug: z.string().trim().min(1).max(100).regex(SLUG_CHARACTERS),
  email: z.string().trim().min(1).max(300),
  password: z.string().min(1).max(512),
});

/** Exactly 32 random bytes as unpadded Base64url, the shape the contract gives a credential link's token. */
const CREDENTIAL_TOKEN = /^[A-Za-z0-9_-]{43}$/;

/** Accepting an invitation. Bounds mirror `StaffInvitationAcceptRequest` in the contract. */
export const invitationAcceptInputSchema = z.strictObject({
  restaurantSlug: z.string().trim().min(1).max(100).regex(SLUG_CHARACTERS),
  token: z.string().regex(CREDENTIAL_TOKEN),
  password: z.string().min(12).max(128),
});

/** Asking for a reset link. Bounds mirror `StaffPasswordResetRequest` in the contract. */
export const passwordResetInputSchema = z.strictObject({
  restaurantSlug: z.string().trim().min(1).max(100).regex(SLUG_CHARACTERS),
  email: z.string().trim().min(1).max(300),
});

/** Completing a reset. Bounds mirror `StaffPasswordResetConfirmRequest` in the contract. */
export const passwordResetConfirmInputSchema = invitationAcceptInputSchema;

/** The slug exactly as the backend normalizes it (trim, lowercase). */
export function normalizeSlug(slug: string): string {
  return slug.trim().toLowerCase();
}

export type SignupOutcome =
  | { kind: "signed-in"; credentials: StaffCredentials }
  | { kind: "invalid-signup" }
  | { kind: "conflict" }
  | { kind: "rate-limited"; retryAfterSeconds: number | undefined }
  | { kind: "unavailable" };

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

/** Creates a restaurant through the declared signup operation and validates the returned session. */
export async function signupWithBackend(
  input: StaffSignupRequest,
  idempotencyKey: string,
  requestId: string,
  clientIp?: string,
): Promise<SignupOutcome> {
  try {
    const result = await client().request("post", "/api/staff/v1/auth/signup", {
      body: input,
      headers: { "Idempotency-Key": idempotencyKey },
      requestId,
      clientIp,
      signal: AbortSignal.timeout(AUTH_TIMEOUT_MS),
    });
    const credentials = parseCredentials(result.data);
    return credentials ? { kind: "signed-in", credentials } : { kind: "unavailable" };
  } catch (error) {
    if (error instanceof ApiHttpError) {
      if (error.status === 400) return { kind: "invalid-signup" };
      if (error.status === 409) return { kind: "conflict" };
      if (error.status === 429) return { kind: "rate-limited", retryAfterSeconds: parseRetryAfter(error.headers.get("Retry-After")) };
    }
    return { kind: "unavailable" };
  }
}

/** Signs in through the generated login operation. Backend text is reduced to a kind and dropped. */
export async function loginWithBackend(input: StaffLoginRequest, requestId: string, clientIp?: string): Promise<LoginOutcome> {
  try {
    const result = await client().request("post", "/api/staff/v1/auth/login", {
      body: input,
      requestId,
      clientIp,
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
export async function refreshWithBackend(restaurantSlug: string, refreshToken: string, requestId: string, clientIp?: string): Promise<RefreshOutcome> {
  try {
    const result = await client().request("post", "/api/staff/v1/auth/refresh", {
      body: { restaurantSlug, refreshToken },
      requestId,
      clientIp,
      signal: AbortSignal.timeout(AUTH_TIMEOUT_MS),
    });
    const credentials = parseCredentials(result.data);
    return credentials ? { kind: "refreshed", credentials } : { kind: "unavailable" };
  } catch (error) {
    if (error instanceof ApiHttpError && (error.status === 401 || error.status === 400)) return { kind: "rejected" };
    return { kind: "unavailable" };
  }
}

/**
 * What a credential route can answer. `invalid-link` covers every unusable link, because the backend answers one
 * `401` for all of them and the page must not invent a distinction the API refuses to make.
 */
export type CredentialOutcome =
  | { kind: "done" }
  | { kind: "invalid-link" }
  | { kind: "invalid-password" }
  | { kind: "rate-limited"; retryAfterSeconds: number | undefined }
  | { kind: "unavailable" };

function credentialOutcome(error: unknown): CredentialOutcome {
  if (error instanceof ApiHttpError) {
    if (error.status === 401) return { kind: "invalid-link" };
    if (error.status === 400) return { kind: "invalid-password" };
    if (error.status === 429) return { kind: "rate-limited", retryAfterSeconds: parseRetryAfter(error.headers.get("Retry-After")) };
  }
  return { kind: "unavailable" };
}

/** Sets an invited member's first password. Returns no token and starts no session. */
export async function acceptInvitationWithBackend(
  input: z.infer<typeof invitationAcceptInputSchema>,
  requestId: string,
  clientIp?: string,
): Promise<CredentialOutcome> {
  try {
    await client().request("post", "/api/staff/v1/auth/invitation/accept", {
      body: input,
      requestId,
      clientIp,
      signal: AbortSignal.timeout(AUTH_TIMEOUT_MS),
    });
    return { kind: "done" };
  } catch (error) {
    return credentialOutcome(error);
  }
}

/**
 * Asks for a reset link. The backend answers `202` whatever the restaurant code and email are, so this returns
 * `done` for an account that does not exist as well: the page must say the same thing either way.
 */
export async function requestPasswordResetWithBackend(
  input: z.infer<typeof passwordResetInputSchema>,
  requestId: string,
  clientIp?: string,
): Promise<CredentialOutcome> {
  try {
    await client().request("post", "/api/staff/v1/auth/password-reset", {
      body: input,
      requestId,
      clientIp,
      signal: AbortSignal.timeout(AUTH_TIMEOUT_MS),
    });
    return { kind: "done" };
  } catch (error) {
    return credentialOutcome(error);
  }
}

/** Sets a new password from a reset link. The backend ends every earlier session of that account. */
export async function confirmPasswordResetWithBackend(
  input: z.infer<typeof passwordResetConfirmInputSchema>,
  requestId: string,
  clientIp?: string,
): Promise<CredentialOutcome> {
  try {
    await client().request("post", "/api/staff/v1/auth/password-reset/confirm", {
      body: input,
      requestId,
      clientIp,
      signal: AbortSignal.timeout(AUTH_TIMEOUT_MS),
    });
    return { kind: "done" };
  } catch (error) {
    return credentialOutcome(error);
  }
}

/** Revokes a session family. Best effort: failures are swallowed because the caller clears cookies anyway. */
export async function logoutWithBackend(restaurantSlug: string, refreshToken: string, requestId: string, clientIp?: string): Promise<void> {
  try {
    await client().request("post", "/api/staff/v1/auth/logout", {
      body: { restaurantSlug, refreshToken },
      requestId,
      clientIp,
      signal: AbortSignal.timeout(AUTH_TIMEOUT_MS),
    });
  } catch {
    // Best effort: the session is over for this browser whether or not the backend heard about it.
  }
}
