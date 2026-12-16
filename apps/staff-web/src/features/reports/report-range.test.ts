import { describe, expect, it } from "vitest";
import { formatReportDate, isUsableRange, methodLabel, rangeForPreset, rangeQuery, statusLabel } from "./report-range";

/** A Manila morning: 09:00 on 15 March 2026 is 01:00 UTC the same day. */
const MANILA_MORNING = new Date("2026-03-15T01:00:00Z");
/** 07:00 Manila on 1 March 2026, which is still 28 February in UTC. */
const MANILA_FIRST_OF_MONTH = new Date("2026-02-28T23:00:00Z");

describe("rangeForPreset", () => {
  it("reads today from the restaurant's clock, not the browser's", () => {
    expect(rangeForPreset("today", MANILA_MORNING)).toEqual({ from: "2026-03-15", to: "2026-03-15" });
    expect(rangeForPreset("today", MANILA_FIRST_OF_MONTH)).toEqual({ from: "2026-03-01", to: "2026-03-01" });
  });

  it("covers yesterday as one whole day", () => {
    expect(rangeForPreset("yesterday", MANILA_MORNING)).toEqual({ from: "2026-03-14", to: "2026-03-14" });
    expect(rangeForPreset("yesterday", MANILA_FIRST_OF_MONTH)).toEqual({ from: "2026-02-28", to: "2026-02-28" });
  });

  it("counts the last seven days inclusive of today", () => {
    expect(rangeForPreset("7-days", MANILA_MORNING)).toEqual({ from: "2026-03-09", to: "2026-03-15" });
  });

  it("starts this month on the first, even on the first", () => {
    expect(rangeForPreset("this-month", MANILA_MORNING)).toEqual({ from: "2026-03-01", to: "2026-03-15" });
    expect(rangeForPreset("this-month", MANILA_FIRST_OF_MONTH)).toEqual({ from: "2026-03-01", to: "2026-03-01" });
  });
});

describe("isUsableRange", () => {
  it("accepts a window the API will accept", () => {
    expect(isUsableRange({ from: "2026-03-01", to: "2026-03-01" })).toBe(true);
    expect(isUsableRange({ from: "2026-01-01", to: "2026-12-31" })).toBe(true);
  });

  it("refuses a backwards, incomplete or over-wide window before asking the server", () => {
    expect(isUsableRange({ from: "2026-03-02", to: "2026-03-01" })).toBe(false);
    expect(isUsableRange({ from: "", to: "2026-03-01" })).toBe(false);
    expect(isUsableRange({ from: "2026-03-01", to: "" })).toBe(false);
    expect(isUsableRange({ from: "2025-01-01", to: "2026-03-01" })).toBe(false);
  });
});

describe("labels and query", () => {
  it("builds the query every report and export of one window shares", () => {
    expect(rangeQuery({ from: "2026-03-01", to: "2026-03-15" })).toBe("from=2026-03-01&to=2026-03-15");
  });

  it("reads a bare date as the restaurant's own day", () => {
    expect(formatReportDate("2026-03-15")).toBe("Mar 15");
  });

  it("names a payment method the way the payments screen does", () => {
    expect(methodLabel("gcash")).toBe("GCash");
    expect(methodLabel("qrph")).toBe("QR Ph");
    expect(methodLabel(null)).toBe("Unrecorded");
  });

  it("turns a wire status into sentence case", () => {
    expect(statusLabel("PAID")).toBe("Paid");
    expect(statusLabel("SENIOR_CITIZEN")).toBe("Senior citizen");
  });
});
