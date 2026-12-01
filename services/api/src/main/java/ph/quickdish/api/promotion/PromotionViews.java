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
}
