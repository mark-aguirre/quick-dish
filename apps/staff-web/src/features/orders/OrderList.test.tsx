import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { OrderList } from "./OrderList";
const fetchMock = vi.fn<typeof fetch>();
const id = "77777777-7777-4777-8777-777777777777";
const summary = { id, orderNumber: "20261123-0001", tableNumber: "Patio 1", status: "NEW", version: 1, totalCentavos: 25050, currency: "PHP", createdAt: "2026-11-23T01:00:00Z", updatedAt: "2026-11-23T01:00:00Z" };
const detail = { ...summary, items: [{ name: "Adobo", quantity: 1, unitPriceCentavos: 25050, note: "No onions", lineTotalCentavos: 25050, modifiers: [{ group: "Rice", name: "Garlic", priceDeltaCentavos: 2500 }] }], timeline: [{ status: "NEW", at: "2026-11-23T01:00:00Z" }] };
const json = (body: unknown, status = 200) => Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));
beforeEach(() => { fetchMock.mockReset(); vi.stubGlobal("fetch", fetchMock); });
afterEach(() => { cleanup(); vi.unstubAllGlobals(); });
describe("OrderList", () => {
  it("filters, paginates, formats Manila time/PHP, and opens a safe order snapshot", async () => {
    fetchMock.mockImplementationOnce(() => json({ items: [summary], page: 0, size: 20, totalElements: 21, totalPages: 2 }));
    render(<OrderList />);
    expect(await screen.findByText("₱250.50")).toBeInTheDocument();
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
  it("shows loading, error, retry and empty states", async () => {
    fetchMock.mockImplementationOnce(() => json({}, 503));
    render(<OrderList />);
    expect(screen.getByRole("status")).toHaveTextContent("Loading orders");
    expect(await screen.findByRole("alert")).toHaveTextContent("couldn't load orders");
    fetchMock.mockImplementationOnce(() => json({ items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 }));
    fireEvent.click(screen.getByRole("button", { name: "Try again" }));
    expect(await screen.findByText("No orders match these filters.")).toBeInTheDocument();
  });
});
