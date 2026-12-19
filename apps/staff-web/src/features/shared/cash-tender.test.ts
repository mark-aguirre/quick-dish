// @vitest-environment node
import { describe, expect, it } from "vitest";
import { MAX_CHANGE_CENTAVOS, cashRefusalSentence, changeCentavos, tenderHint, tenderIsAcceptable } from "./cash-tender";

describe("cash tender arithmetic", () => {
  it("gives back the tender less the amount due, in exact centavos", () => {
    expect(changeCentavos(34_200, 50_000)).toBe(15_800);
    expect(changeCentavos(34_250, 34_255)).toBe(5);
  });

  it("calls an exact tender zero change rather than nothing", () => {
    expect(changeCentavos(34_200, 34_200)).toBe(0);
    expect(tenderIsAcceptable(34_200, 34_200)).toBe(true);
  });

  it("refuses a tender below the amount due and one above the change cap", () => {
    expect(tenderIsAcceptable(34_200, 34_199)).toBe(false);
    expect(tenderIsAcceptable(34_200, 34_200 + MAX_CHANGE_CENTAVOS)).toBe(true);
    expect(tenderIsAcceptable(34_200, 34_200 + MAX_CHANGE_CENTAVOS + 1)).toBe(false);
    expect(tenderIsAcceptable(34_200, undefined)).toBe(false);
  });

  it("names the bound the tender crossed, and the change once it is covered", () => {
    expect(tenderHint(34_200, undefined, false)).toContain("₱342.00");
    expect(tenderHint(34_200, undefined, true)).toContain("in pesos");
    expect(tenderHint(34_200, 20_000, true)).toBe("That doesn't cover the ₱342.00 due.");
    expect(tenderHint(34_200, 34_200 + MAX_CHANGE_CENTAVOS + 1, true)).toContain("₱10,000.00");
    expect(tenderHint(34_200, 50_000, true)).toBe("Change ₱158.00.");
  });

  it("says every refusal in the console's own words", () => {
    expect(cashRefusalSentence("cash-amount-changed")).toContain("changed");
    expect(cashRefusalSentence("payment-already-settled")).toContain("already been paid");
    expect(cashRefusalSentence("payment-in-progress")).toContain("online");
    expect(cashRefusalSentence(undefined)).toContain("Nothing was collected");
  });
});
