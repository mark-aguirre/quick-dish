import type { components } from "@quickdish/api-client";
import { describe, expect, it } from "vitest";
import {
  connectionPresentation,
  orderRangeLabel,
  sortOrdersNewestFirst,
  summarizeOrders,
  validateDateRange,
} from "./order-view";

type Summary = components["schemas"]["StaffOrderSummary"];

function order(overrides: Partial<Summary>): Summary {
  return {
    id: crypto.randomUUID(),
    orderNumber: "20261127-0001",
    tableNumber: "Table 12",
    chairNumber: null,
    channel: "DINE_IN_QR",
    status: "COMPLETED",
    version: 1,
    totalCentavos: 22000,
    currency: "PHP",
    createdAt: "2026-11-27T11:00:00Z",
    updatedAt: "2026-11-27T11:00:00Z",
    cancelledAt: null,
    ...overrides,
  };
}

describe("order history view", () => {
  it("sorts by the authoritative creation timestamp and summarizes only displayed rows", () => {
    const rows = [
      order({ orderNumber: "20261127-0011", createdAt: "2026-11-27T06:51:00Z" }),
      order({ orderNumber: "20261127-0013", status: "AWAITING_PAYMENT", createdAt: "2026-11-27T11:27:00Z" }),
      order({ orderNumber: "20261127-0012", status: "AWAITING_PAYMENT", createdAt: "2026-11-27T11:26:00Z" }),
    ];

    expect(sortOrdersNewestFirst(rows).map((row) => row.orderNumber)).toEqual([
      "20261127-0013",
      "20261127-0012",
      "20261127-0011",
    ]);
    expect(summarizeOrders(rows)).toEqual({ shown: 3, awaitingPayment: 2, completed: 1 });
  });

  it("validates inclusive Manila date filters before a request is sent", () => {
    expect(validateDateRange("2026-11-28", "2026-11-27")).toBe("From date must be on or before To date.");
    expect(validateDateRange("2026-11-27", "2026-11-27")).toBeUndefined();
    expect(validateDateRange("", "2026-11-27")).toBeUndefined();
  });

  it("describes reliable result ranges and never invents totals", () => {
    expect(orderRangeLabel(0, 20, 143, 20)).toBe("1–20 of 143 orders");
    expect(orderRangeLabel(7, 20, 143, 3)).toBe("141–143 of 143 orders");
    expect(orderRangeLabel(0, 20, 0, 0)).toBe("0 orders shown");
  });

  it("never describes a disconnected stream as live", () => {
    expect(connectionPresentation("connected").label).toBe("Live updates on");
    expect(connectionPresentation("reconnecting").label).toBe("Reconnecting");
    expect(connectionPresentation("connecting").label).toBe("Updates paused");
    expect(connectionPresentation("offline").label).toBe("Offline");
  });
});
