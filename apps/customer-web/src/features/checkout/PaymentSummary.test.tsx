import { act, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { CartItem } from "../cart/cart-reducer";
import { promotionQuoteSchema } from "../promotions/promotion-schema";
import { useCartQuote } from "../promotions/use-cart-quote";
import { selectionFixture } from "./checkout.fixture";
import { PaymentSummary } from "./PaymentSummary";

const SCENE = "Ab1_-".repeat(6) + "Ab";
const PRODUCT = "00000000-0000-4000-8000-000000000001";
const TEA = "00000000-0000-4000-8000-000000000009";
const IMAGE_URL = `/api/public/v1/tables/${SCENE}/product-images/00000000-0000-4000-8000-000000000900`;

function items(): CartItem[] {
  return [{ productId: PRODUCT, productName: "Pork sisig", imageUrl: IMAGE_URL, unitPriceCentavos: 20000, quantity: 2, note: "", selectedModifiers: [] }];
}

const quote = (overrides: Record<string, unknown> = {}) => {
  const quoted: Record<string, unknown> = {
    grossCentavos: 40000,
    merchantDiscountCentavos: 8000,
    postPromotionSubtotalCentavos: 32000,
    // No service charge by default, so a quote reads exactly as it did before the charge existed.
    serviceChargeRateBasisPoints: 0,
    serviceChargeCentavos: 0,
    currency: "PHP",
    lines: [{ position: 0, grossCentavos: 40000, merchantDiscountCentavos: 8000, netCentavos: 32000 }],
    promotions: [{ name: "Happy Hour", type: "PERCENTAGE", activation: "AUTOMATIC", offer: "20% off", discountCentavos: 8000 }],
    rewardLines: [],
    promoCode: { outcome: "NOT_ENTERED", code: null },
    statutoryComparison: null,
    ...overrides,
  };
  // What the diner pays, derived after the overrides so a case that moves the subtotal or adds a service
  // charge moves the total with it, exactly as the server's own quote does.
  return {
    ...quoted,
    amountDueCentavos: quoted.amountDueCentavos
      ?? Number(quoted.postPromotionSubtotalCentavos) + Number(quoted.serviceChargeCentavos),
  };
};

function Harness({ cart = items(), promoCode = null as string | null }: { cart?: CartItem[]; promoCode?: string | null }) {
  const { state, retry } = useCartQuote({ scene: SCENE, items: cart, promoCode });
  return <PaymentSummary quoteState={state} fallbackSubtotalCentavos={40000} claimType={null} selection={null} onRetry={retry} />;
}

function stubQuote(...responses: Array<Response | Error>) {
  const queue = [...responses];
  const fetchMock = vi.fn().mockImplementation(() => {
    const next = queue.length > 1 ? queue.shift() : queue[0];
    return next instanceof Error ? Promise.reject(next) : Promise.resolve((next as Response).clone());
  });
  vi.stubGlobal("fetch", fetchMock);
  return fetchMock;
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe("PaymentSummary with the cart quote", () => {
  it("asks for the current cart without display metadata and shows server-priced savings", async () => {
    const fetchMock = stubQuote(Response.json(quote()));
    render(<Harness />);

    expect(await screen.findByText("Happy Hour")).toBeInTheDocument();
    expect(screen.getByRole("heading", { name: "Payment summary" })).toBeInTheDocument();
    expect(screen.getByText("Subtotal")).toBeInTheDocument();
    expect(screen.queryByText("Merchant savings")).toBeNull();
    expect(screen.getByText("Total to pay")).toBeInTheDocument();
    expect(screen.getByText("₱320.00")).toBeInTheDocument();
    expect(screen.getByRole("status")).toHaveTextContent("You’re saving ₱80.00 on this order.");

    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe(`/api/quote/${SCENE}`);
    expect(init.method).toBe("POST");
    expect(init.cache).toBe("no-store");
    const body = JSON.parse(String(init.body)) as { items: unknown[]; promoCode?: string };
    expect(body.items).toEqual([{ productId: PRODUCT, quantity: 2 }]);
    expect(JSON.stringify(body)).not.toMatch(/imageUrl|product-images|Centavos|unitPrice|productName/);
  });

  it("keeps fallback totals while checking, then retries a recoverable failure", async () => {
    const fetchMock = stubQuote(new Response("", { status: 502 }), Response.json(quote()));
    render(<Harness />);

    expect(screen.getByRole("status")).toHaveTextContent(/checking today’s deals/i);
    expect(screen.getAllByText("₱400.00")).toHaveLength(2);
    const failure = await screen.findByRole("alert");
    expect(failure).toHaveTextContent(/couldn’t check today’s deals/i);
    expect(failure).toHaveTextContent(/still priced when you pay/i);
    await act(async () => fireEvent.click(screen.getByRole("button", { name: /try again/i })));
    await waitFor(() => expect(screen.getByText("Happy Hour")).toBeInTheDocument());
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it("uses the danger recovery message when the cart no longer prices", async () => {
    stubQuote(new Response("", { status: 409 }));
    render(<Harness />);
    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent(/menu changed/i);
    expect(screen.getByText("Total to pay")).toBeInTheDocument();
  });

  it("tells the diner to wait when the quote was throttled, naming the server's own delay", async () => {
    stubQuote(new Response("", { status: 429, headers: { "Retry-After": "4" } }));
    render(<Harness />);
    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent(/too many attempts\. try again in 4 seconds/i);
    expect(alert).toHaveTextContent(/still priced when you pay/i);
    expect(screen.getByRole("button", { name: /try again/i })).toBeInTheDocument();
  });

  it("still tells the diner to wait when a throttled quote carries no delay", async () => {
    stubQuote(new Response("", { status: 429 }));
    render(<Harness />);
    expect(await screen.findByRole("alert")).toHaveTextContent(/too many attempts\. try again in a moment/i);
  });

  it("treats an unreadable or tampered answer as a failure", async () => {
    stubQuote(Response.json({ ...quote(), merchantDiscountCentavos: -1 }));
    render(<Harness />);
    expect(await screen.findByRole("alert")).toHaveTextContent(/couldn’t check today’s deals/i);
  });

  it("keeps a stable fallback summary for an empty quote input and never asks", () => {
    const fetchMock = stubQuote(Response.json(quote()));
    render(<Harness cart={[]} />);
    expect(screen.getByRole("heading", { name: "Payment summary" })).toBeInTheDocument();
    expect(screen.getAllByText("₱400.00")).toHaveLength(2);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("shows subtotal and total without a savings claim when no deal applies", async () => {
    stubQuote(Response.json(quote({ merchantDiscountCentavos: 0, postPromotionSubtotalCentavos: 40000, promotions: [], lines: [{ position: 0, grossCentavos: 40000, merchantDiscountCentavos: 0, netCentavos: 40000 }] })));
    render(<Harness />);
    const summary = screen.getByRole("region", { name: "Payment summary" });
    await waitFor(() => expect(within(summary).getAllByText("₱400.00")).toHaveLength(2));
    expect(within(summary).queryByText(/you’re saving/i)).toBeNull();
  });

  it("names the service charge with its rate and adds it to the total before payment", async () => {
    // A 10 percent charge on the post-promotion ₱320.00, which is what the diner owes for food and drink.
    stubQuote(Response.json(quote({ serviceChargeRateBasisPoints: 1000, serviceChargeCentavos: 3200 })));
    render(<Harness />);
    const summary = screen.getByRole("region", { name: "Payment summary" });

    expect(await within(summary).findByText("Service charge (10%)")).toBeInTheDocument();
    expect(within(summary).getByText("₱32.00")).toBeInTheDocument();
    expect(within(summary).getByText("₱352.00")).toBeInTheDocument();
  });

  it("lists an item a deal adds before the discount that pays for it", async () => {
    stubQuote(Response.json(quote({
      grossCentavos: 45000,
      merchantDiscountCentavos: 5000,
      postPromotionSubtotalCentavos: 40000,
      rewardLines: [{ productId: TEA, productName: "Iced Tea", quantity: 1, unitPriceCentavos: 5000, discountCentavos: 5000, promotionName: "Free Iced Tea" }],
      promotions: [{ name: "Free Iced Tea", type: "FREE_ITEM", activation: "AUTOMATIC", offer: "Free item", discountCentavos: 5000 }],
    })));
    render(<Harness />);
    expect(await screen.findByText("1 × Iced Tea")).toBeInTheDocument();
    expect(screen.getByText("Free Iced Tea")).toBeInTheDocument();
    expect(screen.getAllByText("₱400.00")).toHaveLength(1);
  });

  it("announces updated pricing politely without moving focus", async () => {
    stubQuote(Response.json(quote()));
    render(<Harness />);
    const region = screen.getByRole("region", { name: "Payment summary" });
    await screen.findByText("Happy Hour");
    expect(region).toHaveAttribute("aria-live", "polite");
    expect(document.activeElement).toBe(document.body);
  });
});

describe("PaymentSummary authoritative checkout totals", () => {
  it("labels an unverified statutory calculation as an estimate", () => {
    render(
      <PaymentSummary
        quoteState={{ kind: "ready", quote: promotionQuoteSchema.parse(quote()) }}
        fallbackSubtotalCentavos={40000}
        authoritativeCalculation={{ grossCentavos: 41000, merchantDiscountCentavos: 2000, eligibleBaseCentavos: 32000, vatExemptCentavos: 3000, discountCentavos: 4000, payableCentavos: 32000, serviceChargeRateBasisPoints: 0, serviceChargeCentavos: 0, amountDueCentavos: 32000 }}
        claimType={null}
        selection={null}
        provisional
        onRetry={vi.fn()}
      />,
    );
    expect(screen.getByText("Estimated total")).toBeInTheDocument();
    expect(screen.getByText(/may change after the restaurant reviews your discount/i)).toBeInTheDocument();
    expect(screen.queryByText("Total to pay")).toBeNull();
  });

  it("states what a rejection will cost while the claim is pending", () => {
    render(
      <PaymentSummary
        quoteState={{ kind: "idle" }}
        fallbackSubtotalCentavos={100000}
        authoritativeCalculation={{ grossCentavos: 100000, merchantDiscountCentavos: 0, eligibleBaseCentavos: 89286, vatExemptCentavos: 10714, discountCentavos: 17857, payableCentavos: 71429, serviceChargeRateBasisPoints: 0, serviceChargeCentavos: 0, amountDueCentavos: 71429 }}
        claimType="PWD"
        selection={selectionFixture({ provisional: true })}
        provisional
        onRetry={vi.fn()}
      />,
    );
    const caption = screen.getByText(/This is the amount if your PWD ID is accepted/);
    expect(caption).toHaveTextContent("If it is not, today’s deal applies instead and you will pay ₱900.00.");
    expect(screen.queryByText(/may change after the restaurant reviews your discount/i)).toBeNull();
  });

  it("replaces an older advisory quote with the checkout calculation", () => {
    render(
      <PaymentSummary
        quoteState={{ kind: "ready", quote: promotionQuoteSchema.parse(quote()) }}
        fallbackSubtotalCentavos={40000}
        authoritativeCalculation={{ grossCentavos: 41000, merchantDiscountCentavos: 2000, eligibleBaseCentavos: 32000, vatExemptCentavos: 3000, discountCentavos: 4000, payableCentavos: 32000, serviceChargeRateBasisPoints: 0, serviceChargeCentavos: 0, amountDueCentavos: 32000 }}
        claimType={null}
        selection={null}
        onRetry={vi.fn()}
      />,
    );
    const summary = screen.getByRole("region", { name: "Payment summary" });
    expect(within(summary).getByText("₱410.00")).toBeInTheDocument();
    expect(within(summary).getByText("VAT exemption")).toBeInTheDocument();
    expect(within(summary).getByText("Senior / PWD discount")).toBeInTheDocument();
    expect(within(summary).getByText("₱320.00")).toBeInTheDocument();
    expect(within(summary).getByRole("status")).toHaveTextContent("You’re saving ₱90.00 on this order.");
    expect(within(summary).queryByText("Happy Hour")).toBeNull();
  });
});

describe("the advisory comparison, before any order exists", () => {
  const comparison = { merchantPayableCentavos: 20000, statutoryPayableCentavos: 21429, recommendedOption: "MERCHANT", merchantSelectable: true, excludedRewardLineCount: 0 };

  function renderWithComparison(overrides: Record<string, unknown> = {}) {
    render(
      <PaymentSummary
        quoteState={{ kind: "ready", quote: promotionQuoteSchema.parse(quote({ statutoryComparison: { ...comparison, ...overrides } })) }}
        fallbackSubtotalCentavos={40000}
        claimType="SENIOR_CITIZEN"
        selection={null}
        onRetry={vi.fn()}
      />,
    );
    return screen.getByRole("region", { name: "Payment summary" });
  }

  it("prices both lawful options and names the one that will be used", () => {
    const summary = renderWithComparison();
    const compare = summary.querySelector(".cm-payment__compare");
    expect(compare).toHaveTextContent("With your Senior Citizen discount you pay ₱214.29.");
    expect(compare).toHaveTextContent("With today’s restaurant deal you pay ₱200.00.");
    expect(compare).toHaveTextContent("We will use today’s deal unless you choose your Senior Citizen discount.");
  });

  it("names the benefit as the default when it is the recommended option", () => {
    const compare = renderWithComparison({ recommendedOption: "STATUTORY", merchantSelectable: false }).querySelector(".cm-payment__compare");
    expect(compare).toHaveTextContent("We will use your Senior Citizen discount unless you choose the deal.");
  });

  it("states the option the diner chose, not the default they did not take", () => {
    // The last statement about which discount applies before paying. The server honours the preference, so a
    // diner who chose the benefit while the deal is recommended must not read that the deal will be used.
    render(
      <PaymentSummary
        quoteState={{ kind: "ready", quote: promotionQuoteSchema.parse(quote({ statutoryComparison: comparison })) }}
        fallbackSubtotalCentavos={40000}
        claimType="SENIOR_CITIZEN"
        selection={null}
        preference="STATUTORY"
        onRetry={vi.fn()}
      />,
    );
    const compare = screen.getByRole("region", { name: "Payment summary" }).querySelector(".cm-payment__compare");
    expect(compare).toHaveTextContent("You chose your Senior Citizen discount, so we will use it.");
    expect(compare).not.toHaveTextContent("unless you choose");
  });

  it("states a chosen deal the same way round", () => {
    render(
      <PaymentSummary
        quoteState={{ kind: "ready", quote: promotionQuoteSchema.parse(quote({ statutoryComparison: comparison })) }}
        fallbackSubtotalCentavos={40000}
        claimType="PWD"
        selection={null}
        preference="MERCHANT"
        onRetry={vi.fn()}
      />,
    );
    expect(screen.getByRole("region", { name: "Payment summary" }).querySelector(".cm-payment__compare"))
      .toHaveTextContent("You chose today’s deal, so we will use it.");
  });

  it("keeps the default wording for a diner who has not chosen", () => {
    render(
      <PaymentSummary
        quoteState={{ kind: "ready", quote: promotionQuoteSchema.parse(quote({ statutoryComparison: comparison })) }}
        fallbackSubtotalCentavos={40000}
        claimType="SENIOR_CITIZEN"
        selection={null}
        preference="BEST"
        onRetry={vi.fn()}
      />,
    );
    expect(screen.getByRole("region", { name: "Payment summary" }).querySelector(".cm-payment__compare"))
      .toHaveTextContent("We will use today’s deal unless you choose your Senior Citizen discount.");
  });

  it("explains a choice that stopped being lawful, and states the option it changed to", () => {
    render(
      <PaymentSummary
        quoteState={{ kind: "ready", quote: promotionQuoteSchema.parse(quote({ statutoryComparison: { ...comparison, merchantPayableCentavos: 25000, recommendedOption: "STATUTORY", merchantSelectable: false } })) }}
        fallbackSubtotalCentavos={40000}
        claimType="SENIOR_CITIZEN"
        selection={null}
        preference="MERCHANT"
        preferenceClamped
        onRetry={vi.fn()}
      />,
    );
    const compare = screen.getByRole("region", { name: "Payment summary" }).querySelector(".cm-payment__compare");
    expect(compare).toHaveTextContent("We will use your Senior Citizen discount.");
    expect(compare).toHaveTextContent("Today’s deal now costs more than your Senior Citizen discount, so it can’t be kept on this order.");
    expect(compare).not.toHaveTextContent("You chose today’s deal");
  });

  it("explains a deal-locked cart the way the breakdown after payment does", () => {
    // A deal has priced every eligible line, so no benefit can be granted. Those items do qualify, which is
    // why design 11.1 gives this shape its own sentence and the breakdown after payment prints the same one.
    const compare = renderWithComparison({ statutoryPayableCentavos: 20000, excludedRewardLineCount: 2 })
      .querySelector(".cm-payment__compare");
    expect(compare).toHaveTextContent("Items priced by a deal keep that deal. The Senior Citizen discount cannot also be applied to them, so no Senior Citizen discount applies to this order.");
    expect(compare).not.toHaveTextContent("No items on this order qualify");
    expect(compare).not.toHaveTextContent("unless you choose");
    expect(compare).not.toHaveTextContent("already priced");
  });

  it("says when no item qualifies, instead of naming a choice that cannot change the amount", () => {
    const compare = renderWithComparison({ statutoryPayableCentavos: 20000 }).querySelector(".cm-payment__compare");
    expect(compare).toHaveTextContent("No items on this order qualify for your Senior Citizen discount, so today’s deal will be used.");
    expect(compare).not.toHaveTextContent("unless you choose");
    expect(compare).not.toHaveTextContent("keep that deal");
  });

  it("states the benefit alone on a cart no deal applies to, naming no deal that does not exist", () => {
    // The comparison is priced from the claim intent alone, so a restaurant with no applicable campaign
    // still gets a merchant candidate: the cart at catalog price. Its amount must not be shown as a deal.
    render(
      <PaymentSummary
        quoteState={{ kind: "ready", quote: promotionQuoteSchema.parse(quote({
          merchantDiscountCentavos: 0,
          postPromotionSubtotalCentavos: 40000,
          promotions: [],
          lines: [{ position: 0, grossCentavos: 40000, merchantDiscountCentavos: 0, netCentavos: 40000 }],
          statutoryComparison: { ...comparison, merchantPayableCentavos: 40000, statutoryPayableCentavos: 35714, recommendedOption: "STATUTORY", merchantSelectable: false },
        })) }}
        fallbackSubtotalCentavos={40000}
        claimType="SENIOR_CITIZEN"
        selection={null}
        preference="MERCHANT"
        preferenceClamped
        onRetry={vi.fn()}
      />,
    );
    const compare = screen.getByRole("region", { name: "Payment summary" }).querySelector(".cm-payment__compare");
    expect(compare).toHaveTextContent("Your Senior Citizen discount");
    expect(compare).toHaveTextContent("With your Senior Citizen discount you pay ₱357.14. We will use it.");
    expect(compare).not.toHaveTextContent(/deal/i);
    expect(compare).not.toHaveTextContent("₱400.00");
  });

  it("says only that nothing qualifies when neither a deal nor the benefit can give anything", () => {
    render(
      <PaymentSummary
        quoteState={{ kind: "ready", quote: promotionQuoteSchema.parse(quote({
          merchantDiscountCentavos: 0,
          postPromotionSubtotalCentavos: 40000,
          promotions: [],
          lines: [{ position: 0, grossCentavos: 40000, merchantDiscountCentavos: 0, netCentavos: 40000 }],
          statutoryComparison: { ...comparison, merchantPayableCentavos: 40000, statutoryPayableCentavos: 40000, recommendedOption: "MERCHANT", merchantSelectable: true },
        })) }}
        fallbackSubtotalCentavos={40000}
        claimType="PWD"
        selection={null}
        preference="BEST"
        onRetry={vi.fn()}
      />,
    );
    const compare = screen.getByRole("region", { name: "Payment summary" }).querySelector(".cm-payment__compare");
    expect(compare).toHaveTextContent("No items on this order qualify for your PWD discount.");
    expect(compare).not.toHaveTextContent(/deal/i);
  });

  it("states how many items a deal has already priced", () => {
    expect(renderWithComparison({ excludedRewardLineCount: 1 }).querySelector(".cm-payment__compare"))
      .toHaveTextContent("1 item is already priced by a restaurant deal, so your Senior Citizen discount does not apply to it.");
  });

  it("says nothing about options on a cart the server made no comparison for", () => {
    render(
      <PaymentSummary quoteState={{ kind: "ready", quote: promotionQuoteSchema.parse(quote()) }} fallbackSubtotalCentavos={40000} claimType={null} selection={null} onRetry={vi.fn()} />,
    );
    expect(screen.getByRole("region", { name: "Payment summary" }).querySelector(".cm-payment__compare")).toBeNull();
  });

  it("drops the comparison once the server has priced the order itself", () => {
    render(
      <PaymentSummary
        quoteState={{ kind: "ready", quote: promotionQuoteSchema.parse(quote({ statutoryComparison: comparison })) }}
        fallbackSubtotalCentavos={40000}
        authoritativeCalculation={{ grossCentavos: 40000, merchantDiscountCentavos: 0, eligibleBaseCentavos: 35714, vatExemptCentavos: 4286, discountCentavos: 7143, payableCentavos: 28571, serviceChargeRateBasisPoints: 0, serviceChargeCentavos: 0, amountDueCentavos: 28571 }}
        claimType="SENIOR_CITIZEN"
        selection={selectionFixture({ reason: "CUSTOMER_SELECTED_STATUTORY", customerPreference: "STATUTORY" })}
        onRetry={vi.fn()}
      />,
    );
    const summary = screen.getByRole("region", { name: "Payment summary" });
    expect(summary.querySelector(".cm-payment__compare")).toBeNull();
    expect(summary.querySelector(".cm-calculation__why")).toHaveTextContent("You chose the Senior Citizen benefit");
  });
});

describe("the quote response schema", () => {
  it("drops unknown fields and refuses impossible amounts", () => {
    const parsed = promotionQuoteSchema.safeParse({ ...quote(), orderAccessToken: "leaked" });
    expect(parsed.success).toBe(true);
    expect(JSON.stringify(parsed.success ? parsed.data : {})).not.toMatch(/leaked/);
    expect(promotionQuoteSchema.safeParse({ ...quote(), currency: "USD" }).success).toBe(false);
    expect(promotionQuoteSchema.safeParse({ ...quote(), grossCentavos: 1.5 }).success).toBe(false);
    expect(promotionQuoteSchema.safeParse({ ...quote(), promoCode: { outcome: "MAYBE", code: null } }).success).toBe(false);
  });
});
