/** @vitest-environment node */
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { buildCheckoutRequest } from "../../../../features/checkout/checkout-request";
import { CHECKOUT_URL, CLIENT_REQUEST_ID, ORDER_ID, ORDER_TOKEN, SCENE, cartItems, checkoutStart, withoutSelection } from "../../../../features/checkout/checkout.fixture";
import { POST } from "./route";

const body = () => buildCheckoutRequest(cartItems(), CLIENT_REQUEST_ID);

function call(scene: string, payload: unknown = body(), headers: Record<string, string> = {}) {
  return POST(
    new Request(`http://customer.test/api/checkout/${scene}`, {
      method: "POST",
      headers: { "Content-Type": "application/json", ...headers },
      body: typeof payload === "string" ? payload : JSON.stringify(payload),
    }),
    { params: Promise.resolve({ scene }) },
  );
}

function backendReplies(response: Response) {
  const fetchMock = vi.fn().mockResolvedValue(response);
  vi.stubGlobal("fetch", fetchMock);
  return fetchMock;
}

function problem(status: number, extra: Record<string, string> = {}) {
  return new Response(JSON.stringify({ type: "urn:quickdish:problem:x", title: "Secret backend title", status, requestId: "backend-id", detail: "PayMongo said sk_test_SECRET" }), {
    status,
    headers: { "Content-Type": "application/problem+json", ...extra },
  });
}

/** The one 423 the money path answers while a restaurant has paused new orders. */
function pausedProblem(detail: string | null) {
  return new Response(
    JSON.stringify({
      type: "urn:quickdish:problem:ordering-paused",
      title: "Locked",
      status: 423,
      detail: detail ?? undefined,
      requestId: "backend-id",
    }),
    { status: 423, headers: { "Content-Type": "application/problem+json" } },
  );
}

async function expectSafeProblem(response: Response, status: number) {
  expect(response.status).toBe(status);
  expect(response.headers.get("Content-Type")).toBe("application/problem+json");
  expect(response.headers.get("Cache-Control")).toBe("no-store");
  expect(response.headers.get("Set-Cookie")).toBeNull();
  const text = await response.text();
  const parsed = JSON.parse(text) as Record<string, unknown>;
  expect(parsed.status).toBe(status);
  expect(String(parsed.type)).toMatch(/^urn:quickdish:problem:/);
  for (const secret of ["Secret backend title", "sk_test_SECRET", ORDER_TOKEN, "stack", "api.test"]) expect(text).not.toContain(secret);
  return parsed;
}

beforeEach(() => {
  vi.stubEnv("QUICKDISH_API_BASE_URL", "http://api.test");
});

afterEach(() => {
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

describe("POST /api/checkout/[scene]", () => {
  it("sends the validated body to the generated checkout operation and nothing else", async () => {
    const fetchMock = backendReplies(Response.json(checkoutStart(), { status: 201 }));
    await call(SCENE, body(), { "X-Request-ID": "diner-req-1", Cookie: "qd_order_other=secret", Authorization: "Bearer nope" });
    expect(fetchMock).toHaveBeenCalledOnce();
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe(`http://api.test/api/public/v1/tables/${SCENE}/checkout`);
    expect(init.method).toBe("POST");
    expect(JSON.parse(String(init.body))).toEqual(body());
    const headers = new Headers(init.headers);
    expect(headers.get("X-Request-ID")).toBe("diner-req-1");
    expect(headers.get("Authorization")).toBeNull();
    expect(headers.get("Cookie")).toBeNull();
    expect(init.cache).toBe("no-store");
  });

  it.each([
    ["one literal", "203.0.113.7", "203.0.113.7"],
    ["a proxy chain", "203.0.113.7, 198.51.100.1", null],
    ["no header at all", undefined, null],
  ])("forwards the diner's address to the backend for %s", async (_label, inbound, expected) => {
    const fetchMock = backendReplies(Response.json(checkoutStart(), { status: 201 }));

    await call(SCENE, body(), inbound === undefined ? {} : { "X-Forwarded-For": inbound });

    const [, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(new Headers(init.headers).get("X-Forwarded-For")).toBe(expected);
  });

  it("returns only orderId, checkoutUrl, amount and currency, and keeps the token in a strict cookie", async () => {
    backendReplies(Response.json(checkoutStart(), { status: 201 }));
    const response = await call(SCENE);
    expect(response.status).toBe(200);
    expect(response.headers.get("Cache-Control")).toBe("no-store");
    const text = await response.text();
    const parsed = JSON.parse(text) as Record<string, unknown>;
    expect(parsed).toMatchObject({ state: "READY_FOR_PAYMENT", orderId: ORDER_ID, checkoutUrl: CHECKOUT_URL, amountCentavos: 40000, currency: "PHP" });
    expect(Object.keys(parsed).sort()).toEqual(["amountCentavos", "calculation", "checkoutUrl", "currency", "orderId", "state"]);
    expect(text).not.toContain(ORDER_TOKEN);
    expect(text).not.toContain("orderAccessToken");
    const cookie = response.headers.get("Set-Cookie") ?? "";
    expect(cookie).toBe(`qd_order_${ORDER_ID}=${ORDER_TOKEN}; HttpOnly; Secure; SameSite=Lax; Path=/; Max-Age=86400`);
    for (const [name, value] of response.headers) {
      if (name.toLowerCase() !== "set-cookie") expect(value).not.toContain(ORDER_TOKEN);
    }
  });

  // This hop parses the API's calculation with a schema of its own and Zod drops what that schema omits, so a
  // field missing there never reaches checkout-client.ts, which requires the service charge trio and refuses
  // the whole checkout without it. The calculation has to arrive whole.
  it("passes the API's calculation to the browser whole, service charge included", async () => {
    const started = checkoutStart({ calculation: { serviceChargeRateBasisPoints: 1000, serviceChargeCentavos: 4000, amountDueCentavos: 44000 } });
    backendReplies(Response.json(started, { status: 201 }));

    const response = await call(SCENE);

    expect(response.status).toBe(200);
    expect(((await response.json()) as { calculation: unknown }).calculation).toEqual(started.calculation);
  });

  it("stores the token and returns a safe pending-verification response without requiring a URL", async () => {
    backendReplies(Response.json(checkoutStart({ state: "AWAITING_VERIFICATION", checkoutUrl: null }), { status: 201 }));
    const response = await call(SCENE);
    expect(response.status).toBe(200);
    expect(await response.json()).toMatchObject({ state: "AWAITING_VERIFICATION", orderId: ORDER_ID, checkoutUrl: null });
    expect(response.headers.get("Set-Cookie")).toContain(`qd_order_${ORDER_ID}=${ORDER_TOKEN}`);
  });

  it("answers a repeat (200) the same way, so a retry recovers the same order", async () => {
    backendReplies(Response.json(checkoutStart(), { status: 200 }));
    const response = await call(SCENE);
    expect(response.status).toBe(200);
    expect((await response.json()) as unknown).toMatchObject({ orderId: ORDER_ID });
    expect(response.headers.get("Set-Cookie")).toContain(`qd_order_${ORDER_ID}=${ORDER_TOKEN}`);
  });

  it("names the cookie after the lowercase order id", async () => {
    backendReplies(Response.json({ ...checkoutStart(), orderPublicId: ORDER_ID.toUpperCase() }, { status: 201 }));
    const response = await call(SCENE);
    expect(response.headers.get("Set-Cookie")).toMatch(new RegExp(`^qd_order_${ORDER_ID}=`));
  });

  it("rejects a malformed scene without calling the backend", async () => {
    const fetchMock = backendReplies(Response.json(checkoutStart()));
    for (const scene of ["short", "../etc/passwd", `${SCENE}x`]) {
      await expectSafeProblem(await call(scene), 404);
    }
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it.each([
    ["not JSON", "{nope"],
    ["an array", "[]"],
    ["no items", { clientRequestId: CLIENT_REQUEST_ID, items: [] }],
    ["too many lines", { clientRequestId: CLIENT_REQUEST_ID, items: Array.from({ length: 51 }, () => ({ productId: "00000000-0000-4000-8000-000000000001", quantity: 1 })) }],
    ["an uppercase request id", { ...body(), clientRequestId: CLIENT_REQUEST_ID.toUpperCase() }],
    ["a local price", { ...body(), items: [{ ...body().items[0], unitPriceCentavos: 1 }] }],
    ["a local total", { ...body(), totalCentavos: 1 }],
    ["quantity zero", { ...body(), items: [{ productId: "00000000-0000-4000-8000-000000000001", quantity: 0 }] }],
    ["quantity 100", { ...body(), items: [{ productId: "00000000-0000-4000-8000-000000000001", quantity: 100 }] }],
    ["a fractional quantity", { ...body(), items: [{ productId: "00000000-0000-4000-8000-000000000001", quantity: 1.5 }] }],
    ["a product id that is not a UUID", { ...body(), items: [{ productId: "pork-sisig", quantity: 1 }] }],
    ["a 501 character note", { ...body(), items: [{ productId: "00000000-0000-4000-8000-000000000001", quantity: 1, note: "x".repeat(501) }] }],
    ["duplicate modifier ids", { ...body(), items: [{ productId: "00000000-0000-4000-8000-000000000001", quantity: 1, modifierOptionIds: ["00000000-0000-4000-8000-000000000002", "00000000-0000-4000-8000-000000000002"] }] }],
  ])("rejects %s with a 400 and never calls the backend", async (_name, payload) => {
    const fetchMock = backendReplies(Response.json(checkoutStart()));
    const result = await expectSafeProblem(await call(SCENE, payload as never), 400);
    expect(String(result.type)).toBe("urn:quickdish:problem:invalid-request");
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("refuses a body that is not declared as JSON, and an oversized one", async () => {
    const fetchMock = backendReplies(Response.json(checkoutStart()));
    const text = await POST(new Request(`http://customer.test/api/checkout/${SCENE}`, { method: "POST", headers: { "Content-Type": "text/plain" }, body: JSON.stringify(body()) }), { params: Promise.resolve({ scene: SCENE }) });
    await expectSafeProblem(text, 415);
    await expectSafeProblem(await call(SCENE, JSON.stringify({ ...body(), pad: "x".repeat(200_000) })), 400);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("refuses a request that the browser says came from another site", async () => {
    const fetchMock = backendReplies(Response.json(checkoutStart()));
    await expectSafeProblem(await call(SCENE, body(), { "Sec-Fetch-Site": "cross-site" }), 403);
    await expectSafeProblem(await call(SCENE, body(), { "Sec-Fetch-Site": "same-site" }), 403);
    expect(fetchMock).not.toHaveBeenCalled();
    backendReplies(Response.json(checkoutStart(), { status: 201 }));
    expect((await call(SCENE, body(), { "Sec-Fetch-Site": "same-origin" })).status).toBe(200);
  });

  describe("checkout URL policy", () => {
    it.each([
      ["another host", "https://checkout.paymongo.com.evil.example/cs_1"],
      ["plain http", "http://checkout.paymongo.com/cs_1"],
      ["a javascript URL", "javascript:alert(1)"],
      ["the local fake origin in production", "http://localhost:3000/fake-checkout/cs_1"],
    ])("answers 502 and sets no cookie for %s", async (_name, checkoutUrl) => {
      backendReplies(Response.json(checkoutStart({ checkoutUrl }), { status: 201 }));
      const response = await call(SCENE);
      const result = await expectSafeProblem(response, 502);
      expect(String(result.type)).toBe("urn:quickdish:problem:checkout-unavailable");
    });

    it("accepts the configured loopback fake origin only in the local-e2e profile", async () => {
      vi.stubEnv("QUICKDISH_PROFILE", "local-e2e");
      vi.stubEnv("QUICKDISH_PAYMENT_FAKE_CHECKOUT_BASE_URL", "http://localhost:3000/fake-checkout");
      backendReplies(Response.json(checkoutStart({ checkoutUrl: "http://localhost:3000/fake-checkout/cs_1" }), { status: 201 }));
      expect((await call(SCENE)).status).toBe(200);
      backendReplies(Response.json(checkoutStart({ checkoutUrl: "http://localhost:3000/elsewhere/cs_1" }), { status: 201 }));
      await expectSafeProblem(await call(SCENE), 502);
    });
  });

  describe("backend failures", () => {
    it.each([
      [400, 400, "invalid-request"],
      [404, 404, "scene-not-found"],
      [409, 409, "checkout-conflict"],
      // The checkout operation raises one 422 only: the refused discount preference (design 18). It keeps its
      // own code, because no order exists and the same request will be refused again.
      [422, 422, "discount-choice-refused"],
    ])("maps %i to a fixed %i problem without backend text or a cookie", async (backendStatus, status, code) => {
      backendReplies(problem(backendStatus));
      const result = await expectSafeProblem(await call(SCENE), status);
      expect(String(result.type)).toBe(`urn:quickdish:problem:${code}`);
    });

    it("passes a paused restaurant's refusal on as its own 423 with the restaurant's message", async () => {
      backendReplies(pausedProblem("We're catching up on orders."));

      const response = await call(SCENE);
      const result = await expectSafeProblem(response, 423);

      expect(String(result.type)).toBe("urn:quickdish:problem:ordering-paused");
      expect(result.title).toBe("Ordering is paused.");
      expect(result.detail).toBe("We're catching up on orders.");
      expect(response.headers.get("Set-Cookie")).toBeNull();
    });

    it("shows the fixed sentence when the restaurant left no message of its own", async () => {
      backendReplies(pausedProblem(null));

      const result = await expectSafeProblem(await call(SCENE), 423);

      expect(result.detail).toBe("The restaurant has paused new orders. Please ask a staff member for help.");
    });

    it("treats a 423 that is not the paused refusal as an outage, never as a pause", async () => {
      backendReplies(problem(423));

      const result = await expectSafeProblem(await call(SCENE), 502);

      expect(String(result.type)).not.toContain("ordering-paused");
    });

    it("passes a bounded Retry-After on 429 and 503", async () => {
      backendReplies(problem(429, { "Retry-After": "120" }));
      let response = await call(SCENE);
      await expectSafeProblem(response, 429);
      expect(response.headers.get("Retry-After")).toBe("120");
      backendReplies(problem(503, { "Retry-After": "99999" }));
      response = await call(SCENE);
      const result = await expectSafeProblem(response, 503);
      expect(String(result.type)).toBe("urn:quickdish:problem:checkout-busy");
      expect(response.headers.get("Retry-After")).toBe("3600");
    });

    it("answers 502 when the API omits the selection, which is why the API deploys first", async () => {
      const started = checkoutStart();
      backendReplies(Response.json({ ...started, calculation: withoutSelection(started.calculation) }, { status: 201 }));

      await expectSafeProblem(await call(SCENE), 502);

      backendReplies(Response.json(started, { status: 201 }));
      expect((await call(SCENE)).status).toBe(200);
    });

    it("answers 502 for a 500, an unreachable backend and an unusable success body", async () => {
      backendReplies(problem(500));
      await expectSafeProblem(await call(SCENE), 502);
      vi.stubGlobal("fetch", vi.fn().mockRejectedValue(new TypeError("connect ECONNREFUSED api.test")));
      await expectSafeProblem(await call(SCENE), 502);
      backendReplies(Response.json({ orderPublicId: ORDER_ID }, { status: 201 }));
      await expectSafeProblem(await call(SCENE), 502);
      backendReplies(Response.json({ ...checkoutStart(), orderAccessToken: "short" }, { status: 201 }));
      await expectSafeProblem(await call(SCENE), 502);
    });

    it("answers 502 without a backend call when production has no API base URL", async () => {
      vi.stubEnv("NODE_ENV", "production");
      vi.stubEnv("QUICKDISH_API_BASE_URL", "");
      const fetchMock = backendReplies(Response.json(checkoutStart()));
      await expectSafeProblem(await call(SCENE), 502);
      expect(fetchMock).not.toHaveBeenCalled();
    });
  });
});
