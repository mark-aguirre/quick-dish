/** @vitest-environment node */
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { menu, SCENE } from "../../../../features/menu/menu.fixture";
import { GET } from "./route";

const ETAG = '"7-0a1b2c3d"';

function call(scene: string, headers: Record<string, string> = {}) {
  return GET(new Request(`http://customer.test/api/menu/${scene}`, { headers }), { params: Promise.resolve({ scene }) });
}

function backendReplies(response: Response) {
  const fetchMock = vi.fn().mockResolvedValue(response);
  vi.stubGlobal("fetch", fetchMock);
  return fetchMock;
}

function problem(status: number, extra: Record<string, string> = {}) {
  return new Response(JSON.stringify({ type: "urn:quickdish:problem:x", title: "Secret backend title", status, requestId: "backend-id", detail: "stack trace here" }), {
    status,
    headers: { "Content-Type": "application/problem+json", ...extra },
  });
}

beforeEach(() => {
  vi.stubEnv("QUICKDISH_API_BASE_URL", "http://api.test");
});

afterEach(() => {
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

describe("GET /api/menu/[scene]", () => {
  it("rejects a malformed scene without calling the backend", async () => {
    const fetchMock = backendReplies(new Response("{}"));
    for (const scene of ["short", "../etc/passwd", `${SCENE}x`, "http%3A%2F%2Fevil.example"]) {
      const response = await call(scene);
      expect(response.status).toBe(404);
      expect(response.headers.get("Content-Type")).toBe("application/problem+json");
    }
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("calls only the public menu operation on the configured API and returns the menu with its ETag", async () => {
    const fetchMock = backendReplies(Response.json(menu, { headers: { ETag: ETAG, "X-Request-ID": "backend-id" } }));
    const response = await call(SCENE, { "X-Request-ID": "diner-req-1" });
    expect(response.status).toBe(200);
    expect(await response.json()).toEqual(menu);
    expect(response.headers.get("ETag")).toBe(ETAG);
    expect(response.headers.get("X-Request-ID")).toBe("backend-id");
    expect(fetchMock).toHaveBeenCalledOnce();
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe(`http://api.test/api/public/v1/tables/${SCENE}/menu`);
    expect(init.method).toBe("GET");
    expect(new Headers(init.headers).get("X-Request-ID")).toBe("diner-req-1");
    expect(new Headers(init.headers).get("Authorization")).toBeNull();
    expect(init.cache).toBe("no-store");
  });

  it("forwards a valid If-None-Match and answers 304 without a body", async () => {
    const fetchMock = backendReplies(new Response(null, { status: 304, headers: { ETag: ETAG } }));
    const response = await call(SCENE, { "If-None-Match": ETAG });
    expect(response.status).toBe(304);
    expect(response.headers.get("ETag")).toBe(ETAG);
    expect(await response.text()).toBe("");
    const [, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(new Headers(init.headers).get("If-None-Match")).toBe(ETAG);
  });

  it("does not forward an If-None-Match that is not a menu ETag", async () => {
    const fetchMock = backendReplies(Response.json(menu, { headers: { ETag: ETAG } }));
    await call(SCENE, { "If-None-Match": "*" });
    const [, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(new Headers(init.headers).has("If-None-Match")).toBe(false);
  });

  it.each([
    ["one literal", "203.0.113.7", "203.0.113.7"],
    ["a proxy chain", "203.0.113.7, 198.51.100.1", null],
    ["a hostname", "proxy.internal", null],
    ["no header at all", undefined, null],
  ])("forwards the diner's address to the backend for %s", async (_label, inbound, expected) => {
    const fetchMock = backendReplies(Response.json(menu, { headers: { ETag: ETAG } }));

    await call(SCENE, inbound === undefined ? {} : { "X-Forwarded-For": inbound });

    const [, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(new Headers(init.headers).get("X-Forwarded-For")).toBe(expected);
  });

  it("maps a backend 404 to the same safe 404", async () => {
    backendReplies(problem(404));
    const response = await call(SCENE);
    expect(response.status).toBe(404);
    const body = await response.json();
    expect(body).toMatchObject({ type: "urn:quickdish:problem:scene-not-found", status: 404 });
    expect(JSON.stringify(body)).not.toContain("Secret backend title");
  });

  it("returns public table and chair context for a disabled ordering QR", async () => {
    backendReplies(problem(423, {
      "X-QuickDish-Table-Label": Buffer.from("Table 01").toString("base64url"),
      "X-QuickDish-Chair-Label": Buffer.from("Chair 03").toString("base64url"),
    }));
    const response = await call(SCENE);
    expect(response.status).toBe(423);
    expect(await response.json()).toEqual({
      tableLabel: "Table 01",
      chairLabel: "Chair 03",
      message: "Ordering is unavailable for Table 01 · Chair 03. Please ask a staff member for assistance.",
    });
  });

  it("passes the throttle on as 429 with a bounded Retry-After", async () => {
    backendReplies(problem(429, { "Retry-After": "120" }));
    const response = await call(SCENE);
    expect(response.status).toBe(429);
    expect(response.headers.get("Retry-After")).toBe("120");
  });

  it("hides backend failures behind a generic 502 that carries only a request id", async () => {
    backendReplies(problem(500));
    const response = await call(SCENE);
    expect(response.status).toBe(502);
    const text = await response.text();
    expect(text).not.toContain("Secret backend title");
    expect(text).not.toContain("stack trace");
    expect(JSON.parse(text).requestId).toEqual(expect.any(String));
  });

  it("answers 502 when the backend cannot be reached", async () => {
    vi.stubGlobal("fetch", vi.fn().mockRejectedValue(new TypeError("connect ECONNREFUSED")));
    const response = await call(SCENE);
    expect(response.status).toBe(502);
    expect(await response.text()).not.toContain("ECONNREFUSED");
  });

  it("answers 502 when the backend sends an ETag the contract does not allow", async () => {
    backendReplies(Response.json(menu, { headers: { ETag: "W/weird" } }));
    expect((await call(SCENE)).status).toBe(502);
  });
});
