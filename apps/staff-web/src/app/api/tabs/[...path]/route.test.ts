// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ACCESS_TOKEN, KITCHEN_PROFILE, NEW_ACCESS_TOKEN, STAFF_ORIGIN, backendProblem, backendSession, jsonResponse, sameOriginInit, sessionCookies, setCookies, useStaffEnvironment } from "../../../../test/session-fixtures";
import { GET, POST } from "./route";

const fetchMock = vi.fn<typeof fetch>();
const tab = "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a10";
const share = "2b4c6d8e-1f03-4a5b-8c7d-9e0f1a2b3c4d";
const ctx = (path: string[]) => ({ params: Promise.resolve({ path }) });
const request = (method: string, path: string, cookie = sessionCookies()) =>
  new Request(`${STAFF_ORIGIN}/api/tabs/${path}`, { ...sameOriginInit(method, cookie, method === "GET" ? {} : { "content-type": "application/json" }), body: method === "GET" ? undefined : "{}" });

beforeEach(() => { fetchMock.mockReset(); vi.stubGlobal("fetch", fetchMock); useStaffEnvironment(); });
afterEach(() => { vi.unstubAllGlobals(); vi.unstubAllEnvs(); });

describe("tab resource route", () => {
  it.each([
    [["list"], "/api/staff/v1/tabs"],
    [[tab], `/api/staff/v1/tabs/${tab}`],
    [[tab, "shares", share, "receipt"], `/api/staff/v1/tabs/${tab}/shares/${share}/receipt`],
  ] as const)("maps the read %j to one fixed backend path", async (segments, upstream) => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));

    const response = await GET(request("GET", segments.join("/")), ctx([...segments]));

    expect(response.status).toBe(200);
    expect(new URL(String(fetchMock.mock.calls[0][0])).pathname).toBe(upstream);
  });

  // The three acts this feature added, beside the five the screen already had. Each shape reaches exactly one
  // operation, so a path from the browser can never choose a backend operation the console has no screen for.
  it.each([
    [["open"], "/api/staff/v1/tabs"],
    [[tab, "rounds"], `/api/staff/v1/tabs/${tab}/rounds`],
    [[tab, "splits"], `/api/staff/v1/tabs/${tab}/splits`],
    [[tab, "close"], `/api/staff/v1/tabs/${tab}/close`],
    [[tab, "move"], `/api/staff/v1/tabs/${tab}/move`],
    [[tab, "shares", share, "void"], `/api/staff/v1/tabs/${tab}/shares/${share}/void`],
    [[tab, "shares", share, "refunds"], `/api/staff/v1/tabs/${tab}/shares/${share}/refunds`],
    [[tab, "shares", share, "cash-payment"], `/api/staff/v1/tabs/${tab}/shares/${share}/cash-payment`],
  ] as const)("maps the act %j to one fixed backend path", async (segments, upstream) => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));

    const response = await POST(request("POST", segments.join("/")), ctx([...segments]));

    expect(response.status).toBe(200);
    const call = fetchMock.mock.calls[0];
    expect(new URL(String(call[0])).pathname).toBe(upstream);
    expect(call[1]?.method).toBe("POST");
  });

  it.each([
    [["unknown"]],
    [[".."]],
    [["list", "more"]],
    [["open", "tab"]],
    [[tab, "rounds", "1"]],
    [[tab, "split"]],
    [[tab, "splits", "cancel"]],
    [["not-a-uuid", "rounds"]],
    [[tab, "shares", share, "receipts"]],
  ])("refuses the shape %j before any backend access", async (segments) => {
    expect((await POST(request("POST", segments.join("/")), ctx(segments))).status).toBe(404);
    expect((await GET(request("GET", segments.join("/")), ctx(segments))).status).toBe(404);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("refuses the three acts on the wrong method, so a read can never perform one", async () => {
    for (const segments of [["open"], [tab, "rounds"], [tab, "splits"]]) {
      expect((await GET(request("GET", segments.join("/")), ctx(segments))).status).toBe(404);
    }
    // And a read path is not reachable as an act either.
    expect((await POST(request("POST", "list"), ctx(["list"]))).status).toBe(404);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("denies the kitchen role at the real resource route", async () => {
    const response = await POST(request("POST", "open", sessionCookies(KITCHEN_PROFILE)), ctx(["open"]));

    expect(response.status).toBe(403);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("refreshes once after a backend 401 and retries the round it was sending", async () => {
    fetchMock.mockImplementation(async (input, init) => {
      const url = new URL(String(input));
      if (url.pathname.endsWith("/auth/refresh")) return jsonResponse(backendSession());
      return new Headers(init?.headers).get("Authorization") === `Bearer ${NEW_ACCESS_TOKEN}` ? jsonResponse({ tabNumber: 7 }) : backendProblem(401, "Unauthorized");
    });

    const response = await POST(request("POST", `${tab}/rounds`), ctx([tab, "rounds"]));

    expect(response.status).toBe(200);
    expect(fetchMock.mock.calls.map(([input]) => new URL(String(input)).pathname)).toEqual([
      `/api/staff/v1/tabs/${tab}/rounds`,
      "/api/staff/v1/auth/refresh",
      `/api/staff/v1/tabs/${tab}/rounds`,
    ]);
    expect(new Headers(fetchMock.mock.calls[0][1]?.headers).get("Authorization")).toBe(`Bearer ${ACCESS_TOKEN}`);
    expect(setCookies(response).qd_staff_access).toContain(NEW_ACCESS_TOKEN);
  });
});
