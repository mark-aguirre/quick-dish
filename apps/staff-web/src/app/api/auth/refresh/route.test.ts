// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  NEW_ACCESS_TOKEN,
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

type RouteModule = typeof import("./route");
let route: RouteModule;
const fetchMock = vi.fn<typeof fetch>();

beforeEach(async () => {
  vi.resetModules();
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  useStaffEnvironment();
  route = await import("./route");
});
afterEach(() => {
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

const refreshRequest = (cookie: string = sessionCookies(), extra: Record<string, string> = {}) =>
  new Request(`${STAFF_ORIGIN}/api/auth/refresh`, sameOriginInit("POST", cookie, extra));

describe("POST /api/auth/refresh", () => {
  it("exchanges the refresh cookie for new cookies and returns no body", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse(backendSession()));
    const response = await route.POST(refreshRequest());
    expect(response.status).toBe(204);
    expect(await response.text()).toBe("");
    const set = setCookies(response);
    expect(set.qd_staff_access).toContain(NEW_ACCESS_TOKEN);
    expect(set.qd_staff_refresh).toContain(NEW_REFRESH_TOKEN);
    expect(JSON.parse(String(fetchMock.mock.calls[0][1]?.body))).toEqual({ restaurantSlug: "casa-verde", refreshToken: REFRESH_TOKEN });
  });

  it("uses one backend refresh for parallel calls", async () => {
    fetchMock.mockResolvedValue(jsonResponse(backendSession()));
    const responses = await Promise.all([route.POST(refreshRequest()), route.POST(refreshRequest()), route.POST(refreshRequest())]);
    expect(responses.map((response) => response.status)).toEqual([204, 204, 204]);
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it.each([
    ["one literal", "203.0.113.7", "203.0.113.7"],
    ["a proxy chain", "203.0.113.7, 198.51.100.1", null],
    ["no header at all", undefined, null],
  ])("forwards the staff member's address to the backend for %s", async (_label, inbound, expected) => {
    fetchMock.mockResolvedValueOnce(jsonResponse(backendSession()));

    await route.POST(refreshRequest(sessionCookies(), inbound === undefined ? {} : { "x-forwarded-for": inbound }));

    expect(new Headers(fetchMock.mock.calls[0][1]?.headers).get("X-Forwarded-For")).toBe(expected);
  });

  it("clears the cookies when the backend rejects the refresh token", async () => {
    fetchMock.mockResolvedValueOnce(backendProblem(401, "Token reuse detected for family f-123"));
    const response = await route.POST(refreshRequest());
    expect(response.status).toBe(401);
    expect(JSON.stringify(await response.json())).not.toContain("f-123");
    expect(Object.keys(setCookies(response)).sort()).toEqual(["qd_staff_access", "qd_staff_refresh", "qd_staff_session"]);
  });

  it("keeps the cookies and answers 502 when the backend is unavailable", async () => {
    fetchMock.mockRejectedValueOnce(new TypeError("fetch failed"));
    const response = await route.POST(refreshRequest());
    expect(response.status).toBe(502);
    expect(response.headers.getSetCookie()).toEqual([]);
  });

  it.each([
    ["no cookies", () => ""],
    ["a tampered profile cookie", () => sessionCookies(undefined, { session: "v1.AAAA.BBBB.CCCC" })],
  ])("answers 401 with %s without calling the backend", async (_name, cookie) => {
    const response = await route.POST(refreshRequest(cookie()));
    expect(response.status).toBe(401);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("refuses a cross-origin call", async () => {
    const response = await route.POST(refreshRequest(sessionCookies(), { origin: "https://evil.test" }));
    expect(response.status).toBe(403);
    expect(fetchMock).not.toHaveBeenCalled();
  });
});
