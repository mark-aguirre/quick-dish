/** @vitest-environment node */
import { describe, expect, it } from "vitest";
import { round, share, split, tab } from "./tab.fixture";
import { tabSchema } from "./tab-schema";
import { canAddRound, canCancelSplit, isSettled, liveRounds, outstandingCentavos, shareDiscountNote, unpaidShares } from "./tab-view";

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
