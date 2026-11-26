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
    const response = await GET(new Request(`${STAFF_ORIGIN}/api/payments/list?status=PAID`, sameOriginInit("GET", sessionCookies())), ctx(["list"]));
    expect(response.status).toBe(200);
    expect(new URL(String(fetchMock.mock.calls[0][0])).pathname).toBe("/api/staff/v1/payments");
  });
  it.each([["unknown", ["unknown"]], ["..", [".."]], ["list/more", ["list", "more"]]])("rejects %s before backend access", async (path, segments) => {
    expect((await GET(new Request(`${STAFF_ORIGIN}/api/payments/${path}`, sameOriginInit("GET", sessionCookies())), ctx(segments))).status).toBe(404);
    expect(fetchMock).not.toHaveBeenCalled();
  });
});
