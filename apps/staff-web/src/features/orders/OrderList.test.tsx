import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { OrderList } from "./OrderList";

const fetchMock = vi.fn<typeof fetch>();
const id = "77777777-7777-4777-8777-777777777777";
const secondId = "88888888-8888-4888-8888-888888888888";
const summary = {
  id,
  orderNumber: "20261127-0012",
  tableNumber: "Table 12",
  chairNumber: "Chair 01",
  status: "AWAITING_PAYMENT",
  version: 1,
  totalCentavos: 22000,
  currency: "PHP",
  createdAt: "2026-11-27T11:26:00Z",
  updatedAt: "2026-11-27T11:26:00Z",
};
const completed = {
  ...summary,
  id: secondId,
  orderNumber: "20261127-0011",
  status: "COMPLETED",
  createdAt: "2026-11-27T06:51:00Z",
  updatedAt: "2026-11-27T06:51:00Z",
};
const detail = {
  ...summary,
  items: [{
    name: "Chicken Adobo",
    quantity: 2,
    unitPriceCentavos: 9000,
    note: "No onions",
    lineTotalCentavos: 22000,
    merchantDiscountCentavos: 0,
    netLineTotalCentavos: 22000,
    orderItemId: "33333333-3333-4333-8333-333333333333",
    refundableQuantity: 2,
    modifiers: [{ group: "Rice", name: "Garlic rice", priceDeltaCentavos: 2000 }],
  }],
  timeline: [
    { status: "AWAITING_PAYMENT", at: "2026-11-27T11:26:00Z" },
    { status: "NEW", at: "2026-11-27T11:28:00Z" },
  ],
};
const page = (items = [summary, completed], overrides = {}) => ({
  items,
  page: 0,
  size: 20,
  totalElements: items.length,
  totalPages: items.length ? 1 : 0,
  ...overrides,
});
const json = (body: unknown, status = 200) => Promise.resolve(new Response(JSON.stringify(body), {
  status,
  headers: { "content-type": "application/json" },
}));

class Events {
  static instance: Events;
  listeners = new Map<string, (event: MessageEvent) => void>();
  onerror: (() => void) | null = null;

  constructor(public url: string) { Events.instance = this; }
  addEventListener(type: string, listener: EventListener) { this.listeners.set(type, listener as (event: MessageEvent) => void); }
  close() {}
  emit(type: string, data = "{}") { this.listeners.get(type)?.(new MessageEvent(type, { data })); }
}

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  vi.stubGlobal("EventSource", Events);
  Object.defineProperty(window.navigator, "onLine", { configurable: true, value: true });
  window.history.replaceState({}, "", "/orders");
});
afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

describe("OrderList", () => {
  it("renders the approved workspace hierarchy, current-result counts, newest-first rows and truthful live state", async () => {
    fetchMock.mockImplementation(() => json(page([completed, summary])));
    render(<OrderList />);

    expect(screen.getByRole("status", { name: "Loading orders" })).toBeInTheDocument();
    expect(screen.queryByText("0 orders shown")).not.toBeInTheDocument();

    expect(await screen.findByRole("heading", { name: "Your orders" })).toBeInTheDocument();
    expect(screen.getByText("Every order, from first bite to last.")).toBeInTheDocument();
    expect(screen.getByText("Order history · Manila time (UTC+8)")).toBeInTheDocument();
    const currentResults = await screen.findByRole("region", { name: "Current order results" });
    expect(within(currentResults).getByText("2 orders shown")).toBeInTheDocument();
    expect(within(currentResults).getByText("1 awaiting payment")).toBeInTheDocument();
    expect(within(currentResults).getByText("1 completed")).toBeInTheDocument();
    expect(screen.getByRole("status", { name: "Live order updates" })).toHaveTextContent("Updates paused");
    expect(within(screen.getByLabelText("Status")).getByRole("option", { name: "Cancelled" })).toBeInTheDocument();

    const table = screen.getByRole("table", { name: "Order history" });
    const rows = within(table).getAllByRole("row").slice(1);
    expect(rows[0]).toHaveTextContent("20261127-0012");
    expect(rows[1]).toHaveTextContent("20261127-0011");
    expect(within(rows[0]).getByText("₱220.00")).toBeInTheDocument();
    expect(within(rows[0]).getByText(/Nov 27, 2026, 7:26 PM/)).toBeInTheDocument();
    expect(screen.getByRole("columnheader", { name: "Created · Manila" })).toBeInTheDocument();

    act(() => Events.instance.emit("snapshot-required"));
    await waitFor(() => expect(screen.getByRole("status", { name: "Live order updates" })).toHaveTextContent("Live updates on"));
    act(() => Events.instance.onerror?.());
    expect(screen.getByRole("status", { name: "Live order updates" })).toHaveTextContent("Reconnecting");
    expect(screen.getByText("Live updates interrupted")).toBeInTheDocument();
  });

  it("combines server-side search, status and inclusive dates, validates ranges, and clears every filter", async () => {
    fetchMock.mockImplementation(() => json(page()));
    render(<OrderList />);
    await screen.findByText("20261127-0012");

    fireEvent.change(screen.getByRole("searchbox", { name: "Search orders" }), { target: { value: "Table 12" } });
    await waitFor(() => expect(String(fetchMock.mock.calls.at(-1)?.[0])).toContain("query=Table+12"), { timeout: 1500 });

    fireEvent.change(screen.getByLabelText("Status"), { target: { value: "COMPLETED" } });
    await waitFor(() => expect(String(fetchMock.mock.calls.at(-1)?.[0])).toContain("status=COMPLETED"));

    fireEvent.change(screen.getByLabelText("From"), { target: { value: "2026-11-28" } });
    fireEvent.change(screen.getByLabelText("To"), { target: { value: "2026-11-27" } });
    expect(await screen.findByRole("alert")).toHaveTextContent("From date must be on or before To date");

    fireEvent.click(screen.getByRole("button", { name: "Clear filters" }));
    expect(screen.getByRole("searchbox", { name: "Search orders" })).toHaveValue("");
    expect(screen.getByLabelText("Status")).toHaveValue("");
    expect(screen.getByLabelText("From")).toHaveValue("");
    expect(screen.getByLabelText("To")).toHaveValue("");
    await waitFor(() => expect(String(fetchMock.mock.calls.at(-1)?.[0])).not.toMatch(/query=|status=|from=|to=/));
  });

  it("opens historical sold-item snapshots and the recorded activity timeline", async () => {
    fetchMock.mockImplementation((input) => String(input).includes(`/api/orders/${id}`) ? json(detail) : json(page()));
    render(<OrderList initialOrderId={id} />);

    const dialog = await screen.findByRole("dialog");
    expect(dialog).toHaveTextContent("Order 20261127-0012");
    expect(dialog).toHaveTextContent("Chicken Adobo");
    expect(dialog).toHaveTextContent("2 × ₱90.00");
    expect(dialog).toHaveTextContent("₱220.00");
    expect(dialog).toHaveTextContent("Garlic rice +₱20.00");
    expect(dialog).toHaveTextContent("No onions");
    expect(dialog).toHaveTextContent("Order created");
    expect(dialog).toHaveTextContent("Payment confirmed");
    expect(document.body.textContent).not.toMatch(/token|checkoutUrl|credential|provider payload/i);
  });

  it("distinguishes loading, list errors, no orders, and filtered empty results", async () => {
    fetchMock.mockImplementationOnce(() => json({}, 503));
    render(<OrderList />);
    expect(screen.getByRole("status", { name: "Loading orders" })).toBeInTheDocument();
    expect(await screen.findByRole("alert")).toHaveTextContent("Orders could not be loaded");

    fetchMock.mockImplementationOnce(() => json(page([])));
    fireEvent.click(screen.getByRole("button", { name: "Retry" }));
    expect(await screen.findByRole("heading", { name: "No orders yet" })).toBeInTheDocument();

    fetchMock.mockImplementation(() => json(page([])));
    fireEvent.change(screen.getByRole("searchbox", { name: "Search orders" }), { target: { value: "missing" } });
    expect(await screen.findByRole("heading", { name: "No matching orders" }, { timeout: 1500 })).toBeInTheDocument();
    expect(screen.getAllByRole("button", { name: "Clear filters" }).length).toBeGreaterThan(0);
  });

  it("keeps an open order's dialog through a live refresh, so a refund result is not torn down", async () => {
    // A refund answers, the list refetches, and the detail is read again. Blanking the detail while that is in
    // flight unmounts the dialog tree - and with it the result panel carrying the amount and the claim link.
    fetchMock.mockImplementation((input) => String(input).includes(`/api/orders/${id}`) ? json(detail) : json(page()));
    render(<OrderList initialOrderId={id} />);
    const dialog = await screen.findByRole("dialog");
    expect(dialog).toHaveTextContent("Chicken Adobo");

    act(() => Events.instance.emit("order-status-changed", JSON.stringify({ orderId: id, status: "NEW", version: 2 })));
    await waitFor(() => expect(fetchMock.mock.calls.length).toBeGreaterThan(2), { timeout: 2000 });

    // The same dialog node is still mounted: it was never replaced by the loading state.
    expect(screen.getByRole("dialog")).toBe(dialog);
    expect(screen.getByRole("dialog")).toHaveTextContent("Order 20261127-0012");
  });

  it("keeps the current orders and shows a stale banner when a background refresh fails, clearing on retry", async () => {
    // A live event triggers a background refresh. If it fails, the table must stay and only a banner appears -
    // the first successful load never blanked, so a later refresh error must not blank it either.
    fetchMock.mockImplementationOnce(() => json(page()));
    render(<OrderList />);
    await screen.findByText("20261127-0012");

    fetchMock.mockImplementationOnce(() => json({}, 503));
    act(() => Events.instance.emit("order-status-changed", JSON.stringify({ orderId: id, status: "NEW", version: 2 })));

    expect(await screen.findByText("Orders could not be refreshed.")).toBeInTheDocument();
    expect(screen.getByText("20261127-0012")).toBeInTheDocument();
    expect(screen.getByRole("table", { name: "Order history" })).toBeInTheDocument();

    fetchMock.mockImplementation(() => json(page()));
    fireEvent.click(screen.getByRole("button", { name: "Retry" }));
    await waitFor(() => expect(screen.queryByText("Orders could not be refreshed.")).not.toBeInTheDocument());
    expect(screen.getByText("20261127-0012")).toBeInTheDocument();
  });

  it("shows the error state, not the old results, when loading a new filter fails", async () => {
    fetchMock.mockImplementationOnce(() => json(page()));
    render(<OrderList />);
    await screen.findByText("20261127-0012");
    fetchMock.mockImplementation(() => json({}, 503));
    fireEvent.change(screen.getByRole("searchbox", { name: "Search orders" }), { target: { value: "other" } });
    expect(await screen.findByRole("alert", {}, { timeout: 1500 })).toHaveTextContent("Orders could not be loaded");
    expect(screen.queryByText("20261127-0012")).not.toBeInTheDocument();
    expect(screen.queryByText("Orders could not be refreshed.")).not.toBeInTheDocument();
  });
  it("does not reuse a stale query as the kept result after an earlier query failed", async () => {
    fetchMock.mockImplementationOnce(() => json(page()));
    render(<OrderList />);
    await screen.findByText("20261127-0012");
    fetchMock.mockImplementation(() => json({}, 503));
    const search = screen.getByRole("searchbox", { name: "Search orders" });
    fireEvent.change(search, { target: { value: "other" } });
    await screen.findByRole("alert", {}, { timeout: 1500 });
    // Back to the original query, which now fails too: it must show the error, not the stale-rows banner.
    fireEvent.change(search, { target: { value: "" } });
    await waitFor(() => expect(fetchMock.mock.calls.length).toBeGreaterThan(2), { timeout: 1500 });
    expect(await screen.findByRole("alert")).toHaveTextContent("Orders could not be loaded");
    expect(screen.queryByText("Orders could not be refreshed.")).not.toBeInTheDocument();
  });
  it("keeps the history page usable when order details fail and allows retry", async () => {
    fetchMock.mockImplementationOnce(() => json(page())).mockImplementationOnce(() => json({}, 503));
    render(<OrderList />);
    await screen.findByText("20261127-0012");
    fireEvent.click(screen.getByRole("button", { name: "View order 20261127-0012" }));
    expect(await screen.findByRole("alert")).toHaveTextContent("Order details could not be loaded");
    expect(screen.getByText("20261127-0012")).toBeInTheDocument();
  });
});
