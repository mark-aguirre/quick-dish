import { describe, expect, it } from "vitest";
import type { components } from "@quickdish/api-client";
import {
  buildPaymentCsv,
  dateRangeForPreset,
  filterCounts,
  isCashPayment,
  paymentMethodLabel,
  paymentOutcome,
  paymentReference,
  paymentStatusLabel,
} from "./payment-view";

type Payment = components["schemas"]["StaffPayment"];

const payment: Payment = {
  id: "88888888-8888-4888-8888-888888888888",
  orderId: "77777777-7777-4777-8777-777777777777",
  orderNumber: "QD-1042",
  tableNumber: "Table 02",
  chairNumber: "Chair 01",
  restaurantName: "QuickDish Demo",
  provider: "PAYMONGO",
  environment: "TEST",
  status: "PAID",
  amountCentavos: 78000,
  currency: "PHP",
  paymentMethod: "gcash",
  providerSessionId: "cs_****1a2b",
  providerPaymentId: "pay_****9f3c",
  paidAt: "2026-11-27T04:42:00Z",
  reconciliationCode: null,
  lastFailureCode: null,
  createdAt: "2026-11-27T04:40:00Z",
  updatedAt: "2026-11-27T04:42:00Z",
  refundState: "NONE",
  refundedCentavos: 0,
  refundPendingCentavos: 0,
  refundableCentavos: 78000,
  refundCount: 0,
  tenderedCentavos: null,
  changeCentavos: null,
  collectedBy: null,
};

/** The same sale settled at the counter: no session, no provider payment, and the drawer's own three facts. */
const cashPayment: Payment = {
  ...payment,
  provider: "CASH",
  environment: "NONE",
  paymentMethod: "cash",
  providerSessionId: null,
  providerPaymentId: null,
  tenderedCentavos: 100000,
  changeCentavos: 22000,
  collectedBy: { id: "33333333-3333-4333-8333-333333333333", displayName: "Rosa Dela Cruz" },
};

describe("payment view helpers", () => {
  it("maps provider statuses into explicit staff outcomes", () => {
    expect(paymentOutcome("PAID")).toBe("successful");
    expect(paymentOutcome("CREATING")).toBe("pending");
    expect(paymentOutcome("PENDING")).toBe("pending");
    expect(paymentOutcome("FAILED")).toBe("failed");
    expect(paymentOutcome("EXPIRED")).toBe("failed");
    expect(paymentStatusLabel("PAID")).toBe("Successful");
    expect(paymentStatusLabel("EXPIRED")).toBe("Failed");
  });

  it("uses summary totals for readable filter counts", () => {
    expect(filterCounts({
      totalCount: 5,
      successfulCount: 3,
      collectedCentavos: 189000,
      pendingCount: 1,
      pendingCentavos: 43000,
      failedCount: 1,
      refundedCentavos: 0,
      netCollectedCentavos: 189000,
    })).toEqual({ all: 5, successful: 3, pending: 1, failed: 1 });
  });

  it("creates date presets in Asia Manila rather than the browser timezone", () => {
    const instant = new Date("2026-11-26T16:30:00Z");
    expect(dateRangeForPreset("today", instant)).toEqual({ from: "2026-11-27", to: "2026-11-27" });
    expect(dateRangeForPreset("7-days", instant)).toEqual({ from: "2026-11-21", to: "2026-11-27" });
  });

  it("formats only known payment methods and safe references", () => {
    expect(paymentMethodLabel("gcash")).toBe("GCash");
    expect(paymentMethodLabel("paymaya")).toBe("Maya");
    expect(paymentMethodLabel(null)).toBe("Unavailable");
    expect(paymentMethodLabel("unexpected")).toBe("Unavailable");
    expect(paymentReference(payment)).toBe("pay_****9f3c");
    expect(paymentReference({ ...payment, providerPaymentId: null })).toBe("cs_****1a2b");
    expect(paymentReference({ ...payment, providerPaymentId: null, providerSessionId: null })).toBe("Unavailable");
  });

  it("names cash as the rail it is and says a counter sale has no provider reference", () => {
    expect(paymentMethodLabel("cash")).toBe("Cash");
    expect(isCashPayment(cashPayment)).toBe(true);
    expect(isCashPayment(payment)).toBe(false);
    expect(paymentReference(cashPayment)).toBe("Cash at the counter");
    expect(buildPaymentCsv([cashPayment])).toContain("Cash,780.00,Successful,Cash at the counter");
  });

  it("exports only safe fields and neutralizes spreadsheet formulas", () => {
    const csv = buildPaymentCsv([{ ...payment, tableNumber: "=HYPERLINK(\"bad\")" }]);

    expect(csv).toContain("Order number,Table,Payment method,Amount,Status,Transaction reference,Payment timestamp");
    expect(csv).toContain("QD-1042");
    expect(csv).toContain("GCash");
    expect(csv).toContain("780.00");
    expect(csv).toContain("Successful");
    expect(csv).toContain("pay_****9f3c");
    expect(csv).toContain("'=HYPERLINK");
    expect(csv).not.toMatch(/providerSessionId|credential|token|checkout|payload/i);
  });
});
