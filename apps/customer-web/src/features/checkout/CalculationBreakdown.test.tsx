import { cleanup, render, screen, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { OrderStatus } from "../order/OrderStatus";
import { ORDER_ID, publicOrder, selectionFixture } from "./checkout.fixture";
import { PaymentSummary } from "./PaymentSummary";
import type { DiscountSelection } from "./checkout-client";
import type { CalculationBreakdownValue } from "./CalculationBreakdown";

const POLICY = { fakeCheckoutBase: null };

/** One outcome of design 11.1: the amounts, the selection, and the rows and sentences they must produce. */
interface Outcome {
  claimType: "SENIOR_CITIZEN" | "PWD";
  calculation: CalculationBreakdownValue;
  selection: DiscountSelection;
  /** Rows that must be present, as a label and the amount its row carries. */
  rows: readonly (readonly [string, string])[];
  /** Row labels that must not appear at all. */
  absent: readonly string[];
  comparison: readonly (string | RegExp)[] | null;
  split: string | null;
}

const E1_MERCHANT_WINS: Outcome = {
  claimType: "SENIOR_CITIZEN",
  calculation: { grossCentavos: 100000, merchantDiscountCentavos: 30000, eligibleBaseCentavos: 0, vatExemptCentavos: 0, discountCentavos: 0, payableCentavos: 70000, serviceChargeRateBasisPoints: 0, serviceChargeCentavos: 0, amountDueCentavos: 70000 },
  selection: selectionFixture({
    selectedOption: "MERCHANT",
    reason: "MERCHANT_LOWER_PAYABLE",
    merchantPayableCentavos: 70000,
    statutoryPayableCentavos: 71429,
    merchantDiscountForgoneCentavos: 0,
    statutoryBenefitForgoneCentavos: 28571,
  }),
  rows: [["Menu subtotal", "₱1,000.00"], ["Merchant savings", "₱300.00"], ["Senior Citizen benefit not applied", "₱285.71"], ["Amount due", "₱700.00"]],
  absent: ["Eligible amount", "VAT exemption", "Senior Citizen discount", "Deal not applied"],
  comparison: [/Today’s deal gave you more than the Senior Citizen benefit/, "₱700.00", "₱714.29"],
  split: null,
};

const E2_STATUTORY_WINS: Outcome = {
  claimType: "SENIOR_CITIZEN",
  calculation: { grossCentavos: 100000, merchantDiscountCentavos: 0, eligibleBaseCentavos: 89286, vatExemptCentavos: 10714, discountCentavos: 17857, payableCentavos: 71429, serviceChargeRateBasisPoints: 0, serviceChargeCentavos: 0, amountDueCentavos: 71429 },
  selection: selectionFixture(),
  rows: [["Menu subtotal", "₱1,000.00"], ["Eligible amount", "₱892.86"], ["VAT exemption", "₱107.14"], ["Senior Citizen discount", "₱178.57"], ["Deal not applied", "₱100.00"], ["Amount due", "₱714.29"]],
  absent: ["Merchant savings", "Senior Citizen benefit not applied"],
  comparison: [/The Senior Citizen benefit gave you more than today’s deal/, "₱714.29", "₱900.00"],
  split: null,
};

const TIE: Outcome = {
  claimType: "PWD",
  calculation: { grossCentavos: 100000, merchantDiscountCentavos: 0, eligibleBaseCentavos: 89286, vatExemptCentavos: 10714, discountCentavos: 17857, payableCentavos: 71429, serviceChargeRateBasisPoints: 0, serviceChargeCentavos: 0, amountDueCentavos: 71429 },
  selection: selectionFixture({
    reason: "EQUAL_PAYABLE_STATUTORY_PREFERRED",
    merchantPayableCentavos: 71429,
    statutoryPayableCentavos: 71429,
    merchantDiscountForgoneCentavos: 28571,
  }),
  rows: [["VAT exemption", "₱107.14"], ["PWD discount", "₱178.57"], ["Deal not applied", "₱285.71"], ["Amount due", "₱714.29"]],
  absent: ["PWD benefit not applied"],
  comparison: [/came to the same amount, so your PWD benefit was applied/],
  split: null,
};

const E5_NO_BENEFIT: Outcome = {
  claimType: "SENIOR_CITIZEN",
  calculation: { grossCentavos: 100000, merchantDiscountCentavos: 25000, eligibleBaseCentavos: 0, vatExemptCentavos: 0, discountCentavos: 0, payableCentavos: 75000, serviceChargeRateBasisPoints: 0, serviceChargeCentavos: 0, amountDueCentavos: 75000 },
  selection: selectionFixture({
    selectedOption: "MERCHANT",
    reason: "NO_STATUTORY_BENEFIT",
    merchantPayableCentavos: 75000,
    statutoryPayableCentavos: 75000,
    merchantDiscountForgoneCentavos: 0,
    statutoryBenefitForgoneCentavos: 0,
    excludedRewardLineCount: 1,
  }),
  rows: [["Merchant savings", "₱250.00"], ["Amount due", "₱750.00"]],
  absent: ["Eligible amount", "VAT exemption", "Senior Citizen discount", "Deal not applied", "Senior Citizen benefit not applied"],
  comparison: null,
  split: "Items priced by a deal keep that deal. The Senior Citizen discount cannot also be applied to them, so no Senior Citizen discount applies to this order.",
};

const CLAIM_REJECTED: Outcome = {
  claimType: "PWD",
  calculation: { grossCentavos: 100000, merchantDiscountCentavos: 10000, eligibleBaseCentavos: 0, vatExemptCentavos: 0, discountCentavos: 0, payableCentavos: 90000, serviceChargeRateBasisPoints: 0, serviceChargeCentavos: 0, amountDueCentavos: 90000 },
  selection: selectionFixture({
    selectedOption: "MERCHANT",
    reason: "CLAIM_REJECTED",
    merchantPayableCentavos: 90000,
    statutoryPayableCentavos: 71429,
    merchantDiscountForgoneCentavos: 0,
    statutoryBenefitForgoneCentavos: 28571,
  }),
  rows: [["Merchant savings", "₱100.00"], ["Amount due", "₱900.00"]],
  absent: ["Eligible amount", "VAT exemption", "PWD discount", "Deal not applied", "PWD benefit not applied"],
  comparison: null,
  split: null,
};

const CUSTOMER_CHOSE_STATUTORY: Outcome = {
  claimType: "SENIOR_CITIZEN",
  calculation: { grossCentavos: 100000, merchantDiscountCentavos: 0, eligibleBaseCentavos: 89286, vatExemptCentavos: 10714, discountCentavos: 17857, payableCentavos: 71429, serviceChargeRateBasisPoints: 0, serviceChargeCentavos: 0, amountDueCentavos: 71429 },
  selection: selectionFixture({
    reason: "CUSTOMER_SELECTED_STATUTORY",
    merchantPayableCentavos: 70000,
    statutoryPayableCentavos: 71429,
    merchantDiscountForgoneCentavos: 30000,
    customerPreference: "STATUTORY",
  }),
  rows: [["VAT exemption", "₱107.14"], ["Deal not applied", "₱300.00"], ["Amount due", "₱714.29"]],
  absent: ["Senior Citizen benefit not applied"],
  comparison: [/You chose the Senior Citizen benefit/, "₱714.29", "₱700.00"],
  split: null,
};

const CUSTOMER_CHOSE_DEAL: Outcome = {
  claimType: "SENIOR_CITIZEN",
  calculation: { grossCentavos: 100000, merchantDiscountCentavos: 30000, eligibleBaseCentavos: 0, vatExemptCentavos: 0, discountCentavos: 0, payableCentavos: 70000, serviceChargeRateBasisPoints: 0, serviceChargeCentavos: 0, amountDueCentavos: 70000 },
  selection: selectionFixture({
    selectedOption: "MERCHANT",
    reason: "CUSTOMER_SELECTED_MERCHANT",
    merchantPayableCentavos: 70000,
    statutoryPayableCentavos: 71429,
    merchantDiscountForgoneCentavos: 0,
    statutoryBenefitForgoneCentavos: 28571,
    customerPreference: "MERCHANT",
  }),
  rows: [["Merchant savings", "₱300.00"], ["Senior Citizen benefit not applied", "₱285.71"], ["Amount due", "₱700.00"]],
  absent: ["Eligible amount", "VAT exemption", "Senior Citizen discount"],
  comparison: [/You chose today’s deal/, "₱700.00", "₱714.29"],
  split: null,
};

/** Design E3: the deal on a line the benefit could not reach is kept, so both rows are true at once. */
const E3_BOTH_KEPT: Outcome = {
  claimType: "SENIOR_CITIZEN",
  calculation: { grossCentavos: 150000, merchantDiscountCentavos: 5000, eligibleBaseCentavos: 89286, vatExemptCentavos: 10714, discountCentavos: 17857, payableCentavos: 116429, serviceChargeRateBasisPoints: 0, serviceChargeCentavos: 0, amountDueCentavos: 116429 },
  selection: selectionFixture({
    merchantPayableCentavos: 145000,
    statutoryPayableCentavos: 116429,
    merchantDiscountForgoneCentavos: 0,
  }),
  rows: [["Menu subtotal", "₱1,500.00"], ["Merchant savings", "₱50.00"], ["VAT exemption", "₱107.14"], ["Senior Citizen discount", "₱178.57"], ["Amount due", "₱1,164.29"]],
  absent: ["Deal not applied", "Senior Citizen benefit not applied"],
  comparison: [/The Senior Citizen benefit gave you more than today’s deal/],
  split: null,
};

/** Design E4: a benefit was granted on the other lines, and the deal-priced ones keep their deal. */
const E4_SPLIT: Outcome = {
  claimType: "PWD",
  calculation: { grossCentavos: 120000, merchantDiscountCentavos: 20000, eligibleBaseCentavos: 89286, vatExemptCentavos: 10714, discountCentavos: 17857, payableCentavos: 71429, serviceChargeRateBasisPoints: 0, serviceChargeCentavos: 0, amountDueCentavos: 71429 },
  selection: selectionFixture({
    merchantPayableCentavos: 100000,
    statutoryPayableCentavos: 71429,
    merchantDiscountForgoneCentavos: 0,
    excludedRewardLineCount: 1,
  }),
  rows: [["Merchant savings", "₱200.00"], ["PWD discount", "₱178.57"], ["Amount due", "₱714.29"]],
  absent: ["Deal not applied"],
  comparison: [/The PWD benefit gave you more than today’s deal/],
  split: "Items priced by a deal keep that deal. The PWD discount applies to your other eligible items.",
};

/** No eligible line at all, so there is no split to explain either. */
const NOTHING_QUALIFIES: Outcome = {
  claimType: "SENIOR_CITIZEN",
  calculation: { grossCentavos: 50000, merchantDiscountCentavos: 0, eligibleBaseCentavos: 0, vatExemptCentavos: 0, discountCentavos: 0, payableCentavos: 50000, serviceChargeRateBasisPoints: 0, serviceChargeCentavos: 0, amountDueCentavos: 50000 },
  selection: selectionFixture({
    selectedOption: "MERCHANT",
    reason: "NO_STATUTORY_BENEFIT",
    merchantPayableCentavos: 50000,
    statutoryPayableCentavos: 50000,
    merchantDiscountForgoneCentavos: 0,
    statutoryBenefitForgoneCentavos: 0,
  }),
  rows: [["Menu subtotal", "₱500.00"], ["Amount due", "₱500.00"]],
  absent: ["Merchant savings", "Eligible amount", "VAT exemption", "Senior Citizen discount"],
  comparison: null,
  split: "No items on this order qualify for the Senior Citizen benefit.",
};

const REASON_CASES: readonly (readonly [string, Outcome])[] = [
  ["MERCHANT_LOWER_PAYABLE", E1_MERCHANT_WINS],
  ["STATUTORY_LOWER_PAYABLE", E2_STATUTORY_WINS],
  ["EQUAL_PAYABLE_STATUTORY_PREFERRED", TIE],
  ["NO_STATUTORY_BENEFIT", E5_NO_BENEFIT],
  ["CLAIM_REJECTED", CLAIM_REJECTED],
  ["CUSTOMER_SELECTED_STATUTORY", CUSTOMER_CHOSE_STATUTORY],
  ["CUSTOMER_SELECTED_MERCHANT", CUSTOMER_CHOSE_DEAL],
];

/** The checkout mount: PaymentSummary, as CheckoutSummary renders it once the server has answered. */
function renderCheckoutMount(outcome: Pick<Outcome, "calculation" | "claimType" | "selection">, provisional = false) {
  render(
    <PaymentSummary
      quoteState={{ kind: "idle" }}
      fallbackSubtotalCentavos={outcome.calculation.grossCentavos}
      authoritativeCalculation={outcome.calculation}
      claimType={outcome.claimType}
      selection={outcome.selection}
      provisional={provisional}
      onRetry={vi.fn()}
    />,
  );
  return breakdown(provisional);
}

/** The order-page mount: the claim card on the diner's own order page, after the decision. */
async function renderOrderMount(outcome: Pick<Outcome, "calculation" | "claimType" | "selection">, provisional = false) {
  renderOrderPage({
    statutoryClaim: { type: outcome.claimType, status: "VERIFIED", maskedIdReference: "••••5678", rejectionReason: null },
    calculation: {
      version: "QUICKDISH_CALCULATION_3.0",
      grossCentavos: outcome.calculation.grossCentavos,
      merchantDiscountCentavos: outcome.calculation.merchantDiscountCentavos,
      postPromotionGrossCentavos: outcome.calculation.grossCentavos - outcome.calculation.merchantDiscountCentavos,
      eligibleBaseCentavos: outcome.calculation.eligibleBaseCentavos,
      vatExemptCentavos: outcome.calculation.vatExemptCentavos,
      statutoryDiscountCentavos: outcome.calculation.discountCentavos,
      payableCentavos: outcome.calculation.payableCentavos,
      serviceChargeRateBasisPoints: outcome.calculation.serviceChargeRateBasisPoints,
      serviceChargeCentavos: outcome.calculation.serviceChargeCentavos,
      amountDueCentavos: outcome.calculation.amountDueCentavos,
      provisional,
      selection: outcome.selection,
    },
    serviceChargeCentavos: outcome.calculation.serviceChargeCentavos,
  });
  await screen.findByRole("heading", { level: 1 });
  return breakdown(provisional);
}

/** Renders the order page against one stubbed status answer. */
function renderOrderPage(overrides: Record<string, unknown>) {
  const fetchMock = vi.fn().mockImplementation((url: string) =>
    url === `/api/orders/${ORDER_ID}`
      ? Promise.resolve(Response.json(publicOrder("AWAITING_PAYMENT", overrides)))
      : Promise.reject(new Error(`unexpected request ${url}`)));
  vi.stubGlobal("fetch", fetchMock);
  render(<OrderStatus orderId={ORDER_ID} variant="status" policy={POLICY} navigate={vi.fn()} />);
}

function breakdown(provisional: boolean) {
  return screen.getByRole("region", { name: provisional ? "Estimated price calculation" : "Final price calculation" });
}

/** One row of the breakdown. The total is found by its own class, because the heading repeats its label. */
function row(region: HTMLElement, label: string): Element | null {
  if (label === "Amount due" || label === "Estimated amount") return region.querySelector(".cm-calculation__total");
  return within(region).getByText(label).closest("div");
}

/** Every row, omission and sentence design 11.1 requires for one outcome, wherever it is mounted. */
function expectOutcome(region: HTMLElement, outcome: Outcome) {
  for (const [label, amount] of outcome.rows) {
    expect(row(region, label), `row ${label}`).toHaveTextContent(amount);
  }
  for (const label of outcome.absent) {
    expect(within(region).queryByText(label), `row ${label}`).toBeNull();
  }
  const why = region.querySelector(".cm-calculation__why");
  if (outcome.comparison === null) {
    expect(why).toBeNull();
  } else {
    for (const fragment of outcome.comparison) expect(why).toHaveTextContent(fragment);
  }
  const split = region.querySelector(".cm-calculation__split");
  if (outcome.split === null) expect(split).toBeNull();
  else expect(split).toHaveTextContent(outcome.split);
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe("one case per reason, through both of the component's mounts", () => {
  it.each(REASON_CASES)("%s on the checkout panel", (_reason, outcome) => {
    expectOutcome(renderCheckoutMount(outcome), outcome);
  });

  it.each(REASON_CASES)("%s on the order page", async (_reason, outcome) => {
    expectOutcome(await renderOrderMount(outcome), outcome);
  });
});

describe("the four rules that govern every row", () => {
  it("R1: a statutory selection that kept a deal shows both, and the rows reconcile to the amount due", async () => {
    const reconciles = (region: HTMLElement) => {
      expectOutcome(region, E3_BOTH_KEPT);
      const amounts = [...region.querySelectorAll("dd data")].map((amount) => Number(amount.getAttribute("value")));
      expect(amounts).toEqual([150000, 5000, 89286, 10714, 17857, 116429]);
      expect(150000 - 5000 - 10714 - 17857).toBe(116429);
    };

    reconciles(renderCheckoutMount(E3_BOTH_KEPT));
    cleanup();
    reconciles(await renderOrderMount(E3_BOTH_KEPT));
  });

  it("R2: a statutory selection that forgoes nothing shows no Deal not applied row", () => {
    const region = renderCheckoutMount(E3_BOTH_KEPT);
    expect(E3_BOTH_KEPT.selection.merchantDiscountForgoneCentavos).toBe(0);
    expect(within(region).queryByText("Deal not applied")).toBeNull();
    expect(region).not.toHaveTextContent("₱0.00");
  });

  it("R3: a rejected claim and an order with no benefit weigh nothing, so neither explains a comparison", async () => {
    for (const outcome of [CLAIM_REJECTED, E5_NO_BENEFIT]) {
      const region = await renderOrderMount(outcome);
      expect(region.querySelector(".cm-calculation__why")).toBeNull();
      cleanup();
    }
  });

  it("R1 and R4: a merchant selection on the order page shows no zero-amount statutory row", async () => {
    const region = await renderOrderMount(E1_MERCHANT_WINS);
    expect(E1_MERCHANT_WINS.calculation.eligibleBaseCentavos).toBe(0);
    expect(within(region).queryByText("Eligible amount")).toBeNull();
    expect(within(region).queryByText("VAT exemption")).toBeNull();
    expect(within(region).queryByText("Senior Citizen discount")).toBeNull();
    expect(region).not.toHaveTextContent("₱0.00");
  });
});

describe("the reward and bundle split", () => {
  it("names the split when a benefit was granted on the other lines", () => {
    expectOutcome(renderCheckoutMount(E4_SPLIT), E4_SPLIT);
  });

  it("says a deal is the reason no benefit applies, without implying one was granted", () => {
    const region = renderCheckoutMount(E5_NO_BENEFIT);
    expect(region.querySelector(".cm-calculation__split")).toHaveTextContent(E5_NO_BENEFIT.split!);
  });

  it("says nothing qualified when no eligible line existed at all", () => {
    const region = renderCheckoutMount(NOTHING_QUALIFIES);
    expect(region.querySelector(".cm-calculation__split")).toHaveTextContent("No items on this order qualify for the Senior Citizen benefit.");
    expect(region.querySelector(".cm-calculation__split")).not.toHaveTextContent("priced by a deal");
  });

  it("answers a diner who asked for the benefit that could not be granted", () => {
    const asked = { ...NOTHING_QUALIFIES, selection: selectionFixture({ ...NOTHING_QUALIFIES.selection, customerPreference: "STATUTORY" }) };
    const region = renderCheckoutMount(asked);
    expect(region.querySelector(".cm-calculation__split"))
      .toHaveTextContent("No items on this order qualify for the Senior Citizen benefit, so today’s deal was applied instead.");
  });
});

describe("the breakdown replaces the panel's own rows rather than joining them", () => {
  it("renders one subtotal, one merchant savings and one total on a claimed checkout", () => {
    render(
      <PaymentSummary
        quoteState={{ kind: "idle" }}
        fallbackSubtotalCentavos={150000}
        authoritativeCalculation={E3_BOTH_KEPT.calculation}
        claimType="SENIOR_CITIZEN"
        selection={E3_BOTH_KEPT.selection}
        onRetry={vi.fn()}
      />,
    );
    const panel = screen.getByRole("region", { name: "Payment summary" });
    expect(within(panel).getAllByText("Menu subtotal")).toHaveLength(1);
    expect(within(panel).getAllByText("Merchant savings")).toHaveLength(1);
    expect(panel.querySelectorAll(".cm-calculation__total")).toHaveLength(1);
    expect(panel.querySelectorAll("dl")).toHaveLength(1);
    expect(within(panel).queryByText("Subtotal")).toBeNull();
    expect(within(panel).queryByText("Restaurant discounts")).toBeNull();
    expect(within(panel).queryByText("Total to pay")).toBeNull();
    expect(within(panel).queryByText("Estimated total")).toBeNull();
  });

  it("keeps today's rows and exactly one total on an order with no claim", () => {
    render(
      <PaymentSummary
        quoteState={{ kind: "idle" }}
        fallbackSubtotalCentavos={40000}
        authoritativeCalculation={{ grossCentavos: 40000, merchantDiscountCentavos: 0, eligibleBaseCentavos: 0, vatExemptCentavos: 0, discountCentavos: 0, payableCentavos: 40000, serviceChargeRateBasisPoints: 0, serviceChargeCentavos: 0, amountDueCentavos: 40000 }}
        claimType={null}
        selection={null}
        onRetry={vi.fn()}
      />,
    );
    const panel = screen.getByRole("region", { name: "Payment summary" });
    expect(within(panel).getByText("Subtotal")).toBeInTheDocument();
    expect(within(panel).getAllByText("Total to pay")).toHaveLength(1);
    expect(within(panel).queryByText("Eligible amount")).toBeNull();
    expect(within(panel).queryByText("VAT exemption")).toBeNull();
    expect(within(panel).queryByText("Senior / PWD discount")).toBeNull();
    expect(within(panel).queryByText("Amount due")).toBeNull();
    expect(panel).not.toHaveTextContent("₱0.00");
  });
});

describe("a historical order that has no selection to explain", () => {
  it("renders every stored amount and says nothing about a comparison that was never made", async () => {
    renderOrderPage({
      statutoryClaim: { type: "SENIOR_CITIZEN", status: "VERIFIED", maskedIdReference: "••••1234", rejectionReason: null },
      totalCentavos: 40000,
      calculation: {
        version: "QUICKDISH_CALCULATION_2.0",
        grossCentavos: 56000,
        merchantDiscountCentavos: 0,
        postPromotionGrossCentavos: 56000,
        eligibleBaseCentavos: 50000,
        vatExemptCentavos: 6000,
        statutoryDiscountCentavos: 10000,
        payableCentavos: 40000,
        serviceChargeRateBasisPoints: 0,
        serviceChargeCentavos: 0,
        amountDueCentavos: 40000,
        provisional: false,
        selection: null,
      },
    });
    await screen.findByRole("heading", { name: /Senior Citizen discount verified/i });

    const region = breakdown(false);
    expect(row(region, "Eligible amount")).toHaveTextContent("₱500.00");
    expect(row(region, "VAT exemption")).toHaveTextContent("₱60.00");
    expect(row(region, "Senior Citizen discount")).toHaveTextContent("₱100.00");
    expect(row(region, "Amount due")).toHaveTextContent("₱400.00");
    expect(region.querySelector(".cm-calculation__why")).toBeNull();
    expect(region.querySelector(".cm-calculation__split")).toBeNull();
    expect(within(region).queryByText("Deal not applied")).toBeNull();
  });
});
