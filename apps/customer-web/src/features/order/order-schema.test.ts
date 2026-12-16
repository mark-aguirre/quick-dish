import { describe, expect, it } from "vitest";
import { publicOrder, selectionFixture, withoutSelection } from "../checkout/checkout.fixture";
import { publicOrderSchema } from "./order-schema";

type Calculation = Record<string, unknown> & { selection: unknown };

const order = (calculation: Record<string, unknown> | null) => ({ ...publicOrder("NEW"), calculation });

const claimed = (): Calculation => ({
  version: "QUICKDISH_CALCULATION_3.0",
  grossCentavos: 100000,
  merchantDiscountCentavos: 0,
  postPromotionGrossCentavos: 100000,
  eligibleBaseCentavos: 89286,
  vatExemptCentavos: 10714,
  statutoryDiscountCentavos: 17857,
  payableCentavos: 71429,
  serviceChargeRateBasisPoints: 0,
  serviceChargeCentavos: 0,
  amountDueCentavos: 71429,
  provisional: false,
  selection: selectionFixture(),
});

describe("the public order schema", () => {
  it("rejects a calculation that omits the selection key", () => {
    expect(publicOrderSchema.safeParse(order(withoutSelection(claimed()))).success).toBe(false);
  });

  it("accepts an explicit null, which is an order with no claim or a historical calculation", () => {
    expect(publicOrderSchema.safeParse(order({ ...claimed(), selection: null })).success).toBe(true);
    expect(publicOrderSchema.safeParse(order(null)).success).toBe(true);
  });

  it("accepts a recorded selection and keeps every field the breakdown reads", () => {
    const parsed = publicOrderSchema.safeParse(order(claimed()));

    expect(parsed.success).toBe(true);
    expect(parsed.success ? parsed.data.calculation?.selection : null).toEqual(selectionFixture());
  });

  it("refuses a selection with an unknown reason, option or preference", () => {
    for (const broken of [
      { reason: "CLAIM_CANCELLED" },
      { selectedOption: "BOTH" },
      { customerPreference: "CHEAPEST" },
      { merchantPayableCentavos: -1 },
      { excludedRewardLineCount: 1.5 },
    ]) {
      const calculation = { ...claimed(), selection: { ...selectionFixture(), ...broken } };
      expect(publicOrderSchema.safeParse(order(calculation)).success, JSON.stringify(broken)).toBe(false);
    }
  });

  it("requires the granted flag on every listed promotion", () => {
    const promotion = { name: "Merienda 10", type: "PERCENTAGE", activation: "AUTOMATIC", discountCentavos: 10000 };

    expect(publicOrderSchema.safeParse({ ...order(claimed()), promotions: [promotion] }).success).toBe(false);
    expect(publicOrderSchema.safeParse({ ...order(claimed()), promotions: [{ ...promotion, granted: false }] }).success).toBe(true);
  });
});

describe("the refund fields on a public order", () => {
  const refund = {
    state: "PARTIALLY_REFUNDED",
    refundedCentavos: 14286,
    refundPendingCentavos: 0,
    currency: "PHP",
    cancelledAt: "2026-11-24T05:00:00Z",
    reason: "An item wasn't available.",
    claimLink: "https://transfer.paymongo.test/claim/abc",
  } as const;

  it("keeps every refund field through parsing", () => {
    const parsed = publicOrderSchema.parse({ ...order(null), refund: structuredClone(refund) });

    expect(parsed.refund).toEqual(refund);
  });

  it("defaults to no refund at all when the server sends none", () => {
    const parsed = publicOrderSchema.parse(order(null));

    expect(parsed.refund).toEqual({
      state: "NONE",
      refundedCentavos: 0,
      refundPendingCentavos: 0,
      currency: "PHP",
      cancelledAt: null,
      reason: null,
      claimLink: null,
    });
  });

  it("accepts a cancelled order and a cancelled timeline entry", () => {
    const cancelled = { ...publicOrder("CANCELLED"), timeline: [{ status: "NEW", at: "2026-11-24T04:20:00Z" }, { status: "CANCELLED", at: "2026-11-24T05:00:00Z" }] };

    const parsed = publicOrderSchema.parse(cancelled);

    expect(parsed.status).toBe("CANCELLED");
    expect(parsed.timeline.at(-1)?.status).toBe("CANCELLED");
  });

  it("keeps a line's cancelled units and defaults them to none", () => {
    const withCancelled = publicOrder("CANCELLED") as Record<string, unknown>;
    const items = structuredClone(withCancelled.items) as Record<string, unknown>[];
    items[0].cancelledQuantity = 1;

    const parsed = publicOrderSchema.parse({ ...withCancelled, items });

    expect(parsed.items[0].cancelledQuantity).toBe(1);
    expect(parsed.items[1].cancelledQuantity).toBe(0);
  });

  it("refuses a refund that is not the contract's", () => {
    for (const broken of [
      { state: "REFUNDING" },
      { currency: "USD" },
      { refundedCentavos: -1 },
      { refundPendingCentavos: 1.5 },
      { claimLink: "x".repeat(513) },
    ]) {
      expect(publicOrderSchema.safeParse({ ...order(null), refund: { ...refund, ...broken } }).success,
        JSON.stringify(broken)).toBe(false);
    }
  });
});
