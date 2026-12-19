import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { DiscountClaimWorkspace } from "./DiscountClaimWorkspace";

const fetchMock = vi.fn<typeof fetch>();
const summary = {
  id: "11111111-1111-4111-8111-111111111111", orderId: "22222222-2222-4222-8222-222222222222",
  orderNumber: "20261130-0001", tableNumber: "Table 7", chairNumber: "Chair 01", type: "PWD", status: "PENDING",
  version: 0, customerName: "Maria Santos", evidenceState: "MASKED", idType: "PWD_ID", idReferenceMasked: "••••5678",
  submittedAt: "2026-11-30T04:00:00Z", payableCentavos: 80000, currency: "PHP",
};
/** The provisional comparison a reviewer sees before deciding: the statutory benefit leaves less to pay. */
const selection = {
  selectionVersion: "QUICKDISH_DISCOUNT_SELECTION_1.0", selectedOption: "STATUTORY",
  reason: "STATUTORY_LOWER_PAYABLE", merchantPayableCentavos: 109000, statutoryPayableCentavos: 80000,
  merchantDiscountForgoneCentavos: 3000, statutoryBenefitForgoneCentavos: 0, excludedRewardLineCount: 1,
  provisional: true, customerPreference: null,
};
const detail = {
  ...summary, decidedAt: null, decidedBy: null, rejectionReason: null,
  calculation: { calculationVersion: "QUICKDISH_CALCULATION_3.0", policyVersion: "PH_STATUTORY_DISCOUNT_1.0", provisional: true, grossCentavos: 112000, merchantDiscountCentavos: 0, postPromotionGrossCentavos: 112000, eligibleGrossCentavos: 112000, eligibleBaseCentavos: 100000, vatExemptCentavos: 12000, discountCentavos: 20000, nonEligibleCentavos: 0, payableCentavos: 80000, selection },
  items: [{ name: "Meal", quantity: 1, lineTotalCentavos: 112000, taxTreatment: "VATABLE", statutoryDiscountEligible: true }],
};
/** A claim recorded before the selection rule: there is nothing to compare, so no comparison is shown. */
const historicalDetail = {
  ...detail,
  calculation: { ...detail.calculation, calculationVersion: "QUICKDISH_CALCULATION_2.0", selection: null },
};
const json = (value: unknown, status = 200) => Promise.resolve(Response.json(value, { status }));

beforeEach(() => { fetchMock.mockReset(); vi.stubGlobal("fetch", fetchMock); });
afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

describe("DiscountClaimWorkspace", () => {
  it("shows loading, then a compact pending list and masked review detail", async () => {
    fetchMock.mockImplementation((input) => String(input).includes("/list?") ? json({ items: [summary], page: 0, size: 20, totalElements: 1, totalPages: 1 }) : json(detail));
    render(<DiscountClaimWorkspace />);
    expect(screen.getByRole("status")).toHaveTextContent(/loading discount claims/i);
    expect(await screen.findByText("Maria Santos")).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: /review Maria Santos/i }));
    expect(await screen.findByRole("region", { name: /claim review/i })).toHaveTextContent("••••5678");
    expect(screen.getByText("VAT exemption")).toBeInTheDocument();
    expect(screen.getByText("PWD discount")).toBeInTheDocument();
    expect(document.body).not.toHaveTextContent(/PWD-12345678/);
  });

  it("shows what verifying will grant and what the restaurant deal would have cost", async () => {
    fetchMock.mockImplementation((input) => String(input).includes("/list?") ? json({ items: [summary], page: 0, size: 20, totalElements: 1, totalPages: 1 }) : json(detail));
    render(<DiscountClaimWorkspace />);
    fireEvent.click(await screen.findByRole("button", { name: /review Maria Santos/i }));

    const panel = await screen.findByRole("region", { name: /claim review/i });
    expect(within(panel).getByText("Merchant savings").closest("div")).toHaveTextContent("₱0.00");
    const comparison = within(panel).getByRole("region", { name: /discount comparison/i });
    expect(within(comparison).getByText("Restaurant deal pays").closest("div")).toHaveTextContent("₱1,090.00");
    expect(within(comparison).getByText("Statutory benefit pays").closest("div")).toHaveTextContent("₱800.00");
    expect(within(comparison).getByText("Selected").closest("div")).toHaveTextContent("Statutory benefit");
    expect(within(comparison).getByText("Reason").closest("div")).toHaveTextContent("The statutory benefit leaves less to pay");
    expect(within(comparison).getByText("Deal-priced eligible lines").closest("div")).toHaveTextContent("1");
    expect(within(comparison).getByText("Customer preference").closest("div")).toHaveTextContent("Not recorded");
  });

  it("hides the comparison for a claim recorded before the selection rule", async () => {
    fetchMock.mockImplementation((input) => String(input).includes("/list?") ? json({ items: [summary], page: 0, size: 20, totalElements: 1, totalPages: 1 }) : json(historicalDetail));
    render(<DiscountClaimWorkspace />);
    fireEvent.click(await screen.findByRole("button", { name: /review Maria Santos/i }));

    const panel = await screen.findByRole("region", { name: /claim review/i });
    expect(within(panel).getByText("Amount due").closest("div")).toHaveTextContent("₱800.00");
    expect(within(panel).queryByRole("region", { name: /discount comparison/i })).toBeNull();
    expect(within(panel).queryByText("Restaurant deal pays")).toBeNull();
  });

  it("states the amount each decision produces before it is taken", async () => {
    fetchMock.mockImplementation((input) => String(input).includes("/list?") ? json({ items: [summary], page: 0, size: 20, totalElements: 1, totalPages: 1 }) : json(detail));
    render(<DiscountClaimWorkspace />);
    fireEvent.click(await screen.findByRole("button", { name: /review Maria Santos/i }));

    fireEvent.click(await screen.findByRole("button", { name: /^verify claim$/i }));
    const verify = screen.getByRole("dialog", { name: /verify discount claim/i });
    expect(verify).toHaveTextContent("This order will come to ₱800.00.");
    fireEvent.click(within(verify).getByRole("button", { name: /cancel/i }));

    fireEvent.click(screen.getByRole("button", { name: /^reject claim$/i }));
    const reject = screen.getByRole("dialog", { name: /reject discount claim/i });
    expect(reject).toHaveTextContent("Rejecting restores the restaurant promotion this order was sold with, in full.");
    expect(reject).toHaveTextContent("The order will come to ₱1,090.00.");
  });

  it("shows useful empty and load-error states", async () => {
    fetchMock.mockResolvedValueOnce(Response.json({}, { status: 503 }));
    const view = render(<DiscountClaimWorkspace />);
    expect(await screen.findByRole("alert")).toHaveTextContent(/could not load/i);
    view.unmount();
    fetchMock.mockResolvedValueOnce(Response.json({ items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 }));
    render(<DiscountClaimWorkspace />);
    expect(await screen.findByText(/no pending discount claims/i)).toBeInTheDocument();
  });

  it("verifies once and refreshes the queue", async () => {
    let listCalls = 0;
    fetchMock.mockImplementation((input, init) => {
      const url = String(input);
      if (url.includes("/list?")) { listCalls++; return json({ items: listCalls === 1 ? [summary] : [], page: 0, size: 20, totalElements: listCalls === 1 ? 1 : 0, totalPages: listCalls === 1 ? 1 : 0 }); }
      if (url.endsWith("/verify") && init?.method === "POST") return json({ ...detail, status: "VERIFIED", version: 1, calculation: { ...detail.calculation, provisional: false } });
      return json(detail);
    });
    render(<DiscountClaimWorkspace />);
    fireEvent.click(await screen.findByRole("button", { name: /review Maria Santos/i }));
    const verify = await screen.findByRole("button", { name: /^verify claim$/i });
    fireEvent.click(verify);
    const dialog = screen.getByRole("dialog", { name: /verify discount claim/i });
    expect(fetchMock.mock.calls.filter(([url]) => String(url).endsWith("/verify"))).toHaveLength(0);
    const confirm = within(dialog).getByRole("button", { name: /confirm verification/i });
    fireEvent.click(confirm);
    fireEvent.click(confirm);
    await waitFor(() => expect(fetchMock.mock.calls.filter(([url]) => String(url).endsWith("/verify"))).toHaveLength(1));
    expect(await screen.findByText(/no pending discount claims/i)).toBeInTheDocument();
  });

  it("requires a rejection reason and submits the expected version", async () => {
    fetchMock.mockImplementation((input, init) => {
      const url = String(input);
      if (url.includes("/list?")) return json({ items: [summary], page: 0, size: 20, totalElements: 1, totalPages: 1 });
      if (url.endsWith("/reject") && init?.method === "POST") return json({ ...detail, status: "REJECTED", version: 1 });
      return json(detail);
    });
    render(<DiscountClaimWorkspace />);
    fireEvent.click(await screen.findByRole("button", { name: /review Maria Santos/i }));
    fireEvent.click(await screen.findByRole("button", { name: /^reject claim$/i }));
    const dialog = screen.getByRole("dialog", { name: /reject discount claim/i });
    expect(within(dialog).getByRole("button", { name: /^reject claim$/i })).toBeDisabled();
    fireEvent.change(within(dialog).getByLabelText("Reason"), { target: { value: "ID could not be verified" } });
    fireEvent.click(within(dialog).getByRole("button", { name: /^reject claim$/i }));
    await waitFor(() => expect(fetchMock.mock.calls.some(([, init]) => String(init?.body).includes('"expectedVersion":0') && String(init?.body).includes("ID could not be verified"))).toBe(true));
  });
});
