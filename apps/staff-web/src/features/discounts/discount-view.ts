export function claimTypeLabel(type: "SENIOR_CITIZEN" | "PWD"): string {
  return type === "SENIOR_CITIZEN" ? "Senior Citizen" : "PWD";
}

export function claimStatusLabel(status: "PENDING" | "VERIFIED" | "REJECTED" | "CANCELLED"): string {
  return { PENDING: "Pending review", VERIFIED: "Verified", REJECTED: "Rejected", CANCELLED: "Cancelled" }[status];
}

export function newestFirst<T extends { id: string; submittedAt: string }>(items: readonly T[]): T[] {
  return [...items].sort((left, right) => right.submittedAt.localeCompare(left.submittedAt) || right.id.localeCompare(left.id));
}
