// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  ACCESS_TOKEN,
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

function signupRequest(body: unknown, extra: Record<string, string> = {}, init: Partial<ReturnType<typeof sameOriginInit>> = {}): Request {
  return new Request(`${STAFF_ORIGIN}/api/auth/signup`, {
    ...sameOriginInit("POST", undefined, { "content-type": "application/json", ...extra }),
    ...init,
    body: typeof body === "string" ? body : JSON.stringify(body),
  });
}

const signup = {
  idempotencyKey: "123e4567-e89b-42d3-a456-426614174000",
  restaurantName: "  Casa Verde  ",
  restaurantSlug: "  Casa-Verde  ",
  displayName: "  Ana Reyes  ",
  email: "  Owner@Casa-Verde.test  ",
  password: "correct horse battery staple",
};

describe("POST /api/auth/signup", () => {
  it("creates the account through the backend and answers with secure cookies only", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse(backendSession({ accessToken: ACCESS_TOKEN })));

    const response = await POST(signupRequest(signup));

    expect(response.status).toBe(204);
    expect(await response.text()).toBe("");
    expect(response.headers.get("Cache-Control")).toBe("no-store");
    const set = setCookies(response);
    expect(Object.keys(set).sort()).toEqual(["qd_staff_access", "qd_staff_refresh", "qd_staff_session"]);
    for (const header of Object.values(set)) {
      expect(header).toMatch(/HttpOnly/i);
      expect(header).toMatch(/SameSite=strict/i);
      expect(header).toMatch(/Secure/i);
    }
    const sealed = decodeURIComponent(set.qd_staff_session.split(";")[0].split("=")[1]);
    expect(openStaffSession(sealed)).toMatchObject({ restaurantSlug: "casa-verde" });
  });

  it("normalizes input and forwards the browser's idempotency key to the declared signup operation", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse(backendSession()));

    await POST(signupRequest(signup));

    const [url, init] = fetchMock.mock.calls[0];
    expect(String(url)).toBe("https://api.quickdish.test/api/staff/v1/auth/signup");
    expect(init?.method).toBe("POST");
    expect(JSON.parse(String(init?.body))).toEqual({
      restaurantName: "Casa Verde",
      restaurantSlug: "casa-verde",
      displayName: "Ana Reyes",
      email: "Owner@Casa-Verde.test",
      password: signup.password,
    });
    const headers = new Headers(init?.headers);
    expect(headers.get("Idempotency-Key")).toBe(signup.idempotencyKey);
    expect(headers.has("Authorization")).toBe(false);
  });

  it.each([
    ["one literal", "203.0.113.7", "203.0.113.7"],
    ["a proxy chain", "203.0.113.7, 198.51.100.1", null],
    ["no header at all", undefined, null],
  ])("forwards the applicant's address to the backend for %s", async (_label, inbound, expected) => {
    fetchMock.mockResolvedValueOnce(jsonResponse(backendSession()));

    await POST(signupRequest(signup, inbound === undefined ? {} : { "x-forwarded-for": inbound }));

    expect(new Headers(fetchMock.mock.calls[0][1]?.headers).get("X-Forwarded-For")).toBe(expected);
  });

  it.each([
    [400, "invalid-signup", "Check the details and try again."],
    [409, "restaurant-code-unavailable", "That restaurant code is already in use."],
  ])("maps backend %i details to a fixed safe problem", async (status, type, title) => {
    fetchMock.mockResolvedValueOnce(backendProblem(status, "owner@casa-verde.test already exists"));

    const response = await POST(signupRequest(signup));

    expect(response.status).toBe(status);
    const text = JSON.stringify(await response.json());
    expect(text).toContain(type);
    expect(text).toContain(title);
    expect(text).not.toContain("owner@casa-verde");
    expect(text).not.toContain("backend-secret-type");
    expect(response.headers.getSetCookie()).toEqual([]);
  });

  it("passes a bounded Retry-After on to the browser when signup is throttled", async () => {
    fetchMock.mockResolvedValueOnce(new Response("{}", {
      status: 429,
      headers: { "Content-Type": "application/problem+json", "Retry-After": "7200" },
    }));

    const response = await POST(signupRequest(signup));

    expect(response.status).toBe(429);
    expect(response.headers.get("Retry-After")).toBe("3600");
  });

  it.each([
    ["an empty restaurant name", { ...signup, restaurantName: " " }],
    ["a malformed restaurant code", { ...signup, restaurantSlug: "../admin" }],
    ["a leading hyphen in the restaurant code", { ...signup, restaurantSlug: "-casa" }],
    ["a short password", { ...signup, password: "too-short" }],
    ["an invalid idempotency key", { ...signup, idempotencyKey: "not-a-uuid" }],
    ["an unknown field", { ...signup, role: "ADMIN" }],
    ["a non-object body", "[]"],
    ["invalid JSON", "{nope"],
  ])("answers 400 for %s without calling the backend", async (_name, body) => {
    const response = await POST(signupRequest(body));
    expect(response.status).toBe(400);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("rejects oversized and cross-origin requests before calling the backend", async () => {
    const oversized = await POST(signupRequest("{}", { "content-length": "8193" }));
    const crossOrigin = await POST(signupRequest(signup, { origin: "https://evil.test" }));

    expect(oversized.status).toBe(413);
    expect(crossOrigin.status).toBe(403);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it.each([500, 503])("hides a backend %i behind a fixed 502", async (status) => {
    fetchMock.mockResolvedValueOnce(backendProblem(status, "NullPointerException at QuickDish"));
    const response = await POST(signupRequest(signup));
    expect(response.status).toBe(502);
    expect(JSON.stringify(await response.json())).not.toContain("NullPointer");
  });

  it("rejects malformed sessions and network failures without setting cookies", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ accessToken: "bad", refreshToken: "bad" }));
    const malformed = await POST(signupRequest(signup));
    fetchMock.mockRejectedValueOnce(new TypeError("connect ECONNREFUSED 10.1.2.3"));
    const unavailable = await POST(signupRequest(signup));

    expect(malformed.status).toBe(502);
    expect(unavailable.status).toBe(502);
    expect(malformed.headers.getSetCookie()).toEqual([]);
    expect(JSON.stringify(await unavailable.json())).not.toContain("10.1.2.3");
  });

  it("answers 503 before calling the backend when secure session storage is unavailable", async () => {
    vi.stubEnv("QUICKDISH_STAFF_SESSION_SECRET", "");
    const response = await POST(signupRequest(signup));
    expect(response.status).toBe(503);
    expect(fetchMock).not.toHaveBeenCalled();
  });
});
