import { readFileSync } from "node:fs";
import { resolve } from "node:path";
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
const TAB_ID = "21212121-2121-4121-8121-212121212121";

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

/** The floor is chosen in a dialog, from the trigger in the action rail that names the chosen table. */
function openTables(trigger: string | RegExp = /^Choose table|^Table/) {
  fireEvent.click(screen.getByRole("button", { name: trigger }));
  return screen.getByRole("dialog", { name: "Choose a table" });
}

function closeTables() {
  fireEvent.click(within(screen.getByRole("dialog", { name: "Choose a table" })).getByRole("button", { name: "Close" }));
}

/** The menu tiles, scoped away from the receipt, whose stepper buttons also name the product. */
function tile(name: RegExp) {
  return within(screen.getByRole("list", { name: "Menu items" })).getByRole("button", { name });
}

/** A counter-sized screen, which is the one the receipt and the action rail are laid out for. */
function stubWideViewport() {
  vi.stubGlobal("matchMedia", (query: string) => ({
    matches: query === "(min-width: 900px)",
    media: query,
    onchange: null,
    addEventListener: () => {},
    removeEventListener: () => {},
    addListener: () => {},
    removeListener: () => {},
    dispatchEvent: () => false,
  }));
}

function bodyOf(call = -1) {
  return JSON.parse(String(fetchMock.mock.calls.at(call)?.[1]?.body)) as Record<string, unknown>;
}

beforeEach(() => {
  fetchMock.mockReset();
  // The counter keeps its cart in session storage so a reload comes back with the lines the cashier keyed. One
  // jsdom serves every case in this file, so each one starts at a terminal nobody has keyed anything into yet.
  window.sessionStorage.clear();
  vi.stubGlobal("fetch", fetchMock);
  vi.stubGlobal("crypto", { ...globalThis.crypto, randomUUID: vi.fn(() => REQUEST_KEY) });
});

afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

describe("the counter screen", () => {
  it("asks which table only for a dine-in order", async () => {
    await openWorkspace();

    // On narrow screens (default test viewport), the table button is in the order sheet, not visible until opened
    openOrder();
    expect(screen.queryByRole("button", { name: /^Choose table|^Table/ })).not.toBeInTheDocument();
    closeOrder();

    fireEvent.click(screen.getByRole("radio", { name: "Dine-in" }));

    // After switching to dine-in, open the order sheet to find the table button
    openOrder();
    openTables();
    expect(screen.getByRole("group", { name: "Table" })).toBeInTheDocument();
    expect(screen.getByRole("radio", { name: "Table 04" })).toBeInTheDocument();
    closeTables();
    expect(screen.getByText("Served at a table, so the restaurant's service charge applies.")).toBeInTheDocument();

    fireEvent.click(screen.getByRole("radio", { name: "Takeout" }));

    expect(screen.queryByRole("button", { name: /^Choose table|^Table/ })).not.toBeInTheDocument();
    expect(screen.getByText("Carried out from the counter. No service charge.")).toBeInTheDocument();
  });

  it("will not create a dine-in order until a table is named", async () => {
    await openWorkspace();
    fireEvent.click(screen.getByRole("radio", { name: "Dine-in" }));
    fireEvent.click(tile(/Barako coffee/));
    openOrder();

    expect(screen.getByRole("button", { name: /^Pay ₱/ })).toBeDisabled();
    expect(screen.getByText("Choose a table before creating this order.")).toBeInTheDocument();

    // Open tables from within the order sheet
    openTables();
    fireEvent.click(screen.getByRole("radio", { name: "Table 04" }));
    // Re-open the order sheet after table selection
    openOrder();

    expect(screen.getByRole("button", { name: /^Pay ₱/ })).toBeEnabled();
  });

  it("adds a one-tap item and totals the menu value, saying whose figure that is", async () => {
    await openWorkspace();

    fireEvent.click(tile(/Barako coffee/));
    fireEvent.click(tile(/Barako coffee/));

    // The bar along the bottom keeps the count and the menu value in view while the sheet is closed.
    expect(screen.getByRole("button", { name: /^This order/ })).toHaveTextContent("2 items");
    expect(screen.getByTestId("order-entry-bar-total")).toHaveTextContent("₱180.00");

    openOrder();
    fireEvent.click(screen.getByRole("button", { name: "One more Barako coffee" }));

    expect(screen.getByTestId("order-entry-preview-total")).toHaveTextContent("₱270.00");
    expect(screen.getByText(/Discounts, VAT and service charge calculated at checkout/)).toBeInTheDocument();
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

  it("lists every table of a large floor as a tile, with no search, and marks the chosen one", async () => {
    const floor = Array.from({ length: 40 }, (_, index) => ({ ...TABLES[0], id: `55555555-5555-4555-8555-${String(index).padStart(12, "0")}`, label: `Table ${index + 1}` }));
    await openWorkspace(PRODUCTS, floor);
    fireEvent.click(screen.getByRole("radio", { name: "Dine-in" }));
    // Open the order sheet to access the table button on narrow screens
    openOrder();
    openTables();

    expect(screen.getAllByRole("radio", { name: /^Table / })).toHaveLength(40);
    expect(screen.queryByRole("searchbox", { name: "Find a table" })).not.toBeInTheDocument();
    expect(screen.queryByTestId("order-entry-table-check")).not.toBeInTheDocument();

    // Naming the table is the only thing to do here, so choosing closes the dialog and the button carries the choice.
    fireEvent.click(screen.getByRole("radio", { name: "Table 37" }));

    expect(screen.queryByRole("dialog", { name: "Choose a table" })).not.toBeInTheDocument();
    // Re-open order sheet to find the button with the chosen table
    openOrder();
    openTables("Table 37");
    // The chosen tile carries a check as well as the fill, and only that tile does.
    expect(screen.getByTestId("order-entry-table-check").closest("label")).toHaveTextContent("Table 37");
  });

  it("makes a product with a required group choose from it before the line is added", async () => {
    await openWorkspace();
    fireEvent.click(screen.getByRole("button", { name: "Mains" }));
    fireEvent.click(tile(/Pork adobo/));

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
    fireEvent.click(tile(/Barako coffee/));
    openOrder();
    // Click the note button to reveal the note input
    fireEvent.click(screen.getByRole("button", { name: /Add kitchen note for Barako coffee/ }));
    fireEvent.change(screen.getByLabelText("Note for Barako coffee"), { target: { value: "extra hot" } });
    fireEvent.change(screen.getByLabelText("Promo code"), { target: { value: " MERIENDA " } });
    fetchMock.mockReturnValueOnce(json(created(), 201));

    fireEvent.click(screen.getByRole("button", { name: /^Pay ₱/ }));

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
    fireEvent.click(tile(/Barako coffee/));
    fetchMock.mockReturnValueOnce(problem("product-sold-out"));
    openOrder();

    fireEvent.click(screen.getByRole("button", { name: /^Pay ₱/ }));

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

describe("the counter screen on a counter-sized display", () => {
  it("integrates the terminal home and account controls into the POS control bar", () => {
    const stylesheet = readFileSync(resolve(process.cwd(), "src/styles/order-entry.css"), "utf8");

    expect(stylesheet).toMatch(/\.qh-shell:has\(\.qoe-page\) > \.qh-bar\s*{[^}]*display:\s*contents;/);
    expect(stylesheet).toMatch(/\.qh-shell:has\(\.qoe-page\) > \.qh-bar \.qh-brand\s*{[^}]*position:\s*fixed;/);
    expect(stylesheet).toMatch(/\.qh-shell:has\(\.qoe-page\) > \.qh-bar \.qh-bar__actions\s*{[^}]*position:\s*fixed;/);
    expect(stylesheet).toMatch(/\.qh-shell:has\(\.qoe-page\) \.qoe-bar\s*{[^}]*padding-inline:[^;]+;/);
    expect(stylesheet).toMatch(/\.qh-shell:has\(\.qoe-page\) \.qoe-bar\s*{[^}]*background:\s*#1f2426;/);
  });

  it("keeps the current-order lines scrollable without showing a scrollbar", () => {
    const stylesheet = readFileSync(resolve(process.cwd(), "src/styles/order-entry.css"), "utf8");

    expect(stylesheet).toMatch(/\.qoe-cart__lines\s*{[^}]*overflow-y:\s*auto;[^}]*scrollbar-width:\s*none;/);
    expect(stylesheet).toMatch(/\.qoe-cart__lines::-webkit-scrollbar\s*{[^}]*display:\s*none;/);
  });

  beforeEach(stubWideViewport);

  it("keeps the order as a receipt beside the menu, with no sheet to open", async () => {
    await openWorkspace();

    fireEvent.click(tile(/Barako coffee/));

    expect(screen.getByRole("heading", { level: 2, name: "Current order" })).toBeInTheDocument();
    expect(screen.getByTestId("order-entry-line")).toHaveTextContent("Barako coffee");
    expect(screen.getByTestId("order-entry-preview-total")).toHaveTextContent("₱90.00");
    expect(screen.getByRole("button", { name: "Pay ₱90.00" })).toBeEnabled();
    // The order bar and its sheet are the narrow fallback, so neither is mounted beside the receipt.
    expect(screen.queryByRole("button", { name: /^This order/ })).not.toBeInTheDocument();
    expect(screen.queryByTestId("order-entry-bar-total")).not.toBeInTheDocument();
  });

  it("says on a product's own tile how many of it the order already holds", async () => {
    await openWorkspace();

    fireEvent.click(tile(/Barako coffee/));
    fireEvent.click(tile(/Barako coffee/));

    expect(tile(/Barako coffee/)).toHaveAccessibleName(/2 on this order/);
    expect(tile(/Pork adobo/)).not.toHaveAccessibleName(/on this order/);
  });

  it("empties the cart from Clear order in the rail", async () => {
    await openWorkspace();
    fireEvent.click(tile(/Barako coffee/));

    fireEvent.click(screen.getByRole("button", { name: "Clear order" }));

    expect(screen.getByText("Tap an item to start this order.")).toBeInTheDocument();
    expect(screen.queryByTestId("order-entry-line")).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Clear order" })).toBeDisabled();
    expect(screen.getByRole("button", { name: "Pay ₱0.00" })).toBeDisabled();
  });

  it("highlights the matching cart line on each product tap, re-triggering on repeat clicks", async () => {
    await openWorkspace();

    fireEvent.click(tile(/Barako coffee/));
    // The line should be highlighted after adding
    const line = screen.getByTestId("order-entry-line");
    expect(line).toHaveClass("qoe-cart__line--highlighted");

    // Repeat click on the same product — quantity increases and highlight re-triggers
    fireEvent.click(tile(/Barako coffee/));
    expect(screen.getByTestId("order-entry-line")).toHaveClass("qoe-cart__line--highlighted");
    // Verify quantity increased (2 items in cart now)
    expect(screen.getByTestId("order-entry-preview-total")).toHaveTextContent("₱180.00");
  });
});

/** The tab a cashier is keying a round on, with one round already on it. */
function tab(overrides: Record<string, unknown> = {}) {
  return {
    id: TAB_ID,
    tabNumber: 7,
    tableLabel: "Table 12",
    status: "OPEN",
    closedReason: null,
    openedAt: "2026-03-23T12:00:00Z",
    closedAt: null,
    flaggedAt: null,
    roundCount: 1,
    shareCount: 0,
    paidShareCount: 0,
    amountDueCentavos: 9_000,
    paidCentavos: 0,
    unpaidCentavos: 0,
    currency: "PHP",
    serviceChargeRateBasisPoints: 0,
    serviceChargeCentavos: 0,
    grossCentavos: 9_000,
    merchantDiscountCentavos: 0,
    payableCentavos: 9_000,
    split: null,
    shares: [],
    rounds: [{
      orderId: "23232323-2323-4323-8323-232323232323",
      publicId: "24242424-2424-4424-8424-242424242424",
      orderNumber: "A-001",
      roundSequence: 1,
      chairLabel: null,
      status: "NEW",
      placedAt: "2026-03-23T12:05:00Z",
      netCentavos: 9_000,
      lines: [{
        orderItemId: "25252525-2525-4525-8525-252525252525",
        name: "Barako coffee",
        quantity: 1,
        unitPriceCentavos: 9_000,
        note: null,
        lineTotalCentavos: 9_000,
        merchantDiscountCentavos: 0,
        netLineTotalCentavos: 9_000,
        promotionLabel: null,
        bundleLabel: null,
        modifiers: [],
        cancelledQuantity: 0,
      }],
      cancellable: true,
    }],
    ...overrides,
  };
}

/** Routes the two catalog reads and the tab read; the table list is deliberately not one of them. */
function routeRoundMode(loadedTab: unknown = tab()) {
  fetchMock.mockImplementation((input) => {
    const url = String(input);
    if (url.startsWith("/api/catalog/categories")) return json(page(CATEGORIES));
    if (url.startsWith("/api/catalog/products")) return json(page(PRODUCTS));
    if (url === `/api/tabs/${TAB_ID}`) return json(loadedTab);
    return json({ title: "unexpected" }, 500);
  });
}

async function openRoundWorkspace(loadedTab: unknown = tab()) {
  routeRoundMode(loadedTab);
  render(<OrderEntryWorkspace tabId={TAB_ID} />);
  await screen.findByRole("navigation", { name: "Menu categories" });
}

describe("the counter screen in round mode", () => {
  beforeEach(stubWideViewport);

  it("fixes the header to the tab and offers no channel or table to choose", async () => {
    await openRoundWorkspace();

    expect(screen.getByTestId("order-entry-tab")).toHaveTextContent("Tab 7 · Table 12");
    expect(screen.queryByRole("radio", { name: "Dine-in" })).not.toBeInTheDocument();
    expect(screen.queryByRole("radio", { name: "Takeout" })).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /^Choose table|^Table/ })).not.toBeInTheDocument();
    expect(screen.getByRole("heading", { level: 2, name: "This round" })).toBeInTheDocument();
    expect(screen.getByText(/goes on the table's tab and is cooked now/)).toBeInTheDocument();
    // The table list is the one read this screen does not make: the tab fixes the table.
    expect(fetchMock.mock.calls.some(([input]) => String(input).startsWith("/api/tables/list"))).toBe(false);
  });

  it("ends in Send round to kitchen and carries no cash, receipt or discount control", async () => {
    await openRoundWorkspace();
    fireEvent.click(tile(/Barako coffee/));

    expect(screen.getByRole("button", { name: "Send round to kitchen · ₱90.00" })).toBeEnabled();
    expect(screen.queryByRole("button", { name: /^Pay ₱/ })).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Take cash" })).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "View receipt" })).not.toBeInTheDocument();
    // A claim belongs to the share its holder pays, which is where the split dialog attaches it.
    expect(screen.queryByRole("button", { name: /discount/i })).not.toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Back to tab" })).toHaveAttribute("href", `/tabs?tab=${TAB_ID}`);
  });

  it("sends the cart as a round and reads back what the tab now holds, with nothing paid", async () => {
    await openRoundWorkspace();
    fireEvent.click(tile(/Barako coffee/));
    fireEvent.change(screen.getByLabelText("Promo code"), { target: { value: " MERIENDA " } });
    fetchMock.mockReturnValueOnce(json(tab({
      roundCount: 2,
      amountDueCentavos: 18_000,
      rounds: [...tab().rounds, { ...tab().rounds[0], orderId: "26262626-2626-4626-8626-262626262626", publicId: "27272727-2727-4727-8727-272727272727", orderNumber: "A-002", roundSequence: 2 }],
    }), 201));

    fireEvent.click(screen.getByRole("button", { name: /^Send round to kitchen/ }));

    await screen.findByTestId("order-entry-sent");
    const call = fetchMock.mock.calls.at(-1);
    expect(String(call?.[0])).toBe(`/api/tabs/${TAB_ID}/rounds`);
    expect(bodyOf()).toEqual({
      clientRequestId: REQUEST_KEY,
      items: [{ productId: COFFEE, quantity: 1 }],
      promoCode: "MERIENDA",
    });
    expect(screen.getByText(/Round 2 is with the kitchen/)).toBeInTheDocument();
    expect(screen.getByTestId("order-entry-tab-total")).toHaveTextContent("₱180.00");
    expect(screen.getByText("Nothing is paid yet. The table pays when the bill is split.")).toBeInTheDocument();
  });

  it("offers another round and a way back to the bill once the round is with the kitchen", async () => {
    await openRoundWorkspace();
    fireEvent.click(tile(/Barako coffee/));
    fetchMock.mockReturnValueOnce(json(tab({ roundCount: 2 }), 201));
    fireEvent.click(screen.getByRole("button", { name: /^Send round to kitchen/ }));
    await screen.findByTestId("order-entry-sent");

    expect(screen.getByRole("link", { name: "Back to tab" })).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Add another round" }));

    expect(screen.queryByTestId("order-entry-sent")).not.toBeInTheDocument();
    expect(screen.getByText("Tap an item to start this order.")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Send round to kitchen · ₱0.00" })).toBeDisabled();
  });

  it("says a refused round in the round screen's own words and sends no second one", async () => {
    await openRoundWorkspace();
    fireEvent.click(tile(/Barako coffee/));
    fetchMock.mockReturnValueOnce(problem("tab-settling"));

    fireEvent.click(screen.getByRole("button", { name: /^Send round to kitchen/ }));

    await waitFor(() => expect(screen.getByRole("alert")).toHaveTextContent("This table has asked for the bill. Pay the shares or cancel the split before adding more food."));
    expect(screen.queryByTestId("order-entry-sent")).not.toBeInTheDocument();
  });

  it("keeps one request key across a retry of the same round, so the API sees a replay", async () => {
    await openRoundWorkspace();
    fireEvent.click(tile(/Barako coffee/));
    fetchMock.mockReturnValueOnce(problem("staff-unavailable", 503));
    fireEvent.click(screen.getByRole("button", { name: /^Send round to kitchen/ }));
    await waitFor(() => expect(screen.getByRole("alert")).toBeInTheDocument());

    fetchMock.mockReturnValueOnce(json(tab({ roundCount: 2 }), 201));
    fireEvent.click(screen.getByRole("button", { name: /^Send round to kitchen/ }));

    await screen.findByTestId("order-entry-sent");
    const sends = fetchMock.mock.calls.filter(([input]) => String(input) === `/api/tabs/${TAB_ID}/rounds`);
    expect(sends).toHaveLength(2);
    expect(sends.map(([, init]) => JSON.parse(String(init?.body)).clientRequestId)).toEqual([REQUEST_KEY, REQUEST_KEY]);
  });
});
