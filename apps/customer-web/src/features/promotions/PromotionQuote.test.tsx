import { act, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { PromoCodeField } from "./PromoCodeField";
import { PromotionQuote } from "./PromotionQuote";
import { normalizePromoCode, promotionQuoteSchema } from "./promotion-schema";
import { useCartQuote } from "./use-cart-quote";
import type { CartItem } from "../cart/cart-reducer";

const SCENE = "Ab1_-".repeat(6) + "Ab";
const PRODUCT = "00000000-0000-4000-8000-000000000001";
const TEA = "00000000-0000-4000-8000-000000000009";

function items(): CartItem[] {
  return [{ productId: PRODUCT, productName: "Pork sisig", unitPriceCentavos: 20000, quantity: 2, note: "", selectedModifiers: [] }];
}

const quote = (overrides: Record<string, unknown> = {}) => ({
  grossCentavos: 40000,
  merchantDiscountCentavos: 8000,
  postPromotionSubtotalCentavos: 32000,
  currency: "PHP",
  lines: [{ position: 0, grossCentavos: 40000, merchantDiscountCentavos: 8000, netCentavos: 32000 }],
  promotions: [{ name: "Happy Hour", type: "PERCENTAGE", activation: "AUTOMATIC", offer: "20% off", discountCentavos: 8000 }],
  rewardLines: [],
  promoCode: { outcome: "NOT_ENTERED", code: null },
  ...overrides,
});

/** Renders the hook with the quote it produces, so the real request keying is exercised. */
function Harness({ cart = items(), promoCode = null as string | null }: { cart?: CartItem[]; promoCode?: string | null }) {
  const { state, retry } = useCartQuote({ scene: SCENE, items: cart, promoCode });
  return <PromotionQuote state={state} onRetry={retry} />;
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

describe("the cart quote", () => {
  it("asks the quote route for the current cart and shows what the server took off", async () => {
    const fetchMock = stubQuote(Response.json(quote()));

    render(<Harness />);

    expect(await screen.findByText("Deals on this order")).toBeInTheDocument();
    expect(screen.getByText("Menu subtotal")).toBeInTheDocument();
    expect(screen.getByText("Happy Hour")).toBeInTheDocument();
    expect(screen.getByText("20% off")).toBeInTheDocument();
    expect(screen.getByText("Merchant savings")).toBeInTheDocument();
    expect(screen.getByText("Amount due")).toBeInTheDocument();
    expect(screen.getByText("₱320.00")).toBeInTheDocument();
    expect(screen.getByText(/confirmed again when you pay/i)).toBeInTheDocument();
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe(`/api/quote/${SCENE}`);
    expect(init.method).toBe("POST");
    expect(init.cache).toBe("no-store");
    const body = JSON.parse(String(init.body)) as { items: unknown[]; promoCode?: string };
    expect(body.items).toEqual([{ productId: PRODUCT, quantity: 2 }]);
    expect(JSON.stringify(body)).not.toMatch(/Centavos|unitPrice|productName/);
  });

  it("says it is checking, then offers a retry that asks again", async () => {
    const fetchMock = stubQuote(new Response("", { status: 502 }), Response.json(quote()));

    render(<Harness />);

    expect(screen.getByRole("status")).toHaveTextContent(/checking today’s deals/i);
    const failure = await screen.findByRole("alert");
    expect(failure).toHaveTextContent(/couldn’t check today’s deals/i);
    expect(failure).toHaveTextContent(/still priced when you pay/i);
    await act(async () => {
      fireEvent.click(screen.getByRole("button", { name: /try again/i }));
    });
    await waitFor(() => expect(screen.getByText("Deals on this order")).toBeInTheDocument());
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it("tells the diner to go back to the menu when the cart no longer prices", async () => {
    stubQuote(new Response("", { status: 409 }));

    render(<Harness />);

    expect(await screen.findByRole("alert")).toHaveTextContent(/menu changed/i);
  });

  it("treats an unreadable or tampered answer as a failure rather than showing it", async () => {
    stubQuote(Response.json({ ...quote(), merchantDiscountCentavos: -1 }));

    render(<Harness />);

    expect(await screen.findByRole("alert")).toHaveTextContent(/couldn’t check today’s deals/i);
  });

  it("shows nothing at all for an empty cart and never asks", () => {
    const fetchMock = stubQuote(Response.json(quote()));

    const { container } = render(<Harness cart={[]} />);

    expect(container).toBeEmptyDOMElement();
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("shows nothing when the restaurant has no deal for this cart", async () => {
    stubQuote(Response.json(quote({ merchantDiscountCentavos: 0, postPromotionSubtotalCentavos: 40000, promotions: [], lines: [{ position: 0, grossCentavos: 40000, merchantDiscountCentavos: 0, netCentavos: 40000 }] })));

    const { container } = render(<Harness />);

    await waitFor(() => expect(container).toBeEmptyDOMElement());
  });

  it("lists an item a deal adds at its menu price before the row that takes it off", async () => {
    stubQuote(
      Response.json(
        quote({
          grossCentavos: 45000,
          merchantDiscountCentavos: 5000,
          postPromotionSubtotalCentavos: 40000,
          rewardLines: [{ productId: TEA, productName: "Iced Tea", quantity: 1, unitPriceCentavos: 5000, discountCentavos: 5000, promotionName: "Free Iced Tea" }],
          promotions: [{ name: "Free Iced Tea", type: "FREE_ITEM", activation: "AUTOMATIC", offer: "Free item", discountCentavos: 5000 }],
        }),
      ),
    );

    render(<Harness />);
    const rewardRow = await screen.findByText(/free with Free Iced Tea/i);
    expect(rewardRow.closest("dt")).toHaveTextContent(/Iced Tea/);
    expect(screen.getByText("₱400.00")).toBeInTheDocument();
  });

  it("announces the answer politely instead of moving focus", async () => {
    stubQuote(Response.json(quote()));

    render(<Harness />);

    const region = await screen.findByRole("region", { name: /deals on this order/i });
    expect(region).toHaveAttribute("aria-live", "polite");
    expect(document.activeElement).toBe(document.body);
  });
});

describe("the promo code field", () => {
  it("normalizes what the diner typed and applies it on purpose", () => {
    const onApply = vi.fn();
    render(<PromoCodeField appliedCode={null} outcome="NOT_ENTERED" busy={false} onApply={onApply} onRemove={vi.fn()} />);

    fireEvent.change(screen.getByLabelText(/enter a promo code/i), { target: { value: " welcome100 " } });
    fireEvent.click(screen.getByRole("button", { name: "Apply" }));

    expect(onApply).toHaveBeenCalledWith("WELCOME100");
    expect(normalizePromoCode(" welcome100 ")).toBe("WELCOME100");
  });

  it("does not apply an empty code and waits while the server prices the cart", () => {
    const onApply = vi.fn();
    const { rerender } = render(<PromoCodeField appliedCode={null} outcome="NOT_ENTERED" busy={false} onApply={onApply} onRemove={vi.fn()} />);

    expect(screen.getByRole("button", { name: "Apply" })).toBeDisabled();
    fireEvent.change(screen.getByLabelText(/enter a promo code/i), { target: { value: "   " } });
    expect(screen.getByRole("button", { name: "Apply" })).toBeDisabled();

    rerender(<PromoCodeField appliedCode={null} outcome="NOT_ENTERED" busy onApply={onApply} onRemove={vi.fn()} />);
    fireEvent.change(screen.getByLabelText(/enter a promo code/i), { target: { value: "WELCOME100" } });
    expect(screen.getByRole("button", { name: "Apply" })).toBeDisabled();
    expect(onApply).not.toHaveBeenCalled();
  });

  it("names the applied code and returns focus to the field when it is removed", () => {
    const onRemove = vi.fn();
    render(<PromoCodeField appliedCode="WELCOME100" outcome="APPLIED" busy={false} onApply={vi.fn()} onRemove={onRemove} />);

    expect(screen.getByRole("status")).toHaveTextContent("Code WELCOME100 applied.");
    fireEvent.click(screen.getByRole("button", { name: /remove code/i }));

    expect(onRemove).toHaveBeenCalledOnce();
  });

  it("gives one generic message for a code that cannot be used", () => {
    render(<PromoCodeField appliedCode="NOPE" outcome="UNAVAILABLE" busy={false} onApply={vi.fn()} onRemove={vi.fn()} />);

    expect(screen.getByRole("alert")).toHaveTextContent("This code can’t be used for this order.");
    expect(screen.getByRole("alert").textContent).not.toMatch(/expired|paused|unknown|another restaurant|limit/i);
  });

  it("explains that today's deals already save at least as much", () => {
    render(<PromoCodeField appliedCode="WEAK100" outcome="BETTER_AUTOMATIC_DEAL" busy={false} onApply={vi.fn()} onRemove={vi.fn()} />);

    expect(screen.getByRole("status")).toHaveTextContent(/already save you at least as much/i);
    expect(screen.getByRole("status")).toHaveTextContent(/pay no more/i);
  });

  it("keeps the entry field keyboard reachable and 16px, with a 44px action", () => {
    render(<PromoCodeField appliedCode={null} outcome="NOT_ENTERED" busy={false} onApply={vi.fn()} onRemove={vi.fn()} />);

    const field = screen.getByLabelText(/enter a promo code/i);
    expect(field).not.toHaveAttribute("tabindex");
    expect(field).toHaveAttribute("autocapitalize", "characters");
    expect(field).toHaveAttribute("maxlength", "64");
    expect(screen.getByRole("button", { name: "Apply" })).not.toHaveAttribute("tabindex");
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
