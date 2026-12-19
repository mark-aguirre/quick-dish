import type { PublicPrivacyNotice } from "../features/menu/menu-model";

/**
 * Where this table's full privacy notice is served. The scene token stays in the path, like every other diner
 * page, which is why that page keeps the checkout page's no-index and no-referrer rules.
 */
export function privacyNoticePath(scene: string): string {
  return `/t/${scene}/privacy`;
}

/**
 * The summary shown beside the evidence fields. It names the restaurant, because the restaurant is the
 * controller of what is collected here, and it says how long the evidence is kept so the period a diner reads
 * at the counter is the period that actually applies to them.
 */
export function consentSummary(notice: PublicPrivacyNotice): string {
  const years = notice.retentionYears === 1 ? "1 year" : `${notice.retentionYears} years`;
  return `${notice.controllerName} stores your name and ID number to apply this discount and to show the BIR it was granted lawfully, and keeps them for ${years}.`;
}

/** The acknowledgement a claimant ticks. The claim cannot be submitted until they do. */
export function consentLabel(notice: PublicPrivacyNotice): string {
  return `I have read the privacy notice and agree to ${notice.controllerName} using my name and ID number to apply this discount.`;
}
