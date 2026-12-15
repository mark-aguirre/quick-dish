package ph.quickdish.api.discount;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.catalog.OrderableProduct;
import ph.quickdish.api.catalog.TaxTreatment;
import ph.quickdish.api.ordering.PricedOrder.PricedLine;
import ph.quickdish.api.promotion.PromotionContext;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionType;
import ph.quickdish.api.promotion.PromotionEvaluation;
import ph.quickdish.api.promotion.PromotionEvaluation.AppliedPromotion;
import ph.quickdish.api.promotion.PromotionEvaluation.ComponentAdjustment;
import ph.quickdish.api.promotion.PromotionEvaluation.RewardLine;

/**
 * Everything the selection of one claimed order is a function of: the lines as they were sold, the merchant
 * promotions the order received, where each of them landed, the claim and what the claimant asked for.
 *
 * <p>The promotion policy version is deliberately not a component. No decision rule reads it and neither candidate
 * is a function of it: it is a property of the snapshot row, so the snapshot writer supplies it.
 *
 * @param claimType null only on the no-claim path, which never reaches the selector
 * @param claimStatus {@code PENDING}, {@code VERIFIED} or {@code REJECTED}; a {@code CANCELLED} claim has no
 *        selection
 * @param preference {@code BEST} in release 1; the claim's recorded preference in release 2
 */
public record SelectionInput(
        StatutoryClaimType claimType,
        StatutoryClaimStatus claimStatus,
        DiscountPreference preference,
        List<SelectionLine> lines,
        List<SelectionApplication> applications,
        List<SelectionAdjustment> adjustments,
        TaxProfile taxProfile) {

    public SelectionInput {
        Objects.requireNonNull(claimStatus, "claimStatus");
        Objects.requireNonNull(preference, "preference");
        lines = List.copyOf(lines);
        applications = List.copyOf(applications);
        adjustments = List.copyOf(adjustments);
        taxProfile = taxProfile == null ? TaxProfile.VAT_REGISTERED : taxProfile;
    }

    /** Compatibility constructor for a VAT-registered restaurant, which is every one of them by default. */
    public SelectionInput(StatutoryClaimType claimType, StatutoryClaimStatus claimStatus,
            DiscountPreference preference, List<SelectionLine> lines, List<SelectionApplication> applications,
            List<SelectionAdjustment> adjustments) {
        this(claimType, claimStatus, preference, lines, applications, adjustments, TaxProfile.VAT_REGISTERED);
    }

    /**
     * One immutable stored line, as the selector needs it.
     *
     * @param lineTotalCentavos the catalog gross of the line
     * @param merchantDiscountCentavos what the merchant promotions took off it, as sold
     * @param promotionRewardLine whether a campaign added the line
     * @param bundleLine whether the line belongs to a bundle instance
     */
    public record SelectionLine(
            int position,
            long lineTotalCentavos,
            long merchantDiscountCentavos,
            TaxTreatment taxTreatment,
            boolean statutoryDiscountEligible,
            boolean promotionRewardLine,
            boolean bundleLine) {

        public SelectionLine {
            Objects.requireNonNull(taxTreatment, "taxTreatment");
        }
    }

    /** What one application took off one line. */
    public record SelectionAdjustment(UUID applicationId, int linePosition, long discountCentavos) {

        public SelectionAdjustment {
            Objects.requireNonNull(applicationId, "applicationId");
        }
    }

    /** One application of the order, with the type that decides whether it may be superseded. */
    public record SelectionApplication(UUID applicationId, PromotionType promotionType, long discountCentavos) {

        public SelectionApplication {
            Objects.requireNonNull(applicationId, "applicationId");
            Objects.requireNonNull(promotionType, "promotionType");
        }
    }

    /**
     * Builds the selector's input from the promotion engine's in-memory output, for an advisory pre-checkout
     * comparison. The application ids are synthetic and live only for this call: nothing is stored, so no
     * identifier escapes the request. Never used on a path that writes a selection row.
     *
     * <p>A quote has no order, so it has no {@code order_items}, no {@code order_promotion_applications} and no
     * adjustment rows. This is the only sanctioned second way to build a {@code SelectionInput}, and the two
     * parameters are the argument and the result of <strong>one</strong>
     * {@code PromotionEngine.evaluate(context, candidates)} call, which is what makes the single-evaluation rule
     * structural rather than a convention a caller has to remember.
     *
     * <p>The combined line list has {@code context.lines().size() + evaluation.rewardLines().size()} entries, in
     * two consecutive ranges with no gap: the diner's own lines and the lines their bundles added come from
     * {@code context.lines()}, then the lines an item reward added come from {@code evaluation.rewardLines()},
     * each read together with its product in {@code context.rewardProducts()}. A reward line's position is
     * {@link RewardLine#linePosition()}, the position the engine itself assigned, rather than one recomputed
     * here, so the boundary and the positions agree by construction.
     *
     * @param intent the claim type the diner says they hold; a quote models an unverified claim, so the claim
     *        status is {@code PENDING} and the preference is {@code BEST} - a quote shows what each option is
     *        worth, it does not pre-commit a choice
     * @throws IllegalStateException when a reward line names a product the context did not price, the same
     *         programming error {@code PromotionApplicationService.rewardLines(...)} raises
     */
    public static SelectionInput fromEvaluation(PromotionContext context, PromotionEvaluation evaluation,
            StatutoryClaimType intent) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(evaluation, "evaluation");

        Map<Integer, Long> discountByLine = new HashMap<>();
        for (ComponentAdjustment adjustment : evaluation.componentAdjustments()) {
            discountByLine.merge(adjustment.linePosition(), adjustment.discountCentavos(), Math::addExact);
        }

        List<SelectionLine> lines = new ArrayList<>(
                context.lines().size() + evaluation.rewardLines().size());
        for (int position = 0; position < context.lines().size(); position++) {
            PricedLine line = context.lines().get(position);
            int linePosition = position;
            lines.add(new SelectionLine(linePosition, line.lineTotalCentavos(),
                    discountByLine.getOrDefault(linePosition, 0L), line.taxTreatment(),
                    line.statutoryDiscountEligible(), false,
                    context.bundles().stream().anyMatch(b -> b.linePositions().contains(linePosition))));
        }
        for (RewardLine reward : evaluation.rewardLines()) {
            OrderableProduct product = context.rewardProducts().get(reward.productId());
            if (product == null) {
                throw new IllegalStateException("A promotion reward line names a product that was not priced");
            }
            lines.add(new SelectionLine(reward.linePosition(), reward.grossCentavos(),
                    discountByLine.getOrDefault(reward.linePosition(), 0L), product.taxTreatment(),
                    product.statutoryDiscountEligible(), true, false));
        }

        // ComponentAdjustment carries no application id - applications do not exist until checkout stores them -
        // so the promotion id is the only field that joins an adjustment to the application it belongs to.
        Map<UUID, UUID> applicationIds = new HashMap<>();
        List<SelectionApplication> applications = new ArrayList<>(evaluation.appliedPromotions().size());
        for (AppliedPromotion applied : evaluation.appliedPromotions()) {
            UUID applicationId = applicationIds.computeIfAbsent(applied.promotionId(),
                    id -> UUID.randomUUID());
            applications.add(new SelectionApplication(applicationId, applied.type(), applied.discountCentavos()));
        }
        List<SelectionAdjustment> adjustments = new ArrayList<>(evaluation.componentAdjustments().size());
        for (ComponentAdjustment adjustment : evaluation.componentAdjustments()) {
            UUID applicationId = applicationIds.get(adjustment.promotionId());
            if (applicationId == null) {
                throw new IllegalStateException("A promotion adjustment has no stored application");
            }
            adjustments.add(new SelectionAdjustment(applicationId, adjustment.linePosition(),
                    adjustment.discountCentavos()));
        }

        return new SelectionInput(intent, StatutoryClaimStatus.PENDING, DiscountPreference.BEST, lines,
                applications, adjustments);
    }
}
