import { readFileSync } from "node:fs";
import { afterEach, describe, expect, it, vi } from "vitest";
import { ApiClientError, ApiHttpError, clientAddressFromForwardedFor, createApiClient } from "./index";

const BASE_URL = "https://api.quickdish.test";
const TOKEN = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJzdGFmZi0xIn0.c2lnbmF0dXJlLXZhbHVl";
const SAFE_REQUEST_ID = /^[A-Za-z0-9._-]{1,64}$/;
const CATEGORY_ID = "7c9f4a52-0f8e-4c8b-9a7d-5d2f3d3a1b10";

type FetchMock = ReturnType<typeof vi.fn<typeof fetch>>;

function jsonResponse(body: unknown, init: ResponseInit = {}): Response {
  return new Response(JSON.stringify(body), {
    status: 200,
    headers: { "Content-Type": "application/json" },
    ...init,
  });
}

function problemResponse(body: unknown, status: number, contentType = "application/problem+json"): Response {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": contentType } });
}

function problem(overrides: Record<string, unknown> = {}) {
  return {
    type: "urn:quickdish:problem:not-found",
    title: "Not found",
    status: 404,
    requestId: "req-from-server",
    ...overrides,
  };
}

function lastRequest(fetchMock: FetchMock) {
  const [url, init] = fetchMock.mock.calls.at(-1) ?? [];
  return { url: String(url), init: init ?? {}, headers: new Headers(init?.headers) };
}

function clientWith(fetchMock: FetchMock, getAccessToken?: () => string | null | undefined | Promise<string | null | undefined>) {
  return createApiClient({ baseUrl: BASE_URL, getAccessToken, fetchImpl: fetchMock });
}

afterEach(() => {
  vi.restoreAllMocks();
});

describe("createApiClient requests", () => {
  it("builds the URL from the contract path, path parameters and query, and returns typed data", async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(
      jsonResponse(
        { items: [{ id: CATEGORY_ID, name: "Rice meals", position: 1, available: true }], page: 0, size: 20, totalElements: 1, totalPages: 1 },
        { headers: { "Content-Type": "application/json", "X-Request-ID": "server-req-1" } },
      ),
    );

    const result = await clientWith(fetchMock).request("get", "/api/staff/v1/categories", { query: { page: 0, size: 20 } });

    const { url, init } = lastRequest(fetchMock);
    expect(url).toBe("https://api.quickdish.test/api/staff/v1/categories?page=0&size=20");
    expect(init.method).toBe("GET");
    expect(result.status).toBe(200);
    expect(result.data.items[0]?.name).toBe("Rice meals");
    expect(result.requestId).toBe("server-req-1");
  });

  it("keeps a base URL path prefix and encodes path parameters", async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(jsonResponse({ id: CATEGORY_ID, name: "Drinks", position: 1, available: true }));
    const client = createApiClient({ baseUrl: "https://gateway.quickdish.test/backend/", fetchImpl: fetchMock });

    await client.request("get", "/api/staff/v1/categories/{categoryId}", { pathParams: { categoryId: "a b/c" } });

    expect(lastRequest(fetchMock).url).toBe("https://gateway.quickdish.test/backend/api/staff/v1/categories/a%20b%2Fc");
  });

  it("serializes a JSON body with its content type", async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(jsonResponse({ id: CATEGORY_ID, name: "Drinks", position: 2, available: true }, { status: 201 }));

    const result = await clientWith(fetchMock).request("post", "/api/staff/v1/categories", {
      body: { name: "Drinks", position: 2, available: true },
    });

    const { init, headers } = lastRequest(fetchMock);
    expect(init.body).toBe(JSON.stringify({ name: "Drinks", position: 2, available: true }));
    expect(headers.get("Content-Type")).toBe("application/json");
    expect(result.status).toBe(201);
  });

  it("sends multipart uploads without forcing a content type so fetch adds the boundary", async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(jsonResponse({}, { status: 201 }));
    const formData = new FormData();
    formData.append("file", new Blob(["x"], { type: "image/png" }), "dish.png");

    await clientWith(fetchMock).request("post", "/api/staff/v1/product-images", { formData });

    const { init, headers } = lastRequest(fetchMock);
    expect(init.body).toBe(formData);
    expect(headers.has("Content-Type")).toBe(false);
  });

  it("returns no data for 204 and 304 answers", async () => {
    const fetchMock = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(new Response(null, { status: 204 }))
      .mockResolvedValueOnce(new Response(null, { status: 304, headers: { ETag: '"3-abcd1234"' } }));
    const client = clientWith(fetchMock);

    const removed = await client.request("delete", "/api/staff/v1/categories/{categoryId}", { pathParams: { categoryId: CATEGORY_ID } });
    const cached = await client.request("get", "/api/public/v1/tables/{scene}/menu", {
      pathParams: { scene: "a".repeat(32) },
      headers: { "If-None-Match": '"3-abcd1234"' },
    });

    expect(removed.status).toBe(204);
    expect(removed.data).toBeUndefined();
    expect(cached.status).toBe(304);
    expect(cached.data).toBeUndefined();
    expect(cached.headers.get("ETag")).toBe('"3-abcd1234"');
    expect(lastRequest(fetchMock).headers.get("If-None-Match")).toBe('"3-abcd1234"');
  });

  it("does not follow redirects, so the bearer token cannot leave the configured origin", async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(jsonResponse({}));
    await clientWith(fetchMock, () => TOKEN).request("get", "/api/staff/v1/tables");
    expect(lastRequest(fetchMock).init.redirect).toBe("error");
  });

  it("passes an abort signal to fetch", async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(jsonResponse({}));
    const controller = new AbortController();
    await clientWith(fetchMock).request("get", "/api/staff/v1/tables", { signal: controller.signal });
    expect(lastRequest(fetchMock).init.signal).toBe(controller.signal);
  });

  it("returns the raw response for binary and streaming operations", async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(new Response("<svg/>", { headers: { "Content-Type": "image/svg+xml" } }));

    const result = await clientWith(fetchMock).requestRaw("get", "/api/staff/v1/tables/{tableId}/qr.svg", {
      pathParams: { tableId: CATEGORY_ID },
      accept: "image/svg+xml",
    });

    expect(await result.response.text()).toBe("<svg/>");
    expect(lastRequest(fetchMock).headers.get("Accept")).toBe("image/svg+xml");
  });

  it("rejects a JSON request that answers with another content type", async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(new Response("<svg/>", { headers: { "Content-Type": "image/svg+xml" } }));

    await expect(
      clientWith(fetchMock).request("get", "/api/staff/v1/tables/{tableId}/qr.svg", { pathParams: { tableId: CATEGORY_ID } }),
    ).rejects.toMatchObject({ name: "ApiClientError", code: "unexpected_response" });
  });
});

describe("bearer token", () => {
  it("adds Authorization only when the callback returns a token", async () => {
    const fetchMock = vi.fn<typeof fetch>().mockImplementation(async () => jsonResponse({}));
    const getAccessToken = vi.fn<() => Promise<string | null>>().mockResolvedValueOnce(TOKEN).mockResolvedValueOnce(null).mockResolvedValueOnce("");
    const client = clientWith(fetchMock, getAccessToken);

    await client.request("get", "/api/staff/v1/tables");
    expect(lastRequest(fetchMock).headers.get("Authorization")).toBe(`Bearer ${TOKEN}`);
    await client.request("get", "/api/staff/v1/tables");
    expect(lastRequest(fetchMock).headers.has("Authorization")).toBe(false);
    await client.request("get", "/api/staff/v1/tables");
    expect(lastRequest(fetchMock).headers.has("Authorization")).toBe(false);
    expect(getAccessToken).toHaveBeenCalledTimes(3);
  });

  it("sends no Authorization header without a callback", async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(jsonResponse({}));
    await clientWith(fetchMock).request("get", "/api/staff/v1/tables");
    expect(lastRequest(fetchMock).headers.has("Authorization")).toBe(false);
  });

  it("refuses a token that could inject headers without leaking it", async () => {
    const fetchMock = vi.fn<typeof fetch>();
    const badToken = `${TOKEN}\r\nX-Evil: 1`;

    const failure = await clientWith(fetchMock, () => badToken)
      .request("get", "/api/staff/v1/tables")
      .catch((error: unknown) => error);

    expect(failure).toBeInstanceOf(ApiClientError);
    expect((failure as ApiClientError).code).toBe("invalid_token");
    expect(String((failure as Error).message)).not.toContain("eyJ");
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("does not let callers set Authorization, request id or other reserved headers by hand", async () => {
    const fetchMock = vi.fn<typeof fetch>();
    const client = clientWith(fetchMock);

    for (const name of ["Authorization", "authorization", "X-Request-ID", "Cookie", "Host"]) {
      const headers = { "X-Order-Token": "t".repeat(43), [name]: "x" };
      await expect(
        client.request("get", "/api/public/v1/orders/{publicId}", { pathParams: { publicId: "ord_12345678" }, headers }),
      ).rejects.toMatchObject({ code: "invalid_header" });
    }
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("sends declared header parameters such as the order token", async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(jsonResponse({}));
    await clientWith(fetchMock).request("get", "/api/public/v1/orders/{publicId}", {
      pathParams: { publicId: "ord_12345678" },
      headers: { "X-Order-Token": "t".repeat(43) },
    });
    expect(lastRequest(fetchMock).headers.get("X-Order-Token")).toBe("t".repeat(43));
  });
});

describe("client address", () => {
  it("sends a valid client address as the only X-Forwarded-For element", async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(jsonResponse({}));

    await clientWith(fetchMock).request("get", "/api/staff/v1/tables", { clientIp: "203.0.113.7" });

    expect(lastRequest(fetchMock).headers.get("X-Forwarded-For")).toBe("203.0.113.7");
  });

  it("sends an IPv6 client address unchanged", async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(jsonResponse({}));

    await clientWith(fetchMock).request("get", "/api/staff/v1/tables", { clientIp: "2001:db8::1" });

    expect(lastRequest(fetchMock).headers.get("X-Forwarded-For")).toBe("2001:db8::1");
  });

  it.each([
    ["a proxy chain", "203.0.113.7, 198.51.100.1"],
    ["a port", "203.0.113.7:443"],
    ["brackets", "[2001:db8::1]"],
    ["a hostname", "proxy.internal"],
    ["an out-of-range octet", "256.0.0.1"],
    ["an empty value", ""],
    ["whitespace", "   "],
    ["a header injection attempt", "203.0.113.7\r\nX-Evil: 1"],
  ])("omits the header for %s rather than forwarding it", async (_label, clientIp) => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(jsonResponse({}));

    await clientWith(fetchMock).request("get", "/api/staff/v1/tables", { clientIp });

    expect(lastRequest(fetchMock).headers.has("X-Forwarded-For")).toBe(false);
  });

  it("refuses an x-forwarded-for passed through the typed headers option", async () => {
    const fetchMock = vi.fn<typeof fetch>();

    for (const name of ["x-forwarded-for", "X-Forwarded-For"]) {
      await expect(
        clientWith(fetchMock).request("get", "/api/public/v1/orders/{publicId}", {
          pathParams: { publicId: "ord_12345678" },
          headers: { "X-Order-Token": "t".repeat(43), [name]: "6.6.6.6" },
        }),
      ).rejects.toMatchObject({ name: "ApiClientError", code: "invalid_header" });
    }
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("reads one address from an inbound X-Forwarded-For and nothing else", () => {
    expect(clientAddressFromForwardedFor("203.0.113.7")).toBe("203.0.113.7");
    expect(clientAddressFromForwardedFor(" 2001:db8::1 ")).toBe("2001:db8::1");
    for (const value of ["203.0.113.7, 198.51.100.1", "203.0.113.7,", "", "   ", "proxy.internal", null]) {
      expect(clientAddressFromForwardedFor(value), JSON.stringify(value)).toBeUndefined();
    }
  });
});

describe("request id", () => {
  it("generates a safe id when none is supplied", async () => {
    const fetchMock = vi.fn<typeof fetch>().mockImplementation(async () => jsonResponse({}));
    const client = clientWith(fetchMock);

    await client.request("get", "/api/staff/v1/tables");
    const first = lastRequest(fetchMock).headers.get("X-Request-ID");
    await client.request("get", "/api/staff/v1/tables");
    const second = lastRequest(fetchMock).headers.get("X-Request-ID");

    expect(first).toMatch(SAFE_REQUEST_ID);
    expect(second).toMatch(SAFE_REQUEST_ID);
    expect(first).not.toBe(second);
  });

  it("forwards a well-formed inbound id", async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(jsonResponse({}));
    await clientWith(fetchMock).request("get", "/api/staff/v1/tables", { requestId: "browser-req.42_a" });
    expect(lastRequest(fetchMock).headers.get("X-Request-ID")).toBe("browser-req.42_a");
  });

  it.each(["has space", "new\nline", "x".repeat(65), "", "emoji-🍜", "<script>"])("replaces the unsafe inbound id %j with a generated one", async (unsafe) => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(jsonResponse({}));
    await clientWith(fetchMock).request("get", "/api/staff/v1/tables", { requestId: unsafe });
    const sent = lastRequest(fetchMock).headers.get("X-Request-ID");
    expect(sent).toMatch(SAFE_REQUEST_ID);
    expect(sent).not.toBe(unsafe);
  });

  it("reports the sent id when the server does not echo one", async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(jsonResponse({}));
    const result = await clientWith(fetchMock).request("get", "/api/staff/v1/tables", { requestId: "mine-1" });
    expect(result.requestId).toBe("mine-1");
  });
});

describe("problem responses", () => {
  it("parses application/problem+json into ApiHttpError", async () => {
    const body = problem({ status: 400, title: "Validation failed", detail: "Check the fields", errors: [{ field: "name", message: "must not be blank" }] });
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(problemResponse(body, 400, "application/problem+json; charset=utf-8"));

    const failure = await clientWith(fetchMock)
      .request("post", "/api/staff/v1/categories", { body: { name: "", position: 1, available: true } })
      .catch((error: unknown) => error);

    expect(failure).toBeInstanceOf(ApiHttpError);
    const error = failure as ApiHttpError;
    expect(error.status).toBe(400);
    expect(error.problem).toEqual(body);
    expect(error.requestId).toBe("req-from-server");
    expect(error.message).toBe("Validation failed");
  });

  it("prefers the problem requestId over the response header and falls back to the sent id", async () => {
    const withBody = vi.fn<typeof fetch>().mockResolvedValue(
      new Response(JSON.stringify(problem()), { status: 404, headers: { "Content-Type": "application/problem+json", "X-Request-ID": "header-id" } }),
    );
    const withoutBody = vi.fn<typeof fetch>().mockResolvedValue(new Response("<html>bad gateway</html>", { status: 502, headers: { "Content-Type": "text/html" } }));

    const fromProblem = await clientWith(withBody).request("get", "/api/staff/v1/tables").catch((error: unknown) => error);
    const fromSent = await clientWith(withoutBody).request("get", "/api/staff/v1/tables", { requestId: "sent-id" }).catch((error: unknown) => error);

    expect((fromProblem as ApiHttpError).requestId).toBe("req-from-server");
    expect((fromSent as ApiHttpError).requestId).toBe("sent-id");
  });

  it("keeps a safe generic error for non-problem failures without echoing the body", async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(new Response("<html>secret upstream stack trace</html>", { status: 502, headers: { "Content-Type": "text/html" } }));

    const error = (await clientWith(fetchMock).request("get", "/api/staff/v1/tables").catch((e: unknown) => e)) as ApiHttpError;

    expect(error).toBeInstanceOf(ApiHttpError);
    expect(error.status).toBe(502);
    expect(error.problem).toBeUndefined();
    expect(error.message).toBe("QuickDish API answered HTTP 502");
    expect(JSON.stringify(error)).not.toContain("stack trace");
  });

  it.each([
    ["invalid JSON", "{not json"],
    ["a missing title", JSON.stringify({ type: "x", status: 400, requestId: "r" })],
    ["a wrong status type", JSON.stringify({ type: "x", title: "t", status: "400", requestId: "r" })],
    ["a malformed errors list", JSON.stringify({ type: "x", title: "t", status: 400, requestId: "r", errors: [{ field: 1 }] })],
  ])("treats %s as no problem document", async (_label, raw) => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(new Response(raw, { status: 400, headers: { "Content-Type": "application/problem+json" } }));
    const error = (await clientWith(fetchMock).request("get", "/api/staff/v1/tables").catch((e: unknown) => e)) as ApiHttpError;
    expect(error).toBeInstanceOf(ApiHttpError);
    expect(error.problem).toBeUndefined();
    expect(error.status).toBe(400);
  });

  it("exposes Retry-After for throttled answers", async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(
      new Response(JSON.stringify(problem({ status: 429, title: "Too many requests" })), {
        status: 429,
        headers: { "Content-Type": "application/problem+json", "Retry-After": "30" },
      }),
    );
    const error = (await clientWith(fetchMock).request("get", "/api/staff/v1/tables").catch((e: unknown) => e)) as ApiHttpError;
    expect(error.headers.get("Retry-After")).toBe("30");
  });

  it("raises the same ApiHttpError from requestRaw", async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(problemResponse(problem({ status: 403, title: "Forbidden" }), 403));
    await expect(
      clientWith(fetchMock).requestRaw("get", "/api/staff/v1/kitchen/events", { accept: "text/event-stream" }),
    ).rejects.toMatchObject({ name: "ApiHttpError", status: 403 });
  });
});

describe("token redaction and logging", () => {
  it("redacts the bearer token, Authorization values and JWTs from server-provided problem text", async () => {
    const leak = `Rejected Authorization: Bearer ${TOKEN}; token ${TOKEN}; other eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.abcDEF123_-xyz`;
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(
      problemResponse(problem({ status: 401, title: `Bad ${TOKEN}`, detail: leak, errors: [{ field: "token", message: leak }] }), 401),
    );

    const error = (await clientWith(fetchMock, () => TOKEN).request("get", "/api/staff/v1/tables").catch((e: unknown) => e)) as ApiHttpError;

    const everything = JSON.stringify({ message: error.message, stack: error.stack, problem: error.problem, own: { ...error } });
    expect(everything).not.toContain(TOKEN);
    expect(everything).not.toContain("eyJhbGciOiJIUzI1NiJ9");
    expect(everything).not.toMatch(/Bearer\s+[A-Za-z0-9._-]{10,}/);
    expect(error.problem?.detail).toContain("[redacted]");
  });

  it("wraps network failures without the cause, request headers or token", async () => {
    const fetchMock = vi.fn<typeof fetch>().mockRejectedValue(new TypeError(`fetch failed: Authorization: Bearer ${TOKEN}`));

    const error = (await clientWith(fetchMock, () => TOKEN).request("get", "/api/staff/v1/tables").catch((e: unknown) => e)) as ApiClientError;

    expect(error).toBeInstanceOf(ApiClientError);
    expect(error.code).toBe("network");
    expect(error.cause).toBeUndefined();
    expect(JSON.stringify({ message: error.message, stack: error.stack, own: { ...error } })).not.toContain(TOKEN);
  });

  it("lets aborts surface as the caller's AbortError", async () => {
    const abort = new DOMException("Aborted", "AbortError");
    const fetchMock = vi.fn<typeof fetch>().mockRejectedValue(abort);
    await expect(clientWith(fetchMock).request("get", "/api/staff/v1/tables")).rejects.toBe(abort);
  });

  it("never writes to the console on success or failure", async () => {
    const spies = (["log", "info", "warn", "error", "debug", "trace"] as const).map((method) => vi.spyOn(console, method).mockImplementation(() => undefined));
    const fetchMock = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(jsonResponse({}))
      .mockResolvedValueOnce(problemResponse(problem({ status: 401, title: "Unauthorized" }), 401))
      .mockRejectedValueOnce(new TypeError("boom"));
    const client = clientWith(fetchMock, () => TOKEN);

    await client.request("get", "/api/staff/v1/tables");
    await client.request("get", "/api/staff/v1/tables").catch(() => undefined);
    await client.request("get", "/api/staff/v1/tables").catch(() => undefined);

    for (const spy of spies) expect(spy).not.toHaveBeenCalled();
  });

  it("contains no console, localStorage or sessionStorage use in the client sources", () => {
    for (const file of ["client.ts", "errors.ts", "operations.ts", "index.ts"]) {
      const source = readFileSync(new URL(`./${file}`, import.meta.url), "utf8");
      expect(source, file).not.toMatch(/console\.|localStorage|sessionStorage|document\.cookie/);
    }
  });
});

describe("URL and operation allowlist", () => {
  it.each([
    ["an absolute URL", "https://evil.test/api/staff/v1/tables"],
    ["a protocol-relative URL", "//evil.test/api/staff/v1/tables"],
    ["a path outside the contract", "/api/staff/v1/unknown"],
    ["a path with a query string", "/api/staff/v1/tables?x=1"],
    ["a path traversal", "/api/staff/v1/tables/../../internal"],
    ["an inherited object key", "__proto__"],
    ["a webhook path", "/api/webhooks/paymongo/test"],
    ["an operator-only path", "/api/internal/v1/restaurants"],
    ["an empty path", ""],
  ])("rejects %s before calling fetch", async (_label, path) => {
    const fetchMock = vi.fn<typeof fetch>();
    // @ts-expect-error only contract paths are accepted by the types
    const attempt = clientWith(fetchMock).request("get", path);
    await expect(attempt).rejects.toMatchObject({ name: "ApiClientError", code: "operation_not_allowed" });
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("rejects a method the contract does not define for the path", async () => {
    const fetchMock = vi.fn<typeof fetch>();
    // @ts-expect-error DELETE is not an operation of the categories collection
    const attempt = clientWith(fetchMock).request("delete", "/api/staff/v1/categories");
    await expect(attempt).rejects.toMatchObject({ code: "operation_not_allowed" });
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it.each([".", "..", "", "   ", "a\u0000b"])("rejects the unsafe path parameter %j", async (value) => {
    const fetchMock = vi.fn<typeof fetch>();
    await expect(
      clientWith(fetchMock).request("get", "/api/staff/v1/categories/{categoryId}", { pathParams: { categoryId: value } }),
    ).rejects.toMatchObject({ code: "invalid_path_param" });
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("rejects a missing path parameter", async () => {
    const fetchMock = vi.fn<typeof fetch>();
    await expect(
      // @ts-expect-error path parameters are required by the types
      clientWith(fetchMock).request("get", "/api/staff/v1/categories/{categoryId}"),
    ).rejects.toMatchObject({ code: "invalid_path_param" });
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it.each([
    ["a relative URL", "/api"],
    ["a non-HTTP scheme", "ftp://api.quickdish.test"],
    ["embedded credentials", "https://user:pass@api.quickdish.test"],
    ["a query string", "https://api.quickdish.test?x=1"],
    ["a fragment", "https://api.quickdish.test#x"],
    ["an empty value", ""],
  ])("rejects a base URL with %s", (_label, baseUrl) => {
    expect(() => createApiClient({ baseUrl, fetchImpl: vi.fn<typeof fetch>() })).toThrowError(ApiClientError);
  });

  it("does not echo the rejected base URL, which may hold credentials", () => {
    const attempt = () => createApiClient({ baseUrl: "https://user:hunter2@api.quickdish.test", fetchImpl: vi.fn<typeof fetch>() });
    expect(attempt).toThrowError(/base URL/i);
    expect(attempt).not.toThrowError(/hunter2/);
  });
});
