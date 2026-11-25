import { isValidElement } from "react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { OrderStatus } from "../../../features/order/OrderStatus";
import { ORDER_ID } from "../../../features/checkout/checkout.fixture";
import OrderPage from "./page";
import ReturnPage from "./return/page";

afterEach(() => {
  vi.unstubAllEnvs();
});

describe("order pages", () => {
  it("render the status page and the return page from the order id alone", async () => {
    const status = await OrderPage({ params: Promise.resolve({ orderId: ORDER_ID }) });
    const back = await ReturnPage({ params: Promise.resolve({ orderId: ORDER_ID.toUpperCase() }) });
    expect(isValidElement(status) && status.type === OrderStatus).toBe(true);
    expect(isValidElement(back) && back.type === OrderStatus).toBe(true);
    expect((status as { props: { variant: string; orderId: string } }).props).toMatchObject({ variant: "status", orderId: ORDER_ID });
    expect((back as { props: { variant: string; orderId: string } }).props).toMatchObject({ variant: "return", orderId: ORDER_ID });
  });

  it("ignore the redirect's query: the page takes no search parameters at all", () => {
    expect(OrderPage.length).toBe(1);
    expect(ReturnPage.length).toBe(1);
  });

  it("give not-found for an id that is not a UUID", async () => {
    await expect(OrderPage({ params: Promise.resolve({ orderId: "../x" }) })).rejects.toMatchObject({ digest: expect.stringContaining("404") });
    await expect(ReturnPage({ params: Promise.resolve({ orderId: "nope" }) })).rejects.toMatchObject({ digest: expect.stringContaining("404") });
  });

  it("hand the client only the approved-destination policy, which is production's unless local-e2e is configured", async () => {
    const production = await OrderPage({ params: Promise.resolve({ orderId: ORDER_ID }) });
    expect((production as { props: { policy: unknown } }).props.policy).toEqual({ fakeCheckoutBase: null });
    vi.stubEnv("QUICKDISH_PROFILE", "local-e2e");
    vi.stubEnv("QUICKDISH_PAYMENT_FAKE_CHECKOUT_BASE_URL", "http://localhost:3000/fake-checkout");
    const local = await OrderPage({ params: Promise.resolve({ orderId: ORDER_ID }) });
    expect((local as { props: { policy: unknown } }).props.policy).toEqual({ fakeCheckoutBase: "http://localhost:3000/fake-checkout" });
  });
});