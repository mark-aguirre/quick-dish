// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { STAFF_ORIGIN, jsonResponse, sameOriginInit, sessionCookies, useStaffEnvironment } from "../../../../test/session-fixtures";
import { GET, PATCH, POST } from "./route";
const fetchMock = vi.fn<typeof fetch>();
const id = "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a10";
const chairId = "8b2e9f9f-4d2c-4e2b-8b63-1f7a4c7e4b21";
const ctx = (path: string[]) => ({ params: Promise.resolve({ path }) });
const req = (method: string, path: string, body?: unknown) => new Request(`${STAFF_ORIGIN}/api/tables/${path}`, { ...sameOriginInit(method, sessionCookies(), body === undefined ? {} : { "content-type": "application/json" }), body: body === undefined ? undefined : JSON.stringify(body) });
beforeEach(() => { fetchMock.mockReset(); vi.stubGlobal("fetch", fetchMock); useStaffEnvironment(); });
afterEach(() => { vi.unstubAllGlobals(); vi.unstubAllEnvs(); });
describe("table resource route", () => {
  it.each([
    [GET, "GET", ["list"], "/api/staff/v1/tables"],
    [POST, "POST", ["create"], "/api/staff/v1/tables"],
    [PATCH, "PATCH", [id], `/api/staff/v1/tables/${id}`],
    [GET, "GET", [id, "chairs"], `/api/staff/v1/tables/${id}/chairs`],
    [POST, "POST", [id, "chairs"], `/api/staff/v1/tables/${id}/chairs`],
    [PATCH, "PATCH", [id, "chairs", chairId], `/api/staff/v1/tables/${id}/chairs/${chairId}`],
    [POST, "POST", [id, "chairs", "reorder"], `/api/staff/v1/tables/${id}/chairs/reorder`],
    [POST, "POST", [id, "chairs", "archive"], `/api/staff/v1/tables/${id}/chairs/archive`],
    [POST, "POST", [id, "chairs", chairId, "regenerate-token"], `/api/staff/v1/tables/${id}/chairs/${chairId}/regenerate-token`],
    [GET, "GET", [id, "chairs", chairId, "ordering-link"], `/api/staff/v1/tables/${id}/chairs/${chairId}/ordering-link`],
    [POST, "POST", [id, "regenerate-token"], `/api/staff/v1/tables/${id}/regenerate-token`],
  ] as const)("maps a fixed path", async (handler, method, segments, backendPath) => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));
    expect((await handler(req(method, segments.join("/"), method === "GET" ? undefined : {}), ctx([...segments]))).status).toBe(200);
    expect(new URL(String(fetchMock.mock.calls[0][0])).pathname).toBe(backendPath);
  });
  it("relays table and chair QR files as SVG", async () => {
    fetchMock.mockResolvedValue(new Response("<svg/>", { headers: { "content-type": "image/svg+xml" } }));
    const tableResponse = await GET(req("GET", `${id}/qr.svg`), ctx([id, "qr.svg"]));
    const chairResponse = await GET(req("GET", `${id}/chairs/${chairId}/qr.svg`), ctx([id, "chairs", chairId, "qr.svg"]));
    expect(tableResponse.headers.get("content-type")).toBe("image/svg+xml");
    expect(chairResponse.headers.get("content-type")).toBe("image/svg+xml");
    expect(await chairResponse.text()).toBe("<svg/>");
  });
  it.each([[GET, "GET", ["..", "qr.svg"]], [POST, "POST", ["list"]], [PATCH, "PATCH", [id, "active"]], [GET, "GET", [id]]])("rejects an unlisted method/path", async (handler, method, segments) => {
    expect((await handler(req(method, segments.join("/"), method === "GET" ? undefined : {}), ctx(segments))).status).toBe(404);
    expect(fetchMock).not.toHaveBeenCalled();
  });
});
