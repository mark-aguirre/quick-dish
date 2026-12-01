package ph.quickdish.api.promotion;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;
import ph.quickdish.api.promotion.PromotionDefinition.ActivationMode;
import ph.quickdish.api.promotion.PromotionDefinition.PermitRequirement;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionType;
import ph.quickdish.api.promotion.PromotionDefinition.QualifierScope;
import ph.quickdish.api.promotion.PromotionDefinition.StackingPolicy;
import ph.quickdish.api.promotion.PromotionDefinition.TargetPurpose;
import ph.quickdish.api.promotion.PromotionDefinition.TargetType;

/** Staff-safe promotion lifecycle projections. */
public final class PromotionViews {

    private PromotionViews() {
    }

    public enum PromotionStatus {
        DRAFT,
        SCHEDULED,
        ACTIVE,
        PAUSED,
        ENDED,
        LIMIT_REACHED
    }

    public record PromotionPage(
            List<PromotionView> items,
            int page,
            int size,
            long totalElements,
            int totalPages) {
    }

    public record PromotionView(
            UUID id,
            String name,
            String lifecycle,
            PromotionStatus status,
            PromotionType type,
            ActivationMode activation,
            String code,
            StackingPolicy stacking,
            int priority,
            Instant startsAt,
            Instant endsAt,
            long minimumSpendCentavos,
            PromotionRewardView reward,
            boolean includeAddOns,
            List<PromotionTargetView> targets,
            List<PromotionScheduleView> schedules,
            PromotionUsageLimitsView usageLimits,
            PromotionUsageView usage,
            PromotionComplianceView compliance,
            int currentRevision,
            Integer publishedRevision,
            long version,
            Instant createdAt,
            Instant updatedAt) {
    }

    /** The reward of one campaign; only the fields of its type are filled. */
    public record PromotionRewardView(
            Integer percentageBasisPoints,
            Long fixedDiscountCentavos,
            Long maximumDiscountCentavos,
            Integer buyQuantity,
            QualifierScope qualifierScope,
            Integer rewardQuantity,
            UUID rewardProductId,
            Integer rewardDiscountBasisPoints,
            Long bundlePriceCentavos,
            List<PromotionBundleGroupView> bundleGroups) {

        public PromotionRewardView {
            bundleGroups = List.copyOf(bundleGroups);
        }
    }

    /** One choice of a bundle, in the order the merchant arranged it. */
    public record PromotionBundleGroupView(
            int position,
            String name,
            int requiredQuantity,
            List<PromotionBundleTargetView> targets) {

        public PromotionBundleGroupView {
            targets = List.copyOf(targets);
        }
    }

    /** One product or category a bundle group allows. */
    public record PromotionBundleTargetView(TargetType type, UUID targetId) {
    }

    public record PromotionTargetView(TargetPurpose purpose, TargetType type, UUID targetId) {
    }

    public record PromotionScheduleView(DayOfWeek dayOfWeek, LocalTime startsAt, LocalTime endsAt) {
    }

    public record PromotionUsageLimitsView(Long maximumRedemptions, Long maximumBudgetCentavos) {
    }

    /**
     * What a campaign has taken up. Paid redemptions and the discount they really cost are kept apart from the
     * capacity checkouts in flight are holding, so a merchant never reads a hold as a sale.
     */
    public record PromotionUsageView(
            long redemptions,
            long discountCentavos,
            long reservedRedemptions,
            long reservedDiscountCentavos) {
    }

    public record PromotionComplianceView(
            PermitRequirement permitRequirement,
            String agency,
            String permitNumber,
            LocalDate validFrom,
            LocalDate validUntil) {
    }

    /**
     * What one campaign is attributable to over a window of local restaurant days.
     *
     * @param from the first included local day, or null when the window is open at the start
     * @param to the last included local day, or null when the window is open at the end
     */
    public record PromotionAnalyticsView(
            UUID promotionId,
            String name,
            LocalDate from,
            LocalDate to,
            PromotionAnalyticsTotalsView totals,
            List<PromotionAnalyticsRevisionView> revisions,
            List<PromotionAnalyticsProductView> products,
            List<PromotionAnalyticsTableView> tables) {

        public PromotionAnalyticsView {
            revisions = List.copyOf(revisions);
            products = List.copyOf(products);
            tables = List.copyOf(tables);
        }
    }

    /**
     * The totals of the paid orders that carried the campaign. They are attributable sales, not a causal claim:
     * nothing here says the campaign created the order.
     *
     * @param paidOrders orders whose redemption settled, which is a paid order or one released with nothing to pay
     * @param catalogGrossCentavos what those orders were worth at catalog prices, before any discount
     * @param promotionDiscountCentavos what this campaign alone took off them
     * @param merchantDiscountCentavos what every merchant promotion on those orders took off them together
     * @param salesAfterMerchantPromotionCentavos the catalog gross less every merchant promotion, which is the
     *        amount the statutory rules then worked from
     * @param statutoryDiscountCentavos the Senior Citizen/PWD VAT exemption and discount of those orders, kept
     *        apart from the merchant layer because it is a legal entitlement and not a campaign cost
     * @param paidSalesCentavos what the diners actually paid
     * @param averagePaidOrderCentavos the paid sales divided by the paid orders, rounded half up
     */
    public record PromotionAnalyticsTotalsView(
            long paidOrders,
            long catalogGrossCentavos,
            long promotionDiscountCentavos,
            long merchantDiscountCentavos,
            long salesAfterMerchantPromotionCentavos,
            long statutoryDiscountCentavos,
            long paidSalesCentavos,
            long averagePaidOrderCentavos) {
    }

    /**
     * One published revision the attributed orders were sold under, named as it was published then.
     *
     * @param publishedAt when the revision went live, or null for a revision that was never published
     */
    public record PromotionAnalyticsRevisionView(
            int revision,
            String name,
            Instant publishedAt,
            long paidOrders,
            long promotionDiscountCentavos,
            long paidSalesCentavos) {
    }

    /**
     * One product of the attributed orders.
     *
     * @param quantity units sold in those orders, including units a reward added
     * @param promotionDiscountCentavos what this campaign took off this product's lines, which is zero for a
     *        product it did not discount
     */
    public record PromotionAnalyticsProductView(
            UUID productId,
            String name,
            long quantity,
            long promotionDiscountCentavos) {
    }

    /** One dining table of the attributed orders, labelled as the newest of those orders stored it. */
    public record PromotionAnalyticsTableView(
            UUID tableId,
            String label,
            long paidOrders,
            long promotionDiscountCentavos,
            long paidSalesCentavos) {
    }
}
