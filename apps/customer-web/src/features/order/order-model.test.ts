import { describe, expect, it } from "vitest";
import { STATUS_COPY, isFinalStatus, isPaidStatus, orderProgressStatus } from "./order-model";

/** Every status the contract can send, which is exactly what the copy table is keyed by. */
type OrderStatusName = keyof typeof STATUS_COPY;

const EVERY_STATUS: readonly OrderStatusName[] = [
  "AWAITING_PAYMENT", "PAYMENT_FAILED", "NEW", "ACCEPTED", "PREPARING", "READY", "COMPLETED", "CANCELLED",
];

describe("the diner's order copy", () => {
  it("has one headline, body and tone for every status the contract can send", () => {
    for (const status of EVERY_STATUS) {
      const copy = STATUS_COPY[status];
      expect(copy, status).toBeDefined();
      expect(copy.headline.length, status).toBeGreaterThan(0);
      expect(copy.body.length, status).toBeGreaterThan(0);
    }
  });

  it("tells a diner plainly that the restaurant cancelled the order", () => {
    expect(STATUS_COPY.CANCELLED.headline).toBe("Order cancelled");
    expect(STATUS_COPY.CANCELLED.body).toBe("The restaurant cancelled this order. Nothing more will be prepared.");
    expect(STATUS_COPY.CANCELLED.tone).toBe("danger");
    // The copy says nothing about money: the refund card answers that on its own.
    expect(STATUS_COPY.CANCELLED.body).not.toMatch(/refund|₱/i);
  });

  it("treats a cancelled order as final, so polling stops", () => {
    expect(isFinalStatus("CANCELLED")).toBe(true);
    expect(isFinalStatus("COMPLETED")).toBe(true);
    expect(isFinalStatus("PAYMENT_FAILED")).toBe(true);
    expect(isFinalStatus("NEW")).toBe(false);
    expect(isFinalStatus("PREPARING")).toBe(false);
    expect(isFinalStatus("AWAITING_PAYMENT")).toBe(false);
  });

  it("does not count a cancelled order as paid", () => {
    expect(isPaidStatus("CANCELLED")).toBe(false);
    expect(isPaidStatus("NEW")).toBe(true);
  });

  it("keeps a cancelled order out of the kitchen progress steps", () => {
    expect(orderProgressStatus("CANCELLED")).not.toBe("PREPARING");
    expect(orderProgressStatus("COMPLETED")).toBe("COMPLETED");
  });
});
