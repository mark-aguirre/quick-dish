/** @vitest-environment node */
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { CHECKOUT_URL, ORDER_ID, ORDER_TOKEN, checkoutStart } from "../../../../../features/checkout/checkout.fixture";
import { POST } from "./route";

function call(orderId = ORDER_ID, cookie = `qd_order_${ORDER_ID}=${ORDER_TOKEN}`) {
  return POST(new Request(`http://customer.test/api/orders/${orderId}/payment`, {
    method: "POST",
    headers: cookie ? { Cookie: cookie } : {},
  }), { params: Promise.resolve({ orderId }) });
}

beforeEach(() => vi.stubEnv("QUICKDISH_API_BASE_URL", "http://api.test"));
afterEach(() => { vi.unstubAllGlobals(); vi.unstubAllEnvs(); });

describe("POST /api/orders/[orderId]/payment", () => {
  it("uses only the HttpOnly cookie token and returns a safe approved checkout URL", async () => {
    const started = checkoutStart({ calculation: { serviceChargeRateBasisPoints: 1000, serviceChargeCentavos: 4000, amountDueCentavos: 44000 } });
    const fetchMock = vi.fn().mockResolvedValue(Response.json(started, { status: 200 }));
    vi.stubGlobal("fetch", fetchMock);
    const response = await call();
    expect(response.status).toBe(200);
    const body = await response.json();
    expect(body).toMatchObject({ state: "READY_FOR_PAYMENT", orderId: ORDER_ID, checkoutUrl: CHECKOUT_URL });
    // Resuming a payment shares the calculation schema with the checkout route, so it must arrive whole too.
    expect((body as { calculation: unknown }).calculation).toEqual(started.calculation);
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe(`http://api.test/api/public/v1/orders/${ORDER_ID}/payment`);
    expect(new Headers(init.headers).get("X-Order-Token")).toBe(ORDER_TOKEN);
    expect(JSON.stringify(body)).not.toContain(ORDER_TOKEN);
  });

  it.each([
    ["one literal", "203.0.113.7", "203.0.113.7"],
    ["a proxy chain", "203.0.113.7, 198.51.100.1", null],
    ["no header at all", undefined, null],
  ])("forwards the diner's address to the backend for %s", async (_label, inbound, expected) => {
    const fetchMock = vi.fn().mockResolvedValue(Response.json(checkoutStart(), { status: 200 }));
    vi.stubGlobal("fetch", fetchMock);
    const headers: Record<string, string> = { Cookie: `qd_order_${ORDER_ID}=${ORDER_TOKEN}` };
    if (inbound !== undefined) headers["X-Forwarded-For"] = inbound;

    await POST(new Request(`http://customer.test/api/orders/${ORDER_ID}/payment`, { method: "POST", headers }), {
      params: Promise.resolve({ orderId: ORDER_ID }),
    });

    const [, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(new Headers(init.headers).get("X-Forwarded-For")).toBe(expected);
  });

  it("returns a non-disclosing 404 without a valid order cookie", async () => {
    const fetchMock = vi.fn();
    vi.stubGlobal("fetch", fetchMock);
    expect((await call(ORDER_ID, "")).status).toBe(404);
    expect((await call("not-a-uuid", "")).status).toBe(404);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("rejects an unsafe backend checkout URL and never exposes the token", async () => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(Response.json(checkoutStart({ checkoutUrl: "https://evil.example/pay" }), { status: 200 })));
    const response = await call();
    expect(response.status).toBe(502);
    expect(await response.text()).not.toContain(ORDER_TOKEN);
  });

  it("passes a paused restaurant's refusal on as its own 423, with the restaurant's message", async () => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(new Response(JSON.stringify({
      type: "urn:quickdish:problem:ordering-paused", title: "Locked", status: 423,
      detail: "We're catching up on orders.", requestId: "backend-id",
    }), { status: 423, headers: { "Content-Type": "application/problem+json" } })));

    const response = await call();
    const body = (await response.json()) as Record<string, unknown>;

    expect(response.status).toBe(423);
    expect(body.type).toBe("urn:quickdish:problem:ordering-paused");
    expect(body.detail).toBe("We're catching up on orders.");
    expect(JSON.stringify(body)).not.toContain(ORDER_TOKEN);
  });

  it("answers an order that already has a session the usual way, even while ordering is paused", async () => {
    // The API refuses this route only when there is no session to hand back, so a diner who is already
    // paying is never stranded: the BFF has nothing special to do.
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(Response.json(checkoutStart(), { status: 200 })));

    const response = await call();

    expect(response.status).toBe(200);
    expect(await response.json()).toMatchObject({ checkoutUrl: CHECKOUT_URL });
  });

  it("maps pending and closed-order conflicts without backend text", async () => {
    vi.stubGlobal("fetch", vi.fn().mockResolvedValue(new Response(JSON.stringify({ title: "Secret", status: 409 }), { status: 409 })));
    const response = await call();
    expect(response.status).toBe(409);
    expect(await response.text()).not.toContain("Secret");
  });
});
