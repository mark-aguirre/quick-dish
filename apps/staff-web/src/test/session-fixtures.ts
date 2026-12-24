import { vi } from "vitest";
import { sealStaffSession } from "../lib/staff-session";
import type { StaffProfile } from "../lib/staff-session";

export const TEST_SECRET = Buffer.alloc(48, 7).toString("base64");
export const TEST_API_BASE = "https://api.quickdish.test";
export const STAFF_ORIGIN = "https://staff.quickdish.test";

export const ADMIN_PROFILE: StaffProfile = {
  id: "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a10",
  restaurantId: "0b3c9f3a-5d2e-4c55-8f1e-2a3b4c5d6e7f",
  email: "owner@casa-verde.test",
  displayName: "Ana Reyes",
  roles: ["ADMIN"],
};

export const KITCHEN_PROFILE: StaffProfile = { ...ADMIN_PROFILE, id: "1c2d3e4f-0000-4000-8000-00000000abcd", email: "cook@casa-verde.test", displayName: "Ben Cruz", roles: ["KITCHEN"] };

export const MANAGER_PROFILE: StaffProfile = { ...ADMIN_PROFILE, id: "2d3e4f50-0000-4000-8000-00000000bcde", email: "lead@casa-verde.test", displayName: "Cris Lim", roles: ["MANAGER"] };

export const CASHIER_PROFILE: StaffProfile = { ...ADMIN_PROFILE, id: "3e4f5061-0000-4000-8000-00000000cdef", email: "counter@casa-verde.test", displayName: "Dina Santos", roles: ["CASHIER"] };
/** The public read-only demo visitor. Its roles are exactly `["DEMO"]`; the sign-in route refuses anything else. */
export const DEMO_PROFILE: StaffProfile = { ...ADMIN_PROFILE, id: "4f506172-0000-4000-8000-00000000def0", email: "demo-visitor@quickdish.test", displayName: "Demo visitor", roles: ["DEMO"] };
/** The visitor who chose the counter demo. The second role picks the launcher; the API still refuses every write. */
export const DEMO_CASHIER_PROFILE: StaffProfile = { ...ADMIN_PROFILE, id: "50617283-0000-4000-8000-00000000ef01", email: "demo-cashier@quickdish.test", displayName: "Demo cashier", roles: ["DEMO", "CASHIER"] };
/** The visitor who chose the kitchen demo. */
export const DEMO_KITCHEN_PROFILE: StaffProfile = { ...ADMIN_PROFILE, id: "61728394-0000-4000-8000-00000000f012", email: "demo-kitchen@quickdish.test", displayName: "Demo kitchen", roles: ["DEMO", "KITCHEN"] };

export const ACCESS_TOKEN = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJhZG1pbiJ9.access-signature-value";
export const REFRESH_TOKEN = "refresh_token_value_0123456789_ABCDEFGHIJKLMN";
export const NEW_ACCESS_TOKEN = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJuZXcifQ.new-access-signature";
export const NEW_REFRESH_TOKEN = "new_refresh_token_9876543210_ZYXWVUTSRQPONM";

export function useStaffEnvironment(): void {
  vi.stubEnv("QUICKDISH_STAFF_SESSION_SECRET", TEST_SECRET);
  vi.stubEnv("QUICKDISH_API_BASE_URL", TEST_API_BASE);
}

export interface CookieParts {
  access?: string | null;
  refresh?: string | null;
  session?: string | null;
}

/** A Cookie header carrying a signed-in staff session. Pass `null` to leave a cookie out. */
export function sessionCookies(profile: StaffProfile = ADMIN_PROFILE, parts: CookieParts = {}): string {
  const access = parts.access === undefined ? ACCESS_TOKEN : parts.access;
  const refresh = parts.refresh === undefined ? REFRESH_TOKEN : parts.refresh;
  const session = parts.session === undefined ? sealStaffSession({ profile, restaurantSlug: "casa-verde", expiresAt: Math.floor(Date.now() / 1000) + 3600 }) : parts.session;
  const pairs: string[] = [];
  if (access) pairs.push(`qd_staff_access=${access}`);
  if (refresh) pairs.push(`qd_staff_refresh=${refresh}`);
  if (session) pairs.push(`qd_staff_session=${session}`);
  return pairs.join("; ");
}

export function sameOriginInit(method: string, cookie: string | undefined, extra: Record<string, string> = {}): RequestInit {
  const headers: Record<string, string> = { host: "staff.quickdish.test", origin: STAFF_ORIGIN, "sec-fetch-site": "same-origin", ...extra };
  if (cookie) headers.cookie = cookie;
  return { method, headers };
}

export function jsonResponse(body: unknown, status = 200, headers: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json", ...headers } });
}

export function backendSession(overrides: Partial<{ accessToken: string; refreshToken: string; profile: StaffProfile }> = {}) {
  return {
    accessToken: NEW_ACCESS_TOKEN,
    refreshToken: NEW_REFRESH_TOKEN,
    expiresInSeconds: 900,
    profile: ADMIN_PROFILE,
    ...overrides,
  };
}

export function backendProblem(status: number, title: string, extra: Record<string, unknown> = {}): Response {
  return new Response(JSON.stringify({ type: "urn:quickdish:problem:backend-secret-type", title, status, detail: "stack trace from backend", requestId: "backend-req-1", ...extra }), {
    status,
    headers: { "Content-Type": "application/problem+json" },
  });
}

/** Every `Set-Cookie` of a response as `name -> full header`. */
export function setCookies(response: Response): Record<string, string> {
  const result: Record<string, string> = {};
  for (const header of response.headers.getSetCookie()) {
    const name = header.slice(0, header.indexOf("="));
    result[name] = header;
  }
  return result;
}
