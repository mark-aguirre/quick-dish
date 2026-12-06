// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  NEW_REFRESH_TOKEN,
  REFRESH_TOKEN,
  STAFF_ORIGIN,
  backendProblem,
  backendSession,
  jsonResponse,
  sameOriginInit,
  sessionCookies,
  setCookies,
  useStaffEnvironment,
} from "../../../../test/session-fixtures";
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

const logoutRequest = (cookie: string = sessionCookies(), extra: Record<string, string> = {}) =>
  new Request(`${STAFF_ORIGIN}/api/auth/logout`, sameOriginInit("POST", cookie, extra));

const cleared = (response: Response) => {
  const set = setCookies(response);
  expect(Object.keys(set).sort()).toEqual(["qd_staff_access", "qd_staff_refresh", "qd_staff_session"]);
  for (const header of Object.values(set)) expect(header).toMatch(/Max-Age=0|Expires=Thu, 01 Jan 1970/i);
};

describe("POST /api/auth/logout", () => {
  it("revokes the session at the backend with the retained slug and clears all three cookies", async () => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));
    const response = await POST(logoutRequest());
    expect(response.status).toBe(204);
    cleared(response);
    const [url, init] = fetchMock.mock.calls[0];
    expect(String(url)).toBe("https://api.quickdish.test/api/staff/v1/auth/logout");
    expect(JSON.parse(String(init?.body))).toEqual({ restaurantSlug: "casa-verde", refreshToken: REFRESH_TOKEN });
  });

  it.each([
    ["one literal", "203.0.113.7", "203.0.113.7"],
    ["a proxy chain", "203.0.113.7, 198.51.100.1", null],
    ["no header at all", undefined, null],
  ])("forwards the staff member's address to the backend for %s", async (_label, inbound, expected) => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }));

    await POST(logoutRequest(sessionCookies(), inbound === undefined ? {} : { "x-forwarded-for": inbound }));

    expect(new Headers(fetchMock.mock.calls[0][1]?.headers).get("X-Forwarded-For")).toBe(expected);
  });

  it("clears the cookies even when the backend is down", async () => {
    fetchMock.mockRejectedValueOnce(new TypeError("fetch failed"));
    const response = await POST(logoutRequest());
    expect(response.status).toBe(204);
    cleared(response);
  });

  it("clears the cookies even when the backend answers with an error", async () => {
    fetchMock.mockResolvedValueOnce(backendProblem(500, "boom"));
    const response = await POST(logoutRequest());
    expect(response.status).toBe(204);
    cleared(response);
  });

  it("clears the cookies without calling the backend when the profile cookie was tampered with", async () => {
    const response = await POST(logoutRequest(sessionCookies(undefined, { session: "v1.AAAA.BBBB.CCCC" })));
    expect(response.status).toBe(204);
    cleared(response);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("clears the cookies when the runtime configuration is broken", async () => {
    const request = logoutRequest();
    vi.stubEnv("QUICKDISH_STAFF_SESSION_SECRET", "");
    const response = await POST(request);
    expect(response.status).toBe(204);
    cleared(response);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("is a no-op for a visitor that is not signed in", async () => {
    const response = await POST(logoutRequest(""));
    expect(response.status).toBe(204);
    cleared(response);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("invalidates an overlapping refresh and revokes its rotated credentials", async () => {
    const oldRefreshToken = "overlapping_refresh_token_0123456789_ABCDE";
    const cookie = sessionCookies(undefined, { refresh: oldRefreshToken });
    let releaseRefresh!: () => void;
    const refreshGate = new Promise<void>((resolve) => (releaseRefresh = resolve));
    fetchMock.mockImplementation(async (input) => {
      const path = new URL(String(input)).pathname;
      if (path.endsWith("/auth/refresh")) {
        await refreshGate;
        return jsonResponse(backendSession());
      }
      if (path.endsWith("/auth/logout")) return new Response(null, { status: 204 });
      throw new Error(`Unexpected backend request: ${path}`);
    });

    const refreshRoute = await import("../refresh/route");
    const pendingRefresh = refreshRoute.POST(new Request(`${STAFF_ORIGIN}/api/auth/refresh`, sameOriginInit("POST", cookie)));
    await vi.waitFor(() => expect(fetchMock.mock.calls.some(([input]) => new URL(String(input)).pathname.endsWith("/auth/refresh"))).toBe(true));

    const pendingLogout = POST(logoutRequest(cookie));
    await vi.waitFor(() => expect(fetchMock.mock.calls.some(([input]) => new URL(String(input)).pathname.endsWith("/auth/logout"))).toBe(true));
    releaseRefresh();

    const [refreshResponse, logoutResponse] = await Promise.all([pendingRefresh, pendingLogout]);
    expect(logoutResponse.status).toBe(204);
    expect(refreshResponse.status).toBe(401);
    expect(setCookies(refreshResponse).qd_staff_refresh).toMatch(/Max-Age=0|Expires=Thu, 01 Jan 1970/i);
    expect(setCookies(refreshResponse).qd_staff_refresh).not.toContain(NEW_REFRESH_TOKEN);
    const revokedTokens = fetchMock.mock.calls
      .filter(([input]) => new URL(String(input)).pathname.endsWith("/auth/logout"))
      .map(([, init]) => JSON.parse(String(init?.body)).refreshToken);
    expect(revokedTokens).toEqual(expect.arrayContaining([oldRefreshToken, NEW_REFRESH_TOKEN]));
  });

  it("refuses a cross-origin call and keeps the session", async () => {
    const response = await POST(logoutRequest(sessionCookies(), { origin: "https://evil.test" }));
    expect(response.status).toBe(403);
    expect(response.headers.getSetCookie()).toEqual([]);
    expect(fetchMock).not.toHaveBeenCalled();
  });
});
