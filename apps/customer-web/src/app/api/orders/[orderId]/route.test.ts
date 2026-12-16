/** @vitest-environment node */
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ORDER_ID, ORDER_TOKEN, publicOrder, withoutSelection } from "../../../../features/checkout/checkout.fixture";
import { GET } from "./route";

const COOKIE = `qd_order_${ORDER_ID}=${ORDER_TOKEN}`;

function call(orderId: string, cookie?: string, headers: Record<string, string> = {}) {
  return GET(new Request(`http://customer.test/api/orders/${orderId}`, { headers: { ...(cookie === undefined ? {} : { Cookie: cookie }), ...headers } }), { params: Promise.resolve({ orderId }) });
}

function backendReplies(response: Response) {
  const fetchMock = vi.fn().mockResolvedValue(response);
  vi.stubGlobal("fetch", fetchMock);
  return fetchMock;
}

function problem(status: number) {
  return new Response(JSON.stringify({ type: "urn:quickdish:problem:x", title: "Secret backend title", status, requestId: "backend-id" }), {
    status,
    headers: { "Content-Type": "application/problem+json" },
  });
}

async function uniformNotFound(response: Response) {
  expect(response.status).toBe(404);
  expect(response.headers.get("Content-Type")).toBe("application/problem+json");
  expect(response.headers.get("Cache-Control")).toBe("no-store");
  expect(response.headers.get("Set-Cookie")).toBeNull();
  const text = await response.text();
  const parsed = JSON.parse(text) as { type: string; status: number };
  expect(parsed.type).toBe("urn:quickdish:problem:order-not-found");
  expect(text).not.toContain(ORDER_TOKEN);
  expect(text).not.toContain("qd_order_");
  expect(text).not.toContain(ORDER_ID);
  return { ...parsed, requestId: undefined };
}

beforeEach(() => {
  vi.stubEnv("QUICKDISH_API_BASE_URL", "http://api.test");
});

afterEach(() => {
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

describe("GET /api/orders/[orderId]", () => {
  it("reads the matching cookie, sends it only as X-Order-Token to the generated operation and returns the order", async () => {
    const fetchMock = backendReplies(Response.json(publicOrder("NEW"), { headers: { "Cache-Control": "no-store" } }));
    const response = await call(ORDER_ID, `theme=dark; ${COOKIE}; qd_order_other=${"A".repeat(43)}`, { "X-Request-ID": "poll-1" });
    expect(response.status).toBe(200);
    expect(response.headers.get("Cache-Control")).toBe("no-store");
    const text = await response.text();
    expect(JSON.parse(text)).toMatchObject({ id: ORDER_ID, status: "NEW", totalCentavos: 40000, orderNumber: "20261124-0007" });
    expect(text).not.toContain(ORDER_TOKEN);
    expect(fetchMock).toHaveBeenCalledOnce();
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe(`http://api.test/api/public/v1/orders/${ORDER_ID}`);
    expect(init.method).toBe("GET");
    const headers = new Headers(init.headers);
    expect(headers.get("X-Order-Token")).toBe(ORDER_TOKEN);
    expect(headers.get("X-Request-ID")).toBe("poll-1");
    expect(headers.get("Cookie")).toBeNull();
    expect(headers.get("Authorization")).toBeNull();
    expect(url).not.toContain(ORDER_TOKEN);
    expect(init.cache).toBe("no-store");
  });

  it("never uses another order's cookie", async () => {
    const fetchMock = backendReplies(Response.json(publicOrder("NEW")));
    const otherId = "11111111-2222-4333-8444-555555555555";
    await uniformNotFound(await call(ORDER_ID, `qd_order_${otherId}=${ORDER_TOKEN}`));
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("answers a uniform 404 without calling the backend when the cookie is missing or malformed", async () => {
    const fetchMock = backendReplies(Response.json(publicOrder("NEW")));
    const bodies = [
      await uniformNotFound(await call(ORDER_ID)),
      await uniformNotFound(await call(ORDER_ID, "theme=dark")),
      await uniformNotFound(await call(ORDER_ID, `qd_order_${ORDER_ID}=short`)),
      await uniformNotFound(await call(ORDER_ID, `qd_order_${ORDER_ID}=${"A".repeat(44)}`)),
      await uniformNotFound(await call(ORDER_ID, `qd_order_${ORDER_ID}=${"A".repeat(42)}%0d`)),
      await uniformNotFound(await call("not-a-uuid", COOKIE)),
      await uniformNotFound(await call("../../etc/passwd", COOKIE)),
    ];
    expect(new Set(bodies.map((body) => JSON.stringify(body))).size).toBe(1);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("gives a wrong token and an unknown order the same 404 as a missing cookie", async () => {
    backendReplies(problem(404));
    const wrong = await uniformNotFound(await call(ORDER_ID, COOKIE));
    const missing = await uniformNotFound(await call(ORDER_ID));
    expect(wrong).toEqual(missing);
  });

  it("does not echo the backend's problem text or the request URL in errors", async () => {
    // A 429 keeps its own status so the diner is told to wait rather than shown a misleading 502; every
    // other upstream failure stays 502. Neither may carry the backend's text.
    for (const [status, expected] of [[500, 502], [503, 502], [429, 429]] as const) {
      backendReplies(problem(status));
      const response = await call(ORDER_ID, COOKIE);
      expect(response.status).toBe(expected);
      const text = await response.text();
      for (const secret of ["Secret backend title", ORDER_TOKEN, "api.test", COOKIE]) expect(text).not.toContain(secret);
      expect(response.headers.get("Set-Cookie")).toBeNull();
    }
    vi.stubGlobal("fetch", vi.fn().mockRejectedValue(new TypeError("connect ECONNREFUSED api.test")));
    expect((await call(ORDER_ID, COOKIE)).status).toBe(502);
  });

  it.each([
    ["one literal", "203.0.113.7", "203.0.113.7"],
    ["a proxy chain", "203.0.113.7, 198.51.100.1", null],
    ["no header at all", undefined, null],
  ])("forwards the diner's address to the backend for %s", async (_label, inbound, expected) => {
    const fetchMock = backendReplies(Response.json(publicOrder("NEW")));

    await call(ORDER_ID, COOKIE, inbound === undefined ? {} : { "X-Forwarded-For": inbound });

    const [, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(new Headers(init.headers).get("X-Forwarded-For")).toBe(expected);
  });

  it("turns a throttled backend into a 429 the diner can retry, with a bounded Retry-After", async () => {
    backendReplies(new Response(JSON.stringify({ type: "urn:quickdish:problem:x", title: "Secret backend title", status: 429, requestId: "backend-id" }), {
      status: 429,
      headers: { "Content-Type": "application/problem+json", "Retry-After": "12" },
    }));

    const response = await call(ORDER_ID, COOKIE);

    expect(response.status).toBe(429);
    expect(response.headers.get("Retry-After")).toBe("12");
    expect(response.headers.get("Content-Type")).toBe("application/problem+json");
    const body = (await response.json()) as Record<string, unknown>;
    expect(body.type).toBe("urn:quickdish:problem:too-many-requests");
    expect(JSON.stringify(body)).not.toContain("Secret backend title");
  });

  it("answers 429 without a Retry-After when the backend sends none", async () => {
    backendReplies(problem(429));

    const response = await call(ORDER_ID, COOKIE);

    expect(response.status).toBe(429);
    expect(response.headers.get("Retry-After")).toBeNull();
  });

  it("answers 502 for a body that does not match the contract", async () => {
    backendReplies(Response.json({ id: ORDER_ID, status: "TELEPORTED" }));
    expect((await call(ORDER_ID, COOKIE)).status).toBe(502);
  });

  it("answers 502 when the API omits the selection, which is why the API deploys first", async () => {
    const order = publicOrder("NEW");
    backendReplies(Response.json({ ...order, calculation: withoutSelection(order.calculation) }));

    expect((await call(ORDER_ID, COOKIE)).status).toBe(502);

    backendReplies(Response.json(order));
    expect((await call(ORDER_ID, COOKIE)).status).toBe(200);
  });

  it("returns only fields of the public order", async () => {
    backendReplies(Response.json({ ...publicOrder("READY"), orderAccessToken: ORDER_TOKEN, restaurantId: "internal", payment: { secret: "x" } }));
    const body = (await (await call(ORDER_ID, COOKIE)).json()) as Record<string, unknown>;
    expect(Object.keys(body).sort()).toEqual(["calculation", "chair", "createdAt", "currency", "id", "items", "orderNumber", "promotions", "receiptAvailable", "refund", "restaurant", "serviceChargeCentavos", "status", "statutoryClaim", "table", "timeline", "totalCentavos"]);
  });

  it("does not set or clear any cookie", async () => {
    backendReplies(Response.json(publicOrder("COMPLETED")));
    expect((await call(ORDER_ID, COOKIE)).headers.get("Set-Cookie")).toBeNull();
  });
});
