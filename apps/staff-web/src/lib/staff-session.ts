import { createCipheriv, createDecipheriv, hkdfSync, randomBytes } from "node:crypto";
import { cookies } from "next/headers";
import type { NextResponse } from "next/server";
import { z } from "zod";
import { staffSessionSecret } from "./staff-env";
import { ACCESS_COOKIE, REFRESH_COOKIE, SESSION_COOKIE } from "./staff-cookie-names";

export type { StaffProfile, StaffRole } from "./staff-access";

export { ACCESS_COOKIE, REFRESH_COOKIE, SESSION_COOKIE };

/** Access tokens live 15 minutes and refresh tokens 30 days (contract: StaffSession). */
export const ACCESS_MAX_AGE_SECONDS = 15 * 60;
export const REFRESH_MAX_AGE_SECONDS = 30 * 24 * 60 * 60;

const FORMAT_VERSION = "v1";
const KEY_INFO = "quickdish-staff-session/v1";
const IV_BYTES = 12;
const TAG_BYTES = 16;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

const profileSchema = z.object({
  id: z.string().regex(UUID),
  restaurantId: z.string().regex(UUID),
  email: z.string().min(1).max(300),
  displayName: z.string().min(1).max(200),
  roles: z.array(z.enum(["ADMIN", "MANAGER", "CASHIER", "KITCHEN", "DEMO"])).max(8),
});

/** What the backend returns on login and refresh (`StaffSession`). Server-side only: it holds credentials. */
export const staffCredentialsSchema = z.object({
  accessToken: z.string().regex(/^[\x21-\x7E]+$/).max(4096),
  refreshToken: z.string().regex(/^[\x21-\x7E]+$/).max(256),
  expiresInSeconds: z.number().int().min(1).max(86_400),
  profile: profileSchema,
});

export type StaffCredentials = z.infer<typeof staffCredentialsSchema>;

const sessionSchema = z.object({
  profile: profileSchema,
  restaurantSlug: z.string().min(1).max(100),
  /** Epoch seconds. The session is over after this moment even if every cookie is still present. */
  expiresAt: z.number().int().positive(),
});

/** The server's verified view of a staff session. */
export type StaffSessionData = z.infer<typeof sessionSchema>;

function sessionKey(): Buffer {
  return Buffer.from(hkdfSync("sha256", staffSessionSecret(), Buffer.alloc(0), KEY_INFO, 32));
}

/**
 * Encrypts and authenticates the profile, roles and normalized restaurant slug with AES-256-GCM under a key
 * derived from `QUICKDISH_STAFF_SESSION_SECRET`. The result is the value of the HttpOnly profile cookie.
 */
export function sealStaffSession(data: StaffSessionData): string {
  const iv = randomBytes(IV_BYTES);
  const cipher = createCipheriv("aes-256-gcm", sessionKey(), iv, { authTagLength: TAG_BYTES });
  cipher.setAAD(Buffer.from(FORMAT_VERSION));
  const ciphertext = Buffer.concat([cipher.update(JSON.stringify(sessionSchema.parse(data)), "utf8"), cipher.final()]);
  return [FORMAT_VERSION, iv.toString("base64url"), ciphertext.toString("base64url"), cipher.getAuthTag().toString("base64url")].join(".");
}

/**
 * Verifies and decrypts a profile cookie value. Anything malformed, altered, forged with another secret or
 * past its expiry yields `null`. A missing or weak secret throws, because that is a deployment fault.
 */
export function openStaffSession(value: string | undefined, nowMs: number = Date.now()): StaffSessionData | null {
  if (!value) return null;
  const parts = value.split(".");
  if (parts.length !== 4 || parts[0] !== FORMAT_VERSION) return null;
  const iv = Buffer.from(parts[1], "base64url");
  const ciphertext = Buffer.from(parts[2], "base64url");
  const tag = Buffer.from(parts[3], "base64url");
  if (iv.length !== IV_BYTES || tag.length !== TAG_BYTES || ciphertext.length === 0) return null;
  const key = sessionKey();
  let plaintext: string;
  try {
    const decipher = createDecipheriv("aes-256-gcm", key, iv, { authTagLength: TAG_BYTES });
    decipher.setAAD(Buffer.from(FORMAT_VERSION));
    decipher.setAuthTag(tag);
    plaintext = Buffer.concat([decipher.update(ciphertext), decipher.final()]).toString("utf8");
  } catch {
    return null;
  }
  let parsed: ReturnType<typeof sessionSchema.safeParse>;
  try {
    parsed = sessionSchema.safeParse(JSON.parse(plaintext));
  } catch {
    return null;
  }
  if (!parsed.success || parsed.data.expiresAt * 1000 <= nowMs) return null;
  return parsed.data;
}

const COOKIE_ATTRIBUTES = { httpOnly: true, secure: true, sameSite: "strict", path: "/" } as const;

/**
 * Writes the access, refresh and profile cookies: HttpOnly, Secure, SameSite=Strict and host-only (no Domain).
 * The access cookie is never kept longer than the 15 minutes the contract allows.
 */
export function setSessionCookies(response: NextResponse, credentials: StaffCredentials, restaurantSlug: string, nowMs: number = Date.now()): void {
  const sessionExpiresAt = Math.floor(nowMs / 1000) + REFRESH_MAX_AGE_SECONDS;
  response.cookies.set(ACCESS_COOKIE, credentials.accessToken, { ...COOKIE_ATTRIBUTES, maxAge: Math.min(credentials.expiresInSeconds, ACCESS_MAX_AGE_SECONDS) });
  response.cookies.set(REFRESH_COOKIE, credentials.refreshToken, { ...COOKIE_ATTRIBUTES, maxAge: REFRESH_MAX_AGE_SECONDS });
  response.cookies.set(SESSION_COOKIE, sealStaffSession({ profile: credentials.profile, restaurantSlug, expiresAt: sessionExpiresAt }), {
    ...COOKIE_ATTRIBUTES,
    maxAge: REFRESH_MAX_AGE_SECONDS,
  });
  dropInternalCookieCopy(response);
}

/** Expires all three cookies. Safe to call whatever the session state, and needs no configuration. */
export function clearSessionCookies(response: NextResponse): void {
  for (const name of [ACCESS_COOKIE, REFRESH_COOKIE, SESSION_COOKIE]) {
    response.cookies.set(name, "", { ...COOKIE_ATTRIBUTES, maxAge: 0 });
  }
  dropInternalCookieCopy(response);
}

/** `NextResponse.cookies` also writes a combined copy of every cookie into an internal header; keep tokens out of it. */
function dropInternalCookieCopy(response: NextResponse): void {
  response.headers.delete("x-middleware-set-cookie");
}

/** One cookie of a request, decoded, or `undefined`. */
export function readCookie(request: Request, name: string): string | undefined {
  const header = request.headers.get("cookie");
  if (!header) return undefined;
  for (const pair of header.split(";")) {
    const separator = pair.indexOf("=");
    if (separator === -1 || pair.slice(0, separator).trim() !== name) continue;
    const raw = pair.slice(separator + 1).trim();
    try {
      return decodeURIComponent(raw);
    } catch {
      return undefined;
    }
  }
  return undefined;
}

/** The verified session of a request: a valid profile cookie and a refresh cookie, or `null`. */
export function readRequestSession(request: Request, nowMs: number = Date.now()): StaffSessionData | null {
  if (!readCookie(request, REFRESH_COOKIE)) return null;
  return openStaffSession(readCookie(request, SESSION_COOKIE), nowMs);
}

/** The verified session behind the current Server Component render, or `null` when signed out or expired. */
export async function getStaffSession(): Promise<StaffSessionData | null> {
  const store = await cookies();
  if (!store.get(REFRESH_COOKIE)?.value) return null;
  return openStaffSession(store.get(SESSION_COOKIE)?.value);
}
