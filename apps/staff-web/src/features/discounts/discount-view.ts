import type { components } from "@quickdish/api-client";

export function claimTypeLabel(type: "SENIOR_CITIZEN" | "PWD"): string {
  return type === "SENIOR_CITIZEN" ? "Senior Citizen" : "PWD";
}

export function claimStatusLabel(status: "PENDING" | "VERIFIED" | "REJECTED" | "CANCELLED"): string {
  return { PENDING: "Pending review", VERIFIED: "Verified", REJECTED: "Rejected", CANCELLED: "Cancelled" }[status];
}

/**
 * Who the claim names, as this console may read it. A purged claim has no name to show, so the screen says the
 * evidence was deleted under the retention policy rather than printing a blank or a sentinel: the claim's type,
 * masked reference and decision are still the record a BIR examiner reads.
 */
export function claimantLabel(claim: Pick<components["schemas"]["DiscountClaimSummary"], "customerName" | "evidenceState">): string {
  if (claim.evidenceState === "PURGED" || claim.customerName === null) return "Name deleted";
  return claim.customerName;
}

type DiscountSelection = NonNullable<components["schemas"]["DiscountCalculation"]["selection"]>;

/** Which of the two alternatives the order was priced with. They are never granted together. */
export function selectedOptionLabel(option: DiscountSelection["selectedOption"]): string {
  return option === "MERCHANT" ? "Restaurant deal" : "Statutory benefit";
}

/** Why that option was selected, in the reviewer's terms. */
export function selectionReasonLabel(reason: DiscountSelection["reason"]): string {
  return {
    MERCHANT_LOWER_PAYABLE: "The restaurant deal leaves less to pay",
    STATUTORY_LOWER_PAYABLE: "The statutory benefit leaves less to pay",
    EQUAL_PAYABLE_STATUTORY_PREFERRED: "Both come to the same amount, so the statutory benefit was selected",
    NO_STATUTORY_BENEFIT: "The statutory benefit grants nothing on this order",
    CLAIM_REJECTED: "The claim was rejected, so the restaurant deal stands",
    CUSTOMER_SELECTED_STATUTORY: "The customer asked for the statutory benefit",
    CUSTOMER_SELECTED_MERCHANT: "The customer asked for the restaurant deal",
  }[reason];
}

/** What the claimant asked for. Null means no preference was stored, which is every release-1 order. */
export function claimPreferenceLabel(preference: DiscountSelection["customerPreference"]): string {
  if (preference === null) return "Not recorded";
  return { BEST: "Best available", STATUTORY: "Statutory benefit", MERCHANT: "Restaurant deal" }[preference];
}

export function newestFirst<T extends { id: string; submittedAt: string }>(items: readonly T[]): T[] {
  return [...items].sort((left, right) => right.submittedAt.localeCompare(left.submittedAt) || right.id.localeCompare(left.id));
}
