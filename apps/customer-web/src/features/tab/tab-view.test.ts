/** @vitest-environment node */
import { describe, expect, it } from "vitest";
import { line, round, share, split, tab } from "./tab.fixture";
import { tabSchema } from "./tab-schema";
import {
  assignmentComplete,
  assignmentsFrom,
  canAddRound,
  canCancelSplit,
  isSettled,
  liveRounds,
  liveUnits,
  outstandingCentavos,
  roundGrossCentavos,
  roundStatusLabel,
  seatLabels,
  shareDiscountNote,
  statutoryDiscountCentavos,
  unpaidShares,
} from "./tab-view";

describe("the tab the diners read", () => {
  it("owes the amount due less what the shares have already paid", () => {
    expect(outstandingCentavos(tab({ amountDueCentavos: 48000, paidCentavos: 24000 }))).toBe(24000);
  });

  it("never owes a negative amount, because the database refuses to take more than the total", () => {
    expect(outstandingCentavos(tab({ amountDueCentavos: 48000, paidCentavos: 48000 }))).toBe(0);
    expect(isSettled(tab({ amountDueCentavos: 48000, paidCentavos: 48000 }))).toBe(true);
  });

  it("keeps a cancelled round in the history and off the bill", () => {
    const cancelled = tab({ rounds: [round(), round({ publicId: "66666666-6666-4666-8666-666666666666", roundSequence: 2, status: "CANCELLED", netCentavos: 0 })] });

    expect(cancelled.rounds).toHaveLength(2);
    expect(liveRounds(cancelled)).toHaveLength(1);
  });

  it("prices a round at its menu value, so the rounds sum to the tab's food and drink", () => {
    const discounted = round({
      lines: [line({ lineTotalCentavos: 29500, merchantDiscountCentavos: 2950, netLineTotalCentavos: 26550, quantity: 1, unitPriceCentavos: 29500 })],
      netCentavos: 26550,
    });

    expect(roundGrossCentavos(discounted)).toBe(29500);
  });

  it("names every round state the contract can send, so none is read from a total alone", () => {
    expect(roundStatusLabel("CANCELLED")).toBe("Cancelled");
    expect(roundStatusLabel("PAYMENT_FAILED")).toBe("Payment failed");
    expect(roundStatusLabel("NEW")).toBe("With the kitchen");
    expect(roundStatusLabel("COMPLETED")).toBe("Served");
  });

  it("sums the statutory benefit from the shares that were given it", () => {
    expect(statutoryDiscountCentavos(tab())).toBe(0);
    expect(statutoryDiscountCentavos(tab({ split: split({ shares: [share({ statutoryDiscountCentavos: 4000 }), share()] }) }))).toBe(4000);
  });

  it("takes another round only while the tab is open", () => {
    expect(canAddRound(tab({ status: "OPEN" }))).toBe(true);
    expect(canAddRound(tab({ status: "SETTLING" }))).toBe(false);
    expect(canAddRound(tab({ status: "CLOSED" }))).toBe(false);
  });

  it("cancels a plan only while nobody has started paying a share of it", () => {
    expect(canCancelSplit(split())).toBe(true);
    expect(canCancelSplit(split({ shares: [share({ status: "PAYING" }), share()] }))).toBe(false);
    expect(canCancelSplit(split({ shares: [share({ status: "PAID" }), share()] }))).toBe(false);
  });

  it("lists the shares still waiting for a payer", () => {
    expect(unpaidShares(split({ shares: [share({ status: "PAID" }), share({ status: "PLANNED" }), share({ status: "VOID" })] }))).toHaveLength(1);
  });

  it("expands every sold unit of a live round, which is the quantity the server's check counts", () => {
    const twoRounds = tab({
      rounds: [
        round(),
        round({ publicId: "66666666-6666-4666-8666-666666666666", roundSequence: 2, status: "CANCELLED", netCentavos: 0 }),
      ],
    });

    const units = liveUnits(twoRounds);
    expect(units).toHaveLength(2);
    expect(units.map((unit) => unit.unit)).toEqual([1, 2]);
    expect(units[0]!.unitAmountCentavos).toBe(24000);
  });

  it("names the seats that actually ordered, in the order their rounds were placed", () => {
    const twoSeats = tab({
      rounds: [
        round(),
        round({ publicId: "66666666-6666-4666-8666-666666666666", roundSequence: 2, chairLabel: "Chair 02" }),
        round({ publicId: "77777777-7777-4777-8777-777777777777", roundSequence: 3, chairLabel: "Chair 01" }),
      ],
    });

    expect(seatLabels(twoSeats)).toEqual(["Chair 01", "Chair 02"]);
    expect(seatLabels(tab())).toEqual(["Chair 01"]);
  });

  it("groups assigned units into one entry per line and share, and refuses an incomplete assignment", () => {
    const units = liveUnits(tab());
    const split = { [units[0]!.key]: 0, [units[1]!.key]: 1 };

    expect(assignmentsFrom(units, split)).toEqual([
      { roundPublicId: units[0]!.roundPublicId, orderItemId: units[0]!.orderItemId, quantity: 1, shareIndex: 0 },
      { roundPublicId: units[1]!.roundPublicId, orderItemId: units[1]!.orderItemId, quantity: 1, shareIndex: 1 },
    ]);
    expect(assignmentComplete(units, split, 2)).toBe(true);
    // Every unit has a share, but one share pays for nothing, which the server refuses.
    expect(assignmentComplete(units, { [units[0]!.key]: 0, [units[1]!.key]: 0 }, 2)).toBe(false);
    // One unit has no share, which would be food nobody pays for.
    expect(assignmentComplete(units, { [units[0]!.key]: 0 }, 1)).toBe(false);
  });

  it("merges two units of one line that go to the same share", () => {
    const units = liveUnits(tab());
    const both = { [units[0]!.key]: 0, [units[1]!.key]: 0 };

    expect(assignmentsFrom(units, both)).toEqual([
      { roundPublicId: units[0]!.roundPublicId, orderItemId: units[0]!.orderItemId, quantity: 2, shareIndex: 0 },
    ]);
  });

  it("names one discount on a share and never both, because they are alternatives", () => {
    expect(shareDiscountNote(share())).toBeUndefined();
    expect(shareDiscountNote(share({ merchantDiscountCentavos: 5000 }))).toBe("Restaurant discount applied");
    expect(shareDiscountNote(share({ merchantDiscountCentavos: 5000, statutoryDiscountCentavos: 4800 }))).toBe("Senior or PWD discount applied");
  });
});

describe("the tab schema", () => {
  it("accepts a full payload with a priced split", () => {
    const payload = tab({ status: "SETTLING", split: split() });

    expect(tabSchema.parse(payload)).toEqual(payload);
  });

  it("refuses a tab that is missing an amount the screen has to add up", () => {
    const incomplete: Record<string, unknown> = { ...tab() };
    delete incomplete.paidCentavos;

    expect(tabSchema.safeParse(incomplete).success).toBe(false);
  });
});
