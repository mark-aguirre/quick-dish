// @vitest-environment node
import { describe, expect, it } from "vitest";
import { DEMO_READ_ONLY_CODE, DEMO_READ_ONLY_MESSAGE } from "../../lib/staff-access";
import { CODE_MAX_LENGTH, CODE_MIN_LENGTH, codeError, unlockRefusal } from "./terminal-unlock-view";

describe("a typed terminal code", () => {
  it("accepts a code between four and twelve digits", () => {
    expect(codeError("4821")).toBeUndefined();
    expect(codeError("4".repeat(CODE_MAX_LENGTH))).toBeUndefined();
    expect(CODE_MIN_LENGTH).toBe(4);
  });

  it("refuses a short, a long and a non-numeric code before the server has to", () => {
    expect(codeError("482")).toBe("Enter at least 4 digits.");
    expect(codeError("4".repeat(CODE_MAX_LENGTH + 1))).toBe("A terminal PIN is at most 12 digits.");
    expect(codeError("48a1")).toBe("A terminal PIN is digits only.");
    expect(codeError("")).toBe("Enter at least 4 digits.");
  });
});

describe("a refused unlock", () => {
  it("tells a wrong code and an account with none set apart from nothing", () => {
    // Both answer 401 on purpose: neither the screen nor the person reading it learns which applied.
    expect(unlockRefusal(undefined, 401)).toBe("That PIN is wrong, or your account has none set. Try again, or sign out.");
  });

  it("says to wait rather than to retry when the terminal has locked out", () => {
    expect(unlockRefusal(undefined, 429)).toContain("Wait a few minutes");
  });

  it("keeps the demo sentence for a read-only visitor", () => {
    expect(unlockRefusal(DEMO_READ_ONLY_CODE, 403)).toBe(DEMO_READ_ONLY_MESSAGE);
  });

  it("falls back to a sentence about the connection for anything else", () => {
    expect(unlockRefusal(undefined, 500)).toContain("Check the connection");
    expect(unlockRefusal(undefined, undefined)).toContain("Check the connection");
    expect(unlockRefusal(undefined, 403)).toContain("can't unlock this terminal");
  });
});
