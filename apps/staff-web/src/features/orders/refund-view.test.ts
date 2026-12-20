import { describe, expect, it } from "vitest";
import { detail, refund } from "./refund-fixtures";
import {
  FAILED_REFUND_SENTENCE,
  MODE_LABELS,
  PROVIDER_MINIMUM_CENTAVOS,
  REASON_OPTIONS,
  REFUNDS_UNAVAILABLE_SENTENCES,
  REFUSAL_FALLBACK,
  establishedRefundMode,
  failedRefundUnits,
  isRefundWaiting,
  lineRefundCentavos,
  overridePermission,
  owedRefundSentence,
  owesRefund,
  refundFailureSentence,
  refundableCentavos,
  refusalSentence,
} from "./refund-view";

describe("the refund view helpers", () => {
  it("names every reason and every mode the contract has", () => {
    expect(REASON_OPTIONS.map(([value]) => value)).toEqual([
      "CUSTOMER_CANCELLED", "ITEM_UNAVAILABLE", "WRONG_ORDER", "KITCHEN_ERROR", "DUPLICATE_ORDER",
      "PRICE_DISPUTE", "OTHER",
    ]);
    expect(Object.keys(MODE_LABELS).sort()).toEqual(["AMOUNT", "FULL", "LINES"]);
    expect(Object.keys(REFUNDS_UNAVAILABLE_SENTENCES).sort()).toEqual(["EXTERNAL_REFUND", "NO_PROVIDER_PAYMENT_ID"]);
  });

  describe("the act a manager is asked to approve", () => {
    it("is the cash void for a sale taken at the counter, refund or cancel alike", () => {
      expect(overridePermission("CASH", false)).toBe("PAYMENT_CASH_VOID");
      expect(overridePermission("CASH", true)).toBe("PAYMENT_CASH_VOID");
    });
    it("is the refund or the paid cancel for a sale taken through a provider", () => {
      expect(overridePermission("PROVIDER", false)).toBe("ORDER_REFUND");
      expect(overridePermission("PROVIDER", true)).toBe("ORDER_CANCEL_PAID");
    });
    it("reads an absent method as the provider sale every order used to be", () => {
      expect(overridePermission(undefined, false)).toBe("ORDER_REFUND");
      expect(overridePermission(null, true)).toBe("ORDER_CANCEL_PAID");
    });
  });
  it("counts a refund as waiting only while no decision has been heard", () => {
    expect(isRefundWaiting(refund({ status: "REQUESTED" }))).toBe(true);
    expect(isRefundWaiting(refund({ status: "PENDING" }))).toBe(true);
    expect(isRefundWaiting(refund({ status: "SUCCEEDED" }))).toBe(false);
    expect(isRefundWaiting(refund({ status: "FAILED" }))).toBe(false);
  });

  describe("the established mode", () => {
    it("is the newest non-failed amount or line refund", () => {
      expect(establishedRefundMode([])).toBeUndefined();
      expect(establishedRefundMode([refund({ mode: "FULL" })])).toBeUndefined();
      expect(establishedRefundMode([refund({ mode: "AMOUNT" })])).toBe("AMOUNT");
      expect(establishedRefundMode([refund({ mode: "LINES" }), refund({ mode: "FULL" })])).toBe("LINES");
    });

    it("is not established by a failed attempt, so the other mode is still available", () => {
      expect(establishedRefundMode([refund({ mode: "LINES", status: "FAILED" })])).toBeUndefined();
      expect(establishedRefundMode([
        refund({ mode: "LINES", status: "FAILED" }),
        refund({ id: "a", mode: "AMOUNT", status: "SUCCEEDED" }),
      ])).toBe("AMOUNT");
    });

    it("is established by a refund that is still waiting", () => {
      expect(establishedRefundMode([refund({ mode: "AMOUNT", status: "REQUESTED" })])).toBe("AMOUNT");
    });
  });

  it("prices a line's units from the stored line total rather than from the unit price", () => {
    expect(lineRefundCentavos(40000, 2, 1)).toBe(20000);
    expect(lineRefundCentavos(40000, 2, 2)).toBe(40000);
    expect(lineRefundCentavos(40000, 2, 0)).toBe(0);
    // A free reward line is worth nothing however many units are taken back.
    expect(lineRefundCentavos(0, 1, 1)).toBe(0);
    expect(lineRefundCentavos(5000, 0, 1)).toBe(0);
  });

  it("counts the units a failed refund took off the ticket without moving money", () => {
    const item = detail().items[0];

    expect(failedRefundUnits({ ...item, quantity: 2, cancelledQuantity: 0, refundableQuantity: 2 })).toBe(0);
    expect(failedRefundUnits({ ...item, quantity: 2, cancelledQuantity: 1, refundableQuantity: 1 })).toBe(0);
    // One unit left the ticket and is still owed: its refund failed.
    expect(failedRefundUnits({ ...item, quantity: 2, cancelledQuantity: 1, refundableQuantity: 2 })).toBe(1);
    expect(failedRefundUnits({ ...item, quantity: 2, cancelledQuantity: 2, refundableQuantity: 2 })).toBe(2);
  });

  it("reads the refundable amount as zero when the payload carries none", () => {
    expect(refundableCentavos(detail({ refundableCentavos: 45000 }))).toBe(45000);
    const kitchen = detail();
    delete (kitchen as Record<string, unknown>).refundableCentavos;
    expect(refundableCentavos(kitchen)).toBe(0);
  });

  describe("owing the diner money", () => {
    it("is true only for a cancelled order with money left and nothing in flight", () => {
      expect(owesRefund(detail({ status: "CANCELLED", refundableCentavos: 45000, refunds: [] }))).toBe(true);
      expect(owesRefund(detail({ status: "CANCELLED", refundableCentavos: 0, refunds: [] }))).toBe(false);
      expect(owesRefund(detail({ status: "NEW", refundableCentavos: 45000 }))).toBe(false);
      expect(owesRefund(detail({
        status: "CANCELLED",
        refundableCentavos: 45000,
        refunds: [refund({ status: "REQUESTED" })],
      }))).toBe(false);
      expect(owesRefund(detail({
        status: "CANCELLED",
        refundableCentavos: 45000,
        refunds: [refund({ status: "FAILED" })],
      }))).toBe(true);
    });

    it("says to refund what is owed, or to settle a sub-peso remainder with the diner", () => {
      expect(owedRefundSentence(45000)).toContain("₱450.00 hasn't been refunded yet");
      expect(owedRefundSentence(PROVIDER_MINIMUM_CENTAVOS)).toContain("hasn't been refunded yet");
      expect(owedRefundSentence(60)).toContain("below PayMongo's ₱1.00 minimum, so settle it with the diner");
      expect(owedRefundSentence(99)).toContain("settle it with the diner");
    });
  });

  it("explains a failed refund where the provider's code has a sentence of its own", () => {
    expect(refundFailureSentence("BALANCE_INSUFFICIENT")).toContain("balance is too low");
    expect(refundFailureSentence("METHOD_NEEDS_PAYMONGO")).toContain("card installments");
    expect(refundFailureSentence("PAYMENT_DISPUTED")).toContain("being disputed");
    expect(refundFailureSentence("SOME_NEW_CODE")).toBeUndefined();
    expect(refundFailureSentence(null)).toBeUndefined();
    expect(FAILED_REFUND_SENTENCE).toContain("hasn't been paid back");
  });

  describe("the refusal sentences", () => {
    const order = detail({ refundableCentavos: 45000 });

    it("gives every problem code the API can answer with its own sentence", () => {
      const codes = [
        "order-changed", "order-payment-live", "order-already-paid", "order-not-cancellable", "order-not-paid",
        "refund-window-closed", "refund-not-supported-for-method", "partial-refund-not-supported-for-method",
        "refund-exceeds-refundable", "refund-in-progress", "refund-below-provider-minimum",
        "refund-provider-rejected", "refund-order-too-large", "refund-calculation-unavailable",
        "request-key-reused", "refund-rate-limited",
      ];
      const sentences = codes.map((code) => refusalSentence(code, order));

      expect(new Set(sentences).size).toBe(codes.length);
      expect(sentences).not.toContain(REFUSAL_FALLBACK);
    });

    it("states the caller's own refundable amount where the refusal is about it", () => {
      expect(refusalSentence("refund-exceeds-refundable", order)).toBe("You can only refund up to ₱450.00.");
    });

    it("falls back to one honest sentence for a code it does not know", () => {
      expect(refusalSentence("some-new-code", order)).toBe(REFUSAL_FALLBACK);
      expect(refusalSentence(undefined, order)).toBe(REFUSAL_FALLBACK);
    });
  });
});
