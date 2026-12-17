// @vitest-environment node
import { describe, expect, it } from "vitest";
import { balanceCentavos, canVoidShare, closeConsequence, closeReasonLabel, isLive, tabRefusalSentence } from "./tabs-view";
import type { StaffTabDetail, StaffTabShare, StaffTabSummary } from "./tabs-view";

function summary(overrides: Partial<StaffTabSummary> = {}): StaffTabSummary {
  return {
    id: "11111111-1111-4111-8111-111111111111",
    tabNumber: 7,
    tableLabel: "Table 12",
    status: "SETTLING",
    closedReason: null,
    openedAt: "2026-03-23T12:00:00Z",
    closedAt: null,
    flaggedAt: null,
    roundCount: 2,
    shareCount: 4,
    paidShareCount: 1,
    amountDueCentavos: 160000,
    paidCentavos: 40000,
    unpaidCentavos: 0,
    currency: "PHP",
    ...overrides,
  };
}

function share(overrides: Partial<StaffTabShare> = {}): StaffTabShare {
  return {
    id: "22222222-2222-4222-8222-222222222222",
    shareIndex: 0,
    label: "Share 1 of 4",
    status: "PLANNED",
    payableCentavos: 40000,
    merchantDiscountCentavos: 0,
    statutoryDiscountCentavos: 0,
    serviceChargeCentavos: 0,
    amountDueCentavos: 40000,
    receiptAvailable: false,
    statutoryClaim: null,
    paymentReference: "TAB-0007-1",
    paidAt: null,
    receiptNumber: null,
    refunds: [],
    ...overrides,
  };
}

describe("the tabs a restaurant is running", () => {
  it("shows a live tab's balance and a closed tab's unpaid remainder", () => {
    expect(balanceCentavos(summary())).toBe(120000);
    expect(balanceCentavos(summary({ status: "CLOSED", closedReason: "WALKOUT", paidCentavos: 40000, unpaidCentavos: 120000 }))).toBe(120000);
    expect(balanceCentavos(summary({ status: "CLOSED", closedReason: "PAID", paidCentavos: 160000, unpaidCentavos: 0 }))).toBe(0);
  });

  it("counts open and settling tabs as the ones still in front of staff", () => {
    expect(isLive(summary({ status: "OPEN" }))).toBe(true);
    expect(isLive(summary({ status: "SETTLING" }))).toBe(true);
    expect(isLive(summary({ status: "CLOSED" }))).toBe(false);
  });

  it("names the money before staff close a partly paid tab", () => {
    const detail = {
      status: "SETTLING",
      amountDueCentavos: 160000,
      paidCentavos: 40000,
      shares: [share({ status: "PAID" }), share(), share(), share()],
    } satisfies Pick<StaffTabDetail, "status" | "amountDueCentavos" | "paidCentavos" | "shares">;

    expect(closeConsequence(detail)).toBe("3 shares have not been paid. Closing records ₱1,200.00 as unpaid.");
    expect(closeConsequence({ ...detail, shares: [share({ status: "PAID" })], paidCentavos: 160000 })).toBe("Everything on this tab is paid.");
  });

  it("voids only an unpaid share, because money that arrived is unmade by a refund and not by a status", () => {
    expect(canVoidShare(share({ status: "PLANNED" }))).toBe(true);
    expect(canVoidShare(share({ status: "PAYING" }))).toBe(true);
    expect(canVoidShare(share({ status: "PAID" }))).toBe(false);
  });

  it("explains a refused act in its own words, never the backend's", () => {
    expect(tabRefusalSentence("tab-line-shared")).toBe("Those items were split between diners. Refund an amount from one share instead.");
    expect(tabRefusalSentence(undefined)).toBe("Something went wrong. Refresh and try again.");
  });

  it("never offers PAID as a reason a person can choose", () => {
    expect(closeReasonLabel("PAID")).toBe("Paid in full");
  });
});
