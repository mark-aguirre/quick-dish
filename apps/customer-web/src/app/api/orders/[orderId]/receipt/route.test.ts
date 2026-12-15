/** @vitest-environment node */
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ORDER_ID, ORDER_TOKEN } from "../../../../../features/checkout/checkout.fixture";
import { receiptFixture } from "../../../../../features/receipt/receipt.fixture";
import { GET } from "./route";

const COOKIE = `qd_order_${ORDER_ID}=${ORDER_TOKEN}`;

function call(orderId: string, cookie?: string, headers: Record<string, string> = {}) {
  return GET(
    new Request(`http://customer.test/api/orders/${orderId}/receipt`, { headers: { ...(cookie === undefined ? {} : { Cookie: cookie }), ...headers } }),
    { params: Promise.resolve({ orderId }) },
  );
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

beforeEach(() => {
  vi.stubEnv("QUICKDISH_API_BASE_URL", "http://api.test");
});

afterEach(() => {
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

describe("GET /api/orders/[orderId]/receipt", () => {
  it("sends the cookie only as X-Order-Token to the generated receipt operation and returns the document", async () => {
    const fetchMock = backendReplies(Response.json(receiptFixture()));

    const response = await call(ORDER_ID, `theme=dark; ${COOKIE}`, { "X-Request-ID": "receipt-1" });

    expect(response.status).toBe(200);
    expect(response.headers.get("Cache-Control")).toBe("no-store");
    expect(response.headers.get("Vary")).toBe("Cookie");
    const text = await response.text();
    expect(JSON.parse(text)).toMatchObject({ receiptNumber: "0000000042", currency: "PHP" });
    expect(text).not.toContain(ORDER_TOKEN);
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe(`http://api.test/api/public/v1/orders/${ORDER_ID}/receipt`);
    const headers = new Headers(init.headers);
    expect(headers.get("X-Order-Token")).toBe(ORDER_TOKEN);
    expect(headers.get("Cookie")).toBeNull();
    expect(url).not.toContain(ORDER_TOKEN);
  });

  it("answers the same uniform 404 for every way of not holding this order", async () => {
    const fetchMock = backendReplies(Response.json(receiptFixture()));
    const bodies: string[] = [];
    for (const cookie of [undefined, "theme=dark", `qd_order_${ORDER_ID}=short`, `qd_order_11111111-2222-4333-8444-555555555555=${ORDER_TOKEN}`]) {
      const response = await call(ORDER_ID, cookie);
      expect(response.status).toBe(404);
      const text = await response.text();
      expect(text).not.toContain("qd_order_");
      expect(text).not.toContain(ORDER_TOKEN);
      bodies.push(JSON.stringify({ ...(JSON.parse(text) as Record<string, unknown>), requestId: undefined }));
    }
    expect((await call("not-a-uuid", COOKIE)).status).toBe(404);
    expect(new Set(bodies).size).toBe(1);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("passes the contract's 409 on as a 409 the page can explain", async () => {
    backendReplies(problem(409));

    const response = await call(ORDER_ID, COOKIE);

    expect(response.status).toBe(409);
    const text = await response.text();
    expect(JSON.parse(text)).toMatchObject({ type: "urn:quickdish:problem:receipt-not-available" });
    expect(text).not.toContain("Secret backend title");
  });

  it("keeps a throttle a throttle and every other failure a 502, without backend text", async () => {
    for (const [status, expected] of [[429, 429], [500, 502], [503, 502]] as const) {
      backendReplies(problem(status));
      const response = await call(ORDER_ID, COOKIE);
      expect(response.status).toBe(expected);
      const text = await response.text();
      for (const secret of ["Secret backend title", ORDER_TOKEN, "api.test"]) expect(text).not.toContain(secret);
    }
  });

  it("answers 502 for a body that does not match the contract", async () => {
    backendReplies(Response.json({ ...receiptFixture(), currency: "USD" }));

    expect((await call(ORDER_ID, COOKIE)).status).toBe(502);
  });

  it("does not set or clear any cookie", async () => {
    backendReplies(Response.json(receiptFixture()));

    expect((await call(ORDER_ID, COOKIE)).headers.get("Set-Cookie")).toBeNull();
  });
});
