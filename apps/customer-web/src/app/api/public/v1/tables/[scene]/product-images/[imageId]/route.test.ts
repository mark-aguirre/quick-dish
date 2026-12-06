/** @vitest-environment node */
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { SCENE } from "../../../../../../../../features/menu/menu.fixture";
import { GET } from "./route";

const IMAGE_ID = "0b3f6c1e-5d2a-4c1b-9a7e-3f2d1c0b9a88";
const BYTES = new Uint8Array([0x89, 0x50, 0x4e, 0x47, 1, 2, 3, 4]);

function call(scene = SCENE, imageId = IMAGE_ID, headers: Record<string, string> = {}) {
  return GET(new Request(`http://customer.test/api/public/v1/tables/${scene}/product-images/${imageId}`, { headers }), {
    params: Promise.resolve({ scene, imageId }),
  });
}

function backendReplies(response: Response) {
  const fetchMock = vi.fn().mockResolvedValue(response);
  vi.stubGlobal("fetch", fetchMock);
  return fetchMock;
}

function imageResponse(contentType = "image/png", extra: Record<string, string> = {}) {
  return new Response(BYTES, { status: 200, headers: { "Content-Type": contentType, "X-Request-ID": "backend-id", ...extra } });
}

function backendProblem(status: number, extra: Record<string, string> = {}) {
  return new Response(JSON.stringify({ type: "urn:quickdish:problem:x", title: "Secret backend title", status, detail: "stack trace at db-host-7" }), {
    status,
    headers: { "Content-Type": "application/problem+json", ...extra },
  });
}

async function expectSafeProblem(response: Response, status: number) {
  expect(response.status).toBe(status);
  expect(response.headers.get("Content-Type")).toBe("application/problem+json");
  expect(response.headers.get("Cache-Control")).toBe("no-store");
  const text = await response.text();
  expect(text).not.toMatch(/Secret backend title|stack trace|db-host-7|api\.test|localhost/);
  expect(JSON.parse(text)).toMatchObject({ status });
}

beforeEach(() => {
  vi.stubEnv("QUICKDISH_API_BASE_URL", "http://api.test");
});

afterEach(() => {
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

describe("GET /api/public/v1/tables/[scene]/product-images/[imageId]", () => {
  it("rejects a malformed scene or image id without calling the backend", async () => {
    const fetchMock = backendReplies(imageResponse());
    for (const [scene, imageId] of [
      ["short", IMAGE_ID],
      ["../etc/passwd", IMAGE_ID],
      [`${SCENE}x`, IMAGE_ID],
      [SCENE, "not-a-uuid"],
      [SCENE, "..%2f..%2fadmin"],
      [SCENE, IMAGE_ID.toUpperCase()],
      [SCENE, `${IMAGE_ID}/extra`],
      [SCENE, "http://evil.example/x.png"],
    ] as const) {
      await expectSafeProblem(await call(scene, imageId), 404);
    }
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("proxies exactly the contract's image operation on the runtime API origin and returns the bytes with safe headers", async () => {
    const fetchMock = backendReplies(imageResponse("image/png", { "Cache-Control": "private,max-age=1", "Set-Cookie": "sid=1", "X-Internal": "bucket-a" }));
    const response = await call(SCENE, IMAGE_ID, { "X-Request-ID": "diner-req-1", Cookie: "session=secret", Authorization: "Bearer diner" });
    expect(response.status).toBe(200);
    expect(new Uint8Array(await response.arrayBuffer())).toEqual(BYTES);
    expect(response.headers.get("Content-Type")).toBe("image/png");
    expect(response.headers.get("Cache-Control")).toBe("public,max-age=31536000,immutable");
    expect(response.headers.get("X-Content-Type-Options")).toBe("nosniff");
    expect(response.headers.get("X-Request-ID")).toBe("backend-id");
    expect(response.headers.get("Set-Cookie")).toBeNull();
    expect(response.headers.get("X-Internal")).toBeNull();
    expect(fetchMock).toHaveBeenCalledOnce();
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe(`http://api.test/api/public/v1/tables/${SCENE}/product-images/${IMAGE_ID}`);
    expect(init.method).toBe("GET");
    const sent = new Headers(init.headers);
    expect(sent.get("X-Request-ID")).toBe("diner-req-1");
    expect(sent.get("Authorization")).toBeNull();
    expect(sent.get("Cookie")).toBeNull();
    expect(init.credentials).toBe("omit");
  });

  it.each([
    ["one literal", "203.0.113.7", "203.0.113.7"],
    ["a proxy chain", "203.0.113.7, 198.51.100.1", null],
    ["no header at all", undefined, null],
  ])("forwards the diner's address to the backend for %s", async (_label, inbound, expected) => {
    const fetchMock = backendReplies(imageResponse());

    await call(SCENE, IMAGE_ID, inbound === undefined ? {} : { "X-Forwarded-For": inbound });

    const [, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(new Headers(init.headers).get("X-Forwarded-For")).toBe(expected);
  });

  it.each(["image/jpeg", "image/webp"])("passes %s through", async (type) => {
    backendReplies(imageResponse(type));
    const response = await call();
    expect(response.status).toBe(200);
    expect(response.headers.get("Content-Type")).toBe(type);
  });

  it("reads the API origin from the environment on every request", async () => {
    const fetchMock = backendReplies(imageResponse());
    await call();
    vi.stubEnv("QUICKDISH_API_BASE_URL", "https://images.example.com/prefix/");
    fetchMock.mockResolvedValue(imageResponse());
    await call();
    expect((fetchMock.mock.calls[0] as [string])[0]).toMatch(/^http:\/\/api\.test\/api\/public\//);
    expect((fetchMock.mock.calls[1] as [string])[0]).toBe(`https://images.example.com/prefix/api/public/v1/tables/${SCENE}/product-images/${IMAGE_ID}`);
  });

  it("answers 404 for an unknown or foreign image without backend text", async () => {
    backendReplies(backendProblem(404));
    await expectSafeProblem(await call(), 404);
  });

  it("answers 429 with a bounded Retry-After", async () => {
    backendReplies(backendProblem(429, { "Retry-After": "99999" }));
    const response = await call();
    expect(response.headers.get("Retry-After")).toBe("3600");
    await expectSafeProblem(response, 429);
  });

  it.each([500, 503])("answers 502 without leaking a backend %i body", async (status) => {
    backendReplies(backendProblem(status));
    await expectSafeProblem(await call(), 502);
  });

  it("answers 502 when the backend cannot be reached", async () => {
    vi.stubGlobal("fetch", vi.fn().mockRejectedValue(new TypeError("connect ECONNREFUSED 10.1.2.3:8080")));
    const response = await call();
    await expectSafeProblem(response, 502);
  });

  it("does not relay a 200 whose content type is not an image", async () => {
    for (const type of ["text/html", "image/svg+xml", "application/json", ""]) {
      backendReplies(new Response("<script>alert(1)</script>", { status: 200, headers: type ? { "Content-Type": type } : {} }));
      const response = await call();
      await expectSafeProblem(response, 502);
    }
  });

  it("does not follow a backend redirect to another origin", async () => {
    backendReplies(new Response(null, { status: 302, headers: { Location: "http://evil.example/x.png" } }));
    const response = await call();
    await expectSafeProblem(response, 502);
  });

  describe("production configuration", () => {
    beforeEach(() => {
      vi.stubEnv("NODE_ENV", "production");
    });

    it.each([
      ["missing", undefined],
      ["empty", ""],
      ["not a URL", "api.internal"],
      ["a non-http scheme", "ftp://api.internal"],
      ["with credentials", "https://user:pass@api.internal"],
      ["with a query", "https://api.internal?x=1"],
    ])("never calls a backend when the API base URL is %s", async (_name, value) => {
      if (value === undefined) vi.stubEnv("QUICKDISH_API_BASE_URL", undefined as unknown as string);
      else vi.stubEnv("QUICKDISH_API_BASE_URL", value);
      const fetchMock = backendReplies(imageResponse());
      await expectSafeProblem(await call(), 502);
      expect(fetchMock).not.toHaveBeenCalled();
    });

    it("serves the image when the base URL is valid", async () => {
      vi.stubEnv("QUICKDISH_API_BASE_URL", "https://api.example.com");
      const fetchMock = backendReplies(imageResponse());
      expect((await call()).status).toBe(200);
      expect((fetchMock.mock.calls[0] as [string])[0]).toBe(`https://api.example.com/api/public/v1/tables/${SCENE}/product-images/${IMAGE_ID}`);
    });
  });
});
