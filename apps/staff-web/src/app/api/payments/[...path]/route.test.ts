// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { STAFF_ORIGIN, jsonResponse, sameOriginInit, sessionCookies, useStaffEnvironment } from "../../../../test/session-fixtures";
import { GET } from "./route";
const fetchMock = vi.fn<typeof fetch>();
const ctx = (path: string[]) => ({ params: Promise.resolve({ path }) });
beforeEach(() => { fetchMock.mockReset(); vi.stubGlobal("fetch", fetchMock); useStaffEnvironment(); });
afterEach(() => { vi.unstubAllGlobals(); vi.unstubAllEnvs(); });
describe("payment resource route", () => {
  it("maps only GET list", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ items: [] }));
    const response = await GET(new Request(`${STAFF_ORIGIN}/api/payments/list?group=SUCCESSFUL&query=GCash&from=2026-11-27&to=2026-11-27`, sameOriginInit("GET", sessionCookies())), ctx(["list"]));
    expect(response.status).toBe(200);
    const upstream = new URL(String(fetchMock.mock.calls[0][0]));
    expect(upstream.pathname).toBe("/api/staff/v1/payments");
    expect(upstream.searchParams.get("group")).toBe("SUCCESSFUL");
    expect(upstream.searchParams.get("query")).toBe("GCash");
  });
  it.each([["unknown", ["unknown"]], ["..", [".."]], ["list/more", ["list", "more"]]])("rejects %s before backend access", async (path, segments) => {
    expect((await GET(new Request(`${STAFF_ORIGIN}/api/payments/${path}`, sameOriginInit("GET", sessionCookies())), ctx(segments))).status).toBe(404);
    expect(fetchMock).not.toHaveBeenCalled();
  });
});
