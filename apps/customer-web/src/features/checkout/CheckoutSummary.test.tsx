import { StrictMode } from "react";
import { act, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { CartProvider } from "../cart/CartProvider";
import { cartStorageKey, loadCart, saveCart } from "../cart/cart-storage";
import type { OrderingNotice } from "../menu/menu-model";
import { privacyNotice } from "../menu/menu.fixture";
import { CheckoutSummary } from "./CheckoutSummary";
import { orderRecordKey, parseOrderRecord } from "./checkout-storage";
import { CHECKOUT_URL, LOCAL_TOTAL, MENU_VERSION, ORDER_ID, SCENE, SISIG_IMAGE_URL, bffProblem, bffQuote, bffStarted, cartItems, selectionFixture } from "./checkout.fixture";

// The page moves the table to its tab through the app router once a round is placed. These tests render the
// component outside a router, so one stable stub stands in for it.
const router = vi.hoisted(() => ({ replace: vi.fn(), push: vi.fn(), refresh: vi.fn() }));
vi.mock("next/navigation", () => ({ useRouter: () => router }));

const POLICY = { fakeCheckoutBase: null };
const QUOTE_PATH = `/api/quote/${SCENE}`;
const loadOrderRecord = (storage: Storage, id: string) => parseOrderRecord(storage.getItem(orderRecordKey(id)));

function renderCheckout(items = cartItems(), { strict = false, ordering }: { strict?: boolean; ordering?: OrderingNotice } = {}) {
  if (items.length > 0) saveCart(window.sessionStorage, SCENE, MENU_VERSION, items);
  const navigate = vi.fn();
  const tree = (
    <CartProvider scene={SCENE} menuVersion={MENU_VERSION}>
      <CheckoutSummary scene={SCENE} menuVersion={MENU_VERSION} restaurantName="Mang Tomas Grill" tableLabel="Table 12" chairLabel="Chair 03" ordering={ordering} privacy={privacyNotice} policy={POLICY} navigate={navigate} />
    </CartProvider>
  );
  const view = render(strict ? <StrictMode>{tree}</StrictMode> : tree);
  return { navigate, ...view };
}

/**
 * Answers the page's two same-origin calls. The advisory quote is answered on its own, so the queued responses
 * and every assertion below still belong to the checkout call alone.
 */
function stubFetch(...responses: Array<Response | Error | Promise<Response>>) {
  const queue = [...responses];
  const fetchMock = vi.fn().mockImplementation(() => {
    const next = queue.length > 1 ? queue.shift() : queue[0];
    return next instanceof Error ? Promise.reject(next) : Promise.resolve(next instanceof Response ? next.clone() : next);
  });
  vi.stubGlobal(
    "fetch",
    vi.fn().mockImplementation((url: string, init?: RequestInit) => {
      if (String(url) === QUOTE_PATH) return Promise.resolve(bffQuote().clone());
      return fetchMock(url, init);
    }),
  );
  return fetchMock;
}

const bodyOf = (fetchMock: ReturnType<typeof vi.fn>, call = 0) => JSON.parse(String((fetchMock.mock.calls[call] as [string, RequestInit])[1].body)) as { clientRequestId: string; items: unknown[] };
/** A tap, flushed so state updates and resolved promises settle before the next assertion. */
async function tap(element: Element) {
  await act(async () => {
    fireEvent.click(element);
  });
}
const payButton = () => screen.getByRole("button", { name: /^pay/i });

/** Fills and submits the statutory claim form, which is the only way a selection can exist. */
async function submitPwdClaim() {
  fireEvent.click(screen.getByRole("button", { name: /senior \/ pwd discount/i }));
  fireEvent.click(screen.getByRole("radio", { name: "PWD" }));
  fireEvent.change(screen.getByLabelText("Full name on ID"), { target: { value: "Maria Santos" } });
  fireEvent.change(screen.getByLabelText("PWD ID number"), { target: { value: "PWD-12345678" } });
  fireEvent.click(screen.getByRole("checkbox", { name: /agree to Mang Tomas Grill using my name/ }));
  fireEvent.click(screen.getByRole("button", { name: "Add discount" }));
  await tap(screen.getByRole("button", { name: /submit for verification/i }));
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe("CheckoutSummary", () => {
  it("shows the reference hierarchy, every order line, and one matching payment total", () => {
    const { container } = renderCheckout();
    expect(screen.getByRole("heading", { name: "Review and pay" })).toBeInTheDocument();
    expect(screen.getByRole("heading", { name: "Order summary" })).toBeInTheDocument();
    expect(screen.getByRole("heading", { name: "Payment summary" })).toBeInTheDocument();
    expect(screen.getByText("QuickDish")).toBeInTheDocument();
    expect(screen.getByText(/Mang Tomas Grill/)).toBeInTheDocument();
    expect(screen.getByText(/Table 12/)).toBeInTheDocument();
    expect(screen.getByText(/Chair 03/)).toBeInTheDocument();
    const lines = screen.getAllByRole("listitem");
    expect(lines).toHaveLength(2);
    expect(within(lines[0]!).getByText("Pork sisig")).toBeInTheDocument();
    expect(within(lines[0]!).getByText(/Large, Egg/)).toBeInTheDocument();
    expect(within(lines[0]!).getByText(/No onions/)).toBeInTheDocument();
    expect(within(lines[0]!).getByText("Qty 2")).toBeInTheDocument();
    const photo = container.querySelector("img.cm-co__image");
    expect(photo).toBeInTheDocument();
    expect(photo?.getAttribute("src")).toContain(SISIG_IMAGE_URL);
    expect(container.querySelector(".cm-co__image--empty")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: /add a promo code/i })).toHaveAttribute("aria-expanded", "false");
    expect(screen.getByRole("button", { name: /senior \/ pwd discount/i })).toHaveAttribute("aria-expanded", "false");
    expect(screen.getByText(/prices and offers are rechecked before payment/i)).toBeInTheDocument();
    expect(payButton()).toHaveTextContent("₱400.00");
    expect(screen.getByRole("link", { name: "Menu" })).toHaveAttribute("href", `/t/${SCENE}`);
  });

  it("submits a PWD claim, stores the order, and waits without redirecting", async () => {
    const pending = Response.json({
      state: "AWAITING_VERIFICATION",
      orderId: ORDER_ID,
      checkoutUrl: null,
      amountCentavos: 35714,
      currency: "PHP",
      calculation: { grossCentavos: 40000, merchantDiscountCentavos: 0, postPromotionGrossCentavos: 40000, eligibleGrossCentavos: 40000, eligibleBaseCentavos: 35714, vatExemptCentavos: 4286, discountCentavos: 7143, nonEligibleCentavos: 0, payableCentavos: 28571, serviceChargeRateBasisPoints: 0, serviceChargeCentavos: 0, amountDueCentavos: 28571, selection: null },
    });
    const fetchMock = stubFetch(pending);
    const view = renderCheckout();
    const { navigate } = view;
    fireEvent.click(screen.getByRole("button", { name: /senior \/ pwd discount/i }));
    fireEvent.click(screen.getByRole("radio", { name: "PWD" }));
    fireEvent.change(screen.getByLabelText("Full name on ID"), { target: { value: "  Maria Santos  " } });
    fireEvent.change(screen.getByLabelText("PWD ID number"), { target: { value: " PWD-12345678 " } });
    fireEvent.click(screen.getByRole("checkbox", { name: /agree to Mang Tomas Grill using my name/ }));
    fireEvent.click(screen.getByRole("button", { name: "Add discount" }));
    await tap(screen.getByRole("button", { name: /submit for verification/i }));

    const waitingMessage = await screen.findByText(/waiting for restaurant verification/i);
    expect(waitingMessage.closest("[role='status']")).toBeInTheDocument();
    expect(screen.getByText("Estimated total")).toBeInTheDocument();
    expect(screen.getByText(/may change after the restaurant reviews your discount/i)).toBeInTheDocument();
    expect(screen.getAllByText("VAT exemption")).toHaveLength(1);
    expect(screen.getByRole("link", { name: /view verification status/i })).toHaveAttribute("href", `/order/${ORDER_ID}`);
    expect(navigate).not.toHaveBeenCalled();
    const sent = bodyOf(fetchMock) as ReturnType<typeof bodyOf> & { statutoryClaim: Record<string, string> };
    expect(sent.statutoryClaim).toEqual({
      type: "PWD",
      preference: "BEST",
      consent: { noticeVersion: "QUICKDISH_PRIVACY_NOTICE_1.0", acknowledged: true },
      customerName: "Maria Santos",
      idType: "PWD_ID",
      idReference: "PWD-12345678",
    });
    expect(JSON.stringify(sent)).not.toMatch(/discountCentavos|vatExemptCentavos|amountCentavos/);
    const stored = loadOrderRecord(window.sessionStorage, ORDER_ID);
    expect(stored?.request.statutoryClaim).toBeUndefined();
    expect(JSON.stringify(Object.fromEntries(Object.entries(window.sessionStorage))))
      .not.toMatch(/Maria Santos|PWD-12345678/);

    view.unmount();
    renderCheckout();
    expect(screen.getByText(/verification in progress/i).closest("[role='status']")).toBeInTheDocument();
    expect(screen.getByText("Estimated total")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: /view verification status/i })).toHaveAttribute("href", `/order/${ORDER_ID}`);
    expect(fetchMock).toHaveBeenCalledOnce();
  });

  it("explains which benefit applied on a repeated submit, instead of the pre-change rows", async () => {
    // The replay shape: a repeated POST with the same request, which is also the shape a payment start is
    // answered with. Its selection must reach the panel, or the no-claim rows would be shown instead.
    stubFetch(bffStarted({
      state: "AWAITING_VERIFICATION",
      checkoutUrl: null,
      amountCentavos: 71429,
      calculation: {
        grossCentavos: 100000, merchantDiscountCentavos: 0, postPromotionGrossCentavos: 100000,
        eligibleGrossCentavos: 100000, eligibleBaseCentavos: 89286, vatExemptCentavos: 10714,
        discountCentavos: 17857, nonEligibleCentavos: 0, payableCentavos: 71429,
        selection: selectionFixture({ provisional: true }),
      },
    }));
    renderCheckout();
    await submitPwdClaim();

    const breakdown = await screen.findByRole("region", { name: /estimated price calculation/i });
    expect(within(breakdown).getByText("Deal not applied")).toBeInTheDocument();
    expect(within(breakdown).getByText("PWD discount")).toBeInTheDocument();
    expect(breakdown.querySelector(".cm-calculation__why")).toHaveTextContent(/The PWD benefit gave you more than today’s deal/);
    expect(screen.queryByText("Restaurant discounts")).toBeNull();
    expect(screen.queryByText("Senior / PWD discount")).toBeNull();
    expect(screen.queryByText("Estimated total")).toBeNull();
    // The provisional caption names the fallback payable, which is the merchant candidate of the selection.
    expect(document.querySelector(".cm-payment__provisional"))
      .toHaveTextContent("This is the amount if your PWD ID is accepted. If it is not, today’s deal applies instead and you will pay ₱900.00.");
  });

  it("shows no zero VAT exemption row when the deal gave the diner more", async () => {
    stubFetch(bffStarted({
      state: "AWAITING_VERIFICATION",
      checkoutUrl: null,
      amountCentavos: 70000,
      calculation: {
        grossCentavos: 100000, merchantDiscountCentavos: 30000, postPromotionGrossCentavos: 70000,
        eligibleGrossCentavos: 0, eligibleBaseCentavos: 0, vatExemptCentavos: 0, discountCentavos: 0,
        nonEligibleCentavos: 70000, payableCentavos: 70000,
        selection: selectionFixture({
          selectedOption: "MERCHANT", reason: "MERCHANT_LOWER_PAYABLE", provisional: true,
          merchantPayableCentavos: 70000, statutoryPayableCentavos: 71429,
          merchantDiscountForgoneCentavos: 0, statutoryBenefitForgoneCentavos: 1429,
        }),
      },
    }));
    renderCheckout();
    await submitPwdClaim();

    await screen.findByRole("region", { name: /estimated price calculation/i });
    expect(screen.queryByText("VAT exemption")).toBeNull();
    expect(screen.queryByText("PWD discount")).toBeNull();
    expect(screen.getByText("PWD benefit not applied")).toBeInTheDocument();
    expect(document.body).not.toHaveTextContent("₱0.00");
  });

  it("keeps today's rows and exactly one total for an order with no claim", async () => {
    stubFetch(bffStarted({ amountCentavos: 42500 }));
    renderCheckout();
    await tap(payButton());

    await screen.findByRole("button", { name: /continue to payment/i });
    const panel = screen.getByRole("region", { name: "Payment summary" });
    expect(within(panel).getAllByText("Total to pay")).toHaveLength(1);
    expect(within(panel).queryByText("Eligible amount")).toBeNull();
    expect(within(panel).queryByText("VAT exemption")).toBeNull();
    expect(within(panel).queryByText("Senior / PWD discount")).toBeNull();
    expect(panel.querySelectorAll(".cm-calculation__total")).toHaveLength(0);
  });

  it("keeps an incomplete statutory claim in the sheet and restores ordinary payment when cancelled", () => {
    renderCheckout();
    fireEvent.click(screen.getByRole("button", { name: /senior \/ pwd discount/i }));
    fireEvent.click(screen.getByRole("radio", { name: "PWD" }));
    expect(screen.getByRole("button", { name: "Add discount" })).toBeDisabled();
    expect(payButton()).toBeEnabled();
    fireEvent.click(screen.getByRole("button", { name: "Cancel" }));
    expect(payButton()).toBeEnabled();
    expect(screen.queryByRole("alert")).toBeNull();
  });

  it("starts checkout with ids, quantities, notes and modifier option ids only, then redirects when the total matches", async () => {
    const fetchMock = stubFetch(bffStarted());
    const { navigate } = renderCheckout();
    await tap(payButton());
    await waitFor(() => expect(navigate).toHaveBeenCalledWith(CHECKOUT_URL));
    expect(fetchMock).toHaveBeenCalledOnce();
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe(`/api/checkout/${SCENE}`);
    expect(init.method).toBe("POST");
    expect(new Headers(init.headers).get("Content-Type")).toBe("application/json");
    expect(init.credentials).toBe("same-origin");
    const sent = bodyOf(fetchMock);
    expect(sent.clientRequestId).toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
    const text = JSON.stringify(sent);
    for (const forbidden of ["Centavos", "price", "total", "Pork sisig", "groupId", "imageUrl", "product-images"]) expect(text).not.toContain(forbidden);
    expect(Object.keys(sent).sort()).toEqual(["clientRequestId", "items"]);
    expect(navigate).toHaveBeenCalledOnce();
  });

  it("keeps the cart after the redirect starts: only the status API may clear it", async () => {
    stubFetch(bffStarted());
    const { navigate } = renderCheckout();
    await tap(payButton());
    await waitFor(() => expect(navigate).toHaveBeenCalled());
    expect(loadCart(window.sessionStorage, SCENE, MENU_VERSION)).toEqual({ items: cartItems(), bundles: [] });
    expect(window.sessionStorage.getItem(cartStorageKey(SCENE, MENU_VERSION))).not.toBeNull();
  });

  it("remembers the order (scene, menu version and exact request) so the order page can resume or settle it", async () => {
    const fetchMock = stubFetch(bffStarted());
    const { navigate } = renderCheckout();
    await tap(payButton());
    await waitFor(() => expect(navigate).toHaveBeenCalled());
    expect(loadOrderRecord(window.sessionStorage, ORDER_ID)).toEqual({ scene: SCENE, menuVersion: MENU_VERSION, request: bodyOf(fetchMock) });
  });

  it("ignores a second tap while the first request is in flight and sends one clientRequestId", async () => {
    let resolve!: (response: Response) => void;
    const pending = new Promise<Response>((done) => (resolve = done));
    const fetchMock = stubFetch(pending);
    const { navigate } = renderCheckout();
    const button = payButton();
    fireEvent.click(button);
    fireEvent.click(button);
    fireEvent.click(button);
    expect(fetchMock).toHaveBeenCalledOnce();
    expect(button).toHaveAttribute("aria-busy", "true");
    expect(button).toHaveTextContent(/starting payment/i);
    expect(screen.getAllByRole("status").some((region) => /starting payment/i.test(region.textContent ?? ""))).toBe(true);
    await act(async () => resolve(bffStarted()));
    await waitFor(() => expect(navigate).toHaveBeenCalledOnce());
    expect(fetchMock).toHaveBeenCalledOnce();
  });

  it("sends one request in StrictMode too", async () => {
    const fetchMock = stubFetch(bffStarted());
    const { navigate } = renderCheckout(cartItems(), { strict: true });
    await tap(payButton());
    await waitFor(() => expect(navigate).toHaveBeenCalledOnce());
    expect(fetchMock).toHaveBeenCalledOnce();
  });

  it("reuses the same clientRequestId for a retry and after the page is reopened", async () => {
    const fetchMock = stubFetch(bffProblem(503, "checkout-busy", { "Retry-After": "3" }), bffProblem(503, "checkout-busy"), bffStarted());
    const first = renderCheckout();
    await tap(payButton());
    expect(await screen.findByRole("alert")).toHaveTextContent(/payment is busy/i);
    await tap(payButton());
    await screen.findByRole("alert");
    first.unmount();
    const second = renderCheckout();
    await tap(payButton());
    await waitFor(() => expect(second.navigate).toHaveBeenCalled());
    const ids = [0, 1, 2].map((call) => bodyOf(fetchMock, call).clientRequestId);
    expect(new Set(ids).size).toBe(1);
  });

  it("uses a new clientRequestId once the cart changes", async () => {
    const fetchMock = stubFetch(bffProblem(503, "checkout-busy"), bffStarted({ amountCentavos: LOCAL_TOTAL + 3000 }));
    const first = renderCheckout();
    await tap(payButton());
    await screen.findByRole("alert");
    first.unmount();
    const changed = cartItems().map((line, i) => (i === 1 ? { ...line, quantity: 2 } : line));
    const second = renderCheckout(changed);
    await tap(payButton());
    await waitFor(() => expect(second.navigate).toHaveBeenCalled());
    expect(bodyOf(fetchMock, 1).clientRequestId).not.toBe(bodyOf(fetchMock, 0).clientRequestId);
  });

  it("gives the Pay button back when the browser restores the page after the diner came back from payment", async () => {
    stubFetch(bffStarted());
    const { navigate } = renderCheckout();
    await tap(payButton());
    await waitFor(() => expect(navigate).toHaveBeenCalledOnce());
    expect(payButton()).toBeDisabled();
    act(() => {
      const event = new Event("pageshow") as PageTransitionEvent;
      Object.defineProperty(event, "persisted", { value: true });
      window.dispatchEvent(event);
    });
    expect(payButton()).toBeEnabled();
  });
  describe("when the server prices the order differently", () => {
    it("shows the server total, does not redirect, and redirects only after an explicit continue", async () => {
      stubFetch(bffStarted({ amountCentavos: 42500 }));
      const { navigate } = renderCheckout();
      await tap(payButton());
      const notice = await screen.findByRole("alert");
      expect(notice).toHaveTextContent(/total changed/i);
      expect(notice).toHaveTextContent("₱425.00");
      expect(notice).toHaveTextContent("₱400.00");
      expect(navigate).not.toHaveBeenCalled();
      expect(screen.getByRole("link", { name: "Menu" })).toBeInTheDocument();
      await tap(screen.getByRole("button", { name: /continue to payment/i }));
      expect(navigate).toHaveBeenCalledOnce();
      expect(navigate).toHaveBeenCalledWith(CHECKOUT_URL);
    });

    it("keeps the cart untouched and the lines visible", async () => {
      stubFetch(bffStarted({ amountCentavos: 41000 }));
      const { navigate } = renderCheckout();
      await tap(payButton());
      await screen.findByRole("button", { name: /continue to payment/i });
      expect(loadCart(window.sessionStorage, SCENE, MENU_VERSION)).toEqual({ items: cartItems(), bundles: [] });
      expect(screen.getByText("Pork sisig")).toBeInTheDocument();
      expect(navigate).not.toHaveBeenCalled();
    });

    it("also catches a cheaper total", async () => {
      stubFetch(bffStarted({ amountCentavos: LOCAL_TOTAL - 100 }));
      renderCheckout();
      await tap(payButton());
      expect(await screen.findByText(/total changed/i)).toBeInTheDocument();
    });
  });

  describe("when payment cannot start", () => {
    it.each([
      [422, "payment-unavailable", /can.t start payment/i],
      [502, "checkout-unavailable", /couldn.t open the payment page|couldn.t start/i],
      [429, "too-many-requests", /too many attempts/i],
      [404, "scene-not-found", /table link/i],
      [409, "checkout-conflict", /changed|no longer/i],
      [400, "invalid-request", /couldn.t place|check your order/i],
    ])("shows a recovery message for %i, keeps the cart and allows another try", async (status, code, message) => {
      stubFetch(bffProblem(status, code));
      const { navigate } = renderCheckout();
      await tap(payButton());
      expect(await screen.findByRole("alert")).toHaveTextContent(message);
      expect(navigate).not.toHaveBeenCalled();
      expect(loadCart(window.sessionStorage, SCENE, MENU_VERSION)).toEqual({ items: cartItems(), bundles: [] });
      expect(payButton()).toBeEnabled();
      expect(payButton()).not.toHaveAttribute("aria-busy", "true");
    });

    it("names the choice to change when the server refuses the discount preference", async () => {
      // The one 422 the checkout operation raises. Nothing was created and the same request will be refused
      // again, so the diner must not read that their order is saved and to try again in a moment.
      stubFetch(bffProblem(422, "discount-choice-refused"));
      const { navigate } = renderCheckout();
      await submitPwdClaim();

      const alert = await screen.findByRole("alert");
      expect(alert).toHaveTextContent("Today’s deal costs more than your PWD discount, so it can’t be used on this order.");
      expect(alert).toHaveTextContent("Edit your discount details and choose your discount, or let us pick the better one.");
      expect(alert).toHaveTextContent("Your order hasn’t been placed.");
      expect(alert).not.toHaveTextContent(/your order is saved|try again in a moment/i);
      expect(navigate).not.toHaveBeenCalled();
      expect(loadCart(window.sessionStorage, SCENE, MENU_VERSION)).toEqual({ items: cartItems(), bundles: [] });
    });

    it("never shows backend or internal text", async () => {
      stubFetch(new Response(JSON.stringify({ type: "urn:quickdish:problem:payment-unavailable", title: "sk_test_SECRET stack trace", status: 422, requestId: "r" }), { status: 422, headers: { "Content-Type": "application/problem+json" } }));
      renderCheckout();
      await tap(payButton());
      const alert = await screen.findByRole("alert");
      expect(alert).not.toHaveTextContent(/sk_test|stack|urn:quickdish|422/);
    });

    it("explains a lost connection and recovers on retry with the same request id", async () => {
      const fetchMock = stubFetch(new TypeError("Failed to fetch"), bffStarted());
      const { navigate } = renderCheckout();
      await tap(payButton());
      expect(await screen.findByRole("alert")).toHaveTextContent(/connection/i);
      await tap(payButton());
      await waitFor(() => expect(navigate).toHaveBeenCalled());
      expect(bodyOf(fetchMock, 1).clientRequestId).toBe(bodyOf(fetchMock, 0).clientRequestId);
    });

    it("treats an unreadable success body as a failure", async () => {
      stubFetch(Response.json({ orderId: "nope" }));
      const { navigate } = renderCheckout();
      await tap(payButton());
      expect(await screen.findByRole("alert")).toBeInTheDocument();
      expect(navigate).not.toHaveBeenCalled();
    });
  });

  describe("a recorded choice that stops being lawful", () => {
    const dealCheaper = { merchantPayableCentavos: 35000, statutoryPayableCentavos: 35714, recommendedOption: "MERCHANT" as const, merchantSelectable: true, excludedRewardLineCount: 0 };
    const dealRefused = { merchantPayableCentavos: 39000, statutoryPayableCentavos: 35714, recommendedOption: "STATUTORY" as const, merchantSelectable: false, excludedRewardLineCount: 0 };

    /**
     * The quote answers from the cart it is given: the code deal beats the benefit, and the automatic deal
     * left behind when the code is removed does not. Removing the code is what makes a recorded `MERCHANT`
     * choice unlawful on this page, and a deal is still running either way, so the copy may name one.
     */
    function stubQuoteByCode(checkoutResponse: Response) {
      const checkoutMock = vi.fn().mockImplementation(() => Promise.resolve(checkoutResponse.clone()));
      vi.stubGlobal("fetch", vi.fn().mockImplementation((url: string, init?: RequestInit) => {
        if (String(url) !== QUOTE_PATH) return checkoutMock(url, init);
        const code = (JSON.parse(String(init?.body)) as { promoCode?: string | null }).promoCode ?? null;
        return Promise.resolve(bffQuote({
          merchantDiscountCentavos: code ? 5000 : 1000,
          promotions: [code
            ? { name: "Code deal", type: "FIXED_AMOUNT", activation: "PROMO_CODE", offer: "₱50 off", discountCentavos: 5000 }
            : { name: "Merienda 10", type: "FIXED_AMOUNT", activation: "AUTOMATIC", offer: "₱10 off", discountCentavos: 1000 }],
          promoCode: code ? { outcome: "APPLIED", code } : { outcome: "NOT_ENTERED", code: null },
          statutoryComparison: code ? dealCheaper : dealRefused,
        }).clone());
      }));
      return checkoutMock;
    }

    /** The code can only be entered once the cart has a price, so this waits for the first quote. */
    async function applyCode() {
      fireEvent.click(screen.getByRole("button", { name: /add a promo code/i }));
      fireEvent.change(screen.getByLabelText(/enter a promo code/i), { target: { value: "SAVE50" } });
      await waitFor(() => expect(screen.getByRole("button", { name: "Apply" })).toBeEnabled());
      await tap(screen.getByRole("button", { name: "Apply" }));
      await screen.findByText(/code SAVE50 applied/i);
    }

    async function addSeniorClaim() {
      fireEvent.click(screen.getByRole("button", { name: /senior \/ pwd discount/i }));
      fireEvent.click(screen.getByRole("radio", { name: "Senior Citizen" }));
      fireEvent.change(screen.getByLabelText("Full name on ID"), { target: { value: "Maria Santos" } });
      fireEvent.change(screen.getByLabelText("Senior Citizen ID number"), { target: { value: "NCSC-12345678" } });
      fireEvent.click(screen.getByRole("checkbox", { name: /agree to Mang Tomas Grill using my name/ }));
      await tap(screen.getByRole("button", { name: "Add discount" }));
    }

    /**
     * The choice appears once the server has priced the saved claim type, so this waits for that quote. The
     * benefit is picked first because `BEST` already shows the recommended deal as selected, so a diner
     * records the deal explicitly by moving off it and back.
     */
    async function chooseTodaysDeal() {
      fireEvent.click(screen.getByRole("button", { name: /senior \/ pwd discount/i }));
      await tap(await screen.findByRole("radio", { name: /Senior Citizen discount/ }));
      await tap(screen.getByRole("radio", { name: /restaurant deal/i }));
      await tap(screen.getByRole("button", { name: "Add discount" }));
    }

    it("sends BEST rather than the refused choice, and says why the choice changed", async () => {
      const checkoutMock = stubQuoteByCode(bffStarted({ state: "AWAITING_VERIFICATION", checkoutUrl: null, amountCentavos: 35714 }));
      renderCheckout();
      await applyCode();
      await addSeniorClaim();
      await chooseTodaysDeal();

      // The deal was the cheaper option when it was chosen. Removing the code makes the benefit cheaper, so
      // the server would now refuse that preference.
      await tap(screen.getByRole("button", { name: /remove code/i }));
      await waitFor(() => expect(document.querySelector(".cm-payment__compare")).toHaveTextContent("now costs more"));

      const compare = document.querySelector(".cm-payment__compare");
      expect(compare).toHaveTextContent("Today’s deal now costs more than your Senior Citizen discount, so it can’t be kept on this order.");
      expect(compare).toHaveTextContent("We will use your Senior Citizen discount.");
      expect(compare).not.toHaveTextContent("You chose today’s deal");

      await tap(screen.getByRole("button", { name: /submit for verification/i }));

      const sent = bodyOf(checkoutMock) as ReturnType<typeof bodyOf> & { statutoryClaim: Record<string, string> };
      expect(sent.statutoryClaim.preference).toBe("BEST");
      expect(sent.statutoryClaim.type).toBe("SENIOR_CITIZEN");
      expect(await screen.findByText(/waiting for restaurant verification/i)).toBeInTheDocument();
    });

    it("sends the choice unchanged while the server would still accept it", async () => {
      const checkoutMock = stubQuoteByCode(bffStarted({ state: "AWAITING_VERIFICATION", checkoutUrl: null, amountCentavos: 35000 }));
      renderCheckout();
      await applyCode();
      await addSeniorClaim();
      await chooseTodaysDeal();

      const compare = document.querySelector(".cm-payment__compare");
      expect(compare).toHaveTextContent("You chose today’s deal, so we will use it.");
      expect(compare).not.toHaveTextContent("now costs more");

      await tap(screen.getByRole("button", { name: /submit for verification/i }));

      const sent = bodyOf(checkoutMock) as ReturnType<typeof bodyOf> & { statutoryClaim: Record<string, string> };
      expect(sent.statutoryClaim.preference).toBe("MERCHANT");
    });
  });

  describe("a claimed cart at a restaurant with no deal running", () => {
    /**
     * The comparison is priced from the claim intent alone, so this cart still carries a merchant candidate
     * — itself, at catalog price. No deal exists to be priced, named or offered.
     */
    function stubQuoteWithoutDeal() {
      vi.stubGlobal("fetch", vi.fn().mockImplementation((url: string) => {
        if (String(url) !== QUOTE_PATH) return Promise.resolve(bffStarted().clone());
        return Promise.resolve(bffQuote({
          merchantDiscountCentavos: 0,
          statutoryComparison: { merchantPayableCentavos: LOCAL_TOTAL, statutoryPayableCentavos: 35714, recommendedOption: "STATUTORY", merchantSelectable: false, excludedRewardLineCount: 0 },
        }).clone());
      }));
    }

    it("states the benefit alone and offers no choice", async () => {
      stubQuoteWithoutDeal();
      renderCheckout();
      fireEvent.click(screen.getByRole("button", { name: /senior \/ pwd discount/i }));
      fireEvent.click(screen.getByRole("radio", { name: "Senior Citizen" }));
      fireEvent.change(screen.getByLabelText("Full name on ID"), { target: { value: "Maria Santos" } });
      fireEvent.change(screen.getByLabelText("Senior Citizen ID number"), { target: { value: "NCSC-12345678" } });
      fireEvent.click(screen.getByRole("checkbox", { name: /agree to Mang Tomas Grill using my name/ }));
      await tap(screen.getByRole("button", { name: "Add discount" }));

      await waitFor(() => expect(document.querySelector(".cm-payment__compare")).toHaveTextContent("With your Senior Citizen discount you pay ₱357.14."));
      const compare = document.querySelector(".cm-payment__compare");
      expect(compare).toHaveTextContent("We will use it.");
      expect(compare).not.toHaveTextContent(/deal/i);
      expect(compare).not.toHaveTextContent("₱400.00");

      fireEvent.click(screen.getByRole("button", { name: /senior \/ pwd discount/i }));
      expect(screen.queryByRole("radiogroup", { name: "Which discount to use" })).toBeNull();
    });
  });

  describe("checkout URL safety", () => {
    it.each(["https://evil.example/pay", "http://checkout.paymongo.com/cs_1", "javascript:alert(1)", "https://checkout.paymongo.com.evil.example/x", "http://localhost:3000/fake-checkout/cs_1"])("does not redirect to %s", async (checkoutUrl) => {
      stubFetch(bffStarted({ checkoutUrl }));
      const { navigate } = renderCheckout();
      await tap(payButton());
      expect(await screen.findByRole("alert")).toHaveTextContent(/couldn.t open the payment page/i);
      expect(navigate).not.toHaveBeenCalled();
      expect(screen.queryByRole("link", { name: /continue to payment/i })).toBeNull();
      expect(loadCart(window.sessionStorage, SCENE, MENU_VERSION)).toEqual({ items: cartItems(), bundles: [] });
    });

    it("does not redirect to an unsafe URL even after a changed-total confirmation", async () => {
      stubFetch(bffStarted({ checkoutUrl: "https://evil.example/pay", amountCentavos: 50000 }));
      const { navigate } = renderCheckout();
      await tap(payButton());
      await screen.findByRole("alert");
      expect(screen.queryByRole("button", { name: /continue to payment/i })).toBeNull();
      expect(navigate).not.toHaveBeenCalled();
    });
  });

  describe("empty and oversized orders", () => {
    it("offers the menu instead of a pay button when the cart is empty", () => {
      renderCheckout([]);
      expect(screen.getByText(/your order is empty/i)).toBeInTheDocument();
      expect(screen.queryByRole("button", { name: /^pay/i })).toBeNull();
      expect(screen.getByRole("link", { name: "Menu" })).toHaveAttribute("href", `/t/${SCENE}`);
    });

    it("disables payment above 50 lines and says why, without calling the API", async () => {
      const fetchMock = stubFetch(bffStarted());
      const many = Array.from({ length: 51 }, (_, i) => ({
        productId: `00000000-0000-4000-8000-${String(1000 + i).padStart(12, "0")}`,
        productName: `Dish ${i}`,
        unitPriceCentavos: 100,
        quantity: 1,
        note: "",
        selectedModifiers: [],
      }));
      renderCheckout(many);
      expect(screen.getByText(/up to 50 different items/i)).toBeInTheDocument();
      expect(payButton()).toBeDisabled();
      await tap(payButton());
      expect(fetchMock).not.toHaveBeenCalled();
    });
  });
});

describe("CheckoutSummary while ordering is paused", () => {
  const PAUSED: OrderingNotice = { acceptingOrders: false, message: "We are catching up on orders." };

  it("says so at the top, keeps the order, and turns the pay button off instead of hiding it", () => {
    stubFetch(bffStarted());

    renderCheckout(cartItems(), { ordering: PAUSED });

    const notice = screen.getAllByRole("status").map((node) => node.textContent ?? "").join(" ");
    expect(notice).toContain("Ordering is paused");
    expect(notice).toContain("We are catching up on orders.");
    expect(notice).toContain("Your order is kept.");
    expect(screen.getByRole("button", { name: "Ordering paused" })).toBeDisabled();
    expect(screen.getByText("Ask a staff member when the restaurant will take orders again.")).toBeInTheDocument();
    expect(loadCart(window.sessionStorage, SCENE, MENU_VERSION).items).toHaveLength(cartItems().length);
  });

  it("never starts a checkout from a paused page", async () => {
    const fetchMock = stubFetch(bffStarted());
    renderCheckout(cartItems(), { ordering: PAUSED });

    await tap(screen.getByRole("button", { name: "Ordering paused" }));

    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("shows the paused refusal of a checkout that was started before the pause, and keeps the cart", async () => {
    stubFetch(
      new Response(
        JSON.stringify({ type: "urn:quickdish:problem:ordering-paused", title: "Ordering is paused.", status: 423, detail: "We are catching up on orders.", requestId: "r1" }),
        { status: 423, headers: { "Content-Type": "application/problem+json" } },
      ),
    );
    renderCheckout();

    await tap(payButton());

    expect(await screen.findByRole("alert")).toHaveTextContent("We are catching up on orders.");
    expect(loadCart(window.sessionStorage, SCENE, MENU_VERSION).items).toHaveLength(cartItems().length);
    expect(loadOrderRecord(window.sessionStorage, ORDER_ID)).toBeNull();
  });

  it("offers no retry for a price it cannot check while the restaurant is paused", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn().mockImplementation((url: string) => {
        if (String(url) === QUOTE_PATH) {
          return Promise.resolve(new Response(
            JSON.stringify({ type: "urn:quickdish:problem:ordering-paused", title: "Ordering is paused.", status: 423, detail: "We are catching up on orders.", requestId: "r1" }),
            { status: 423, headers: { "Content-Type": "application/problem+json" } },
          ));
        }
        return Promise.resolve(bffStarted().clone());
      }),
    );

    renderCheckout(cartItems(), { ordering: PAUSED });

    await waitFor(() => expect(screen.getAllByRole("status").length).toBeGreaterThan(0));
    expect(screen.queryByRole("button", { name: "Try again" })).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Ordering paused" })).toBeDisabled();
  });
});
