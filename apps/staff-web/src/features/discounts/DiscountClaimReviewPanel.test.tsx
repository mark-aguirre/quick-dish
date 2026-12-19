import type { components } from "@quickdish/api-client";
import { cleanup, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { DiscountClaimReviewPanel } from "./DiscountClaimReviewPanel";

type Detail = components["schemas"]["DiscountClaimDetail"];
type Selection = NonNullable<Detail["calculation"]["selection"]>;

const selection: Selection = {
  selectionVersion: "QUICKDISH_DISCOUNT_SELECTION_1.0",
  selectedOption: "STATUTORY",
  reason: "STATUTORY_LOWER_PAYABLE",
  merchantPayableCentavos: 145000,
  statutoryPayableCentavos: 116429,
  merchantDiscountForgoneCentavos: 0,
  statutoryBenefitForgoneCentavos: 0,
  excludedRewardLineCount: 0,
  provisional: true,
  customerPreference: null,
};

/** Design E3: a deal on a line the benefit cannot reach is kept, so the claim grants both amounts. */
const claim = (overrides: Partial<Selection> | null = {}): Detail => ({
  id: "11111111-1111-4111-8111-111111111111",
  orderId: "22222222-2222-4222-8222-222222222222",
  orderNumber: "20261130-0001",
  tableNumber: "Table 7",
  chairNumber: "Chair 01",
  type: "SENIOR_CITIZEN",
  status: "PENDING",
  version: 0,
  customerName: "Juan Dela Cruz",
  evidenceState: "AVAILABLE",
  idType: "NCSC",
  idReferenceMasked: "••••5678",
  submittedAt: "2026-11-30T04:00:00Z",
  decidedAt: null,
  decidedBy: null,
  rejectionReason: null,
  payableCentavos: 116429,
  currency: "PHP",
  calculation: {
    calculationVersion: "QUICKDISH_CALCULATION_3.0",
    policyVersion: "PH_STATUTORY_DISCOUNT_1.0",
    provisional: true,
    grossCentavos: 150000,
    merchantDiscountCentavos: 5000,
    postPromotionGrossCentavos: 145000,
    eligibleGrossCentavos: 100000,
    eligibleBaseCentavos: 89286,
    vatExemptCentavos: 10714,
    discountCentavos: 17857,
    nonEligibleCentavos: 45000,
    payableCentavos: 116429,
    selection: overrides === null ? null : { ...selection, ...overrides },
  },
  items: [{ name: "Feast", quantity: 1, lineTotalCentavos: 100000, taxTreatment: "VATABLE", statutoryDiscountEligible: true }],
});

function renderPanel(detail: Detail) {
  render(<DiscountClaimReviewPanel claim={detail} busy={false} onBack={vi.fn()} onVerify={vi.fn()} onReject={vi.fn()} />);
  return screen.getByRole("region", { name: /claim review/i });
}

afterEach(() => {
  cleanup();
});

describe("DiscountClaimReviewPanel", () => {
  it("shows the kept merchant savings beside the statutory rows it was granted with", () => {
    const panel = renderPanel(claim());

    const calculation = within(panel).getByRole("region", { name: "Calculation" });
    expect(within(calculation).getByText("Merchant savings").closest("div")).toHaveTextContent("₱50.00");
    expect(within(calculation).getByText("Eligible amount").closest("div")).toHaveTextContent("₱892.86");
    expect(within(calculation).getByText("VAT exemption").closest("div")).toHaveTextContent("₱107.14");
    expect(within(calculation).getByText("Senior Citizen discount").closest("div")).toHaveTextContent("₱178.57");
    expect(within(calculation).getByText("Amount due").closest("div")).toHaveTextContent("₱1,164.29");
  });

  it("names both candidates, the selected option, its reason and the unrecorded preference", () => {
    const comparison = within(renderPanel(claim())).getByRole("region", { name: "Discount comparison" });

    expect(within(comparison).getByText("Restaurant deal pays").closest("div")).toHaveTextContent("₱1,450.00");
    expect(within(comparison).getByText("Statutory benefit pays").closest("div")).toHaveTextContent("₱1,164.29");
    expect(within(comparison).getByText("Selected").closest("div")).toHaveTextContent("Statutory benefit");
    expect(within(comparison).getByText("Reason").closest("div")).toHaveTextContent("The statutory benefit leaves less to pay");
    expect(within(comparison).getByText("Customer preference").closest("div")).toHaveTextContent("Not recorded");
  });

  it("names the restaurant deal when that is what the order will be charged with", () => {
    const comparison = within(renderPanel(claim({
      selectedOption: "MERCHANT",
      reason: "MERCHANT_LOWER_PAYABLE",
      merchantPayableCentavos: 70000,
      statutoryPayableCentavos: 71429,
      statutoryBenefitForgoneCentavos: 28571,
    }))).getByRole("region", { name: "Discount comparison" });

    expect(within(comparison).getByText("Selected").closest("div")).toHaveTextContent("Restaurant deal");
    expect(within(comparison).getByText("Reason").closest("div")).toHaveTextContent("The restaurant deal leaves less to pay");
  });

  it("counts the eligible lines a deal priced, so a reviewer can see why a benefit is smaller", () => {
    const comparison = within(renderPanel(claim({ excludedRewardLineCount: 2 })))
      .getByRole("region", { name: "Discount comparison" });

    expect(within(comparison).getByText("Deal-priced eligible lines").closest("div")).toHaveTextContent("2");
  });

  it("shows no comparison for a claim that predates the selection rule", () => {
    const panel = renderPanel(claim(null));

    expect(within(panel).queryByRole("region", { name: "Discount comparison" })).toBeNull();
    expect(within(panel).getByRole("region", { name: "Calculation" })).toBeInTheDocument();
  });

  it("carries no identification data beyond the masked reference", () => {
    const panel = renderPanel(claim());

    expect(panel).toHaveTextContent("••••5678");
    expect(panel).not.toHaveTextContent(/NCSC-\d/);
  });
});
