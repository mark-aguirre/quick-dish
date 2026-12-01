import type { PromotionDraft } from "./promotion-form";

type Props = { draft: PromotionDraft };

export function ReviewSection({ draft }: Props) {
  const reward = draft.type === "PERCENTAGE" ? `${draft.percentage || "0"}% off` : `₱${draft.fixedAmount || "0"} off`;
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
