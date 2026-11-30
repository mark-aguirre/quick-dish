import { describe, expect, it } from "vitest";
import { claimStatusLabel, claimTypeLabel, newestFirst } from "./discount-view";

const claim = (id: string, submittedAt: string) => ({ id, submittedAt });

describe("discount claim view helpers", () => {
  it("uses staff-facing statutory labels", () => {
    expect(claimTypeLabel("SENIOR_CITIZEN")).toBe("Senior Citizen");
    expect(claimTypeLabel("PWD")).toBe("PWD");
    expect(claimStatusLabel("PENDING")).toBe("Pending review");
    expect(claimStatusLabel("VERIFIED")).toBe("Verified");
    expect(claimStatusLabel("REJECTED")).toBe("Rejected");
  });

  it("orders newest claims first with a stable id tie-break", () => {
    expect(newestFirst([claim("a", "2026-11-30T01:00:00Z"), claim("c", "2026-11-30T02:00:00Z"), claim("b", "2026-11-30T02:00:00Z")]).map((item) => item.id))
      .toEqual(["c", "b", "a"]);
  });
});
