import { describe, expect, it } from "vitest";
import { claimPreferenceLabel, claimStatusLabel, claimTypeLabel, newestFirst, selectedOptionLabel, selectionReasonLabel } from "./discount-view";

const claim = (id: string, submittedAt: string) => ({ id, submittedAt });

describe("discount claim view helpers", () => {
  it("uses staff-facing statutory labels", () => {
    expect(claimTypeLabel("SENIOR_CITIZEN")).toBe("Senior Citizen");
    expect(claimTypeLabel("PWD")).toBe("PWD");
    expect(claimStatusLabel("PENDING")).toBe("Pending review");
    expect(claimStatusLabel("VERIFIED")).toBe("Verified");
    expect(claimStatusLabel("REJECTED")).toBe("Rejected");
  });

  it("names which of the two alternatives the order was priced with", () => {
    expect(selectedOptionLabel("MERCHANT")).toBe("Restaurant deal");
    expect(selectedOptionLabel("STATUTORY")).toBe("Statutory benefit");
  });

  it("explains every selection reason in the reviewer's terms", () => {
    expect(selectionReasonLabel("MERCHANT_LOWER_PAYABLE")).toBe("The restaurant deal leaves less to pay");
    expect(selectionReasonLabel("STATUTORY_LOWER_PAYABLE")).toBe("The statutory benefit leaves less to pay");
    expect(selectionReasonLabel("EQUAL_PAYABLE_STATUTORY_PREFERRED"))
      .toBe("Both come to the same amount, so the statutory benefit was selected");
    expect(selectionReasonLabel("NO_STATUTORY_BENEFIT")).toBe("The statutory benefit grants nothing on this order");
    expect(selectionReasonLabel("CLAIM_REJECTED")).toBe("The claim was rejected, so the restaurant deal stands");
    expect(selectionReasonLabel("CUSTOMER_SELECTED_STATUTORY")).toBe("The customer asked for the statutory benefit");
    expect(selectionReasonLabel("CUSTOMER_SELECTED_MERCHANT")).toBe("The customer asked for the restaurant deal");
  });

  it("says a preference was not recorded rather than inventing a default", () => {
    expect(claimPreferenceLabel(null)).toBe("Not recorded");
    expect(claimPreferenceLabel("BEST")).toBe("Best available");
    expect(claimPreferenceLabel("STATUTORY")).toBe("Statutory benefit");
    expect(claimPreferenceLabel("MERCHANT")).toBe("Restaurant deal");
  });

  it("orders newest claims first with a stable id tie-break", () => {
    expect(newestFirst([claim("a", "2026-11-30T01:00:00Z"), claim("c", "2026-11-30T02:00:00Z"), claim("b", "2026-11-30T02:00:00Z")]).map((item) => item.id))
      .toEqual(["c", "b", "a"]);
  });
});
