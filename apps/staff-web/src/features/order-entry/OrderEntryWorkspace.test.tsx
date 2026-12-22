import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { OrderEntryWorkspace } from "./OrderEntryWorkspace";

const fetchMock = vi.fn<typeof fetch>();
const REQUEST_KEY = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const DRINKS = "11111111-1111-4111-8111-111111111111";
const MAINS = "22222222-2222-4222-8222-222222222222";
const COFFEE = "33333333-3333-4333-8333-333333333333";
const ADOBO = "44444444-4444-4444-8444-444444444444";
const TABLE = "55555555-5555-4555-8555-555555555555";
const ORDER = "66666666-6666-4666-8666-666666666666";
const SIZE_GROUP = "77777777-7777-4777-8777-777777777777";
const REGULAR = "88888888-8888-4888-8888-888888888888";
const LARGE = "99999999-9999-4999-8999-999999999999";

const json = (body: unknown, status = 200) => Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));
const problem = (code: string, status = 409) =>
  Promise.resolve(new Response(JSON.stringify({ type: `urn:quickdish:problem:${code}`, title: "Refused", status }), { status, headers: { "content-type": "application/problem+json" } }));

const page = (items: unknown[]) => ({ items, page: 0, size: 100, totalElements: items.length, totalPages: 1 });

const CATEGORIES = [
  { id: DRINKS, name: "Drinks", position: 0, available: true, stationId: null, stationName: null },
  { id: MAINS, name: "Mains", position: 1, available: true, stationId: null, stationName: null },
];

const SIZE = {
  id: SIZE_GROUP,
  name: "Size",
  minSelections: 1,
  maxSelections: 1,
  required: true,
  position: 0,
  options: [
    { id: REGULAR, name: "Regular", priceDeltaCentavos: 0, position: 0, available: true },
    { id: LARGE, name: "Large", priceDeltaCentavos: 2000, position: 1, available: true },
  ],
};

function product(overrides: Record<string, unknown> = {}) {
  return {
    id: COFFEE,
    categoryId: DRINKS,
    name: "Barako coffee",
    priceCentavos: 9000,
    currency: "PHP",
    taxTreatment: "VATABLE",
    statutoryDiscountEligible: true,
    position: 0,
    available: true,
    chefRecommended: false,
    lowStock: false,
    soldOut: false,
    modifierGroups: [],
    ...overrides,
  };
}

const PRODUCTS = [product(), product({ id: ADOBO, categoryId: MAINS, name: "Pork adobo", priceCentavos: 25_000, position: 0, modifierGroups: [SIZE] })];

const TABLES = [{
  id: TABLE,
  label: "Table 04",
  active: true,
  tokenIssuedAt: "2026-03-23T01:00:00Z",
  tokenExpiresAt: null,
  createdAt: "2026-03-23T01:00:00Z",
  chairCount: 4,
  enabledChairCount: 4,
  chairs: [],
}];

function created(overrides: Record<string, unknown> = {}) {
  return {
    orderId: ORDER,
    orderNumber: "20260323-0007",
    status: "AWAITING_PAYMENT",
    channel: "TAKEOUT",
    tableLabel: "Counter",
    payableCentavos: 34_000,
    serviceChargeCentavos: 0,
    amountDueCentavos: 34_000,
    calculation: {
      grossCentavos: 34_000,
      merchantDiscountCentavos: 0,
      postPromotionGrossCentavos: 34_000,
      eligibleGrossCentavos: 34_000,
      eligibleBaseCentavos: 34_000,
      vatExemptCentavos: 0,
      discountCentavos: 0,
      nonEligibleCentavos: 0,
      payableCentavos: 34_000,
      serviceChargeRateBasisPoints: 0,
      serviceChargeCentavos: 0,
      amountDueCentavos: 34_000,
      selection: null,
    },
    claimStatus: null,
    replayed: false,
    ...overrides,
  };
}

function routeCatalog(products: unknown[] = PRODUCTS, tables: unknown[] = TABLES) {
  fetchMock.mockImplementation((input) => {
    const url = String(input);
    if (url.startsWith("/api/catalog/categories")) return json(page(CATEGORIES));
    if (url.startsWith("/api/catalog/products")) return json(page(products));
    if (url.startsWith("/api/tables/list")) return json(page(tables));
    return json({ title: "unexpected" }, 500);
  });
}

async function openWorkspace(products: unknown[] = PRODUCTS, tables: unknown[] = TABLES) {
  routeCatalog(products, tables);
  render(<OrderEntryWorkspace />);
  await screen.findByRole("navigation", { name: "Menu categories" });
}

/** "This order" is a sheet opened from the bar along the bottom of the screen. */
function openOrder() {
  fireEvent.click(screen.getByRole("button", { name: /^This order/ }));
  return screen.getByRole("dialog", { name: "This order" });
}

function closeOrder() {
  fireEvent.click(within(screen.getByRole("dialog", { name: "This order" })).getByRole("button", { name: "Close" }));
}

function bodyOf(call = -1) {
  return JSON.parse(String(fetchMock.mock.calls.at(call)?.[1]?.body)) as Record<string, unknown>;
}

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  vi.stubGlobal("crypto", { ...globalThis.crypto, randomUUID: vi.fn(() => REQUEST_KEY) });
});

afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

describe("the counter screen", () => {
  it("asks which table only for a dine-in order", async () => {
    await openWorkspace();

    expect(screen.queryByRole("group", { name: "Table" })).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole("radio", { name: "Dine-in" }));

    expect(screen.getByRole("group", { name: "Table" })).toBeInTheDocument();
    expect(screen.getByRole("radio", { name: "Table 04" })).toBeInTheDocument();
    expect(screen.getByText("Served at a table, so the restaurant's service charge applies.")).toBeInTheDocument();

    fireEvent.click(screen.getByRole("radio", { name: "Takeout" }));

    expect(screen.queryByRole("group", { name: "Table" })).not.toBeInTheDocument();
    expect(screen.getByText("Carried out from the counter. No service charge.")).toBeInTheDocument();
  });

  it("will not create a dine-in order until a table is named", async () => {
    await openWorkspace();
    fireEvent.click(screen.getByRole("radio", { name: "Dine-in" }));
    fireEvent.click(screen.getByRole("button", { name: /Barako coffee/ }));
    openOrder();

    expect(screen.getByRole("button", { name: "Create order" })).toBeDisabled();
    expect(screen.getByText("Choose a table before creating this order.")).toBeInTheDocument();

    closeOrder();
    fireEvent.click(screen.getByRole("radio", { name: "Table 04" }));
    openOrder();

    expect(screen.getByRole("button", { name: "Create order" })).toBeEnabled();
  });

  it("adds a one-tap item and totals the menu value, saying whose figure that is", async () => {
    await openWorkspace();

    fireEvent.click(screen.getByRole("button", { name: /Barako coffee/ }));
    fireEvent.click(screen.getByRole("button", { name: /Barako coffee/ }));

    // The bar along the bottom keeps the count and the menu value in view while the sheet is closed.
    expect(screen.getByRole("button", { name: /^This order/ })).toHaveTextContent("2 items");
    expect(screen.getByTestId("order-entry-bar-total")).toHaveTextContent("₱180.00");

    openOrder();
    fireEvent.click(screen.getByRole("button", { name: "One more Barako coffee" }));

    expect(screen.getByTestId("order-entry-preview-total")).toHaveTextContent("₱270.00");
    expect(screen.getByText(/worked out by QuickDish when the/)).toBeInTheDocument();
  });

  it("finds an item across every category from the menu search", async () => {
    await openWorkspace();
    fireEvent.click(screen.getByRole("button", { name: "Drinks" }));
    expect(screen.queryByRole("button", { name: /Pork adobo/ })).not.toBeInTheDocument();

    fireEvent.change(screen.getByRole("searchbox", { name: "Search the menu" }), { target: { value: "adobo" } });

    expect(screen.getByRole("button", { name: /Pork adobo/ })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /Barako coffee/ })).not.toBeInTheDocument();

    fireEvent.change(screen.getByRole("searchbox", { name: "Search the menu" }), { target: { value: "lechon" } });
    expect(screen.getByText("No items match that search.")).toBeInTheDocument();
  });

  it("offers a table search once the floor is large", async () => {
    const floor = Array.from({ length: 40 }, (_, index) => ({ ...TABLES[0], id: `55555555-5555-4555-8555-${String(index).padStart(12, "0")}`, label: `Table ${index + 1}` }));
    await openWorkspace(PRODUCTS, floor);
    fireEvent.click(screen.getByRole("radio", { name: "Dine-in" }));

    expect(screen.getAllByRole("radio", { name: /^Table / })).toHaveLength(40);
    fireEvent.change(screen.getByRole("searchbox", { name: "Find a table" }), { target: { value: "37" } });

    expect(screen.getAllByRole("radio", { name: /^Table / })).toHaveLength(1);
    expect(screen.queryByTestId("order-entry-table-check")).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole("radio", { name: "Table 37" }));
    expect(screen.getByText("Chosen: Table 37")).toBeInTheDocument();
    // The chosen tile carries a check as well as the mint fill, and only that tile does.
    expect(screen.getByTestId("order-entry-table-check").closest("label")).toHaveTextContent("Table 37");
  });

  it("keeps the table search away from a small floor", async () => {
    await openWorkspace();
    fireEvent.click(screen.getByRole("radio", { name: "Dine-in" }));
    expect(screen.queryByRole("searchbox", { name: "Find a table" })).not.toBeInTheDocument();
  });

  it("makes a product with a required group choose from it before the line is added", async () => {
    await openWorkspace();
    fireEvent.click(screen.getByRole("button", { name: "Mains" }));
    fireEvent.click(screen.getByRole("button", { name: /Pork adobo/ }));

    const add = await screen.findByRole("button", { name: "Add · ₱250.00" });
    expect(add).toBeDisabled();
    expect(screen.getByText("Choose one.")).toBeInTheDocument();

    // The option names its own price delta, so the accessible name is the whole of it.
    fireEvent.click(screen.getByRole("radio", { name: /^Large/ }));

    fireEvent.click(screen.getByRole("button", { name: "Add · ₱270.00" }));
    openOrder();

    expect(screen.getByTestId("order-entry-preview-total")).toHaveTextContent("₱270.00");
    expect(screen.getByText("Size: Large")).toBeInTheDocument();
  });

  it("sends the cart as the contract's lines and shows the server's own amounts", async () => {
    await openWorkspace();
    fireEvent.click(screen.getByRole("button", { name: /Barako coffee/ }));
    openOrder();
    fireEvent.change(screen.getByLabelText("Note for Barako coffee"), { target: { value: "extra hot" } });
    fireEvent.change(screen.getByLabelText("Promo code"), { target: { value: " MERIENDA " } });
    fetchMock.mockReturnValueOnce(json(created(), 201));

    fireEvent.click(screen.getByRole("button", { name: "Create order" }));

    await screen.findByTestId("order-entry-created");
    expect(bodyOf()).toEqual({
      clientRequestId: REQUEST_KEY,
      channel: "TAKEOUT",
      items: [{ productId: COFFEE, quantity: 1, note: "extra hot" }],
      promoCode: "MERIENDA",
    });
    expect(screen.getByTestId("order-entry-amount-due")).toHaveTextContent("₱340.00");
    expect(screen.getByRole("button", { name: "Take cash" })).toBeEnabled();
  });

  it("says a refusal in the console's own words and charges nothing", async () => {
    await openWorkspace();
    fireEvent.click(screen.getByRole("button", { name: /Barako coffee/ }));
    fetchMock.mockReturnValueOnce(problem("product-sold-out"));
    openOrder();

    fireEvent.click(screen.getByRole("button", { name: "Create order" }));

    await waitFor(() => expect(screen.getByRole("alert")).toHaveTextContent("Something on this order is sold out."));
    expect(screen.queryByTestId("order-entry-created")).not.toBeInTheDocument();
  });

  it("shows the catalog empty state rather than a grid of no rows", async () => {
    await openWorkspace([]);

    expect(screen.getByTestId("order-entry-catalog-empty")).toBeInTheDocument();
    expect(screen.queryByRole("searchbox", { name: "Search the menu" })).not.toBeInTheDocument();
    openOrder();
    expect(screen.getByText("Tap an item to start this order.")).toBeInTheDocument();
  });
});
