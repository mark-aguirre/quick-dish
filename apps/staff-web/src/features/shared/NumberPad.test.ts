import { describe, expect, it } from "vitest";
import { applyPadKey } from "./NumberPad";

describe("applyPadKey", () => {
  it("builds an amount from digits and one decimal point, two decimals at most", () => {
    expect([..."1250"].reduce(applyPadKey, "")).toBe("1250");
    expect(applyPadKey("", ".")).toBe("0.");
    expect(applyPadKey("12.5", ".")).toBe("12.5");
    expect(applyPadKey("12.50", "5")).toBe("12.50");
    expect(applyPadKey("5", "00")).toBe("500");
  });

  it("does not stack leading zeros and supports backspace", () => {
    expect(applyPadKey("", "00")).toBe("0");
    expect(applyPadKey("0", "0")).toBe("0");
    expect(applyPadKey("0", "7")).toBe("7");
    expect(applyPadKey("123", "Backspace")).toBe("12");
  });
});
