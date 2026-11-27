import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { PaymentList } from "./PaymentList";
const fetchMock = vi.fn<typeof fetch>();
const payment = { id: "88888888-8888-4888-8888-888888888888", orderId: "77777777-7777-4777-8777-777777777777", provider: "PAYMONGO", environment: "TEST", status: "PAID", amountCentavos: 25050, currency: "PHP", providerSessionId: "cs_****1a2b", providerPaymentId: "pay_****9f3c", paidAt: "2026-11-23T01:00:00Z", reconciliationCode: null, lastFailureCode: null, createdAt: "2026-11-23T00:55:00Z", updatedAt: "2026-11-23T01:00:00Z" };
const json = (body: unknown, status = 200) => Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));
beforeEach(() => { fetchMock.mockReset(); vi.stubGlobal("fetch", fetchMock); });
afterEach(() => { cleanup(); vi.unstubAllGlobals(); });
describe("PaymentList", () => {
  it("filters, paginates and shows only masked payment identifiers", async () => {
    fetchMock.mockImplementationOnce(() => json({ items: [payment], page: 0, size: 20, totalElements: 21, totalPages: 2 }));
    render(<PaymentList />);
    expect(await screen.findByText("₱250.50")).toBeInTheDocument();
    expect(screen.getByRole("heading", { name: "Payment history" })).toBeInTheDocument();
    const paymentRow = screen.getByText("cs_****1a2b").closest("tr");
    expect(paymentRow).not.toBeNull();
    expect(within(paymentRow!).getByText("Paid").closest(".qd-status")).toHaveClass("qd-status--success");
    expect(screen.queryByText("PAID", { exact: true })).not.toBeInTheDocument();
    expect(screen.getByText("cs_****1a2b")).toBeInTheDocument();
    expect(screen.getByText("pay_****9f3c")).toBeInTheDocument();
    expect(document.body.textContent).not.toMatch(/checkoutUrl|secret|credential|webhook|provider payload/i);
    fetchMock.mockImplementationOnce(() => json({ items: [payment], page: 0, size: 20, totalElements: 21, totalPages: 2 }));
    fireEvent.change(screen.getByLabelText("Payment status"), { target: { value: "PAID" } });
    await waitFor(() => expect(String(fetchMock.mock.calls.at(-1)?.[0])).toContain("status=PAID"));
    fetchMock.mockImplementationOnce(() => json({ items: [], page: 1, size: 20, totalElements: 21, totalPages: 2 }));
    fireEvent.click(screen.getByRole("button", { name: "Next page" }));
    await waitFor(() => expect(String(fetchMock.mock.calls.at(-1)?.[0])).toContain("page=1"));
  });
  it("shows loading, error, retry and empty states", async () => {
    fetchMock.mockImplementationOnce(() => json({}, 503));
    render(<PaymentList />);
    expect(screen.getByRole("status")).toHaveTextContent("Loading payments");
    expect(await screen.findByRole("alert")).toHaveTextContent("couldn't load payments");
    fetchMock.mockImplementationOnce(() => json({ items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 }));
    fireEvent.click(screen.getByRole("button", { name: "Try again" }));
    expect(await screen.findByText("No payments match these filters.")).toBeInTheDocument();
  });
});
