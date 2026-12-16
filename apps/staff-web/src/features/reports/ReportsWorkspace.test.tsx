import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import type { components } from "@quickdish/api-client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ReportsWorkspace } from "./ReportsWorkspace";

type SalesReport = components["schemas"]["SalesReport"];
type SalesTotals = components["schemas"]["SalesTotals"];
type BreakdownPage = components["schemas"]["SalesBreakdownPage"];
type PaymentReport = components["schemas"]["PaymentReport"];
type StatutoryReport = components["schemas"]["StatutoryReport"];

const TODAY = "2026-03-15";
const range = { from: TODAY, to: TODAY, timeZone: "Asia/Manila", days: 1 } as const;

function totals(overrides: Partial<SalesTotals> = {}): SalesTotals {
  return {
    grossCentavos: 120000,
    merchantDiscountCentavos: 5000,
    statutoryDiscountCentavos: 4000,
    seniorDiscountCentavos: 4000,
    pwdDiscountCentavos: 0,
    serviceChargeCentavos: 0,
    vatableSalesCentavos: 96429,
    vatAmountCentavos: 11571,
    vatExemptSalesCentavos: 2400,
    zeroRatedSalesCentavos: 0,
    nonVatSalesCentavos: 0,
    refundedCentavos: 10000,
    refundPendingCentavos: 2500,
    netSalesCentavos: 101000,
    paidOrderCount: 4,
    averageOrderValueCentavos: 25250,
    tabsSettledCentavos: 0,
    tabsUnsettledCentavos: 0,
    openTabCount: 0,
    ...overrides,
  };
}

const sales: SalesReport = {
  range,
  totals: totals(),
  days: [{ date: TODAY, totals: totals() }],
  receiptedOrderCount: 3,
  pendingReceiptCount: 1,
  serviceChargeSupported: true,
  currency: "PHP",
};

const breakdown: BreakdownPage = {
  range,
  dimension: "ITEM",
  rows: [
    { label: "Chicken adobo", paidOrderCount: 3, quantity: 5, grossCentavos: 90000, discountCentavos: 5000, netCentavos: 85000, shareBasisPoints: 8416 },
    { label: "Pork sisig", paidOrderCount: 1, quantity: 1, grossCentavos: 16000, discountCentavos: 0, netCentavos: 16000, shareBasisPoints: 1584 },
  ],
  page: 0,
  size: 20,
  totalRows: 2,
  totalPages: 1,
  netCentavos: 101000,
  currency: "PHP",
};

const payments: PaymentReport = {
  range,
  statuses: [{ status: "PAID", count: 4, amountCentavos: 111000 }],
  methods: [{ method: "gcash", paidCount: 3, collectedCentavos: 86000, refundedCentavos: 10000, netCentavos: 76000 }],
  refunds: [{ status: "SUCCEEDED", count: 1, amountCentavos: 10000 }],
  attemptCount: 5,
  collectedCentavos: 111000,
  refundedCentavos: 10000,
  refundPendingCentavos: 2500,
  netCollectedCentavos: 101000,
  providerFeesAvailable: false,
  payoutDataAvailable: false,
  currency: "PHP",
};

const statutory: StatutoryReport = {
  range,
  totals: { claimCount: 2, verifiedCount: 1, pendingCount: 1, rejectedCount: 0, discountCentavos: 4000, vatExemptCentavos: 2400 },
  claims: [{ claimType: "SENIOR_CITIZEN", status: "VERIFIED", claimCount: 1, discountCentavos: 4000, vatExemptCentavos: 2400 }],
  days: [{ date: TODAY, totals: { claimCount: 2, verifiedCount: 1, pendingCount: 1, rejectedCount: 0, discountCentavos: 4000, vatExemptCentavos: 2400 } }],
  currency: "PHP",
};

const fetchMock = vi.fn<typeof fetch>();
const json = (body: unknown, status = 200) => Promise.resolve(new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } }));
const requestedUrls: string[] = [];

function respond(options: { salesStatus?: number } = {}) {
  fetchMock.mockImplementation((input) => {
    const url = String(input);
    requestedUrls.push(url);
    if (url.includes("/api/reports/sales")) return options.salesStatus ? json({ type: "urn:quickdish:problem:staff-unavailable", title: "Unavailable." }, options.salesStatus) : json(sales);
    if (url.includes("/api/reports/breakdown")) return json(breakdown);
    if (url.includes("/api/reports/payments")) return json(payments);
    if (url.includes("/api/reports/statutory-discounts")) return json(statutory);
    return json({ type: "urn:quickdish:problem:not-found", title: "Not found." }, 404);
  });
}

beforeEach(() => {
  requestedUrls.length = 0;
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
  vi.setSystemTime(new Date("2026-03-15T01:00:00Z"));
  respond();
});

afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe("ReportsWorkspace", () => {
  it("shows the day's numbers, the breakdown, the reconciliation and the statutory totals", async () => {
    render(<ReportsWorkspace />);

    expect(await screen.findByText("Net sales per paid order")).toBeInTheDocument();
    expect(screen.getByRole("heading", { name: "Daily sales" })).toBeInTheDocument();
    // Net sales reads the same on the card, in the table total and in the reconciliation.
    expect(screen.getAllByText("₱1,010.00").length).toBeGreaterThanOrEqual(2);
    expect(await screen.findByRole("rowheader", { name: "Chicken adobo" })).toBeInTheDocument();
    expect(await screen.findByRole("rowheader", { name: "GCash" })).toBeInTheDocument();
    expect(await screen.findByRole("rowheader", { name: "Senior citizen" })).toBeInTheDocument();
    // The VAT figures cover the issued receipts only, and the screen says so when they cover fewer.
    expect(screen.getByText(/no receipt yet/)).toBeInTheDocument();
    expect(screen.getByText(/no provider fee or payout record/)).toBeInTheDocument();
  });

  it("asks for the restaurant's own day and changes the window with a preset", async () => {
    render(<ReportsWorkspace />);
    await screen.findByText("Net sales per paid order");

    expect(requestedUrls.some((url) => url.includes("/api/reports/sales?from=2026-03-15&to=2026-03-15"))).toBe(true);

    fireEvent.click(screen.getByRole("button", { name: "Last 7 days" }));

    await waitFor(() => expect(requestedUrls.some((url) => url.includes("from=2026-03-09&to=2026-03-15"))).toBe(true));
    expect(screen.getByRole("button", { name: "Last 7 days" })).toHaveAttribute("aria-pressed", "true");
  });

  it("offers one CSV download per report, carrying the chosen window", async () => {
    render(<ReportsWorkspace />);

    const salesDownload = await screen.findByRole("link", { name: "Download sales CSV" });
    expect(salesDownload).toHaveAttribute("href", `/api/reports/sales/export.csv?from=${TODAY}&to=${TODAY}`);
    expect(await screen.findByRole("link", { name: "Download breakdown CSV" }))
      .toHaveAttribute("href", `/api/reports/breakdown/export.csv?from=${TODAY}&to=${TODAY}&dimension=ITEM`);
    expect(await screen.findByRole("link", { name: "Download payments CSV" }))
      .toHaveAttribute("href", `/api/reports/payments/export.csv?from=${TODAY}&to=${TODAY}`);
    expect(await screen.findByRole("link", { name: "Download statutory CSV" }))
      .toHaveAttribute("href", `/api/reports/statutory-discounts/export.csv?from=${TODAY}&to=${TODAY}`);
  });

  it("changes the breakdown dimension and the export link with it", async () => {
    render(<ReportsWorkspace />);
    await screen.findByRole("rowheader", { name: "Chicken adobo" });

    fireEvent.change(screen.getByLabelText("Group sales by"), { target: { value: "PAYMENT_METHOD" } });

    await waitFor(() => expect(requestedUrls.some((url) => url.includes("dimension=PAYMENT_METHOD"))).toBe(true));
    expect(screen.getByRole("link", { name: "Download breakdown CSV" }).getAttribute("href"))
      .toContain("dimension=PAYMENT_METHOD");
  });

  it("refuses an impossible window without asking the server", async () => {
    render(<ReportsWorkspace />);
    await screen.findByText("Net sales per paid order");
    requestedUrls.length = 0;

    fireEvent.change(screen.getByLabelText("From"), { target: { value: "2020-01-01" } });

    expect(await screen.findByRole("alert")).toHaveTextContent("366 days or fewer");
    expect(requestedUrls).toHaveLength(0);
  });

  it("reports a section that could not be loaded and retries it", async () => {
    respond({ salesStatus: 503 });
    render(<ReportsWorkspace />);

    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent("Daily sales could not be loaded");

    respond();
    fireEvent.click(within(alert).getByRole("button", { name: "Retry" }));

    expect(await screen.findByText("Net sales per paid order")).toBeInTheDocument();
  });
});
