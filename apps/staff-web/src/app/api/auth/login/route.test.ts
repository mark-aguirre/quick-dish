// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  ACCESS_TOKEN,
  ADMIN_PROFILE,
  KITCHEN_PROFILE,
  NEW_ACCESS_TOKEN,
  NEW_REFRESH_TOKEN,
  STAFF_ORIGIN,
  backendProblem,
  backendSession,
  jsonResponse,
  sameOriginInit,
  setCookies,
  useStaffEnvironment,
} from "../../../../test/session-fixtures";
import { openStaffSession } from "../../../../lib/staff-session";
import { POST } from "./route";

const fetchMock = vi.fn<typeof fetch>();

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  useStaffEnvironment();
});
afterEach(() => {
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

function loginRequest(body: unknown, extra: Record<string, string> = {}, init: Partial<ReturnType<typeof sameOriginInit>> = {}): Request {
  return new Request(`${STAFF_ORIGIN}/api/auth/login`, {
    ...sameOriginInit("POST", undefined, { "content-type": "application/json", ...extra }),
    ...init,
    body: typeof body === "string" ? body : JSON.stringify(body),
  });
}

const credentials = { restaurantSlug: "  Casa-Verde ", email: "Owner@Casa-Verde.test", password: "correct horse battery staple" };

describe("POST /api/auth/login", () => {
  it("signs in through the backend and answers with cookies only", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse(backendSession({ accessToken: ACCESS_TOKEN })));

    const response = await POST(loginRequest(credentials));

    expect(response.status).toBe(204);
    expect(await response.text()).toBe("");
    expect(response.headers.get("Cache-Control")).toBe("no-store");
    const set = setCookies(response);
    expect(Object.keys(set).sort()).toEqual(["qd_staff_access", "qd_staff_refresh", "qd_staff_session"]);
    expect(set.qd_staff_access).toContain(ACCESS_TOKEN);
    expect(set.qd_staff_refresh).toContain(NEW_REFRESH_TOKEN);
    for (const header of Object.values(set)) expect(header).toMatch(/HttpOnly/i);
    for (const header of Object.values(set)) expect(header).toMatch(/SameSite=strict/i);
    for (const header of Object.values(set)) expect(header).toMatch(/Secure/i);
    const sealed = decodeURIComponent(set.qd_staff_session.split(";")[0].split("=")[1]);
    expect(openStaffSession(sealed)).toMatchObject({ restaurantSlug: "casa-verde", profile: ADMIN_PROFILE });
  });

  it("never puts a token in a header other than Set-Cookie", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse(backendSession()));
    const response = await POST(loginRequest(credentials));
    for (const [name, value] of response.headers) {
      if (name === "set-cookie") continue;
      expect(value).not.toContain(NEW_ACCESS_TOKEN);
      expect(value).not.toContain(NEW_REFRESH_TOKEN);
    }
  });

  it("sends the normalized restaurant slug and credentials to the generated login operation", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse(backendSession()));
    await POST(loginRequest(credentials));
    const [url, init] = fetchMock.mock.calls[0];
    expect(String(url)).toBe("https://api.quickdish.test/api/staff/v1/auth/login");
    expect(init?.method).toBe("POST");
    expect(JSON.parse(String(init?.body))).toEqual({ restaurantSlug: "casa-verde", email: "Owner@Casa-Verde.test", password: credentials.password });
    expect(new Headers(init?.headers).has("Authorization")).toBe(false);
  });

  it.each([
    ["one literal", "203.0.113.7", "203.0.113.7"],
    ["a proxy chain", "203.0.113.7, 198.51.100.1", null],
    ["no header at all", undefined, null],
  ])("forwards the staff member's address to the backend for %s", async (_label, inbound, expected) => {
    fetchMock.mockResolvedValueOnce(jsonResponse(backendSession()));

    await POST(loginRequest(credentials, inbound === undefined ? {} : { "x-forwarded-for": inbound }));

    expect(new Headers(fetchMock.mock.calls[0][1]?.headers).get("X-Forwarded-For")).toBe(expected);
  });

  it("answers the same safe 401 for a rejected sign-in, without backend text", async () => {
    fetchMock.mockResolvedValueOnce(backendProblem(401, "Bad credentials for owner@casa-verde.test"));
    const response = await POST(loginRequest(credentials));
    expect(response.status).toBe(401);
    expect(response.headers.getSetCookie()).toEqual([]);
    const text = JSON.stringify(await response.json());
    expect(text).not.toContain("owner@casa-verde");
    expect(text).not.toContain("backend-secret-type");
  });

  it("passes a bounded Retry-After on to the browser when the backend throttles", async () => {
    fetchMock.mockResolvedValueOnce(new Response("{}", { status: 429, headers: { "Content-Type": "application/problem+json", "Retry-After": "600" } }));
    const response = await POST(loginRequest(credentials));
    expect(response.status).toBe(429);
    expect(response.headers.get("Retry-After")).toBe("600");
  });

  it.each([500, 503])("hides a backend %i behind a fixed 502", async (status) => {
    fetchMock.mockResolvedValueOnce(backendProblem(status, "NullPointerException at com.quickdish"));
    const response = await POST(loginRequest(credentials));
    expect(response.status).toBe(502);
    expect(JSON.stringify(await response.json())).not.toContain("NullPointer");
  });

  it("answers 502 when the backend cannot be reached", async () => {
    fetchMock.mockRejectedValueOnce(new TypeError("connect ECONNREFUSED 10.1.2.3:8080"));
    const response = await POST(loginRequest(credentials));
    expect(response.status).toBe(502);
    expect(JSON.stringify(await response.json())).not.toContain("10.1.2.3");
  });

  it("refuses a backend answer that is not a valid session", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ accessToken: "a b", refreshToken: "x", expiresInSeconds: 900, profile: ADMIN_PROFILE }));
    const response = await POST(loginRequest(credentials));
    expect(response.status).toBe(502);
    expect(response.headers.getSetCookie()).toEqual([]);
  });

  it("refuses an account without a staff role and ends the session it just opened", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse(backendSession({ profile: { ...KITCHEN_PROFILE, roles: [] } }))).mockResolvedValueOnce(new Response(null, { status: 204 }));
    const response = await POST(loginRequest(credentials));
    expect(response.status).toBe(403);
    expect(response.headers.getSetCookie()).toEqual([]);
    expect(String(fetchMock.mock.calls[1][0])).toContain("/auth/logout");
  });

  it.each([
    ["an empty password", { ...credentials, password: "" }],
    ["a missing email", { restaurantSlug: "casa-verde", password: "x" }],
    ["a non-ASCII restaurant code", { ...credentials, restaurantSlug: "casa-verde\u212A" }],
    ["a restaurant code with a path", { ...credentials, restaurantSlug: "../admin" }],
    ["an oversized password", { ...credentials, password: "x".repeat(513) }],
    ["an unknown field", { ...credentials, role: "ADMIN" }],
    ["a non-object body", "[]"],
    ["invalid JSON", "{nope"],
  ])("answers 400 for %s without calling the backend", async (_name, body) => {
    const response = await POST(loginRequest(body));
    expect(response.status).toBe(400);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("rejects a declared oversized body before parsing it", async () => {
    const response = await POST(loginRequest("{}", { "content-length": "4097" }));
    expect(response.status).toBe(413);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("bounds a lengthless oversized body while reading it", async () => {
    const response = await POST(loginRequest("x".repeat(4097)));
    expect(response.status).toBe(413);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("refuses a cross-origin sign-in before reading the body", async () => {
    const response = await POST(loginRequest(credentials, { origin: "https://evil.test" }));
    expect(response.status).toBe(403);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("answers 503 before calling the backend when the session secret is not configured", async () => {
    vi.stubEnv("QUICKDISH_STAFF_SESSION_SECRET", "");
    const response = await POST(loginRequest(credentials));
    expect(response.status).toBe(503);
    expect(response.headers.getSetCookie()).toEqual([]);
    expect(fetchMock).not.toHaveBeenCalled();
  });
});
