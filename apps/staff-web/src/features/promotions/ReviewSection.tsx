import type { PromotionDraft } from "./promotion-form";

type Props = { draft: PromotionDraft };

/** The offer in the merchant's own words, from the draft alone, so the review needs no server round trip. */
function rewardSummary(draft: PromotionDraft): string {
  if (draft.type === "PERCENTAGE") return `${draft.percentage || "0"}% off`;
  if (draft.type === "FIXED_AMOUNT") return `₱${draft.fixedAmount || "0"} off`;
  if (draft.type === "BUNDLE") {
    const choices = draft.bundleGroups.map((group) => `${group.requiredQuantity || "0"} ${group.name.trim() || "choice"}`).join(", ");
    return `₱${draft.bundlePrice || "0"} bundle${choices === "" ? "" : ` · ${choices}`}`;
  }
  if (draft.type === "BUY_X_GET_Y") {
    const rate = draft.rewardPercentage.trim();
    const reward = rate === "100" ? "free" : `at ${rate || "0"}% off`;
    return `Buy ${draft.buyQuantity || "0"} get ${draft.rewardQuantity || "0"} ${reward}`;
  }
  return draft.rewardQuantity.trim() === "1" ? "Free item" : `${draft.rewardQuantity || "0"} free items`;
}

export function ReviewSection({ draft }: Props) {
  const reward = rewardSummary(draft);
  const activation = draft.activation === "PROMO_CODE" ? `Code ${draft.code.trim().toUpperCase() || "not set"}` : "Automatic";
  const limit = !draft.limited ? "Unlimited" : [
    draft.maximumRedemptions.trim() ? `${draft.maximumRedemptions.trim()} redemptions` : "",
    draft.maximumBudget.trim() ? `₱${draft.maximumBudget.trim()} cost` : "",
  ].filter(Boolean).join(", ") || "Limit not set";
  return <section className="qp-builder__section qp-review" aria-labelledby="qp-review-heading">
    <header><span aria-hidden="true">8</span><div><h3 id="qp-review-heading">Review</h3><p>Check the essential campaign settings before saving.</p></div></header>
    <dl><div><dt>Offer</dt><dd>{reward}</dd></div><div><dt>Activation</dt><dd>{activation}</dd></div><div><dt>Schedule</dt><dd>{draft.startsAt && draft.endsAt ? `${draft.startsAt.replace("T", " ")} to ${draft.endsAt.replace("T", " ")}` : "Dates not set"}</dd></div><div><dt>Limit</dt><dd>{limit}</dd></div><div><dt>Combination</dt><dd>{draft.stacking === "EXCLUSIVE" ? "Exclusive" : "Compatible"}</dd></div></dl>
  </section>;
}
