import { fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { CartProvider, useCart } from "../cart/CartProvider";
import { INASAL_ID, RICE_ID, SCENE, SISIG_ID, SOUP_ID, TEA_ID, menu } from "../menu/menu.fixture";
import type { PublicMenu } from "../menu/menu-model";
import { BundleBuilder } from "./BundleBuilder";
import type { PublicPromotion } from "./promotion-schema";

const PROMOTION_ID = "11111111-1111-4111-8111-111111111111";
const BUNDLE_PRICE = 18000;

function bundleDeal(overrides: Partial<NonNullable<PublicPromotion["bundle"]>> = {}): PublicPromotion {
  return {
    name: "Barkada Meal",
    type: "BUNDLE",
    offer: "Bundle for ₱180",
    appliesTo: "SELECTED_ITEMS",
    minimumSpendCentavos: 0,
    maximumDiscountCentavos: null,
    activeNow: true,
    endsAt: "2026-12-31T16:00:00Z",
    windowsToday: [],
    bundle: {
      promotionId: PROMOTION_ID,
      revision: 3,
      bundlePriceCentavos: BUNDLE_PRICE,
      groups: [
        { position: 0, name: "Main", requiredQuantity: 1, productIds: [SISIG_ID, INASAL_ID] },
        { position: 1, name: "Drink", requiredQuantity: 1, productIds: [TEA_ID] },
      ],
      ...overrides,
    },
  };
}

/** Shows what the cart holds, so a bundle the diner added can be read back. */
function CartProbe() {
  const cart = useCart();
  return (
    <output data-testid="cart">
      {JSON.stringify({ bundles: cart.bundles, items: cart.items.length, total: cart.totalCentavos })}
    </output>
  );
}

function renderBuilder(deal = bundleDeal(), source: PublicMenu = menu) {
  const onClose = vi.fn();
  const view = render(
    <CartProvider scene={SCENE} menuVersion={source.menuVersion}>
      <BundleBuilder deal={deal} menu={source} scene={SCENE} onClose={onClose} />
      <CartProbe />
    </CartProvider>,
  );
  return { onClose, ...view };
}

const cartState = () => JSON.parse(screen.getByTestId("cart").textContent ?? "{}") as { bundles: { promotionId: string; revision: number; priceCentavos: number; groups: { groupPosition: number; items: { productId: string; selectedModifiers: { optionId: string }[] }[] }[] }[]; items: number; total: number };
const addButton = () => screen.getByRole("button", { name: /add bundle/i });
/** The footer's own live region, which is the one that counts the diner's progress. */
const progress = () => screen.getAllByRole("status").find((region) => /choices made|Ready to add/.test(region.textContent ?? ""))!;

afterEach(() => {
  window.sessionStorage.clear();
});

describe("BundleBuilder", () => {
  it("names the bundle, its published price, and one picker per unit of every choice", () => {
    renderBuilder();

    expect(screen.getByRole("heading", { name: "Barkada Meal" })).toBeInTheDocument();
    expect(screen.getByText("Bundle price")).toBeInTheDocument();
    expect(screen.getByText("₱180.00")).toBeInTheDocument();
    expect(screen.getByRole("heading", { name: "Main", level: 3 })).toBeInTheDocument();
    expect(screen.getByRole("heading", { name: "Drink", level: 3 })).toBeInTheDocument();
    expect(screen.getByLabelText(/choose your main/i)).toBeInTheDocument();
    expect(screen.getByLabelText(/choose your drink/i)).toBeInTheDocument();
    expect(screen.getByText(/charged on top of the bundle price/i)).toBeInTheDocument();
    expect(progress()).toHaveTextContent("0 of 2 choices made");
    expect(addButton()).toBeDisabled();
  });

  it("offers only the products its own choice allows", () => {
    renderBuilder();

    const main = screen.getByLabelText(/choose your main/i);
    expect(within(main).getAllByRole("option").map((option) => option.textContent))
      .toEqual(["Choose one", "Pork sisig", "Chicken inasal"]);
    const drink = screen.getByLabelText(/choose your drink/i);
    expect(within(drink).getAllByRole("option").map((option) => option.textContent))
      .toEqual(["Choose one", "Iced tea"]);
  });

  it("counts progress, requires every choice, and only then adds the bundle at its published price", () => {
    const { onClose } = renderBuilder();

    fireEvent.change(screen.getByLabelText(/choose your main/i), { target: { value: INASAL_ID } });
    expect(progress()).toHaveTextContent("1 of 2 choices made");
    expect(addButton()).toBeDisabled();

    fireEvent.change(screen.getByLabelText(/choose your drink/i), { target: { value: TEA_ID } });
    expect(progress()).toHaveTextContent("Ready to add");
    expect(addButton()).toBeEnabled();
    expect(addButton()).toHaveTextContent("₱180.00");
    expect(screen.getByText(/Normally ₱210.00/)).toBeInTheDocument();

    fireEvent.click(addButton());

    const state = cartState();
    expect(onClose).toHaveBeenCalledOnce();
    expect(state.items).toBe(0);
    expect(state.bundles).toHaveLength(1);
    expect(state.bundles[0]!.promotionId).toBe(PROMOTION_ID);
    expect(state.bundles[0]!.revision).toBe(3);
    expect(state.bundles[0]!.priceCentavos).toBe(BUNDLE_PRICE);
    expect(state.bundles[0]!.groups.map((group) => group.items.map((item) => item.productId)))
      .toEqual([[INASAL_ID], [TEA_ID]]);
    expect(state.total).toBe(BUNDLE_PRICE);
  });

  it("asks for a dish's own required choice before the bundle may be added", () => {
    const deal = bundleDeal({
      groups: [
        { position: 0, name: "Main", requiredQuantity: 1, productIds: [SISIG_ID] },
        { position: 1, name: "Drink", requiredQuantity: 1, productIds: [TEA_ID] },
      ],
    });
    renderBuilder(deal);

    fireEvent.change(screen.getByLabelText(/choose your main/i), { target: { value: SISIG_ID } });
    fireEvent.change(screen.getByLabelText(/choose your drink/i), { target: { value: TEA_ID } });

    expect(screen.getByText(/still needed: size/i)).toBeInTheDocument();
    expect(addButton()).toBeDisabled();

    fireEvent.click(screen.getByRole("radio", { name: /large/i }));

    expect(addButton()).toBeEnabled();
    expect(addButton()).toHaveTextContent("₱210.00");
    fireEvent.click(addButton());
    expect(cartState().total).toBe(BUNDLE_PRICE + 3000);
  });

  it("charges a chosen option on top of the bundle price and keeps it with its own line", () => {
    const deal = bundleDeal({
      groups: [
        { position: 0, name: "Main", requiredQuantity: 1, productIds: [INASAL_ID] },
        { position: 1, name: "Drink", requiredQuantity: 1, productIds: [TEA_ID] },
      ],
    });
    renderBuilder(deal);

    fireEvent.change(screen.getByLabelText(/choose your main/i), { target: { value: INASAL_ID } });
    fireEvent.change(screen.getByLabelText(/choose your drink/i), { target: { value: TEA_ID } });
    fireEvent.click(screen.getByRole("checkbox", { name: /extra rice/i }));

    expect(addButton()).toHaveTextContent("₱205.00");
    fireEvent.click(addButton());

    const state = cartState();
    expect(state.total).toBe(BUNDLE_PRICE + 2500);
    expect(state.bundles[0]!.groups[0]!.items[0]!.selectedModifiers).toHaveLength(1);
  });

  it("asks for every unit of a choice that includes several", () => {
    const deal = bundleDeal({
      groups: [
        { position: 0, name: "Main", requiredQuantity: 1, productIds: [INASAL_ID] },
        { position: 1, name: "Drinks", requiredQuantity: 2, productIds: [TEA_ID] },
      ],
    });
    renderBuilder(deal);

    expect(screen.getByLabelText("Drinks 1")).toBeInTheDocument();
    expect(screen.getByLabelText("Drinks 2")).toBeInTheDocument();

    fireEvent.change(screen.getByLabelText(/choose your main/i), { target: { value: INASAL_ID } });
    fireEvent.change(screen.getByLabelText("Drinks 1"), { target: { value: TEA_ID } });
    expect(addButton()).toBeDisabled();
    fireEvent.change(screen.getByLabelText("Drinks 2"), { target: { value: TEA_ID } });

    expect(addButton()).toBeEnabled();
    fireEvent.click(addButton());
    expect(cartState().bundles[0]!.groups[1]!.items.map((item) => item.productId)).toEqual([TEA_ID, TEA_ID]);
  });

  it("says plainly when a choice has nothing the menu can fill", () => {
    const deal = bundleDeal({
      groups: [
        { position: 0, name: "Main", requiredQuantity: 1, productIds: [INASAL_ID] },
        { position: 1, name: "Dessert", requiredQuantity: 1, productIds: ["00000000-0000-4000-8000-000000000777"] },
      ],
    });
    renderBuilder(deal);

    expect(screen.getByText(/nothing in this choice is available right now/i)).toBeInTheDocument();
    fireEvent.change(screen.getByLabelText(/choose your main/i), { target: { value: INASAL_ID } });
    expect(addButton()).toBeDisabled();
  });

  it("leaves a dish the menu cannot sell out of its choice", () => {
    const deal = bundleDeal({
      groups: [
        { position: 0, name: "Main", requiredQuantity: 1, productIds: [INASAL_ID, SOUP_ID] },
        { position: 1, name: "Drink", requiredQuantity: 1, productIds: [TEA_ID] },
      ],
    });
    renderBuilder(deal);

    const main = screen.getByLabelText(/choose your main/i);
    expect(within(main).getAllByRole("option").map((option) => option.textContent))
      .toEqual(["Choose one", "Chicken inasal"]);
  });

  it("keeps every control keyboard reachable with no positive tab order", () => {
    renderBuilder();

    const selects = screen.getAllByRole("combobox");
    expect(selects).toHaveLength(2);
    for (const select of selects) {
      expect(select).not.toHaveAttribute("tabindex");
      expect(select).toHaveClass("qd-focusable");
      expect(select).toHaveAccessibleName();
    }
    expect(addButton()).not.toHaveAttribute("tabindex");
    expect(screen.getByRole("button", { name: /close/i })).not.toHaveAttribute("tabindex");
  });

  it("renders nothing for a deal that is not a bundle", () => {
    const { container } = renderBuilder({ ...bundleDeal(), bundle: null });

    expect(container.querySelector(".cm-bundle__price")).toBeNull();
    expect(screen.queryByRole("button", { name: /add bundle/i })).not.toBeInTheDocument();
  });

  it("never sends a price: a bundle carries only the campaign, its revision and the chosen ids", () => {
    renderBuilder();

    fireEvent.change(screen.getByLabelText(/choose your main/i), { target: { value: RICE_ID } });
    fireEvent.change(screen.getByLabelText(/choose your main/i), { target: { value: INASAL_ID } });
    fireEvent.change(screen.getByLabelText(/choose your drink/i), { target: { value: TEA_ID } });
    fireEvent.click(addButton());

    const bundle = cartState().bundles[0]!;
    expect(Object.keys(bundle).sort()).toEqual(["groups", "instanceId", "name", "priceCentavos", "promotionId", "revision"]);
    expect(bundle.groups.flatMap((group) => group.items).every((item) => typeof item.productId === "string")).toBe(true);
  });
});
