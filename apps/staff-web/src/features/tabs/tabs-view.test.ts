// @vitest-environment node
import { describe, expect, it } from "vitest";
import { refund as orderRefund } from "../orders/refund-fixtures";
import {
  balanceCentavos,
  canAddRound,
  canPrepareBill,
  canRefundShare,
  canVoidShare,
  closeConsequence,
  closeReasonLabel,
  hasChairlessRound,
  isLive,
  liveRounds,
  refundableShareCentavos,
  seatLabels,
  shareRefundRefusal,
  splitRefusalSentence,
  statutoryDiscountCentavos,
  tabRefusalSentence,
} from "./tabs-view";
import type { StaffTabDetail, StaffTabRound, StaffTabShare, StaffTabSummary } from "./tabs-view";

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

/** One refund of a share, in the two fields the refundable remainder reads. */
function refund(amountCentavos: number, status: "PENDING" | "SUCCEEDED" | "FAILED"): StaffTabShare["refunds"][number] {
  return orderRefund({ amountCentavos, status });
}

/** One round of the tab, with the one line a by-item split would be assigned from. */
function round(sequence: number, overrides: Partial<StaffTabRound> = {}): StaffTabRound {
  return {
    orderId: `4444444${sequence}-4444-4444-8444-444444444444`,
    publicId: `5555555${sequence}-5555-4555-8555-555555555555`,
    orderNumber: `A-00${sequence}`,
    roundSequence: sequence,
    chairLabel: "Chair 01",
    status: "NEW",
    placedAt: "2026-03-23T12:00:00Z",
    netCentavos: 40000,
    lines: [{
      orderItemId: `6666666${sequence}-6666-4666-8666-666666666666`,
      name: "Adobo",
      quantity: 2,
      unitPriceCentavos: 20000,
      note: null,
      lineTotalCentavos: 40000,
      merchantDiscountCentavos: 0,
      netLineTotalCentavos: 40000,
      promotionLabel: null,
      bundleLabel: null,
      modifiers: [],
      cancelledQuantity: 0,
    }],
    cancellable: true,
    ...overrides,
  };
}

describe("the tabs a restaurant is running", () => {
  it("shows a live tab's balance and a closed tab's unpaid remainder", () => {
    expect(balanceCentavos(summary())).toBe(120000);
    expect(balanceCentavos(summary({ status: "CLOSED", closedReason: "WALKOUT", paidCentavos: 40000, unpaidCentavos: 120000 }))).toBe(120000);
    expect(balanceCentavos(summary({ status: "CLOSED", closedReason: "PAID", paidCentavos: 160000, unpaidCentavos: 0 }))).toBe(0);
  });

  it("sums the statutory benefit from the shares that were given it", () => {
    expect(statutoryDiscountCentavos({ shares: [share(), share()] })).toBe(0);
    expect(statutoryDiscountCentavos({ shares: [share({ statutoryDiscountCentavos: 8000 }), share()] })).toBe(8000);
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

  it("refunds only a paid share, and only what it has left", () => {
    expect(canRefundShare(share({ status: "PAID" }))).toBe(true);
    expect(canRefundShare(share({ status: "PLANNED" }))).toBe(false);

    const paid = share({ status: "PAID", amountDueCentavos: 40000 });
    expect(refundableShareCentavos(paid)).toBe(40000);
    // A pending refund counts: the money is already on its way, and refunding it twice is the one mistake
    // this screen must not make possible.
    expect(refundableShareCentavos({ ...paid, refunds: [refund(15000, "PENDING"), refund(5000, "SUCCEEDED")] })).toBe(20000);
    // A failed refund moved no money, so what it named is refundable again.
    expect(refundableShareCentavos({ ...paid, refunds: [refund(40000, "FAILED")] })).toBe(40000);
  });

  it("explains a refused share refund in its own words, never the backend's", () => {
    expect(shareRefundRefusal("tab-line-shared")).toBe("Those items were split between diners. Refund an amount from one share instead.");
    expect(shareRefundRefusal(undefined)).toBe("We couldn't send this refund. Refresh and try again.");
  });

  it("explains a refused act in its own words, never the backend's", () => {
    expect(tabRefusalSentence("tab-line-shared")).toBe("Those items were split between diners. Refund an amount from one share instead.");
    expect(tabRefusalSentence(undefined)).toBe("Something went wrong. Refresh and try again.");
  });

  it("never offers PAID as a reason a person can choose", () => {
    expect(closeReasonLabel("PAID")).toBe("Paid in full");
  });
});

describe("serving a table from the counter", () => {
  it("takes a round only while the tab is open", () => {
    expect(canAddRound({ status: "OPEN" })).toBe(true);
    expect(canAddRound({ status: "SETTLING" })).toBe(false);
    expect(canAddRound({ status: "CLOSED" })).toBe(false);
  });

  it("counts only the rounds that are on the bill, which are the ones a split is assigned from", () => {
    const live = round(1);
    const cancelled = round(2, { status: "CANCELLED", netCentavos: 0 });
    const failed = round(3, { status: "PAYMENT_FAILED" });

    expect(liveRounds({ rounds: [live, cancelled, failed] })).toEqual([live]);
  });

  it("prepares the bill only for an open tab that has food on it and no live plan", () => {
    const rounds = [round(1)];
    expect(canPrepareBill({ status: "OPEN", rounds, split: null })).toBe(true);
    // Nothing has been ordered, so there is no bill to split.
    expect(canPrepareBill({ status: "OPEN", rounds: [], split: null })).toBe(false);
    expect(canPrepareBill({ status: "OPEN", rounds: [round(1, { status: "CANCELLED" })], split: null })).toBe(false);
    // The shares are what gets paid once a plan is live, so the plan is not prepared twice.
    expect(canPrepareBill({ status: "OPEN", rounds, split: { id: "33333333-3333-4333-8333-333333333333", mode: "FULL", shareCount: 1, amountDueCentavos: 40000, shares: [] } })).toBe(false);
    expect(canPrepareBill({ status: "SETTLING", rounds, split: null })).toBe(false);
  });

  it("derives one seat per chair that ordered, first round first, folding a chair's second round in", () => {
    const rounds = [round(1, { chairLabel: "Chair 02" }), round(2, { chairLabel: "Chair 01" }), round(3, { chairLabel: "Chair 02" })];

    expect(seatLabels({ rounds })).toEqual(["Chair 02", "Chair 01"]);
    expect(hasChairlessRound({ rounds })).toBe(false);
  });

  it("sees a round a cashier keyed as belonging to no seat, which is what refuses a seat split", () => {
    const rounds = [round(1, { chairLabel: "Chair 01" }), round(2, { chairLabel: null })];

    expect(hasChairlessRound({ rounds })).toBe(true);
    expect(seatLabels({ rounds })).toEqual(["Chair 01"]);
    // A cancelled chairless round is off the bill, so it refuses nothing.
    expect(hasChairlessRound({ rounds: [round(1, { chairLabel: null, status: "CANCELLED" })] })).toBe(false);
  });

  it("explains a refused split in its own words, and falls back to the tab wording it shares", () => {
    expect(splitRefusalSentence("tab-split-exists")).toBe("This bill is already split. Refresh to see the shares.");
    expect(splitRefusalSentence("tab-partly-paid")).toBe("Part of this bill is already paid, so it can't be split again. Settle the rest share by share.");
    expect(splitRefusalSentence("tab-split-paid")).toBe("Someone is already paying this bill, so the split can't be changed.");
    expect(splitRefusalSentence("tab-share-not-payable")).toBe("One share would have nothing to pay. Choose another way to split it.");
    expect(splitRefusalSentence("http-422")).toBe("This split can't be priced as asked. Check the units you assigned, or split it evenly.");
    // A code the split dialog has no sentence of its own for still reads as the tab's.
    expect(splitRefusalSentence("not-found")).toBe("This tab was not found. Refresh the list.");
    expect(splitRefusalSentence(undefined)).toBe("Something went wrong. Refresh and try again.");
  });

  it("tells a cashier which table to open instead when one already has a tab", () => {
    expect(tabRefusalSentence("tab-conflict")).toBe("That table already has an open tab. Open that one instead.");
    expect(tabRefusalSentence("ordering-paused")).toBe("Ordering is paused. A manager has to resume it before a tab can be opened.");
  });
});
