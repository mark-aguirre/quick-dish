// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  ACCESS_TOKEN,
  ADMIN_PROFILE,
  CASHIER_PROFILE,
  KITCHEN_PROFILE,
  NEW_ACCESS_TOKEN,
  NEW_REFRESH_TOKEN,
  REFRESH_TOKEN,
  STAFF_ORIGIN,
  TEST_API_BASE,
  backendProblem,
  backendSession,
  jsonResponse,
  sameOriginInit,
  sessionCookies,
  setCookies,
  useStaffEnvironment,
} from "../test/session-fixtures";

type ProxyModule = typeof import("./backend-proxy");
let proxyModule: ProxyModule;
const fetchMock = vi.fn<typeof fetch>();

interface UpstreamCall {
  url: URL;
  method: string;
  headers: Headers;
  body: string | FormData | undefined;
}

function upstreamCalls(): UpstreamCall[] {
  return fetchMock.mock.calls.map(([input, init]) => ({
    url: new URL(String(input)),
    method: String(init?.method),
    headers: new Headers(init?.headers),
    body: init?.body as string | FormData | undefined,
  }));
}

beforeEach(async () => {
  vi.resetModules();
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  useStaffEnvironment();
  proxyModule = await import("./backend-proxy");
});
afterEach(() => {
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
  vi.useRealTimers();
});

const categoriesUrl = `${STAFF_ORIGIN}/api/catalog/categories`;

function get(cookie: string = sessionCookies(), extra: Record<string, string> = {}, url = categoriesUrl) {
  return new Request(url, sameOriginInit("GET", cookie, extra));
}

function post(body: unknown, cookie: string = sessionCookies(), extra: Record<string, string> = {}, url = categoriesUrl) {
  return new Request(url, { ...sameOriginInit("POST", cookie, { "content-type": "application/json", ...extra }), body: typeof body === "string" ? body : JSON.stringify(body) });
}

describe("operation table", () => {
  it("reaches the backend only through staff paths of the generated contract", async () => {
    const entries = Object.entries(proxyModule.STAFF_OPERATIONS);
    expect(entries).toHaveLength(134);
    for (const [name, operation] of entries) {
      fetchMock.mockReset();
      fetchMock.mockResolvedValue(jsonResponse({}));
      const pathParams = Object.fromEntries([...operation.path.matchAll(/\{(\w+)\}/g)].map((match) => [match[1], "id-1"]));
      const url = `${STAFF_ORIGIN}/api/anything`;
      const init = sameOriginInit(operation.method.toUpperCase(), sessionCookies(), { "content-type": "application/json" });
      let request: Request;
      if (operation.body === "multipart") {
        const form = new FormData();
        form.set("file", new Blob(["x"], { type: "image/png" }), "x.png");
        request = new Request(url, { ...sameOriginInit(operation.method.toUpperCase(), sessionCookies()), body: form });
      } else if (operation.body === "json") {
        request = new Request(url, { ...init, body: "{}" });
      } else {
        request = new Request(url, init);
      }
      const response = await proxyModule.backendProxy(request, name as keyof typeof proxyModule.STAFF_OPERATIONS, { pathParams });
      expect(response.status, name).toBe(200);
      const [call] = upstreamCalls();
      expect(call.method, name).toBe(operation.method.toUpperCase());
      expect(call.url.pathname, name).toBe(operation.path.replace(/\{(\w+)\}/g, "id-1"));
      // No token-minting endpoint is reachable through the generic proxy: signing in, refreshing, signing out
      // and the password paths all handle their own cookies. Reopening a locked terminal is the one `auth` path
      // that belongs here, because the lock kept the session and the request carries the cookies it already had.
      if (name !== "unlockTerminal") expect(call.url.pathname, name).toMatch(/^\/api\/staff\/v1\/(?!auth\/)/);
      else expect(call.url.pathname, name).toBe("/api/staff/v1/auth/unlock");
    }
  });
  it("admits each operation to the roles its permission reaches", () => {
    const { STAFF_OPERATIONS: operations } = proxyModule;
    // Read at the counter, write on the floor.
    expect(operations.listCategories.roles).toEqual(["ADMIN", "MANAGER", "CASHIER"]);
    expect(operations.createTable.roles).toEqual(["ADMIN", "MANAGER"]);
    expect(operations.regenerateTableToken.roles).toEqual(["ADMIN", "MANAGER"]);
    // The kitchen reads one order through the order list, so that list is every staff member's.
    expect(operations.listStaffOrders.roles).toEqual(["ADMIN", "MANAGER", "CASHIER", "KITCHEN"]);
    expect(operations.listDiscountClaims.roles).toEqual(["ADMIN", "MANAGER", "CASHIER"]);
    expect(operations.verifyDiscountClaim.roles).toEqual(["ADMIN", "MANAGER", "CASHIER"]);
    expect(operations.listStaffPayments.roles).toEqual(["ADMIN", "MANAGER", "CASHIER"]);
    expect(operations.listPromotions.roles).toEqual(["ADMIN", "MANAGER"]);
    expect(operations.publishPromotion.roles).toEqual(["ADMIN"]);
    expect(operations.listKitchenOrders.roles).toEqual(["ADMIN", "MANAGER", "KITCHEN"]);
    expect(operations.streamKitchenEvents.roles).toEqual(["ADMIN", "MANAGER", "KITCHEN"]);
    expect(operations.createKitchenStation.roles).toEqual(["ADMIN", "MANAGER"]);
    expect(operations.listStaff.roles).toEqual(["ADMIN", "MANAGER"]);
    expect(operations.setStaffRoles.roles).toEqual(["ADMIN"]);
  });

  it("admits the three counter-sale operations from the counter and nowhere else", () => {
    const { STAFF_OPERATIONS: operations } = proxyModule;
    expect(operations.createStaffOrder).toMatchObject({ method: "post", path: "/api/staff/v1/orders", roles: ["ADMIN", "MANAGER", "CASHIER"], body: "json", response: "json" });
    expect(operations.collectOrderCash).toMatchObject({ method: "post", path: "/api/staff/v1/orders/{orderId}/cash-payment", roles: ["ADMIN", "MANAGER", "CASHIER"], body: "json", response: "json" });
    expect(operations.collectShareCash).toMatchObject({ method: "post", path: "/api/staff/v1/tabs/{tabId}/shares/{shareId}/cash-payment", roles: ["ADMIN", "MANAGER", "CASHIER"], body: "json", response: "json" });
    // The counter screen names a table for a staff-entered dine-in order, so the counter reads the tables.
    expect(operations.listTables.roles).toEqual(["ADMIN", "MANAGER", "CASHIER"]);
  });

  it("lets a cashier enter an order and take cash, and refuses a cook both", async () => {
    const paths = [
      ["createStaffOrder", "/api/staff/v1/orders"],
      ["collectOrderCash", "/api/staff/v1/orders/o-1/cash-payment"],
      ["collectShareCash", "/api/staff/v1/tabs/t-1/shares/s-1/cash-payment"],
    ] as const;

    for (const [name, path] of paths) {
      fetchMock.mockReset();
      fetchMock.mockResolvedValueOnce(jsonResponse({}));

      const allowed = await proxyModule.backendProxy(
        post({ clientRequestId: "11111111-2222-4333-8444-555555555555" }, sessionCookies(CASHIER_PROFILE), {}, `${STAFF_ORIGIN}/api/anything`),
        name,
        { pathParams: { orderId: "o-1", tabId: "t-1", shareId: "s-1" } },
      );

      expect(allowed.status, name).toBe(200);
      expect(upstreamCalls()[0].url.pathname, name).toBe(path);

      fetchMock.mockReset();
      const refused = await proxyModule.backendProxy(
        post({ clientRequestId: "11111111-2222-4333-8444-555555555555" }, sessionCookies(KITCHEN_PROFILE), {}, `${STAFF_ORIGIN}/api/anything`),
        name,
        { pathParams: { orderId: "o-1", tabId: "t-1", shareId: "s-1" } },
      );

      expect(refused.status, name).toBe(403);
      expect(fetchMock, name).not.toHaveBeenCalled();
    }
  });

  it("admits the four overridable acts from the counter, so the API can ask for a manager", () => {
    const { STAFF_OPERATIONS: operations } = proxyModule;
    for (const name of ["cancelStaffOrder", "createOrderRefund", "voidTabShare", "refundTabShare"] as const) {
      expect(operations[name].roles, name).toEqual(["ADMIN", "MANAGER", "CASHIER"]);
    }
  });

  it("reaches the audit log for the two roles that may read it and the override grant for anyone signed in", () => {
    const { STAFF_OPERATIONS: operations } = proxyModule;
    expect(operations.listAuditEvents).toMatchObject({ method: "get", path: "/api/staff/v1/audit-events", roles: ["ADMIN", "MANAGER"], body: "none", response: "json" });
    expect(operations.requestManagerOverride).toMatchObject({ method: "post", path: "/api/staff/v1/overrides", roles: ["ADMIN", "MANAGER", "CASHIER", "KITCHEN"], body: "json", response: "json" });
  });

  it("keeps the restaurant's own settings to administrators and its ordering switch to the floor", () => {
    const { STAFF_OPERATIONS: operations } = proxyModule;
    for (const name of ["getRestaurantSettings", "updateRestaurantSettings", "pauseOrdering", "resumeOrdering"] as const) {
      expect(operations[name].response, name).toBe("json");
    }
    expect(operations.getRestaurantSettings.roles).toEqual(["ADMIN", "MANAGER"]);
    expect(operations.updateRestaurantSettings.roles).toEqual(["ADMIN"]);
    expect(operations.pauseOrdering.roles).toEqual(["ADMIN", "MANAGER"]);
    expect(operations.getRestaurantSettings.path).toBe("/api/staff/v1/settings");
    expect(operations.updateRestaurantSettings.method).toBe("put");
    expect(operations.pauseOrdering.path).toBe("/api/staff/v1/settings/ordering/pause");
    expect(operations.resumeOrdering.body).toBe("none");
  });

  it("lets a cashier reach the backend on each overridable act", async () => {
    const cashier = sessionCookies(CASHIER_PROFILE);
    for (const [name, path] of [
      ["cancelStaffOrder", "/api/staff/v1/orders/o-1/cancel"],
      ["createOrderRefund", "/api/staff/v1/orders/o-1/refunds"],
      ["voidTabShare", "/api/staff/v1/tabs/t-1/shares/s-1/void"],
      ["refundTabShare", "/api/staff/v1/tabs/t-1/shares/s-1/refunds"],
    ] as const) {
      fetchMock.mockReset();
      fetchMock.mockResolvedValueOnce(jsonResponse({}));

      const response = await proxyModule.backendProxy(
        post({ clientRequestId: "11111111-2222-4333-8444-555555555555" }, cashier, {}, `${STAFF_ORIGIN}/api/anything`),
        name,
        { pathParams: { orderId: "o-1", tabId: "t-1", shareId: "s-1" } },
      );

      expect(response.status, name).toBe(200);
      expect(upstreamCalls()[0].url.pathname, name).toBe(path);
    }
  });

  it("gives the drawer to the counter, keeps the business day to a manager, and refuses a cook every shift operation", async () => {
    const { STAFF_OPERATIONS: operations } = proxyModule;
    const drawer = ["openShift", "listShifts", "getCurrentShift", "getShift", "closeShift", "recordCashMovement", "takeXRead"] as const;
    const businessDay = ["approveShiftVariance", "takeZRead", "listZReads", "getZRead"] as const;
    const pathParams = { shiftId: "11111111-2222-4333-8444-555555555555", zReadId: "22222222-3333-4444-8555-666666666666" };

    const call = async (name: (typeof drawer)[number] | (typeof businessDay)[number], cookie: string) => {
      const spec = operations[name];
      const url = `${STAFF_ORIGIN}/api/anything`;
      const request = spec.body === "json"
        ? post({ clientRequestId: "11111111-2222-4333-8444-555555555555" }, cookie, {}, url)
        : new Request(url, sameOriginInit(spec.method.toUpperCase(), cookie));
      return proxyModule.backendProxy(request, name, { pathParams });
    };

    for (const name of drawer) {
      fetchMock.mockReset();
      fetchMock.mockResolvedValueOnce(jsonResponse({}));
      expect((await call(name, sessionCookies(CASHIER_PROFILE))).status, name).toBe(200);
      expect(upstreamCalls()[0].url.pathname, name).toMatch(/^\/api\/staff\/v1\/shifts/);
    }

    for (const name of businessDay) {
      fetchMock.mockReset();
      expect((await call(name, sessionCookies(CASHIER_PROFILE))).status, name).toBe(403);
      expect(fetchMock, name).not.toHaveBeenCalled();
      fetchMock.mockResolvedValueOnce(jsonResponse({}));
      expect((await call(name, sessionCookies(ADMIN_PROFILE))).status, name).toBe(200);
    }

    for (const name of [...drawer, ...businessDay]) {
      fetchMock.mockReset();
      expect((await call(name, sessionCookies(KITCHEN_PROFILE))).status, name).toBe(403);
      expect(fetchMock, name).not.toHaveBeenCalled();
    }
  });

  it("refuses a cook the audit log before the backend is called", async () => {
    const response = await proxyModule.backendProxy(get(sessionCookies(KITCHEN_PROFILE), {}, `${STAFF_ORIGIN}/api/audit`), "listAuditEvents");

    expect(response.status).toBe(403);
    expect(await response.json()).toMatchObject({ type: "urn:quickdish:problem:forbidden" });
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("throws for an operation that is not in the table", async () => {
    await expect(proxyModule.backendProxy(get(), "dropEverything" as never)).rejects.toThrow(/not an allowed staff operation/i);
    expect(fetchMock).not.toHaveBeenCalled();
  });
});

describe("forwarding", () => {
  it("calls the fixed backend path with the bearer token from the cookie and relays the JSON answer", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ items: [{ id: "c1" }] }, 200, { "X-Request-ID": "backend-req-9" }));

    const response = await proxyModule.backendProxy(get(sessionCookies(), { "x-request-id": "req-from-browser" }), "listCategories");

    expect(response.status).toBe(200);
    expect(await response.json()).toEqual({ items: [{ id: "c1" }] });
    expect(response.headers.get("Cache-Control")).toBe("no-store");
    expect(response.headers.get("X-Request-ID")).toBe("backend-req-9");
    const [call] = upstreamCalls();
    expect(call.url.toString()).toBe(`${TEST_API_BASE}/api/staff/v1/categories`);
    expect(call.method).toBe("GET");
    expect(call.headers.get("Authorization")).toBe(`Bearer ${ACCESS_TOKEN}`);
    expect(call.headers.get("X-Request-ID")).toBe("req-from-browser");
    expect(response.headers.getSetCookie()).toEqual([]);
  });

  it("replaces an unsafe request id", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));
    await proxyModule.backendProxy(get(sessionCookies(), { "x-request-id": "bad id\twith spaces" }), "listCategories");
    expect(upstreamCalls()[0].headers.get("X-Request-ID")).toMatch(/^[A-Za-z0-9._-]{1,64}$/);
  });

  it("sends no browser header to the backend except the token, request id and forwarded address", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));
    await proxyModule.backendProxy(
      get(sessionCookies(), {
        authorization: "Bearer attacker-token",
        "proxy-authorization": "Basic abc",
        "x-forwarded-for": "6.6.6.6",
        "x-forwarded-host": "evil.test",
        "x-restaurant-id": "someone-else",
        referer: "https://evil.test/",
      }),
      "listCategories",
    );
    const { headers } = upstreamCalls()[0];
    expect(headers.get("Authorization")).toBe(`Bearer ${ACCESS_TOKEN}`);
    // The one forwarded element is the single address on the request, which the ingress replaces with the
    // real peer; the API trusts it only from a configured proxy CIDR. Every other browser header is dropped.
    expect([...headers.keys()].sort()).toEqual(["accept", "authorization", "x-forwarded-for", "x-request-id"]);
    expect(headers.get("X-Forwarded-For")).toBe("6.6.6.6");
  });

  it.each([
    ["a proxy chain", "6.6.6.6, 198.51.100.1"],
    ["a hostname", "proxy.internal"],
    ["an empty header", ""],
    ["no header at all", undefined],
  ])("forwards no address at all for %s, rather than a value the API could not trust", async (_label, inbound) => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));

    await proxyModule.backendProxy(
      get(sessionCookies(), inbound === undefined ? {} : { "x-forwarded-for": inbound }),
      "listCategories",
    );

    const { headers } = upstreamCalls()[0];
    expect(headers.has("x-forwarded-for")).toBe(false);
    expect([...headers.keys()].sort()).toEqual(["accept", "authorization", "x-request-id"]);
  });

  it("never forwards cookies and never relays backend CORS or cookie headers", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}, 200, { "Access-Control-Allow-Origin": "*", "Set-Cookie": "backend=1", "Access-Control-Allow-Credentials": "true" }));
    const response = await proxyModule.backendProxy(get(), "listCategories");
    expect(upstreamCalls()[0].headers.has("cookie")).toBe(false);
    expect([...response.headers.keys()].filter((name) => name.startsWith("access-control"))).toEqual([]);
    expect(response.headers.getSetCookie()).toEqual([]);
  });

  it("forwards query parameters and expands path parameters safely", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));
    await proxyModule.backendProxy(get(sessionCookies(), {}, `${categoriesUrl}?page=2&pageSize=20`), "listCategories");
    expect(upstreamCalls()[0].url.search).toBe("?page=2&pageSize=20");

    fetchMock.mockResolvedValueOnce(jsonResponse({}));
    const id = "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a10";
    await proxyModule.backendProxy(get(), "getCategory", { pathParams: { categoryId: id } });
    expect(upstreamCalls()[1].url.pathname).toBe(`/api/staff/v1/categories/${id}`);
  });

  it.each(["..", ".", "x\ny", ""])("answers 400 for the path parameter %j without calling the backend", async (value) => {
    const response = await proxyModule.backendProxy(get(), "getCategory", { pathParams: { categoryId: value } });
    expect(response.status).toBe(400);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("keeps a path parameter containing slashes inside one segment of the fixed path", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));
    await proxyModule.backendProxy(get(), "getCategory", { pathParams: { categoryId: "a/../../auth/login" } });
    expect(upstreamCalls()[0].url.pathname).toBe("/api/staff/v1/categories/a%2F..%2F..%2Fauth%2Flogin");
  });
  it("forwards a JSON body unchanged and rejects malformed JSON", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ id: "c2" }, 201));
    const response = await proxyModule.backendProxy(post({ name: "Mains", position: 1, available: true }), "createCategory");
    expect(response.status).toBe(201);
    expect(upstreamCalls()[0].body).toBe(JSON.stringify({ name: "Mains", position: 1, available: true }));

    const bad = await proxyModule.backendProxy(post("{not json"), "createCategory");
    expect(bad.status).toBe(400);
    expect(upstreamCalls()).toHaveLength(1);
  });

  it("rejects a declared oversized JSON body before parsing it", async () => {
    const response = await proxyModule.backendProxy(post("{}", sessionCookies(), { "content-length": String(1024 * 1024 + 1) }), "createCategory");
    expect(response.status).toBe(413);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("bounds a lengthless oversized multipart body before parsing it", async () => {
    const form = new FormData();
    form.set("file", new Blob([new Uint8Array(6 * 1024 * 1024)], { type: "image/png" }), "dish.png");
    const request = new Request(`${STAFF_ORIGIN}/api/catalog/product-images`, { ...sameOriginInit("POST", sessionCookies()), body: form });
    const response = await proxyModule.backendProxy(request, "uploadProductImage");
    expect(response.status).toBe(413);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("forwards a multipart upload", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ imageId: "i1" }, 201));
    const form = new FormData();
    form.set("file", new Blob(["png-bytes"], { type: "image/png" }), "dish.png");
    const request = new Request(`${STAFF_ORIGIN}/api/catalog/product-images`, { ...sameOriginInit("POST", sessionCookies()), body: form });
    const response = await proxyModule.backendProxy(request, "uploadProductImage");
    expect(response.status).toBe(201);
    const sent = upstreamCalls()[0].body;
    expect(sent).toBeInstanceOf(FormData);
    expect((sent as FormData).get("file")).toBeInstanceOf(Blob);
  });

  it("streams a binary answer with only a safe content type", async () => {
    fetchMock.mockResolvedValueOnce(new Response("<svg/>", { status: 200, headers: { "Content-Type": "image/svg+xml; charset=utf-8", "Content-Disposition": "attachment" } }));
    const response = await proxyModule.backendProxy(get(), "downloadTableQr", { pathParams: { tableId: "7a1d8f8e-3c1b-4d1a-9a52-0e6f3b6d3a10" } });
    expect(response.headers.get("Content-Type")).toBe("image/svg+xml");
    expect(response.headers.get("X-Content-Type-Options")).toBe("nosniff");
    expect(response.headers.get("Content-Security-Policy")).toContain("sandbox");
    expect(await response.text()).toBe("<svg/>");
  });

  it("relays a backend problem without its detail and reduces server failures to a fixed problem", async () => {
    fetchMock.mockResolvedValueOnce(backendProblem(400, "Validation failed", { errors: [{ field: "name", message: "must not be blank" }] }));
    const invalid = await proxyModule.backendProxy(post({ name: "" }), "createCategory");
    expect(invalid.status).toBe(400);
    const body = await invalid.json();
    expect(body).toMatchObject({ title: "Validation failed", status: 400, errors: [{ field: "name", message: "must not be blank" }] });
    expect(JSON.stringify(body)).not.toContain("stack trace");

    fetchMock.mockResolvedValueOnce(backendProblem(500, "database password is hunter2"));
    const failed = await proxyModule.backendProxy(get(), "listCategories");
    expect(failed.status).toBe(502);
    expect(JSON.stringify(await failed.json())).not.toContain("hunter2");
  });

  it("maps safe promotion details to structured reasons without relaying arbitrary backend text", async () => {
    const promotionId = "11111111-1111-4111-8111-111111111111";
    fetchMock.mockResolvedValueOnce(backendProblem(409, "Conflict", { detail: "The promotion changed. Refresh and try again." }));
    const stale = await proxyModule.backendProxy(post({ expectedVersion: 3 }), "publishPromotion", { pathParams: { promotionId } });
    expect(await stale.json()).toMatchObject({
      type: "urn:quickdish:problem:promotion-stale",
      errors: [{ field: "promotion", message: "The promotion changed. Refresh and try again." }],
    });

    fetchMock.mockResolvedValueOnce(backendProblem(409, "Conflict", { detail: "Another active promotion already uses this code." }));
    const codeConflict = await proxyModule.backendProxy(post({ expectedVersion: 3 }), "resumePromotion", { pathParams: { promotionId } });
    expect(await codeConflict.json()).toMatchObject({
      type: "urn:quickdish:problem:promotion-code-conflict",
      errors: [{ field: "code", message: "Another active promotion already uses this code." }],
    });

    fetchMock.mockResolvedValueOnce(backendProblem(400, "Bad Request", { detail: "Compliance validUntil must not precede validFrom." }));
    const validation = await proxyModule.backendProxy(post({ expectedVersion: 3 }), "updatePromotion", { pathParams: { promotionId } });
    expect(await validation.json()).toMatchObject({
      type: "urn:quickdish:problem:promotion-invalid",
      errors: [{ field: "promotion", message: "Compliance validUntil must not precede validFrom." }],
    });

    fetchMock.mockResolvedValueOnce(backendProblem(409, "Conflict", { detail: "database tenant secret" }));
    const unknown = await proxyModule.backendProxy(post({ expectedVersion: 3 }), "publishPromotion", { pathParams: { promotionId } });
    expect(JSON.stringify(await unknown.json())).not.toContain("database tenant secret");
  });

  it.each([
    "minimumSpendCentavos must be between 0 and 100000000 centavos.",
    "fixedDiscountCentavos must be between 0 and 100000000 centavos.",
    "maximumDiscountCentavos must be between 0 and 100000000 centavos.",
  ])("maps the safe promotion money bound through the BFF: %s", async (detail) => {
    const promotionId = "11111111-1111-4111-8111-111111111111";
    fetchMock.mockResolvedValueOnce(backendProblem(400, "Bad Request", { detail }));

    const response = await proxyModule.backendProxy(post({ expectedVersion: 3 }), "updatePromotion", { pathParams: { promotionId } });

    expect(await response.json()).toMatchObject({
      type: "urn:quickdish:problem:promotion-invalid",
      errors: [{ field: "promotion", message: detail }],
    });
  });

  it("answers 502 when the backend cannot be reached", async () => {
    fetchMock.mockRejectedValueOnce(new TypeError("connect ECONNREFUSED 10.0.0.5:8080"));
    const response = await proxyModule.backendProxy(get(), "listCategories");
    expect(response.status).toBe(502);
    expect(JSON.stringify(await response.json())).not.toContain("10.0.0.5");
  });

  it("answers 503 when the runtime configuration is invalid", async () => {
    vi.stubEnv("QUICKDISH_API_BASE_URL", "");
    vi.stubEnv("NODE_ENV", "production");
    const response = await proxyModule.backendProxy(get(), "listCategories");
    expect(response.status).toBe(503);
    expect(fetchMock).not.toHaveBeenCalled();
  });
});

describe("same-origin checks", () => {
  it.each([
    ["a foreign Origin", { origin: "https://evil.test" }],
    ["a null Origin", { origin: "null" }],
    ["an Origin on another scheme", { origin: "http://staff.quickdish.test" }],
    ["an Origin on another port", { origin: "https://staff.quickdish.test:8443" }],
    ["a cross-site fetch", { "sec-fetch-site": "cross-site" }],
    ["a same-site fetch", { "sec-fetch-site": "same-site" }],
  ])("refuses a mutation with %s", async (_name, headers) => {
    const response = await proxyModule.backendProxy(post({ name: "x" }, sessionCookies(), headers), "createCategory");
    expect(response.status).toBe(403);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("refuses a mutation without an Origin header", async () => {
    const request = new Request(categoriesUrl, {
      method: "POST",
      headers: { host: "staff.quickdish.test", cookie: sessionCookies(), "content-type": "application/json" },
      body: "{}",
    });
    expect((await proxyModule.backendProxy(request, "createCategory")).status).toBe(403);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("accepts a same-origin mutation, with or without Sec-Fetch-Site", async () => {
    fetchMock.mockResolvedValue(jsonResponse({ id: "c" }, 201));
    const withHeader = await proxyModule.backendProxy(post({ name: "x" }), "createCategory");
    const request = new Request(categoriesUrl, {
      method: "POST",
      headers: { host: "staff.quickdish.test", origin: STAFF_ORIGIN, cookie: sessionCookies(), "content-type": "application/json" },
      body: "{}",
    });
    const withoutHeader = await proxyModule.backendProxy(request, "createCategory");
    expect([withHeader.status, withoutHeader.status]).toEqual([201, 201]);
  });

  it("treats GET as safe without an Origin header", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}));
    const request = new Request(categoriesUrl, { method: "GET", headers: { host: "staff.quickdish.test", cookie: sessionCookies() } });
    expect((await proxyModule.backendProxy(request, "listCategories")).status).toBe(200);
  });
});

describe("session and role enforcement", () => {
  it.each([
    ["no cookies", () => ""],
    ["no profile cookie", () => sessionCookies(ADMIN_PROFILE, { session: null })],
    ["no refresh cookie", () => sessionCookies(ADMIN_PROFILE, { refresh: null })],
    ["a tampered profile cookie", () => sessionCookies(ADMIN_PROFILE, { session: "v1.AAAA.BBBB.CCCC" })],
  ])("answers 401 and clears the cookies with %s", async (_name, cookie) => {
    const response = await proxyModule.backendProxy(get(cookie()), "listCategories");
    expect(response.status).toBe(401);
    expect(Object.keys(setCookies(response)).sort()).toEqual(["qd_staff_access", "qd_staff_refresh", "qd_staff_session"]);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("answers 403 to kitchen staff for an administrator operation without calling the backend", async () => {
    const response = await proxyModule.backendProxy(get(sessionCookies(KITCHEN_PROFILE)), "listCategories");
    expect(response.status).toBe(403);
    expect(response.headers.getSetCookie()).toEqual([]);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("lets kitchen staff use the kitchen operations", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ orders: [] }));
    const response = await proxyModule.backendProxy(get(sessionCookies(KITCHEN_PROFILE)), "listKitchenOrders");
    expect(response.status).toBe(200);
  });
});

describe("refresh and retry", () => {
  function backend(options: { refresh?: () => Promise<Response> | Response; accepted?: string } = {}) {
    const accepted = options.accepted ?? NEW_ACCESS_TOKEN;
    fetchMock.mockImplementation(async (input, init) => {
      const url = new URL(String(input));
      if (url.pathname === "/api/staff/v1/auth/refresh") return (await options.refresh?.()) ?? jsonResponse(backendSession());
      const authorization = new Headers(init?.headers).get("Authorization");
      if (authorization === `Bearer ${accepted}`) return jsonResponse({ ok: true });
      return backendProblem(401, "Unauthorized");
    });
  }

  it("refreshes once on a 401, updates the cookies and retries the original request once", async () => {
    backend();
    const response = await proxyModule.backendProxy(post({ name: "Mains" }), "createCategory");

    expect(response.status).toBe(200);
    const calls = upstreamCalls();
    expect(calls.map((call) => `${call.method} ${call.url.pathname}`)).toEqual([
      "POST /api/staff/v1/categories",
      "POST /api/staff/v1/auth/refresh",
      "POST /api/staff/v1/categories",
    ]);
    expect(JSON.parse(String(calls[1].body))).toEqual({ restaurantSlug: "casa-verde", refreshToken: REFRESH_TOKEN });
    expect(calls[1].headers.has("Authorization")).toBe(false);
    expect(calls[2].headers.get("Authorization")).toBe(`Bearer ${NEW_ACCESS_TOKEN}`);
    expect(calls[2].body).toBe(calls[0].body);
    const set = setCookies(response);
    expect(set.qd_staff_access).toContain(NEW_ACCESS_TOKEN);
    expect(set.qd_staff_refresh).toContain(NEW_REFRESH_TOKEN);
    expect(set.qd_staff_session).toBeDefined();
    for (const header of Object.values(set)) expect(header).toMatch(/HttpOnly.*Secure|Secure.*HttpOnly/i);
    expect(JSON.stringify(await response.json())).not.toContain(NEW_REFRESH_TOKEN);
  });

  it("does not restore refreshed cookies when logout completes during the retried backend call", async () => {
    let releaseRetry!: () => void;
    const retryGate = new Promise<void>((resolve) => (releaseRetry = resolve));
    let retried = false;
    fetchMock.mockImplementation(async (input, init) => {
      const path = new URL(String(input)).pathname;
      if (path.endsWith("/auth/refresh")) return jsonResponse(backendSession());
      if (path.endsWith("/auth/logout")) return new Response(null, { status: 204 });
      const authorization = new Headers(init?.headers).get("Authorization");
      if (authorization === `Bearer ${NEW_ACCESS_TOKEN}`) {
        retried = true;
        await retryGate;
        return jsonResponse({ ok: true });
      }
      return backendProblem(401, "Unauthorized");
    });

    const pendingProxy = proxyModule.backendProxy(get(), "listCategories");
    await vi.waitFor(() => expect(retried).toBe(true));

    const logoutRoute = await import("../app/api/auth/logout/route");
    const logoutResponse = await logoutRoute.POST(new Request(`${STAFF_ORIGIN}/api/auth/logout`, sameOriginInit("POST", sessionCookies())));
    expect(logoutResponse.status).toBe(204);
    releaseRetry();

    const proxyResponse = await pendingProxy;
    expect(proxyResponse.status).toBe(200);
    expect(setCookies(proxyResponse).qd_staff_refresh).toMatch(/Max-Age=0|Expires=Thu, 01 Jan 1970/i);
    expect(setCookies(proxyResponse).qd_staff_refresh).not.toContain(NEW_REFRESH_TOKEN);
  });

  it("does not let a second old-cookie request restore cookies after logout through the rotated token", async () => {
    let releaseRefresh!: () => void;
    const refreshGate = new Promise<void>((resolve) => (releaseRefresh = resolve));
    let releaseSecondRetry!: () => void;
    const secondRetryGate = new Promise<void>((resolve) => (releaseSecondRetry = resolve));
    let refreshStarted = false;
    let retriedRequests = 0;
    let secondRetryPaused = false;
    fetchMock.mockImplementation(async (input, init) => {
      const path = new URL(String(input)).pathname;
      if (path.endsWith("/auth/refresh")) {
        refreshStarted = true;
        await refreshGate;
        return jsonResponse(backendSession());
      }
      if (path.endsWith("/auth/logout")) return new Response(null, { status: 204 });
      const authorization = new Headers(init?.headers).get("Authorization");
      if (authorization === `Bearer ${NEW_ACCESS_TOKEN}`) {
        retriedRequests += 1;
        if (retriedRequests === 2) {
          secondRetryPaused = true;
          await secondRetryGate;
        }
        return jsonResponse({ ok: true });
      }
      return backendProblem(401, "Unauthorized");
    });

    const pending = [proxyModule.backendProxy(get(), "listCategories"), proxyModule.backendProxy(get(), "listCategories")];
    await vi.waitFor(() => expect(refreshStarted).toBe(true));
    releaseRefresh();
    const firstResponse = await Promise.race(pending);
    await vi.waitFor(() => expect(secondRetryPaused).toBe(true));

    const rotatedCookies = Object.values(setCookies(firstResponse))
      .map((header) => header.split(";")[0])
      .join("; ");
    const logoutRoute = await import("../app/api/auth/logout/route");
    const logoutResponse = await logoutRoute.POST(new Request(`${STAFF_ORIGIN}/api/auth/logout`, sameOriginInit("POST", rotatedCookies)));
    expect(logoutResponse.status).toBe(204);
    releaseSecondRetry();

    const responses = await Promise.all(pending);
    const lateResponse = responses.find((response) => response !== firstResponse);
    expect(lateResponse).toBeDefined();
    expect(setCookies(lateResponse!).qd_staff_refresh).toMatch(/Max-Age=0|Expires=Thu, 01 Jan 1970/i);
    expect(setCookies(lateResponse!).qd_staff_refresh).not.toContain(NEW_REFRESH_TOKEN);
  });

  it("gives up after one retry: a second 401 ends the session without another refresh", async () => {
    backend({ accepted: "token-nobody-has" });
    const response = await proxyModule.backendProxy(get(), "listCategories");

    expect(response.status).toBe(401);
    expect(upstreamCalls()).toHaveLength(3);
    expect(Object.keys(setCookies(response)).sort()).toEqual(["qd_staff_access", "qd_staff_refresh", "qd_staff_session"]);
    expect(setCookies(response).qd_staff_access).toMatch(/Max-Age=0|Expires=Thu, 01 Jan 1970/i);
  });

  it("ends the session without retrying when the refresh is rejected", async () => {
    backend({ refresh: () => backendProblem(401, "Invalid refresh token") });
    const response = await proxyModule.backendProxy(get(), "listCategories");
    expect(response.status).toBe(401);
    expect(upstreamCalls()).toHaveLength(2);
    expect(setCookies(response).qd_staff_refresh).toMatch(/Max-Age=0|Expires=Thu, 01 Jan 1970/i);
  });

  it("keeps the cookies and answers 502 when the refresh cannot reach the backend", async () => {
    backend({ refresh: () => backendProblem(503, "Unavailable") });
    const response = await proxyModule.backendProxy(get(), "listCategories");
    expect(response.status).toBe(502);
    expect(response.headers.getSetCookie()).toEqual([]);
    expect(upstreamCalls()).toHaveLength(2);
  });

  it("refreshes first, and calls the backend once, when the access cookie has expired", async () => {
    backend();
    const response = await proxyModule.backendProxy(get(sessionCookies(ADMIN_PROFILE, { access: null })), "listCategories");
    expect(response.status).toBe(200);
    expect(upstreamCalls().map((call) => call.url.pathname)).toEqual(["/api/staff/v1/auth/refresh", "/api/staff/v1/categories"]);
  });

  it("serializes parallel requests of one session into a single refresh", async () => {
    let release!: () => void;
    const gate = new Promise<void>((resolve) => (release = resolve));
    backend({
      refresh: async () => {
        await gate;
        return jsonResponse(backendSession());
      },
    });

    const pending = [1, 2, 3].map(() => proxyModule.backendProxy(get(), "listCategories"));
    await vi.waitFor(() => expect(upstreamCalls().filter((call) => call.url.pathname.endsWith("/auth/refresh"))).toHaveLength(1));
    release();
    const responses = await Promise.all(pending);

    expect(responses.map((response) => response.status)).toEqual([200, 200, 200]);
    expect(upstreamCalls().filter((call) => call.url.pathname.endsWith("/auth/refresh"))).toHaveLength(1);
    for (const response of responses) expect(setCookies(response).qd_staff_refresh).toContain(NEW_REFRESH_TOKEN);
  });

  it("reuses a just-finished refresh for a request that still carries the old refresh token, then forgets it", async () => {
    vi.useFakeTimers({ toFake: ["Date"] });
    backend();
    await proxyModule.backendProxy(get(), "listCategories");
    const refreshCount = () => upstreamCalls().filter((call) => call.url.pathname.endsWith("/auth/refresh")).length;
    expect(refreshCount()).toBe(1);

    const late = await proxyModule.backendProxy(get(), "listCategories");
    expect(late.status).toBe(200);
    expect(refreshCount()).toBe(1);

    const { REFRESH_REUSE_WINDOW_MS } = await import("./session-refresh");
    vi.setSystemTime(Date.now() + REFRESH_REUSE_WINDOW_MS + 1);
    await proxyModule.backendProxy(get(), "listCategories");
    expect(refreshCount()).toBe(2);
  });

  it("keeps refreshes of different sessions apart", async () => {
    backend();
    const other = sessionCookies(ADMIN_PROFILE, { refresh: "another_users_refresh_token_0123456789_ABCDEFGHIJ" });
    await Promise.all([proxyModule.backendProxy(get(), "listCategories"), proxyModule.backendProxy(get(other), "listCategories")]);
    expect(upstreamCalls().filter((call) => call.url.pathname.endsWith("/auth/refresh"))).toHaveLength(2);
  });

  it("refreshes with the roles the backend returns, so a demoted user loses access on the next request", async () => {
    backend({ refresh: () => jsonResponse(backendSession({ profile: KITCHEN_PROFILE })) });
    const first = await proxyModule.backendProxy(get(), "listCategories");
    const cookie = Object.values(setCookies(first)).map((header) => header.split(";")[0]).join("; ");
    const second = await proxyModule.backendProxy(get(cookie), "listCategories");
    expect(second.status).toBe(403);
  });
});
