/** @vitest-environment node */
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { SCENE } from "../../../../features/menu/menu.fixture";
import { POST } from "./route";

const PRODUCT = "00000000-0000-4000-8000-000000000001";
const OPTION = "00000000-0000-4000-8000-000000000051";

const quote = {
  grossCentavos: 40000,
  merchantDiscountCentavos: 8000,
  postPromotionSubtotalCentavos: 32000,
  // A restaurant that charges no service charge, so the amount due is the food and drink alone.
  serviceChargeRateBasisPoints: 0,
  serviceChargeCentavos: 0,
  amountDueCentavos: 32000,
  currency: "PHP",
  lines: [{ position: 0, grossCentavos: 40000, merchantDiscountCentavos: 8000, netCentavos: 32000 }],
  promotions: [{ name: "Happy Hour", type: "PERCENTAGE", activation: "AUTOMATIC", offer: "20% off", discountCentavos: 8000 }],
  rewardLines: [],
  promoCode: { outcome: "NOT_ENTERED", code: null },
  statutoryComparison: null,
};

function call(scene: string, body: unknown, headers: Record<string, string> = {}) {
  const payload = typeof body === "string" ? body : JSON.stringify(body);
  return POST(
    new Request(`http://customer.test/api/quote/${scene}`, {
      method: "POST",
      body: payload,
      headers: { "Content-Type": "application/json", ...headers },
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
  return new Response(
    JSON.stringify({ type: "urn:quickdish:problem:x", title: "Secret backend title", status, requestId: "backend-id", detail: "stack trace here" }),
    { status, headers: { "Content-Type": "application/problem+json", ...extra } },
  );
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

const cart = (overrides: Record<string, unknown> = {}) => ({
  items: [{ productId: PRODUCT, quantity: 2, note: "No onions", modifierOptionIds: [OPTION] }],
  ...overrides,
});

beforeEach(() => {
  vi.stubEnv("QUICKDISH_API_BASE_URL", "http://api.test");
});

afterEach(() => {
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

describe("POST /api/quote/[scene]", () => {
  it("refuses a malformed scene without calling the backend", async () => {
    const fetchMock = backendReplies(Response.json(quote));
    for (const scene of ["short", "../etc/passwd", `${SCENE}x`, "http%3A%2F%2Fevil.example"]) {
      const response = await call(scene, cart());
      expect(response.status).toBe(404);
      expect(response.headers.get("Content-Type")).toBe("application/problem+json");
    }
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("forwards only the scene and the validated cart to the quote operation and answers no-store", async () => {
    const fetchMock = backendReplies(Response.json(quote, { headers: { "X-Request-ID": "backend-id" } }));

    const response = await call(SCENE, cart({ promoCode: " welcome100 " }), { "X-Request-ID": "diner-req-1" });

    expect(response.status).toBe(200);
    expect(await response.json()).toEqual(quote);
    expect(response.headers.get("Cache-Control")).toBe("no-store");
    expect(response.headers.get("Set-Cookie")).toBeNull();
    expect(fetchMock).toHaveBeenCalledOnce();
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe(`http://api.test/api/public/v1/tables/${SCENE}/quote`);
    expect(init.method).toBe("POST");
    expect(new Headers(init.headers).get("Authorization")).toBeNull();
    expect(JSON.parse(String(init.body))).toEqual({
      items: [{ productId: PRODUCT, quantity: 2, note: "No onions", modifierOptionIds: [OPTION] }],
      promoCode: " welcome100 ",
    });
  });

  it.each([
    ["one literal", "203.0.113.7", "203.0.113.7"],
    ["a proxy chain", "203.0.113.7, 198.51.100.1", null],
    ["no header at all", undefined, null],
  ])("forwards the diner's address to the backend for %s", async (_label, inbound, expected) => {
    const fetchMock = backendReplies(Response.json(quote));

    await call(SCENE, cart(), inbound === undefined ? {} : { "X-Forwarded-For": inbound });

    const [, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(new Headers(init.headers).get("X-Forwarded-For")).toBe(expected);
  });

  it("refuses every body that names a price, a total or an unknown field", async () => {
    const fetchMock = backendReplies(Response.json(quote));
    const bodies = [
      cart({ grossCentavos: 1 }),
      cart({ merchantDiscountCentavos: 1 }),
      cart({ postPromotionSubtotalCentavos: 1 }),
      { items: [{ productId: PRODUCT, quantity: 1, unitPriceCentavos: 1 }] },
      { items: [{ productId: PRODUCT, quantity: 1 }], promotionId: PRODUCT },
      { items: [] },
      { items: [{ productId: "not-a-uuid", quantity: 1 }] },
      { items: [{ productId: PRODUCT, quantity: 0 }] },
      { items: [{ productId: PRODUCT, quantity: 100 }] },
      { items: [{ productId: PRODUCT, quantity: 1 }], promoCode: "x".repeat(65) },
    ];

    for (const body of bodies) {
      const response = await call(SCENE, body);
      expect(response.status, JSON.stringify(body)).toBe(400);
    }
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("refuses a body that is not JSON, is unreadable, or is too large", async () => {
    const fetchMock = backendReplies(Response.json(quote));

    const wrongType = await POST(
      new Request(`http://customer.test/api/quote/${SCENE}`, { method: "POST", body: "{}", headers: { "Content-Type": "text/plain" } }),
      { params: Promise.resolve({ scene: SCENE }) },
    );
    expect(wrongType.status).toBe(415);
    expect((await call(SCENE, "{not json")).status).toBe(400);
    expect((await call(SCENE, { items: [{ productId: PRODUCT, quantity: 1, note: "x".repeat(70_000) }] })).status).toBe(400);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("refuses a cross-site request", async () => {
    const fetchMock = backendReplies(Response.json(quote));

    const response = await call(SCENE, cart(), { "Sec-Fetch-Site": "cross-site" });

    expect(response.status).toBe(403);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("replaces every backend problem with this app's own fixed problem document", async () => {
    const cases: [number, number, string][] = [
      [400, 400, "invalid-request"],
      [404, 404, "scene-not-found"],
      [409, 409, "quote-conflict"],
      [429, 429, "too-many-requests"],
      [500, 502, "quote-unavailable"],
      [503, 502, "quote-unavailable"],
    ];

    for (const [backendStatus, expectedStatus, code] of cases) {
      backendReplies(problem(backendStatus, backendStatus === 429 ? { "Retry-After": "3" } : {}));
      const response = await call(SCENE, cart());
      const body = (await response.json()) as Record<string, unknown>;
      expect(response.status, String(backendStatus)).toBe(expectedStatus);
      expect(body.type).toBe(`urn:quickdish:problem:${code}`);
      expect(JSON.stringify(body)).not.toMatch(/Secret backend title|stack trace/);
    }
  });

  it("passes a paused restaurant's refusal on as its own 423 and prices nothing", async () => {
    backendReplies(pausedProblem("We're catching up on orders."));

    const response = await call(SCENE, cart());
    const body = (await response.json()) as Record<string, unknown>;

    expect(response.status).toBe(423);
    expect(response.headers.get("Content-Type")).toBe("application/problem+json");
    expect(body.type).toBe("urn:quickdish:problem:ordering-paused");
    expect(body.title).toBe("Ordering is paused.");
    expect(body.detail).toBe("We're catching up on orders.");
    expect(JSON.stringify(body)).not.toMatch(/grossCentavos|Secret backend title/);
  });

  it("shows the fixed sentence when the restaurant left no message, and ignores any other 423", async () => {
    backendReplies(pausedProblem(null));
    const withoutNote = (await (await call(SCENE, cart())).json()) as Record<string, unknown>;
    expect(withoutNote.detail).toBe("The restaurant has paused new orders. Please ask a staff member for help.");

    backendReplies(problem(423));
    const other = await call(SCENE, cart());
    expect(other.status).toBe(502);
    expect(String(((await other.json()) as Record<string, unknown>).type)).not.toContain("ordering-paused");
  });

  it("never returns an order token, an order id or a cookie", async () => {
    backendReplies(
      Response.json({ ...quote, orderAccessToken: "leaked-token", orderPublicId: "7c9e6679-7425-40de-944b-e07fc1f90ae7" }, { headers: { "Set-Cookie": "qd_order=leaked; Path=/" } }),
    );

    const response = await call(SCENE, cart());
    const body = await response.text();

    expect(response.status).toBe(200);
    expect(body).not.toMatch(/leaked-token|orderAccessToken|orderPublicId/);
    expect(response.headers.get("Set-Cookie")).toBeNull();
  });
});
