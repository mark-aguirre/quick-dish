import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { OrderList } from "./OrderList";
const fetchMock = vi.fn<typeof fetch>();
const id = "77777777-7777-4777-8777-777777777777";
const summary = { id, orderNumber: "20261123-0001", tableNumber: "Patio 1", chairNumber: "Chair 01", status: "NEW", version: 1, totalCentavos: 25050, currency: "PHP", createdAt: "2026-11-23T01:00:00Z", updatedAt: "2026-11-23T01:00:00Z" };
const detail = { ...summary, items: [{ name: "Adobo", quantity: 1, unitPriceCentavos: 25050, note: "No onions", lineTotalCentavos: 25050, modifiers: [{ group: "Rice", name: "Garlic", priceDeltaCentavos: 2500 }] }], timeline: [{ status: "NEW", at: "2026-11-23T01:00:00Z" }] };
const json = (body: unknown, status = 200) => Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));

class Events {
  static instance: Events;
  listeners = new Map<string, (event: MessageEvent) => void>();
  onerror: (() => void) | null = null;

  constructor(public url: string) { Events.instance = this; }
  addEventListener(type: string, listener: EventListener) { this.listeners.set(type, listener as (event: MessageEvent) => void); }
  close() {}
  emit(type: string, data = "{}") { this.listeners.get(type)?.(new MessageEvent(type, { data })); }
}

beforeEach(() => { fetchMock.mockReset(); vi.stubGlobal("fetch", fetchMock); vi.stubGlobal("EventSource", Events); });
afterEach(() => { cleanup(); vi.unstubAllGlobals(); });
describe("OrderList", () => {
  it("filters, paginates, formats Manila time/PHP, and opens a safe order snapshot", async () => {
    fetchMock.mockImplementationOnce(() => json({ items: [summary], page: 0, size: 20, totalElements: 21, totalPages: 2 }));
    render(<OrderList />);
    expect(await screen.findByText("₱250.50")).toBeInTheDocument();
    expect(screen.getByRole("heading", { name: "Order history" })).toBeInTheDocument();
    const orderRow = screen.getByText("20261123-0001").closest("tr");
    expect(orderRow).not.toBeNull();
    expect(within(orderRow!).getByText("New").closest(".qd-status")).toHaveClass("qd-status--info");
    expect(screen.queryByText("NEW", { exact: true })).not.toBeInTheDocument();
    expect(screen.getByText(/Nov 23, 2026, 9:00 AM/)).toBeInTheDocument();
    fetchMock.mockImplementationOnce(() => json({ items: [summary], page: 0, size: 20, totalElements: 21, totalPages: 2 }));
    fireEvent.change(screen.getByLabelText("Order status"), { target: { value: "NEW" } });
    await waitFor(() => expect(String(fetchMock.mock.calls.at(-1)?.[0])).toContain("status=NEW"));
    fetchMock.mockImplementationOnce(() => json(detail));
    fireEvent.click(screen.getByRole("button", { name: "View order 20261123-0001" }));
    expect(await screen.findByRole("dialog")).toHaveTextContent("No onions");
    expect(document.body.textContent).not.toMatch(/token|checkoutUrl|credential|provider payload/i);
    fireEvent.click(screen.getByRole("button", { name: "Close" }));
    fetchMock.mockImplementationOnce(() => json({ items: [], page: 1, size: 20, totalElements: 21, totalPages: 2 }));
    fireEvent.click(screen.getByRole("button", { name: "Next page" }));
    await waitFor(() => expect(String(fetchMock.mock.calls.at(-1)?.[0])).toContain("page=1"));
  });
  it("opens a valid payment order deep link and ignores an invalid one", async () => {
    fetchMock.mockImplementation((input) => String(input).includes(`/api/orders/${id}`)
      ? json(detail)
      : json({ items: [summary], page: 0, size: 20, totalElements: 1, totalPages: 1 }));
    const valid = render(<OrderList initialOrderId={id} />);

    expect(await screen.findByRole("dialog")).toHaveTextContent("Order 20261123-0001");
    expect(fetchMock.mock.calls.some(([input]) => String(input).includes(`/api/orders/${id}`))).toBe(true);

    valid.unmount();
    fetchMock.mockClear();
    render(<OrderList initialOrderId="not-a-uuid" />);
    await screen.findByText("20261123-0001");
    expect(fetchMock.mock.calls.some(([input]) => String(input).includes("/api/orders/not-a-uuid"))).toBe(false);
  });

  it("shows loading, error, retry and empty states", async () => {
    fetchMock.mockImplementationOnce(() => json({}, 503));
    render(<OrderList />);
    expect(screen.getByText("Loading orders…")).toBeInTheDocument();
    expect(await screen.findByRole("alert")).toHaveTextContent("couldn't load orders");
    fetchMock.mockImplementationOnce(() => json({ items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 }));
    fireEvent.click(screen.getByRole("button", { name: "Try again" }));
    expect(await screen.findByText("No orders match these filters.")).toBeInTheDocument();
  });

  it("refreshes orders from live events and reports connection loss", async () => {
    const released = { ...summary, id: "88888888-8888-4888-8888-888888888888", orderNumber: "20261123-0002" };
    fetchMock.mockImplementationOnce(() => json({ items: [summary], page: 0, size: 20, totalElements: 1, totalPages: 1 }));
    render(<OrderList />);
    expect(await screen.findByText("20261123-0001")).toBeInTheDocument();

    fetchMock.mockImplementationOnce(() => json({ items: [released, summary], page: 0, size: 20, totalElements: 2, totalPages: 1 }));
    act(() => Events.instance.emit("order-released"));

    expect(await screen.findByText("20261123-0002")).toBeInTheDocument();
    expect(screen.getByRole("status", { name: "Live order updates" })).toHaveTextContent("Live updates on");

    act(() => Events.instance.onerror?.());
    expect(screen.getByRole("status", { name: "Live order updates" })).toHaveTextContent("Reconnecting");
  });
});
