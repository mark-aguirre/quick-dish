import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import type { components } from "@quickdish/api-client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { PaymentWorkspace } from "./PaymentList";

type Payment = components["schemas"]["StaffPayment"];
type PaymentPage = components["schemas"]["StaffPaymentPage"];

const ids = {
  paid: "88888888-8888-4888-8888-888888888888",
  pending: "99999999-9999-4999-8999-999999999999",
  failed: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
  paidOrder: "77777777-7777-4777-8777-777777777777",
  pendingOrder: "66666666-6666-4666-8666-666666666666",
  failedOrder: "55555555-5555-4555-8555-555555555555",
};

function makePayment(overrides: Partial<Payment>): Payment {
  return {
    id: ids.paid,
    orderId: ids.paidOrder,
    orderNumber: "20261127-1042",
    tableNumber: "Table 02",
    chairNumber: "Chair 01",
    restaurantName: "QuickDish Demo",
    provider: "PAYMONGO",
    environment: "TEST",
    status: "PAID",
    amountCentavos: 78000,
    currency: "PHP",
    paymentMethod: "gcash",
    providerSessionId: "cs_****1a2b",
    providerPaymentId: "pay_****9f3c",
    paidAt: "2026-11-27T04:42:00Z",
    reconciliationCode: null,
    lastFailureCode: null,
    createdAt: "2026-11-27T04:40:00Z",
    updatedAt: "2026-11-27T04:42:00Z",
    refundState: "NONE",
    refundedCentavos: 0,
    refundPendingCentavos: 0,
    refundableCentavos: 0,
    refundCount: 0,
    tenderedCentavos: null,
    changeCentavos: null,
    collectedBy: null,
    ...overrides,
  };
}

const paid = makePayment({});
const pending = makePayment({
  id: ids.pending,
  orderId: ids.pendingOrder,
  orderNumber: "20261127-1043",
  tableNumber: "Table 05",
  status: "PENDING",
  amountCentavos: 43000,
  paymentMethod: null,
  providerPaymentId: null,
  paidAt: null,
  createdAt: "2026-11-27T04:40:00Z",
  updatedAt: "2026-11-27T04:40:00Z",
});
const failed = makePayment({
  id: ids.failed,
  orderId: ids.failedOrder,
  orderNumber: "20261127-1039",
  tableNumber: "Table 04",
  status: "FAILED",
  amountCentavos: 29500,
  paymentMethod: "card",
  providerPaymentId: null,
  paidAt: null,
  lastFailureCode: "PAYMENT_DECLINED",
  createdAt: "2026-11-27T04:20:00Z",
  updatedAt: "2026-11-27T04:20:00Z",
});

const paymentPage: PaymentPage = {
  items: [paid, pending, failed],
  page: 0,
  size: 20,
  totalElements: 3,
  totalPages: 1,
  summary: {
    totalCount: 5,
    successfulCount: 3,
    collectedCentavos: 189000,
    pendingCount: 1,
    pendingCentavos: 43000,
    failedCount: 1,
    refundedCentavos: 0,
    netCollectedCentavos: 189000,
  },
};

const detail = {
  id: ids.paidOrder,
  orderNumber: "20261127-1042",
  tableNumber: "Table 02",
  chairNumber: "Chair 01",
  status: "NEW" as const,
  version: 1,
  totalCentavos: 78000,
  currency: "PHP" as const,
  createdAt: "2026-11-27T04:40:00Z",
  updatedAt: "2026-11-27T04:42:00Z",
  items: [
    { name: "Chicken Adobo", quantity: 2, unitPriceCentavos: 25000, note: null, lineTotalCentavos: 50000, merchantDiscountCentavos: 0, netLineTotalCentavos: 50000, orderItemId: "11111111-1111-4111-8111-111111111111", refundableQuantity: 2, modifiers: [] },
    { name: "Pancit Canton", quantity: 1, unitPriceCentavos: 22000, note: null, lineTotalCentavos: 22000, merchantDiscountCentavos: 0, netLineTotalCentavos: 22000, orderItemId: "22222222-2222-4222-8222-222222222222", refundableQuantity: 1, modifiers: [] },
    { name: "Garlic Rice", quantity: 1, unitPriceCentavos: 6000, note: null, lineTotalCentavos: 6000, merchantDiscountCentavos: 0, netLineTotalCentavos: 6000, orderItemId: "33333333-3333-4333-8333-333333333333", refundableQuantity: 1, modifiers: [] },
  ],
  timeline: [{ status: "NEW" as const, at: "2026-11-27T04:42:00Z" }],
};

const fetchMock = vi.fn<typeof fetch>();
const json = (body: unknown, status = 200) => Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));

function respondWith(page: PaymentPage = paymentPage) {
  fetchMock.mockImplementation((input) => {
    const url = String(input);
    if (url.includes("/api/catalog/categories")) return json({ items: [{ id: "11111111-1111-4111-8111-111111111111", name: "Mains", position: 0, available: true, stationId: null, stationName: null }], page: 0, size: 100, totalElements: 1, totalPages: 1 });
    if (url.includes("/api/catalog/products")) return json({ items: [{ id: "22222222-2222-4222-8222-222222222222", categoryId: "11111111-1111-4111-8111-111111111111", name: "Adobo", description: null, priceCentavos: 25000, currency: "PHP", position: 0, available: true, imageId: null, imageUrl: null, modifierGroups: [] }], page: 0, size: 100, totalElements: 1, totalPages: 1 });
    if (url.includes(`/api/orders/${ids.paidOrder}`)) return json(detail);
    if (url.includes("/api/orders/")) return json({ ...detail, id: url.split("/").at(-1), items: [] });
    if (url.includes("/api/payments/list")) return json(page);
    return json({}, 404);
  });
}

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  vi.setSystemTime(new Date("2026-11-27T05:00:00Z"));
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe("PaymentWorkspace", () => {
  it("shows accurate summaries, selects the latest payment, and loads its order items", async () => {
    respondWith();
    render(<PaymentWorkspace />);

    expect(screen.getByRole("status", { name: "Loading payments" })).toBeInTheDocument();
    expect(await screen.findByRole("heading", { name: "Your payments" })).toBeInTheDocument();
    const summary = await screen.findByRole("region", { name: "Payment summary" });
    expect(within(summary).getByText("₱1,890.00")).toBeInTheDocument();
    expect(within(summary).getByText("₱430.00")).toBeInTheDocument();
    expect(within(summary).getByText("3 successful payments")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: /20261127-1042/ })).toHaveAttribute("aria-pressed", "true");
    expect(await screen.findByText(/Chicken Adobo/)).toBeInTheDocument();
    expect(screen.getByRole("heading", { name: "Payment details" })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: /View order/ })).toHaveAttribute("href", `/orders?order=${ids.paidOrder}`);
    expect(screen.queryByRole("button", { name: /collect payment|mark as paid|confirm payment/i })).not.toBeInTheDocument();
  });

  it("sends the selected group, search query, and Manila date range", async () => {
    respondWith();
    render(<PaymentWorkspace />);
    await screen.findByText("Payment activity");

    fireEvent.click(screen.getByRole("button", { name: "Successful 3" }));
    fireEvent.change(screen.getByRole("searchbox", { name: "Search payments" }), { target: { value: "GCash" } });

    fireEvent.change(screen.getByRole("combobox", { name: "Payment date range" }), { target: { value: "7-days" } });
    expect(await screen.findByText("Collected in range")).toBeInTheDocument();

    await waitFor(() => {
      const urls = fetchMock.mock.calls.map(([input]) => String(input));
      expect(urls.some((url) => url.includes("group=SUCCESSFUL") && url.includes("query=GCash") && url.includes("from=2026-11-21") && url.includes("to=2026-11-27"))).toBe(true);
    });
  });

  it("updates accessible details for pending and failed selections", async () => {
    respondWith();
    render(<PaymentWorkspace />);
    await screen.findByText("Payment activity");

    fireEvent.click(screen.getByRole("button", { name: /20261127-1043/ }));
    expect(await screen.findByRole("heading", { name: "Payment pending" })).toBeInTheDocument();
    expect(screen.getByText(/confirmation has not been received/)).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /mark as paid|confirm payment/i })).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole("button", { name: /20261127-1039/ }));
    expect(await screen.findByRole("heading", { name: "Payment failed" })).toBeInTheDocument();
    expect(screen.getByText("No successful payment was recorded for this order.")).toBeInTheDocument();
    expect(screen.getByText("Payment was declined.")).toBeInTheDocument();
  });

  it("does not apply stale order details after selection changes", async () => {
    const secondPaid = makePayment({ id: ids.failed, orderId: ids.failedOrder, orderNumber: "20261127-1041", tableNumber: "Table 03", amountCentavos: 65000, paymentMethod: "card" });
    let resolveFirst!: (response: Response) => void;
    const firstDetail = new Promise<Response>((resolve) => { resolveFirst = resolve; });
    fetchMock.mockImplementation((input) => {
      const url = String(input);
      if (url.includes("/api/catalog/categories")) return json({ items: [], page: 0, size: 100, totalElements: 0, totalPages: 0 });
      if (url.includes("/api/catalog/products")) return json({ items: [], page: 0, size: 100, totalElements: 0, totalPages: 0 });
      if (url.includes(`/api/orders/${ids.paidOrder}`)) return firstDetail;
      if (url.includes(`/api/orders/${ids.failedOrder}`)) return json({ ...detail, id: ids.failedOrder, orderNumber: "20261127-1041", items: [{ ...detail.items[1], name: "Second order item" }] });
      return json({ ...paymentPage, items: [paid, secondPaid], totalElements: 2 });
    });
    render(<PaymentWorkspace />);
    await screen.findByRole("button", { name: /20261127-1042/ });
    await waitFor(() => expect(fetchMock.mock.calls.some(([input]) => String(input).includes(ids.paidOrder))).toBe(true));

    fireEvent.click(screen.getByRole("button", { name: /20261127-1041/ }));
    await act(async () => { resolveFirst(await json(detail)); await Promise.resolve(); });

    expect(screen.queryByText(/Chicken Adobo/)).not.toBeInTheDocument();
    expect(await screen.findByText(/Second order item/)).toBeInTheDocument();
  });

  it("copies the selected masked reference and exports every matching page", async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    Object.defineProperty(navigator, "clipboard", { configurable: true, value: { writeText } });
    const createObjectURL = vi.fn(() => "blob:payments");
    const revokeObjectURL = vi.fn();
    vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(() => undefined);
    Object.defineProperty(URL, "createObjectURL", { configurable: true, value: createObjectURL });
    Object.defineProperty(URL, "revokeObjectURL", { configurable: true, value: revokeObjectURL });
    respondWith();
    render(<PaymentWorkspace />);
    await screen.findByText("Payment activity");

    fireEvent.click(await screen.findByRole("button", { name: "Copy transaction reference" }));
    expect(writeText).toHaveBeenCalledWith("pay_****9f3c");
    expect(await screen.findByRole("status", { name: "Payment update" })).toHaveTextContent("Transaction reference copied");

    fireEvent.change(screen.getByRole("searchbox", { name: "Search payments" }), { target: { value: "Table 02" } });
    fetchMock.mockImplementationOnce(() => json({ ...paymentPage, items: [paid], size: 100, totalElements: 2, totalPages: 2 }));
    fetchMock.mockImplementationOnce(() => json({ ...paymentPage, items: [failed], page: 1, size: 100, totalElements: 2, totalPages: 2 }));
    fireEvent.click(screen.getByRole("button", { name: "Export payment records" }));

    await waitFor(() => expect(fetchMock.mock.calls.some(([input]) => String(input).includes("page=1") && String(input).includes("size=100"))).toBe(true));
    expect(fetchMock.mock.calls.some(([input]) => String(input).includes("page=0") && String(input).includes("size=100") && String(input).includes("query=Table+02"))).toBe(true);
    expect(createObjectURL).toHaveBeenCalled();
  });

  it("distinguishes loading errors from empty filtered results and can recover", async () => {
    fetchMock.mockImplementation((input) => String(input).includes("/api/payments/list") ? json({}, 503) : json({ items: [], page: 0, size: 100, totalElements: 0, totalPages: 0 }));
    render(<PaymentWorkspace />);

    expect(await screen.findByRole("alert")).toHaveTextContent("Payments could not be loaded");
    respondWith({ ...paymentPage, items: [], totalElements: 0, totalPages: 0 });
    fireEvent.click(screen.getByRole("button", { name: "Retry" }));
    expect(await screen.findByText("No payments found")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Clear filters" })).toBeInTheDocument();
  });
});

describe("the refund money on the payments screen", () => {
  const refunded = makePayment({
    refundState: "PARTIALLY_REFUNDED",
    refundedCentavos: 14286,
    refundPendingCentavos: 0,
    refundableCentavos: 63714,
    refundCount: 1,
  });

  it("shows a refunded total and net collected on the summary cards", async () => {
    respondWith({
      ...paymentPage,
      items: [refunded, pending, failed],
      summary: { ...paymentPage.summary, refundedCentavos: 14286, netCollectedCentavos: 174714 },
    });
    render(<PaymentWorkspace />);
    await screen.findByRole("button", { name: /20261127-1042/ });

    const cards = screen.getByRole("region", { name: "Payment summary" });
    expect(cards).toHaveTextContent("₱142.86");
    expect(cards).toHaveTextContent("Net collected ₱1,747.14");
    expect(cards).not.toHaveTextContent("No refunds₱0.00");
  });

  it("says No refunds on the cards when nothing has gone back", async () => {
    respondWith();
    render(<PaymentWorkspace />);
    await screen.findByRole("button", { name: /20261127-1042/ });

    const cards = screen.getByRole("region", { name: "Payment summary" });
    expect(cards).toHaveTextContent("Net collected ₱1,890.00");
  });

  it("names each payment's refund state in the restaurant's own words", async () => {
    respondWith({
      ...paymentPage,
      items: [
        refunded,
        makePayment({ id: ids.pending, orderId: ids.pendingOrder, orderNumber: "20261127-1043", refundState: "PENDING", refundPendingCentavos: 5000, refundCount: 1 }),
        makePayment({ id: ids.failed, orderId: ids.failedOrder, orderNumber: "20261127-1039", refundState: "FULLY_REFUNDED", refundedCentavos: 78000, refundCount: 2 }),
      ],
    });
    render(<PaymentWorkspace />);
    await screen.findByRole("button", { name: /20261127-1042/ });

    const transactions = screen.getByRole("list", { name: "Payment transactions" });
    expect(transactions).toHaveTextContent("Partly refunded");
    expect(transactions).toHaveTextContent("Refund pending");
    expect(transactions).toHaveTextContent("Refunded");
    expect(within(transactions).getByText("₱142.86")).toBeInTheDocument();
    // The internal enum name never reaches a screen.
    expect(transactions.textContent).not.toMatch(/PARTIALLY_REFUNDED|FULLY_REFUNDED/);
  });

  it("says No refunds on a payment that has none", async () => {
    respondWith();
    render(<PaymentWorkspace />);
    await screen.findByRole("button", { name: /20261127-1042/ });

    expect(within(screen.getByRole("list", { name: "Payment transactions" })).getAllByText("No refunds").length)
      .toBeGreaterThan(0);
  });

  it("breaks the refunds down on the selected payment and nets what was kept", async () => {
    respondWith({ ...paymentPage, items: [{ ...refunded, refundPendingCentavos: 5000 }, pending, failed] });
    render(<PaymentWorkspace />);
    fireEvent.click(await screen.findByRole("button", { name: /20261127-1042/ }));

    const block = await screen.findByRole("region", { name: "Refunds" });
    expect(block).toHaveTextContent("Refunded₱142.86");
    expect(block).toHaveTextContent("On its way₱50.00");
    expect(block).toHaveTextContent("Net collected₱637.14");
    expect(block).toHaveTextContent("Refunds1");
  });

  it("shows no refund block on a payment with no refunds", async () => {
    respondWith();
    render(<PaymentWorkspace />);
    fireEvent.click(await screen.findByRole("button", { name: /20261127-1042/ }));
    await screen.findByText(/Chicken Adobo/);

    expect(screen.queryByRole("region", { name: "Refunds" })).not.toBeInTheDocument();
  });

  it("notes a payment refunded outside QuickDish and links to its order", async () => {
    respondWith({
      ...paymentPage,
      items: [{ ...refunded, reconciliationCode: "EXTERNAL_REFUND" }, pending, failed],
    });
    render(<PaymentWorkspace />);
    fireEvent.click(await screen.findByRole("button", { name: /20261127-1042/ }));

    const note = await screen.findByText(/Refunded outside QuickDish/);
    expect(note).toHaveTextContent("Check your PayMongo dashboard.");
    expect(within(note).getByRole("link", { name: "View order" }))
      .toHaveAttribute("href", `/orders?order=${ids.paidOrder}`);
  });
});
