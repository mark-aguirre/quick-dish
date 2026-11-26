// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { STAFF_ORIGIN, jsonResponse, sameOriginInit, sessionCookies, useStaffEnvironment } from "../../../../test/session-fixtures";
import { GET, PATCH, POST } from "./route";
const fetchMock = vi.fn<typeof fetch>();
const id = "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a10";
const ctx = (path: string[]) => ({ params: Promise.resolve({ path }) });
const req = (method: string, path: string, body?: unknown) => new Request(`${STAFF_ORIGIN}/api/tables/${path}`, { ...sameOriginInit(method, sessionCookies(), body === undefined ? {} : { "content-type": "application/json" }), body: body === undefined ? undefined : JSON.stringify(body) });
beforeEach(() => { fetchMock.mockReset(); vi.stubGlobal("fetch", fetchMock); useStaffEnvironment(); });
afterEach(() => { vi.unstubAllGlobals(); vi.unstubAllEnvs(); });
describe("table resource route", () => {
  it.each([[GET, "GET", ["list"], "/api/staff/v1/tables"], [POST, "POST", ["create"], "/api/staff/v1/tables"], [PATCH, "PATCH", [id], `/api/staff/v1/tables/${id}`], [POST, "POST", [id, "regenerate-token"], `/api/staff/v1/tables/${id}/regenerate-token`]] as const)("maps a fixed path", async (handler, method, segments, backendPath) => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));
    expect((await handler(req(method, segments.join("/"), method === "GET" ? undefined : {}), ctx([...segments]))).status).toBe(200);
    expect(new URL(String(fetchMock.mock.calls[0][0])).pathname).toBe(backendPath);
  });
  it("relays the QR as SVG", async () => {
    fetchMock.mockResolvedValueOnce(new Response("<svg/>", { headers: { "content-type": "image/svg+xml" } }));
    const response = await GET(req("GET", `${id}/qr.svg`), ctx([id, "qr.svg"]));
    expect(response.headers.get("content-type")).toBe("image/svg+xml");
    expect(await response.text()).toBe("<svg/>");
  });
  it.each([[GET, "GET", ["..", "qr.svg"]], [POST, "POST", ["list"]], [PATCH, "PATCH", [id, "active"]], [GET, "GET", [id]]])("rejects an unlisted method/path", async (handler, method, segments) => {
    expect((await handler(req(method, segments.join("/"), method === "GET" ? undefined : {}), ctx(segments))).status).toBe(404);
    expect(fetchMock).not.toHaveBeenCalled();
  });
});
