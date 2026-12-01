import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { PromotionAnalytics } from "./PromotionAnalytics";
import type { Promotion } from "./promotion-schemas";

const PROMOTION_ID = "11111111-1111-4111-8111-111111111111";
const PRODUCT_ID = "22222222-2222-4222-8222-222222222222";
const SECOND_PRODUCT_ID = "33333333-3333-4333-8333-333333333333";
const TABLE_ID = "44444444-4444-4444-8444-444444444444";

const promotion = {
  id: PROMOTION_ID,
  name: "Happy Hour",
  lifecycle: "PUBLISHED",
  status: "ACTIVE",
  type: "PERCENTAGE",
  activation: "AUTOMATIC",
  code: null,
  stacking: "EXCLUSIVE",
  priority: 10,
  startsAt: "2026-12-01T00:00:00+08:00",
  endsAt: "2026-12-31T23:59:00+08:00",
  minimumSpendCentavos: 0,
  reward: { percentageBasisPoints: 2000, fixedDiscountCentavos: null, maximumDiscountCentavos: null },
  includeAddOns: false,
  targets: [],
  schedules: [],
  usageLimits: { maximumRedemptions: null, maximumBudgetCentavos: null },
  usage: { redemptions: 2, discountCentavos: 9600, reservedRedemptions: 0, reservedDiscountCentavos: 0 },
  compliance: { permitRequirement: "NOT_SURE", agency: null, permitNumber: null, validFrom: null, validUntil: null },
  currentRevision: 2,
  publishedRevision: 2,
  version: 5,
  createdAt: "2026-11-20T08:00:00Z",
  updatedAt: "2026-11-30T08:00:00Z",
} as unknown as Promotion;

const analytics = (overrides: Record<string, unknown> = {}) => ({
  promotionId: PROMOTION_ID,
  name: "Happy Hour",
  from: "2026-11-02",
  to: "2026-12-01",
  totals: {
    paidOrders: 2,
    catalogGrossCentavos: 48000,
    promotionDiscountCentavos: 9600,
    merchantDiscountCentavos: 9600,
    salesAfterMerchantPromotionCentavos: 38400,
    statutoryDiscountCentavos: 0,
    paidSalesCentavos: 38400,
    averagePaidOrderCentavos: 19200,
  },
  revisions: [
    { revision: 1, name: "Merienda 20", publishedAt: "2026-11-20T08:00:00Z", paidOrders: 1, promotionDiscountCentavos: 3000, paidSalesCentavos: 12000 },
    { revision: 2, name: "Happy Hour", publishedAt: null, paidOrders: 1, promotionDiscountCentavos: 6600, paidSalesCentavos: 26400 },
  ],
  products: [
    { productId: PRODUCT_ID, name: "Adobo", quantity: 3, promotionDiscountCentavos: 9600 },
    { productId: SECOND_PRODUCT_ID, name: "Iced Tea", quantity: 1, promotionDiscountCentavos: 0 },
  ],
  tables: [{ tableId: TABLE_ID, label: "Table 7", paidOrders: 2, promotionDiscountCentavos: 9600, paidSalesCentavos: 38400 }],
  ...overrides,
});

const fetchMock = vi.fn<typeof fetch>();
const json = (value: unknown, status = 200) => Promise.resolve(Response.json(value, { status }));

function renderAnalytics() {
  const onClose = vi.fn();
  const view = render(<PromotionAnalytics promotion={promotion} onClose={onClose} />);
  return { onClose, ...view };
}

const requestedUrls = () => fetchMock.mock.calls.map(([url]) => String(url));

/** The 30 Manila days the panel asks for on its own, computed the way the panel computes them. */
function defaultRange(): { from: string; to: string } {
  const to = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Manila", year: "numeric", month: "2-digit", day: "2-digit" }).format(new Date());
  const [year = 2026, month = 1, day = 1] = to.split("-").map(Number);
  const first = new Date(Date.UTC(year, month - 1, day));
  first.setUTCDate(first.getUTCDate() - 29);
  return { from: first.toISOString().slice(0, 10), to };
}

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("PromotionAnalytics", () => {
  it("loads the campaign's own results for a Manila day range and defines every metric", async () => {
    fetchMock.mockImplementation(() => json(analytics()));

    renderAnalytics();

    expect(screen.getByRole("status")).toHaveTextContent(/loading results/i);
    expect(await screen.findByText("Paid orders with this promotion")).toBeInTheDocument();
    expect(screen.getByText(/restaurant time \(Asia\/Manila\)/)).toBeInTheDocument();
    expect(screen.getAllByText("Sales from promoted orders").length).toBeGreaterThan(0);
    expect(screen.getAllByText("₱384.00").length).toBeGreaterThan(0);
    expect(screen.getByText("₱192.00")).toBeInTheDocument();
    expect(screen.getByText("₱480.00")).toBeInTheDocument();
    expect(screen.getByText("Discount from this promotion")).toBeInTheDocument();
    expect(screen.getByText("Discount from all promotions")).toBeInTheDocument();
    expect(screen.getByText("Senior Citizen and PWD discounts")).toBeInTheDocument();
    expect(requestedUrls()).toEqual([`/api/promotions/${PROMOTION_ID}/analytics?from=${defaultRange().from}&to=${defaultRange().to}`]);
    const [, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(init.cache).toBe("no-store");
  });

  it("names the merchant and statutory layers apart and never claims an uplift", async () => {
    fetchMock.mockImplementation(() => json(analytics({
      totals: { ...analytics().totals, statutoryDiscountCentavos: 3429, paidSalesCentavos: 34971, averagePaidOrderCentavos: 17486 },
    })));

    renderAnalytics();

    expect(await screen.findByText("₱349.71")).toBeInTheDocument();
    expect(screen.getByText("₱34.29")).toBeInTheDocument();
    expect(screen.getByText(/legal entitlement, not a cost of this promotion/i)).toBeInTheDocument();
    expect(document.body.textContent).not.toMatch(/revenue generated|revenue increased|uplift/i);
    expect(screen.getByText(/does not report a redemption rate, new or returning guests/i)).toBeInTheDocument();
  });

  it("rolls each published version up under the name it carried", async () => {
    fetchMock.mockImplementation(() => json(analytics()));

    renderAnalytics();

    const versions = within(await screen.findByRole("table", { name: /each published version/i }));
    expect(versions.getByRole("rowheader", { name: "Revision 1" })).toBeInTheDocument();
    expect(versions.getByText("Merienda 20")).toBeInTheDocument();
    expect(versions.getByRole("rowheader", { name: "Revision 2" })).toBeInTheDocument();
    expect(versions.getByText("Never published")).toBeInTheDocument();
  });

  it("breaks the orders down by item and table in the order the server returned", async () => {
    fetchMock.mockImplementation(() => json(analytics()));

    renderAnalytics();

    const items = within(await screen.findByRole("table", { name: /most ordered first/i }));
    expect(items.getAllByRole("rowheader").map((cell) => cell.textContent)).toEqual(["Adobo", "Iced Tea"]);
    expect(items.getByText("₱0.00")).toBeInTheDocument();
    const tables = within(screen.getByRole("table", { name: /most paid orders first/i }));
    expect(tables.getByRole("rowheader", { name: "Table 7" })).toBeInTheDocument();
  });

  it("asks only for the days the administrator chose and shows only that answer", async () => {
    fetchMock.mockImplementationOnce(() => json(analytics()));
    fetchMock.mockImplementation(() => json(analytics({
      totals: { ...analytics().totals, paidOrders: 1, paidSalesCentavos: 12000, averagePaidOrderCentavos: 12000 },
    })));

    renderAnalytics();
    await waitFor(() => expect(screen.getAllByText("₱384.00").length).toBeGreaterThan(0));

    const chosen = defaultRange().to;
    fireEvent.change(screen.getByLabelText("First day"), { target: { value: chosen } });
    fireEvent.click(screen.getByRole("button", { name: /show these days/i }));

    await waitFor(() => expect(screen.getAllByText("₱120.00").length).toBeGreaterThan(0));
    expect(requestedUrls()).toHaveLength(2);
    expect(requestedUrls()[1]).toBe(`/api/promotions/${PROMOTION_ID}/analytics?from=${chosen}&to=${chosen}`);
    expect(screen.getByText("Paid orders with this promotion").closest("div")).toHaveTextContent("1");
  });

  it("refuses a backwards range in the browser before asking", async () => {
    fetchMock.mockImplementation(() => json(analytics()));
    renderAnalytics();
    await screen.findByText("Paid orders with this promotion");

    fireEvent.change(screen.getByLabelText("First day"), { target: { value: "2026-12-01" } });
    fireEvent.change(screen.getByLabelText("Last day"), { target: { value: "2026-11-01" } });
    fireEvent.click(screen.getByRole("button", { name: /show these days/i }));

    expect(screen.getByRole("alert")).toHaveTextContent(/must not be after the last day/i);
    expect(requestedUrls()).toHaveLength(1);
  });

  it("offers a retry when the results cannot load and does not invent figures", async () => {
    fetchMock.mockImplementationOnce(() => json({ detail: "nope" }, 502));
    fetchMock.mockImplementation(() => json(analytics()));

    renderAnalytics();

    const failure = await screen.findByRole("alert");
    expect(failure).toHaveTextContent(/results could not load/i);
    expect(screen.queryByText("Paid orders with this promotion")).not.toBeInTheDocument();
    fireEvent.click(within(failure).getByRole("button", { name: /try again/i }));

    expect(await screen.findByText("Paid orders with this promotion")).toBeInTheDocument();
  });

  it("treats an answer it cannot trust as a failure rather than showing it", async () => {
    fetchMock.mockImplementation(() => json({ ...analytics(), totals: { ...analytics().totals, paidSalesCentavos: -1 } }));

    renderAnalytics();

    expect(await screen.findByRole("alert")).toHaveTextContent(/results could not load/i);
  });

  it("says plainly when no order in those days was paid", async () => {
    fetchMock.mockImplementation(() => json(analytics({
      totals: { paidOrders: 0, catalogGrossCentavos: 0, promotionDiscountCentavos: 0, merchantDiscountCentavos: 0, salesAfterMerchantPromotionCentavos: 0, statutoryDiscountCentavos: 0, paidSalesCentavos: 0, averagePaidOrderCentavos: 0 },
      revisions: [],
      products: [],
      tables: [],
    })));

    renderAnalytics();

    expect(await screen.findByText(/no paid orders in these days/i)).toBeInTheDocument();
    expect(screen.getByText(/or that this promotion made free/i)).toBeInTheDocument();
    expect(screen.queryByRole("table")).not.toBeInTheDocument();
  });

  it("returns to the promotion list on request", async () => {
    fetchMock.mockImplementation(() => json(analytics()));
    const { onClose } = renderAnalytics();
    await screen.findByText("Paid orders with this promotion");

    fireEvent.click(screen.getByRole("button", { name: /back to promotions/i }));

    expect(onClose).toHaveBeenCalledOnce();
  });
});
