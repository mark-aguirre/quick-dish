import { describe, expect, it } from "vitest";
import { formatServiceChargeRate, serviceChargeLabel } from "./service-charge";

/**
 * The rate a diner reads beside the amount. It is integer basis points on the wire, so the only thing that can
 * go wrong here is the split into a percentage, and a wrong rate on a receipt line is a wrong bill.
 */
describe("a service charge rate as a percentage", () => {
  it.each([
    [0, "0%"],
    [1000, "10%"],
    [500, "5%"],
    [2000, "20%"],
    [1250, "12.5%"],
    [1205, "12.05%"],
    [1, "0.01%"],
  ])("prints %i basis points as %s", (basisPoints, expected) => {
    expect(formatServiceChargeRate(basisPoints)).toBe(expected);
  });

  it("names the line with its rate, so the amount can be checked against it", () => {
    expect(serviceChargeLabel(1000)).toBe("Service charge (10%)");
    expect(serviceChargeLabel(1250)).toBe("Service charge (12.5%)");
  });

  it.each([[-1], [2001], [10.5], [Number.NaN]])("refuses %s rather than printing a rate nobody set", (basisPoints) => {
    expect(() => formatServiceChargeRate(basisPoints)).toThrow(RangeError);
  });
});
