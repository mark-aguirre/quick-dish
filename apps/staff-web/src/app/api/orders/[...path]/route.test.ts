// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { STAFF_ORIGIN, jsonResponse, sameOriginInit, sessionCookies, useStaffEnvironment } from "../../../../test/session-fixtures";
import { GET, POST } from "./route";
const fetchMock = vi.fn<typeof fetch>();
const id = "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a10";
const ctx = (path: string[]) => ({ params: Promise.resolve({ path }) });
beforeEach(() => { fetchMock.mockReset(); vi.stubGlobal("fetch", fetchMock); useStaffEnvironment(); });
afterEach(() => { vi.unstubAllGlobals(); vi.unstubAllEnvs(); });
describe("order resource route", () => {
  it.each([["list", ["list"], "/api/staff/v1/orders"], [id, [id], `/api/staff/v1/orders/${id}`]] as const)("maps %s to a fixed operation", async (path, segments, backendPath) => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));
    const response = await GET(new Request(`${STAFF_ORIGIN}/api/orders/${path}?page=1`, sameOriginInit("GET", sessionCookies())), ctx([...segments]));
    expect(response.status).toBe(200);
    expect(new URL(String(fetchMock.mock.calls[0][0])).pathname).toBe(backendPath);
  });
  it.each([["unknown/path", ["unknown", "path"]], ["..", [".."]], ["list/more", ["list", "more"]]])("rejects %s before backend access", async (path, segments) => {
    expect((await GET(new Request(`${STAFF_ORIGIN}/api/orders/${path}`, sameOriginInit("GET", sessionCookies())), ctx(segments))).status).toBe(404);
    expect(fetchMock).not.toHaveBeenCalled();
  });
  it("maps a receipt read to the receipt operation", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));
    const response = await GET(new Request(`${STAFF_ORIGIN}/api/orders/${id}/receipt`, sameOriginInit("GET", sessionCookies())), ctx([id, "receipt"]));
    expect(response.status).toBe(200);
    expect(new URL(String(fetchMock.mock.calls[0][0])).pathname).toBe(`/api/staff/v1/orders/${id}/receipt`);
  });
  it("maps a recorded print to the print operation", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));
    const response = await POST(new Request(`${STAFF_ORIGIN}/api/orders/${id}/receipt/prints`, sameOriginInit("POST", sessionCookies())), ctx([id, "receipt", "prints"]));
    expect(response.status).toBe(200);
    expect(new URL(String(fetchMock.mock.calls[0][0])).pathname).toBe(`/api/staff/v1/orders/${id}/receipt/prints`);
  });
  it.each([[[id, "receipts"]], [[id, "receipt", "print"]], [[id, "receipt", "prints", "1"]], [["receipt", "prints"]]])("rejects %s before backend access", async (segments) => {
    expect((await GET(new Request(`${STAFF_ORIGIN}/api/orders/x`, sameOriginInit("GET", sessionCookies())), ctx(segments))).status).toBe(404);
    expect((await POST(new Request(`${STAFF_ORIGIN}/api/orders/x`, sameOriginInit("POST", sessionCookies())), ctx(segments))).status).toBe(404);
    expect(fetchMock).not.toHaveBeenCalled();
  });
});
