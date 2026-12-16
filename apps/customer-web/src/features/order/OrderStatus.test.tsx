import { act, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { cartStorageKey, loadCart, saveCart } from "../cart/cart-storage";
import { buildCheckoutRequest, checkoutFingerprint } from "../checkout/checkout-request";
import { getClientRequestId, saveOrderRecord } from "../checkout/checkout-storage";
import { CHECKOUT_URL, MENU_VERSION, ORDER_ID, SCENE, bffProblem, bffStarted, cartItems, publicOrder, supersededDealOrder } from "../checkout/checkout.fixture";
import { OrderStatus } from "./OrderStatus";

const POLICY = { fakeCheckoutBase: null };
const ORDER_URL = `/api/orders/${ORDER_ID}`;
const CHECKOUT_PATH = `/api/checkout/${SCENE}`;
const PAYMENT_PATH = `/api/orders/${ORDER_ID}/payment`;

let visibility: DocumentVisibilityState = "visible";

function setVisibility(next: DocumentVisibilityState) {
  visibility = next;
  document.dispatchEvent(new Event("visibilitychange"));
}

type OrderReply = Response | Error | (() => Response | Error);

/** Routes the page's two same-origin calls: the order poll and the resume-payment checkout. */
function stubApi({ order, checkout, payment }: { order: OrderReply[] | OrderReply; checkout?: OrderReply; payment?: OrderReply }) {
  const orders = Array.isArray(order) ? [...order] : [order];
  const answer = (reply: OrderReply | undefined) => {
    const value = typeof reply === "function" ? reply() : reply;
    if (value instanceof Error) return Promise.reject(value);
    return Promise.resolve(value instanceof Response ? value.clone() : new Response("{}", { status: 500 }));
  };
  const fetchMock = vi.fn().mockImplementation((url: string) => {
    if (url === ORDER_URL) return answer(orders.length > 1 ? orders.shift() : orders[0]);
    if (url === CHECKOUT_PATH) return answer(checkout);
    if (url === PAYMENT_PATH) return answer(payment);
    return Promise.reject(new Error(`unexpected request ${url}`));
  });
  vi.stubGlobal("fetch", fetchMock);
  return fetchMock;
}

const orderCalls = (fetchMock: ReturnType<typeof vi.fn>) => fetchMock.mock.calls.filter(([url]) => url === ORDER_URL);
const ok = (status: string, extra: Record<string, unknown> = {}) => Response.json(publicOrder(status, extra));

/** The order the diner placed from this browser tab: cart still saved, request id and order record stored. */
function placeOrderHere() {
  const storage = window.sessionStorage;
  saveCart(storage, SCENE, MENU_VERSION, cartItems());
  const clientRequestId = getClientRequestId(storage, SCENE, checkoutFingerprint(cartItems()));
  const request = buildCheckoutRequest(cartItems(), clientRequestId);
  saveOrderRecord(storage, ORDER_ID, { scene: SCENE, menuVersion: MENU_VERSION, request });
  return request;
}

function renderOrder(variant: "status" | "return" = "status") {
  const navigate = vi.fn();
  const view = render(<OrderStatus orderId={ORDER_ID} variant={variant} policy={POLICY} navigate={navigate} />);
  return { navigate, ...view };
}

async function flush(ms = 0) {
  await act(async () => {
    await vi.advanceTimersByTimeAsync(ms);
  });
}

beforeEach(() => {
  vi.useFakeTimers();
  visibility = "visible";
  Object.defineProperty(document, "visibilityState", { configurable: true, get: () => visibility });
});

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
  window.history.replaceState(null, "", "/");
});

describe("loading and first-load failures", () => {
  it("shows a busy status while the first answer is on its way", () => {
    stubApi({ order: new Promise<Response>(() => undefined) as never });
    renderOrder();
    const loading = screen.getByRole("status");
    expect(loading).toHaveAttribute("aria-busy", "true");
    expect(loading).toHaveTextContent(/checking your order/i);
  });

  it("says the order cannot be opened on this device for a 404, and stops asking", async () => {
    const fetchMock = stubApi({ order: bffProblem(404, "order-not-found") });
    renderOrder();
    await flush();
    expect(screen.getByRole("heading", { name: /can.t open this order/i })).toBeInTheDocument();
    expect(screen.getByText(/same browser/i)).toBeInTheDocument();
    await flush(60_000);
    expect(orderCalls(fetchMock)).toHaveLength(1);
    expect(vi.getTimerCount()).toBe(0);
  });

  it("offers Try again when the first check fails, then shows the order", async () => {
    const fetchMock = stubApi({ order: [bffProblem(502, "order-unavailable"), ok("NEW")] });
    renderOrder();
    await flush();
    expect(screen.getByRole("alert")).toHaveTextContent(/can.t check your order/i);
    expect(screen.queryByText(/502|urn:quickdish/)).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: /try again/i }));
    await flush();
    expect(screen.getByRole("heading", { name: "Order received" })).toBeInTheDocument();
    expect(screen.getByText("Mang Tomas Grill · Table 12 · Chair 03")).toBeInTheDocument();
    expect(orderCalls(fetchMock).length).toBeGreaterThanOrEqual(2);
  });

  it("keeps showing the last status and says so when a later refresh fails", async () => {
    stubApi({ order: [ok("PREPARING"), new TypeError("Failed to fetch"), ok("READY")] });
    renderOrder();
    await flush();
    expect(screen.getByRole("heading", { name: "Being prepared" })).toBeInTheDocument();
    await flush(5000);
    expect(screen.getByRole("heading", { name: "Being prepared" })).toBeInTheDocument();
    expect(screen.getByText(/couldn.t refresh/i)).toBeInTheDocument();
    await flush(5000);
    expect(screen.getByRole("heading", { name: "Being prepared" })).toBeInTheDocument();
    expect(screen.queryByText(/couldn.t refresh/i)).toBeNull();
  });
});

describe("payment pending: the page never decides from the redirect", () => {
  it("shows Payment pending on the return page even when the URL claims success", async () => {
    window.history.replaceState(null, "", `/order/${ORDER_ID}/return?outcome=success&status=paid&payment_intent_status=succeeded`);
    placeOrderHere();
    stubApi({ order: ok("AWAITING_PAYMENT") });
    renderOrder("return");
    await flush();
    expect(screen.getByRole("heading", { name: "Payment pending" })).toBeInTheDocument();
    expect(document.body).not.toHaveTextContent(/successful|payment received|payment confirmed|thank you|\bpaid\b/i);
    expect(loadCart(window.sessionStorage, SCENE, MENU_VERSION)).toEqual({ items: cartItems(), bundles: [] });
  });

  it("explains on the return page that only a confirmation counts", async () => {
    stubApi({ order: ok("AWAITING_PAYMENT") });
    renderOrder("return");
    await flush();
    expect(screen.getByText(/back from the payment page/i)).toBeInTheDocument();
  });

  it("keeps the cart while the payment is pending", async () => {
    placeOrderHere();
    stubApi({ order: ok("AWAITING_PAYMENT") });
    renderOrder();
    await flush(30_000);
    expect(loadCart(window.sessionStorage, SCENE, MENU_VERSION)).toEqual({ items: cartItems(), bundles: [] });
  });

  it("updates to Order received only when the status API says so, and then clears the cart", async () => {
    placeOrderHere();
    stubApi({ order: [ok("AWAITING_PAYMENT"), ok("AWAITING_PAYMENT"), ok("NEW", { timeline: [{ status: "AWAITING_PAYMENT", at: "2026-11-24T04:15:00Z" }, { status: "NEW", at: "2026-11-24T04:16:10Z" }] })] });
    renderOrder("return");
    await flush();
    expect(screen.getByRole("heading", { name: "Payment pending" })).toBeInTheDocument();
    await flush(5000);
    expect(window.sessionStorage.getItem(cartStorageKey(SCENE, MENU_VERSION))).not.toBeNull();
    await flush(5000);
    expect(screen.getByRole("heading", { name: "Order received" })).toBeInTheDocument();
    expect(window.sessionStorage.getItem(cartStorageKey(SCENE, MENU_VERSION))).toBeNull();
    expect(window.sessionStorage.getItem(`quickdish.checkout.${SCENE}`)).toBeNull();
  });

  it("announces the change in a polite live region", async () => {
    stubApi({ order: [ok("AWAITING_PAYMENT"), ok("NEW")] });
    renderOrder();
    await flush();
    const live = document.querySelector("[aria-live]");
    expect(live).toHaveAttribute("aria-live", "polite");
    expect(live).toHaveAttribute("role", "status");
    expect(live).toHaveTextContent("Payment pending");
    await flush(5000);
    expect(live).toHaveTextContent("Order received");
  });
});

describe("Resume payment", () => {
  it("offers it for a pending order, reuses the stored request and goes to the same checkout", async () => {
    const request = placeOrderHere();
    const fetchMock = stubApi({ order: ok("AWAITING_PAYMENT"), checkout: bffStarted() });
    const { navigate } = renderOrder("return");
    await flush();
    fireEvent.click(screen.getByRole("button", { name: /resume payment/i }));
    await flush();
    const checkoutCalls = fetchMock.mock.calls.filter(([url]) => url === CHECKOUT_PATH);
    expect(checkoutCalls).toHaveLength(1);
    const [, init] = checkoutCalls[0] as [string, RequestInit];
    expect(JSON.parse(String(init.body))).toEqual(request);
    expect((JSON.parse(String(init.body)) as { clientRequestId: string }).clientRequestId).toBe(request.clientRequestId);
    expect(navigate).toHaveBeenCalledOnce();
    expect(navigate).toHaveBeenCalledWith(CHECKOUT_URL);
    expect(loadCart(window.sessionStorage, SCENE, MENU_VERSION)).toEqual({ items: cartItems(), bundles: [] });
  });

  it("sends one request for repeated taps", async () => {
    placeOrderHere();
    const fetchMock = stubApi({ order: ok("AWAITING_PAYMENT"), checkout: bffStarted() });
    renderOrder();
    await flush();
    const button = screen.getByRole("button", { name: /resume payment/i });
    fireEvent.click(button);
    fireEvent.click(button);
    await flush();
    expect(fetchMock.mock.calls.filter(([url]) => url === CHECKOUT_PATH)).toHaveLength(1);
  });

  it("does not redirect to a checkout URL that is not approved", async () => {
    placeOrderHere();
    stubApi({ order: ok("AWAITING_PAYMENT"), checkout: bffStarted({ checkoutUrl: "https://evil.example/pay" }) });
    const { navigate } = renderOrder();
    await flush();
    fireEvent.click(screen.getByRole("button", { name: /resume payment/i }));
    await flush();
    expect(navigate).not.toHaveBeenCalled();
    expect(screen.getByRole("alert")).toHaveTextContent(/couldn.t open the payment page/i);
  });

  it("explains a conflict and refreshes the status instead of creating anything", async () => {
    placeOrderHere();
    const fetchMock = stubApi({ order: [ok("AWAITING_PAYMENT"), ok("AWAITING_PAYMENT"), ok("NEW")], checkout: bffProblem(409, "checkout-conflict") });
    const { navigate } = renderOrder();
    await flush();
    const before = orderCalls(fetchMock).length;
    fireEvent.click(screen.getByRole("button", { name: /resume payment/i }));
    await flush();
    expect(navigate).not.toHaveBeenCalled();
    expect(orderCalls(fetchMock).length).toBeGreaterThan(before);
  });

  it("does not offer it when this browser did not place the order", async () => {
    stubApi({ order: ok("AWAITING_PAYMENT") });
    renderOrder();
    await flush();
    expect(screen.queryByRole("button", { name: /resume payment/i })).toBeNull();
    expect(screen.getByText(/browser you ordered with|ask your server/i)).toBeInTheDocument();
  });

  it("is not offered once the order is paid", async () => {
    placeOrderHere();
    stubApi({ order: ok("NEW") });
    renderOrder();
    await flush();
    expect(screen.queryByRole("button", { name: /resume payment/i })).toBeNull();
  });
});

describe("status copy and cart rules", () => {
  it.each([
    ["NEW", "Order received", /kitchen/i],
    ["ACCEPTED", "Being prepared", /prepar/i],
    ["PREPARING", "Being prepared", /prepar/i],
    ["READY", "Being prepared", /prepar/i],
    ["COMPLETED", "Order completed", /kitchen has completed.*enjoy/i],
  ])("%s: shows %s and clears the cart that was paid for", async (status, heading, body) => {
    placeOrderHere();
    stubApi({ order: ok(status) });
    renderOrder();
    await flush();
    expect(screen.getByRole("heading", { name: heading })).toBeInTheDocument();
    expect(screen.getByRole("status")).toHaveTextContent(body);
    expect(document.body).not.toHaveTextContent(new RegExp(`\\b${status}\\b`));
    expect(window.sessionStorage.getItem(cartStorageKey(SCENE, MENU_VERSION))).toBeNull();
  });

  it("does not wipe a cart the diner changed after ordering", async () => {
    placeOrderHere();
    const changed = cartItems().map((line, i) => (i === 0 ? { ...line, quantity: 6 } : line));
    saveCart(window.sessionStorage, SCENE, MENU_VERSION, changed);
    stubApi({ order: ok("NEW") });
    renderOrder();
    await flush();
    expect(loadCart(window.sessionStorage, SCENE, MENU_VERSION)).toEqual({ items: changed, bundles: [] });
  });

  it("PAYMENT_FAILED: names the next step, keeps the cart and frees the request id for a new order", async () => {
    const request = placeOrderHere();
    stubApi({ order: ok("PAYMENT_FAILED") });
    renderOrder();
    await flush();
    expect(screen.getByRole("heading", { name: /payment didn.t go through/i })).toBeInTheDocument();
    expect(screen.getByText(/nothing was sent to the kitchen/i)).toBeInTheDocument();
    expect(screen.getByRole("link", { name: /back to your order/i })).toHaveAttribute("href", `/t/${SCENE}/checkout`);
    expect(screen.queryByRole("button", { name: /resume payment/i })).toBeNull();
    expect(loadCart(window.sessionStorage, SCENE, MENU_VERSION)).toEqual({ items: cartItems(), bundles: [] });
    expect(window.sessionStorage.getItem(`quickdish.checkout.${SCENE}`)).toBeNull();
    expect(request.clientRequestId).toMatch(/^[0-9a-f-]{36}$/);
    expect(document.body).not.toHaveTextContent(/PAYMENT_FAILED/);
  });

  it("COMPLETED offers a new order at the same table", async () => {
    placeOrderHere();
    stubApi({ order: ok("COMPLETED") });
    renderOrder();
    await flush();
    expect(screen.getByRole("link", { name: /order again/i })).toHaveAttribute("href", `/t/${SCENE}`);
  });

  it("shows the restaurant, table, order number, items with options and notes, and the total", async () => {
    stubApi({ order: ok("ACCEPTED") });
    renderOrder();
    await flush();
    expect(screen.getByText(/Mang Tomas Grill/)).toBeInTheDocument();
    expect(screen.getByText(/Table 12/)).toBeInTheDocument();
    expect(screen.getByText(/20261124-0007/)).toBeInTheDocument();
    expect(screen.getByText("Pork sisig")).toBeInTheDocument();
    expect(screen.getByText(/Large/)).toBeInTheDocument();
    expect(screen.getByText(/No onions/)).toBeInTheDocument();
    expect(screen.getAllByText("₱400.00").length).toBeGreaterThan(0);
  });
});

describe("statutory discount status", () => {
  const calculation = {
    version: "QUICKDISH_CALCULATION_2.0",
    grossCentavos: 56000,
    merchantDiscountCentavos: 0,
    postPromotionGrossCentavos: 56000,
    eligibleBaseCentavos: 50000,
    vatExemptCentavos: 6000,
    statutoryDiscountCentavos: 10000,
    payableCentavos: 40000,
    serviceChargeRateBasisPoints: 0,
    serviceChargeCentavos: 0,
    amountDueCentavos: 40000,
    provisional: true,
    selection: null,
  };

  it("shows a pending masked claim and labels the calculation as an estimate", async () => {
    stubApi({ order: ok("AWAITING_PAYMENT", {
      statutoryClaim: { type: "PWD", status: "PENDING", maskedIdReference: "••••5678", rejectionReason: null },
      calculation,
    }) });
    renderOrder();
    await flush();

    expect(screen.getByRole("heading", { name: /PWD discount verification pending/i })).toBeInTheDocument();
    expect(screen.getByText(/••••5678/)).toBeInTheDocument();
    const breakdown = screen.getByRole("region", { name: /estimated price calculation/i });
    expect(within(breakdown).getByText("VAT exemption")).toBeInTheDocument();
    expect(within(breakdown).getByText("PWD discount")).toBeInTheDocument();
    expect(within(breakdown).getByText("Amount due")).toBeInTheDocument();
    expect(document.body).not.toHaveTextContent(/PWD-12345678|Juan Dela Cruz/);
  });

  it("shows a verified claim and separate final VAT and discount rows", async () => {
    stubApi({ order: ok("AWAITING_PAYMENT", {
      statutoryClaim: { type: "SENIOR_CITIZEN", status: "VERIFIED", maskedIdReference: "••••1234", rejectionReason: null },
      calculation: { ...calculation, provisional: false },
    }) });
    renderOrder();
    await flush();

    expect(screen.getByRole("heading", { name: /Senior Citizen discount verified/i })).toBeInTheDocument();
    const breakdown = screen.getByRole("region", { name: /final price calculation/i });
    expect(within(breakdown).getByText("VAT exemption")).toBeInTheDocument();
    expect(within(breakdown).getByText("Senior Citizen discount")).toBeInTheDocument();
    expect(within(breakdown).getAllByText("₱100.00").length).toBeGreaterThan(0);
  });

  it("does not start payment automatically while a claim is pending", async () => {
    placeOrderHere();
    const fetchMock = stubApi({ order: ok("AWAITING_PAYMENT", {
      statutoryClaim: { type: "PWD", status: "PENDING", maskedIdReference: "••••5678", rejectionReason: null }, calculation,
    }), payment: bffStarted() });
    const { navigate } = renderOrder();
    await flush();
    expect(screen.queryByRole("button", { name: /continue to payment/i })).toBeNull();
    expect(fetchMock.mock.calls.filter(([url]) => url === PAYMENT_PATH)).toHaveLength(0);
    expect(navigate).not.toHaveBeenCalled();
  });

  it("requires an explicit payment click after verification and uses the existing-order endpoint", async () => {
    placeOrderHere();
    const fetchMock = stubApi({ order: ok("AWAITING_PAYMENT", {
      statutoryClaim: { type: "SENIOR_CITIZEN", status: "VERIFIED", maskedIdReference: "••••1234", rejectionReason: null },
      calculation: { ...calculation, provisional: false },
    }), payment: bffStarted() });
    const { navigate } = renderOrder();
    await flush();
    expect(fetchMock.mock.calls.filter(([url]) => url === PAYMENT_PATH)).toHaveLength(0);
    fireEvent.click(screen.getByRole("button", { name: /continue to payment/i }));
    await flush();
    expect(fetchMock.mock.calls.filter(([url]) => url === PAYMENT_PATH)).toHaveLength(1);
    expect(fetchMock.mock.calls.filter(([url]) => url === CHECKOUT_PATH)).toHaveLength(0);
    expect(navigate).toHaveBeenCalledWith(CHECKOUT_URL);
  });

  it("explains a rejected claim and shows the stored regular total", async () => {
    stubApi({ order: ok("AWAITING_PAYMENT", {
      statutoryClaim: { type: "PWD", status: "REJECTED", maskedIdReference: "••••5678", rejectionReason: "ID could not be verified" },
      calculation: { ...calculation, grossCentavos: 56000, eligibleBaseCentavos: 0, vatExemptCentavos: 0, statutoryDiscountCentavos: 0, payableCentavos: 56000, provisional: false },
      totalCentavos: 56000,
    }) });
    renderOrder();
    await flush();

    expect(screen.getByRole("heading", { name: /PWD discount not applied/i })).toBeInTheDocument();
    expect(screen.getByText("ID could not be verified")).toBeInTheDocument();
    expect(screen.getByRole("region", { name: /final price calculation/i })).toHaveTextContent("₱560.00");
  });
});

describe("a deal the statutory benefit superseded", () => {
  it("still lists the deal, marks it not applied and leaves it out of the merchant savings", async () => {
    stubApi({ order: ok("NEW", supersededDealOrder()) });
    const { container } = renderOrder();
    await flush();

    const deals = container.querySelector(".cm-order__breakdown");
    expect(deals).not.toBeNull();
    expect(within(deals as HTMLElement).getByText("Merienda 10")).toBeInTheDocument();
    expect(within(deals as HTMLElement).getByText(/not applied/i)).toBeInTheDocument();
    expect(deals?.querySelector("s")).toHaveTextContent("₱100.00");
    const savings = within(deals as HTMLElement).getByText("Merchant savings").closest("div");
    expect(savings).toHaveTextContent("₱0.00");
    expect(within(deals as HTMLElement).getByText("Menu subtotal").closest("div")).toHaveTextContent("₱1,000.00");
    expect(screen.queryByText("Total")).toBeNull();
  });

  it("explains the choice in the claim card, where the amounts that were charged live", async () => {
    stubApi({ order: ok("NEW", supersededDealOrder()) });
    renderOrder();
    await flush();

    const breakdown = screen.getByRole("region", { name: /final price calculation/i });
    expect(within(breakdown).getByText("Deal not applied").closest("div")).toHaveTextContent("₱100.00");
    expect(breakdown.querySelector(".cm-calculation__why"))
      .toHaveTextContent(/The Senior Citizen benefit gave you more than today’s deal/);
    expect(within(breakdown).queryByText("Merchant savings")).toBeNull();
  });
});

describe("timeline", () => {
  it("marks the simplified finished, current, and upcoming steps", async () => {
    stubApi({
      order: ok("PREPARING", {
        timeline: [
          { status: "AWAITING_PAYMENT", at: "2026-11-24T04:15:00Z" },
          { status: "NEW", at: "2026-11-24T04:16:00Z" },
          { status: "PREPARING", at: "2026-11-24T04:18:00Z" },
        ],
      }),
    });
    renderOrder();
    await flush();
    const list = screen.getByRole("list", { name: /order progress/i });
    const steps = within(list).getAllByRole("listitem");
    expect(steps.map((step) => step.textContent)).toEqual([
      expect.stringMatching(/payment.*done/i),
      expect.stringMatching(/sent to the kitchen.*done.*12:16/i),
      expect.stringMatching(/being prepared.*current.*12:18/i),
      expect.stringMatching(/completed.*to come/i),
    ]);
    expect(steps[2]).toHaveAttribute("aria-current", "step");
    expect(steps.filter((step) => step.hasAttribute("aria-current"))).toHaveLength(1);
  });

  it.each(["ACCEPTED", "READY"])("maps legacy %s orders to the Being prepared step", async (status) => {
    stubApi({
      order: ok(status, {
        timeline: [
          { status: "AWAITING_PAYMENT", at: "2026-11-24T04:15:00Z" },
          { status: "NEW", at: "2026-11-24T04:16:00Z" },
          { status, at: "2026-11-24T04:17:00Z" },
        ],
      }),
    });
    renderOrder();
    await flush();

    const steps = within(screen.getByRole("list", { name: /order progress/i })).getAllByRole("listitem");
    expect(steps).toHaveLength(4);
    expect(steps[2]).toHaveTextContent(/being prepared.*current.*12:17/i);
    expect(steps[2]).toHaveAttribute("aria-current", "step");
    expect(steps.map((step) => step.textContent).join(" ")).not.toMatch(/order accepted|ready/i);
  });

  it("marks the payment step as failed and nothing after it", async () => {
    stubApi({ order: ok("PAYMENT_FAILED") });
    renderOrder();
    await flush();
    const steps = within(screen.getByRole("list", { name: /order progress/i })).getAllByRole("listitem");
    expect(steps[0]).toHaveTextContent(/payment.*didn.t go through/i);
    expect(steps[0]).toHaveAttribute("aria-current", "step");
    expect(steps.slice(1).every((step) => /to come/i.test(step.textContent ?? ""))).toBe(true);
  });
});

describe("polling", () => {
  it("checks every 5 seconds, then every 15 seconds after 2 minutes", async () => {
    const fetchMock = stubApi({ order: ok("AWAITING_PAYMENT") });
    renderOrder();
    await flush();
    expect(orderCalls(fetchMock)).toHaveLength(1);
    await flush(4999);
    expect(orderCalls(fetchMock)).toHaveLength(1);
    await flush(1);
    expect(orderCalls(fetchMock)).toHaveLength(2);
    await flush(115_000);
    expect(orderCalls(fetchMock)).toHaveLength(25);
    await flush(14_999);
    expect(orderCalls(fetchMock)).toHaveLength(25);
    await flush(1);
    expect(orderCalls(fetchMock)).toHaveLength(26);
    await flush(15_000);
    expect(orderCalls(fetchMock)).toHaveLength(27);
  });

  it("sends no cache hints and no credentials beyond the same-origin cookie", async () => {
    const fetchMock = stubApi({ order: ok("NEW") });
    renderOrder();
    await flush();
    const [url, init] = orderCalls(fetchMock)[0] as [string, RequestInit];
    expect(url).toBe(ORDER_URL);
    expect(init.cache).toBe("no-store");
    expect(init.credentials).toBe("same-origin");
    expect(new Headers(init.headers).get("X-Order-Token")).toBeNull();
  });

  it.each(["COMPLETED", "PAYMENT_FAILED"])("stops at %s and leaves no timer behind", async (status) => {
    const fetchMock = stubApi({ order: ok(status) });
    renderOrder();
    await flush();
    await flush(300_000);
    expect(orderCalls(fetchMock)).toHaveLength(1);
    expect(vi.getTimerCount()).toBe(0);
  });

  it("keeps polling through every paid, non-final status", async () => {
    const fetchMock = stubApi({ order: ok("READY") });
    renderOrder();
    await flush();
    await flush(10_000);
    expect(orderCalls(fetchMock)).toHaveLength(3);
  });

  it("does not poll while the page is hidden and refetches at once when it is shown again", async () => {
    const fetchMock = stubApi({ order: ok("AWAITING_PAYMENT") });
    renderOrder();
    await flush();
    act(() => setVisibility("hidden"));
    await flush(120_000);
    expect(orderCalls(fetchMock)).toHaveLength(1);
    expect(vi.getTimerCount()).toBe(0);
    act(() => setVisibility("visible"));
    await flush();
    expect(orderCalls(fetchMock)).toHaveLength(2);
    await flush(5000);
    expect(orderCalls(fetchMock)).toHaveLength(3);
  });

  it("ignores a visibility change while a check is already running", async () => {
    let finish!: (response: Response) => void;
    const slow = new Promise<Response>((done) => (finish = done));
    const fetchMock = vi.fn().mockReturnValue(slow);
    vi.stubGlobal("fetch", fetchMock);
    renderOrder();
    act(() => setVisibility("hidden"));
    act(() => setVisibility("visible"));
    expect(fetchMock).toHaveBeenCalledTimes(1);
    await act(async () => finish(ok("NEW")));
    expect(screen.getByRole("heading", { name: "Order received" })).toBeInTheDocument();
  });

  it("clears its timer, its listener and any request in flight when the page goes away", async () => {
    const signals: AbortSignal[] = [];
    const fetchMock = vi.fn().mockImplementation((_url: string, init: RequestInit) => {
      signals.push(init.signal as AbortSignal);
      return new Promise<Response>(() => undefined);
    });
    vi.stubGlobal("fetch", fetchMock);
    const { unmount } = renderOrder();
    expect(signals[0]?.aborted).toBe(false);
    unmount();
    expect(signals[0]?.aborted).toBe(true);
    expect(vi.getTimerCount()).toBe(0);
    act(() => setVisibility("hidden"));
    act(() => setVisibility("visible"));
    await flush(60_000);
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it("leaves no timer after unmounting between polls", async () => {
    const fetchMock = stubApi({ order: ok("PREPARING") });
    const { unmount } = renderOrder();
    await flush();
    expect(vi.getTimerCount()).toBe(1);
    unmount();
    expect(vi.getTimerCount()).toBe(0);
    await flush(60_000);
    expect(orderCalls(fetchMock)).toHaveLength(1);
  });
});

describe("what the diner is getting back", () => {
  const refund = (extra: Record<string, unknown> = {}) => ({
    state: "PARTIALLY_REFUNDED",
    refundedCentavos: 14286,
    refundPendingCentavos: 0,
    currency: "PHP",
    cancelledAt: null,
    reason: null,
    claimLink: null,
    ...extra,
  });

  it("shows no refund card at all on an order with no refunds", async () => {
    stubApi({ order: ok("NEW") });
    renderOrder();
    await flush();

    expect(screen.queryByText(/Refunded/)).not.toBeInTheDocument();
    expect(screen.queryByText(/Partly refunded/)).not.toBeInTheDocument();
  });

  it("says how much was partly refunded, of how much", async () => {
    stubApi({ order: ok("NEW", { refund: refund() }) });
    renderOrder();
    await flush();

    const card = screen.getByRole("region", { name: /Partly refunded/ });
    expect(card).toHaveTextContent("₱142.86");
    expect(card).toHaveTextContent("₱400.00");
  });

  it("says the whole order was refunded", async () => {
    stubApi({ order: ok("CANCELLED", { refund: refund({ state: "FULLY_REFUNDED", refundedCentavos: 40000 }) }) });
    renderOrder();
    await flush();

    expect(screen.getByRole("region", { name: /Refunded/ })).toHaveTextContent("₱400.00");
  });

  it("says a refund is on its way and how it is coming back", async () => {
    stubApi({ order: ok("CANCELLED", { refund: refund({ state: "PENDING", refundedCentavos: 0, refundPendingCentavos: 40000 }) }) });
    renderOrder();
    await flush();

    const card = screen.getByRole("region", { name: "Refund on its way" });
    expect(card).toHaveTextContent("We’re returning ₱400.00 to the way you paid.");
    expect(card).toHaveTextContent("Banks and e-wallets can take a few days.");
  });

  it("leads with the claim link when the diner has to collect the money themselves", async () => {
    const claimLink = "https://transfer.paymongo.test/claim/abc";
    stubApi({ order: ok("CANCELLED", { refund: refund({ state: "PENDING", refundedCentavos: 0, refundPendingCentavos: 40000, claimLink }) }) });
    renderOrder();
    await flush();

    const link = screen.getByRole("link", { name: /Claim your .* refund/ });
    expect(link).toHaveAttribute("href", claimLink);
    expect(link).toHaveAttribute("rel", expect.stringContaining("noreferrer"));
    expect(link).toHaveTextContent("₱400.00");
    expect(screen.getByText("Open this link and fill in where to send the money. The link works for 3 days."))
      .toBeInTheDocument();
    // The link replaces the "we're returning it" sentence rather than sitting beside it.
    expect(screen.queryByText(/We’re returning/)).not.toBeInTheDocument();
  });

  it("shows the restaurant's public reason and never a staff note", async () => {
    stubApi({ order: ok("CANCELLED", { refund: refund({ state: "FULLY_REFUNDED", refundedCentavos: 40000, reason: "An item wasn't available." }) }) });
    renderOrder();
    await flush();

    expect(screen.getByText("An item wasn't available.")).toBeInTheDocument();
    expect(document.body.textContent).not.toMatch(/ITEM_UNAVAILABLE|staff note/i);
  });

  it("tells a cancelled order's diner what happened and how to order again", async () => {
    stubApi({ order: ok("CANCELLED", { refund: refund({ state: "FULLY_REFUNDED", refundedCentavos: 40000 }), timeline: [{ status: "NEW", at: "2026-11-24T04:20:00Z" }, { status: "CANCELLED", at: "2026-11-24T05:00:00Z" }] }) });
    renderOrder();
    await flush();

    expect(screen.getByRole("heading", { name: "Order cancelled" })).toBeInTheDocument();
    expect(screen.getByText("The restaurant cancelled this order. Nothing more will be prepared.")).toBeInTheDocument();
    expect(screen.getByText("Scan the QR code on your table to order again.")).toBeInTheDocument();
  });

  it("offers a cancelled order's own diner the way back to the menu", async () => {
    placeOrderHere();
    stubApi({ order: ok("CANCELLED", { refund: refund({ state: "FULLY_REFUNDED", refundedCentavos: 40000 }) }) });
    renderOrder();
    await flush();

    expect(screen.getByRole("link", { name: "Order again" })).toHaveAttribute("href", `/t/${SCENE}`);
  });

  it("names a line's cancelled units on the diner's own copy of the order", async () => {
    const cancelledLine = ok("CANCELLED", {
      refund: refund({ state: "FULLY_REFUNDED", refundedCentavos: 40000 }),
      items: publicOrder("CANCELLED").items.map((item, index) => index === 0 ? { ...item, cancelledQuantity: 1 } : item),
    });
    stubApi({ order: cancelledLine });
    renderOrder();
    await flush();

    expect(screen.getByText("1 cancelled")).toBeInTheDocument();
  });

  it("stops polling once the order is cancelled", async () => {
    const fetchMock = stubApi({ order: ok("CANCELLED", { refund: refund({ state: "FULLY_REFUNDED", refundedCentavos: 40000 }) }) });
    renderOrder();
    await flush();
    const before = orderCalls(fetchMock).length;

    await flush(60_000);

    expect(orderCalls(fetchMock).length).toBe(before);
  });
});

describe("the receipt", () => {
  it("offers the receipt only once the order says one can be read", async () => {
    stubApi({ order: ok("COMPLETED", { receiptAvailable: true }) });
    renderOrder();
    await flush();
    expect(screen.getByTestId("order-receipt-link")).toHaveAttribute("href", `/order/${ORDER_ID}/receipt`);
    expect(screen.getByRole("link", { name: "View receipt" })).toBeInTheDocument();
  });
  it("offers none while the payment is not confirmed", async () => {
    stubApi({ order: ok("NEW") });
    renderOrder();
    await flush();
    expect(screen.queryByTestId("order-receipt-link")).not.toBeInTheDocument();
  });
});