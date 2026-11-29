// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ACCESS_TOKEN, KITCHEN_PROFILE, NEW_ACCESS_TOKEN, STAFF_ORIGIN, backendProblem, backendSession, jsonResponse, sameOriginInit, sessionCookies, setCookies, useStaffEnvironment } from "../../../../test/session-fixtures";
import { DELETE, GET, PATCH, POST, PUT } from "./route";

const fetchMock = vi.fn<typeof fetch>();
const id = "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a10";
const context = (path: string[]) => ({ params: Promise.resolve({ path }) });
const request = (method: string, path: string, body?: unknown, cookie = sessionCookies()) =>
  new Request(`${STAFF_ORIGIN}/api/catalog/${path}`, { ...sameOriginInit(method, cookie, body === undefined ? {} : { "content-type": "application/json" }), body: body === undefined ? undefined : JSON.stringify(body) });

beforeEach(() => { vi.resetModules(); fetchMock.mockReset(); vi.stubGlobal("fetch", fetchMock); useStaffEnvironment(); });
afterEach(() => { vi.unstubAllGlobals(); vi.unstubAllEnvs(); });

describe("catalog resource route", () => {
  it.each([
    [GET, "GET", ["categories"], "/api/staff/v1/categories"],
    [POST, "POST", ["categories"], "/api/staff/v1/categories"],
    [GET, "GET", ["categories", id], `/api/staff/v1/categories/${id}`],
    [PUT, "PUT", ["categories", id], `/api/staff/v1/categories/${id}`],
    [DELETE, "DELETE", ["categories", id], `/api/staff/v1/categories/${id}`],
    [GET, "GET", ["products"], "/api/staff/v1/products"],
    [POST, "POST", ["products"], "/api/staff/v1/products"],
    [GET, "GET", ["products", id], `/api/staff/v1/products/${id}`],
    [PUT, "PUT", ["products", id], `/api/staff/v1/products/${id}`],
    [DELETE, "DELETE", ["products", id], `/api/staff/v1/products/${id}`],
    [PATCH, "PATCH", ["products", id, "availability"], `/api/staff/v1/products/${id}/availability`],
    [POST, "POST", ["product-images"], "/api/staff/v1/product-images"],
  ] as const)("maps %s %j to one fixed backend path", async (handler, method, segments, upstreamPath) => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));
    let routedRequest = request(method, segments.join("/"), method === "GET" || method === "DELETE" ? undefined : {});
    if (segments[0] === "product-images") {
      const form = new FormData();
      form.set("file", new Blob(["png"], { type: "image/png" }), "dish.png");
      routedRequest = new Request(`${STAFF_ORIGIN}/api/catalog/product-images`, { ...sameOriginInit("POST", sessionCookies()), body: form });
    }
    const response = await handler(routedRequest, context([...segments]));
    expect(response.status).toBe(200);
    expect(new URL(String(fetchMock.mock.calls[0][0])).pathname).toBe(upstreamPath);
  });

  it("proxies an authenticated product image as binary content", async () => {
    const bytes = new Uint8Array([137, 80, 78, 71]);
    fetchMock.mockResolvedValueOnce(new Response(bytes, { status: 200, headers: { "content-type": "image/png", "x-request-id": "image-request" } }));

    const response = await GET(request("GET", `product-images/${id}`), context(["product-images", id]));

    expect(response.status).toBe(200);
    expect(response.headers.get("content-type")).toBe("image/png");
    expect(new Uint8Array(await response.arrayBuffer())).toEqual(bytes);
    expect(new URL(String(fetchMock.mock.calls[0][0])).pathname).toBe(`/api/staff/v1/product-images/${id}`);
  });

  it.each([["GET", ["..", "auth", "login"]], ["POST", ["products", id, "availability"]], ["PATCH", ["categories", id]], ["GET", ["unknown"]]])("rejects unknown or traversal-shaped %s paths before backend access", async (method, segments) => {
    const handler = { GET, POST, PATCH }[method as "GET" | "POST" | "PATCH"];
    const response = await handler(request(method, segments.join("/"), method === "GET" ? undefined : {}), context(segments));
    expect(response.status).toBe(404);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("denies kitchen role at the real resource route", async () => {
    const response = await GET(request("GET", "categories", undefined, sessionCookies(KITCHEN_PROFILE)), context(["categories"]));
    expect(response.status).toBe(403);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("refreshes once after a backend 401 and retries the resource operation", async () => {
    fetchMock.mockImplementation(async (input, init) => {
      const url = new URL(String(input));
      if (url.pathname.endsWith("/auth/refresh")) return jsonResponse(backendSession());
      return new Headers(init?.headers).get("Authorization") === `Bearer ${NEW_ACCESS_TOKEN}` ? jsonResponse({ items: [] }) : backendProblem(401, "Unauthorized");
    });
    const response = await GET(request("GET", "categories"), context(["categories"]));
    expect(response.status).toBe(200);
    expect(fetchMock.mock.calls.map(([input]) => new URL(String(input)).pathname)).toEqual(["/api/staff/v1/categories", "/api/staff/v1/auth/refresh", "/api/staff/v1/categories"]);
    expect(new Headers(fetchMock.mock.calls[0][1]?.headers).get("Authorization")).toBe(`Bearer ${ACCESS_TOKEN}`);
    expect(setCookies(response).qd_staff_access).toContain(NEW_ACCESS_TOKEN);
  });
});
