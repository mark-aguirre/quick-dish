import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { TabsWorkspace } from "./TabsWorkspace";
import type { StaffTabDetail, StaffTabRound, StaffTabShare, StaffTabSummary } from "./tabs-view";

const fetchMock = vi.fn<typeof fetch>();
const REQUEST_KEY = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const TAB = "55555555-5555-4555-8555-555555555555";
const FREE_TABLE = "66666666-6666-4666-8666-666666666666";
const BUSY_TABLE = "77777777-7777-4777-8777-777777777777";
const ROUND = "88888888-8888-4888-8888-888888888888";
const ADOBO = "99999999-9999-4999-8999-999999999999";
const SHARE = "12121212-1212-4212-8212-121212121212";

const json = (body: unknown, status = 200) => Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));
const problem = (code: string, status = 409) =>
  Promise.resolve(new Response(JSON.stringify({ type: `urn:quickdish:problem:${code}`, title: "Refused", status }), { status, headers: { "content-type": "application/problem+json" } }));
const page = (items: unknown[]) => ({ items, page: 0, size: 50, totalElements: items.length, totalPages: 1 });

function round(): StaffTabRound {
  return {
    orderId: "13131313-1313-4313-8313-131313131313",
    publicId: ROUND,
    orderNumber: "A-001",
    roundSequence: 1,
    chairLabel: null,
    status: "NEW",
    placedAt: "2026-03-23T12:00:00Z",
    netCentavos: 40000,
    lines: [{
      orderItemId: ADOBO,
      name: "Adobo",
      quantity: 2,
      unitPriceCentavos: 20000,
      note: null,
      lineTotalCentavos: 40000,
      merchantDiscountCentavos: 0,
      netLineTotalCentavos: 40000,
      promotionLabel: null,
      bundleLabel: null,
      modifiers: [],
      cancelledQuantity: 0,
    }],
    cancellable: true,
  };
}

function share(overrides: Partial<StaffTabShare> = {}): StaffTabShare {
  return {
    id: SHARE,
    shareIndex: 0,
    label: "Whole bill",
    status: "PLANNED",
    payableCentavos: 40000,
    merchantDiscountCentavos: 0,
    statutoryDiscountCentavos: 0,
    serviceChargeCentavos: 0,
    amountDueCentavos: 40000,
    receiptAvailable: false,
    statutoryClaim: null,
    paymentReference: "7-S1",
    paidAt: null,
    receiptNumber: null,
    refunds: [],
    ...overrides,
  };
}

function summary(overrides: Partial<StaffTabSummary> = {}): StaffTabSummary {
  return {
    id: TAB,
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
    amountDueCentavos: 40000,
    paidCentavos: 0,
    unpaidCentavos: 0,
    currency: "PHP",
    ...overrides,
  };
}

function detail(overrides: Partial<StaffTabDetail> = {}): StaffTabDetail {
  return {
    ...summary(),
    serviceChargeRateBasisPoints: 0,
    serviceChargeCentavos: 0,
    grossCentavos: 40000,
    merchantDiscountCentavos: 0,
    payableCentavos: 40000,
    rounds: [round()],
    shares: [],
    split: null,
    ...overrides,
  };
}

/** The settling tab a whole-bill plan leaves behind: one planned share worth the whole amount. */
function settling(overrides: Partial<StaffTabDetail> = {}): StaffTabDetail {
  return detail({
    status: "SETTLING",
    shareCount: 1,
    shares: [share()],
    split: { id: "14141414-1414-4414-8414-141414141414", mode: "FULL", shareCount: 1, amountDueCentavos: 40000, shares: [] },
    ...overrides,
  });
}

const TABLES = [
  { id: FREE_TABLE, label: "Table 03", active: true, tokenIssuedAt: "2026-03-23T01:00:00Z", tokenExpiresAt: null, createdAt: "2026-03-23T01:00:00Z", chairCount: 4, enabledChairCount: 4, chairs: [] },
  { id: BUSY_TABLE, label: "Table 12", active: true, tokenIssuedAt: "2026-03-23T01:00:00Z", tokenExpiresAt: null, createdAt: "2026-03-23T01:00:00Z", chairCount: 4, enabledChairCount: 4, chairs: [] },
];

/** The reads the screen and its dialogs make, with every write left to the test that drives it. */
function routeReads(tabs: unknown[], tab: unknown = detail()) {
  fetchMock.mockImplementation((input, init) => {
    const url = String(input);
    if ((init?.method ?? "GET") === "GET") {
      if (url.startsWith("/api/tabs/list")) return json(page(tabs));
      if (url.startsWith("/api/tables/list")) return json({ items: TABLES, page: 0, size: 100, totalElements: 2, totalPages: 1 });
      if (url === `/api/tabs/${TAB}`) return json(tab);
    }
    return json({ title: "unexpected" }, 500);
  });
}

async function openWorkspace(tabs: unknown[] = [summary()], tab: unknown = detail()) {
  routeReads(tabs, tab);
  render(<TabsWorkspace />);
  await screen.findByText(tabs.length === 1 ? "1 tab is open" : `${tabs.length} tabs are open`);
}

/** Opens the one listed tab and waits for its panel. */
async function openTab() {
  fireEvent.click(screen.getByRole("button", { name: "Open tab 7" }));
  return await screen.findByRole("dialog", { name: "Tab 7" });
}

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  vi.stubGlobal("crypto", { ...globalThis.crypto, randomUUID: vi.fn(() => REQUEST_KEY) });
});

afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

describe("the tabs a restaurant is running", () => {
  it("lists what each table owes and says how many tabs are open", async () => {
    await openWorkspace();

    expect(screen.getByRole("rowheader", { name: "7" })).toBeInTheDocument();
    expect(screen.getByText("Table 12")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Start tab" })).toBeEnabled();
  });

  it("still offers Start tab when no table has one yet", async () => {
    routeReads([]);
    render(<TabsWorkspace />);

    expect(await screen.findByText(/No table has a tab yet/)).toBeInTheDocument();
    expect(screen.getByTestId("start-tab")).toBeEnabled();
  });

  it("says the list could not load rather than showing an empty restaurant", async () => {
    fetchMock.mockImplementation(() => Promise.reject(new Error("offline")));
    render(<TabsWorkspace />);

    expect(await screen.findByRole("heading", { name: "Tabs could not load" })).toBeInTheDocument();
  });
});

describe("starting a table's tab at the counter", () => {
  it("offers only the tables with no live tab and opens the one the cashier named", async () => {
    await openWorkspace();

    fireEvent.click(screen.getByTestId("start-tab"));
    const dialog = await screen.findByRole("dialog", { name: "Start a tab" });
    await waitFor(() => expect(within(dialog).getByRole("option", { name: "Table 03" })).toBeInTheDocument());
    // Table 12 is mid-dinner, so it is reached by opening its tab from the list instead.
    expect(within(dialog).queryByRole("option", { name: "Table 12" })).not.toBeInTheDocument();

    fireEvent.change(within(dialog).getByLabelText("Which table?"), { target: { value: FREE_TABLE } });
    fetchMock.mockReturnValueOnce(json(detail({ id: TAB, tabNumber: 8, tableLabel: "Table 03", rounds: [], roundCount: 0, amountDueCentavos: 0, grossCentavos: 0, payableCentavos: 0 }), 201));

    fireEvent.click(within(dialog).getByRole("button", { name: "Start tab" }));

    expect(await screen.findByRole("dialog", { name: "Tab 8" })).toBeInTheDocument();
    const call = fetchMock.mock.calls.find(([input]) => String(input) === "/api/tabs/open");
    expect(call?.[1]?.method).toBe("POST");
    expect(JSON.parse(String(call?.[1]?.body))).toEqual({ clientRequestId: REQUEST_KEY, tableId: FREE_TABLE });
  });

  it("says a table that already has a tab in the console's own words", async () => {
    await openWorkspace();
    fireEvent.click(screen.getByTestId("start-tab"));
    const dialog = await screen.findByRole("dialog", { name: "Start a tab" });
    await waitFor(() => expect(within(dialog).getByRole("option", { name: "Table 03" })).toBeInTheDocument());
    fireEvent.change(within(dialog).getByLabelText("Which table?"), { target: { value: FREE_TABLE } });
    fetchMock.mockReturnValueOnce(problem("tab-conflict"));

    fireEvent.click(within(dialog).getByRole("button", { name: "Start tab" }));

    await waitFor(() => expect(within(dialog).getByRole("alert")).toHaveTextContent("That table already has an open tab. Open that one instead."));
    expect(screen.queryByRole("dialog", { name: /^Tab / })).not.toBeInTheDocument();
  });
});

describe("serving an open tab", () => {
  it("links Add items to the counter screen in round mode for this tab", async () => {
    await openWorkspace();
    await openTab();

    expect(screen.getByTestId("tab-add-items")).toHaveAttribute("href", `/order-entry?tab=${TAB}`);
  });

  it("opens straight into the tab a cashier came back to from the counter screen", async () => {
    routeReads([summary()]);
    render(<TabsWorkspace initialTabId={TAB} />);

    expect(await screen.findByRole("dialog", { name: "Tab 7" })).toBeInTheDocument();
  });

  it("prepares the bill and shows the shares the server priced", async () => {
    await openWorkspace();
    await openTab();

    fireEvent.click(screen.getByTestId("tab-prepare-bill"));
    const dialog = await screen.findByRole("dialog", { name: "Prepare the bill" });
    fetchMock.mockReturnValueOnce(json(settling(), 201));

    fireEvent.click(within(dialog).getByRole("button", { name: "Prepare bill" }));

    await waitFor(() => expect(screen.getByText("Whole bill")).toBeInTheDocument());
    const call = fetchMock.mock.calls.find(([input]) => String(input) === `/api/tabs/${TAB}/splits`);
    expect(call?.[1]?.method).toBe("POST");
    expect(screen.getByTestId("share-take-cash")).toBeEnabled();
  });
});

describe("taking cash for a share", () => {
  it("tenders against the amount the screen showed and reads the tab again afterwards", async () => {
    await openWorkspace([summary({ status: "SETTLING", shareCount: 1 })], settling());
    await openTab();

    fireEvent.click(screen.getByTestId("share-take-cash"));
    const dialog = await screen.findByRole("dialog", { name: "Take cash" });
    expect(within(dialog).getByText("Tab 7 · Whole bill")).toBeInTheDocument();
    fireEvent.click(within(dialog).getByRole("button", { name: "Exact" }));
    fetchMock.mockReturnValueOnce(json({
      paymentId: "15151515-1515-4515-8515-151515151515",
      subjectKind: "TAB_SHARE",
      orderNumber: null,
      paymentReference: "7-S1",
      amountDueCentavos: 40000,
      tenderedCentavos: 40000,
      changeCentavos: 0,
      paidAt: "2026-03-23T13:00:00Z",
      subjectStatus: "PAID",
      receiptAvailable: true,
    }, 201));

    fireEvent.click(within(dialog).getByRole("button", { name: "Confirm cash payment" }));

    expect(await screen.findByTestId("cash-change")).toHaveTextContent("₱0.00");
    const tender = fetchMock.mock.calls.find(([input]) => String(input) === `/api/tabs/${TAB}/shares/${SHARE}/cash-payment`);
    expect(JSON.parse(String(tender?.[1]?.body))).toEqual({
      clientRequestId: REQUEST_KEY,
      tenderedCentavos: 40000,
      expectedAmountDueCentavos: 40000,
    });
  });

  it("redraws the amount the server says moved rather than charging the stale one", async () => {
    await openWorkspace([summary({ status: "SETTLING", shareCount: 1 })], settling());
    await openTab();
    fireEvent.click(screen.getByTestId("share-take-cash"));
    const dialog = await screen.findByRole("dialog", { name: "Take cash" });
    fireEvent.click(within(dialog).getByRole("button", { name: "Exact" }));
    // The share was repriced while the dialog was open, which is what the expected amount is for.
    fetchMock.mockImplementationOnce(() => problem("cash-amount-changed"));
    routeReads([summary({ status: "SETTLING", shareCount: 1 })], settling({ shares: [share({ amountDueCentavos: 32000 })] }));

    fireEvent.click(within(dialog).getByRole("button", { name: "Confirm cash payment" }));

    await waitFor(() => expect(within(dialog).getByRole("alert")).toBeInTheDocument());
    await waitFor(() => expect(within(dialog).getByTestId("cash-amount-due")).toHaveTextContent("₱320.00"));
  });

  it("opens the canonical receipt for a paid share, with no print trail of its own", async () => {
    const paid = settling({
      paidCentavos: 40000,
      paidShareCount: 1,
      shares: [share({ status: "PAID", paidAt: "2026-03-23T13:00:00Z", receiptNumber: "0000000042", receiptAvailable: true })],
    });
    await openWorkspace([summary({ status: "SETTLING", shareCount: 1, paidShareCount: 1, paidCentavos: 40000 })], paid);
    await openTab();

    fetchMock.mockReturnValueOnce(json({ title: "unexpected" }, 500));
    fireEvent.click(screen.getByRole("button", { name: "View receipt" }));

    await waitFor(() => expect(fetchMock.mock.calls.some(([input]) => String(input) === `/api/tabs/${TAB}/shares/${SHARE}/receipt`)).toBe(true));
  });
});
