package ph.quickdish.api.discount;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.catalog.TaxTreatment;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionType;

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
        List<SelectionAdjustment> adjustments) {

    public SelectionInput {
        Objects.requireNonNull(claimStatus, "claimStatus");
        Objects.requireNonNull(preference, "preference");
        lines = List.copyOf(lines);
        applications = List.copyOf(applications);
        adjustments = List.copyOf(adjustments);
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
}
