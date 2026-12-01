package ph.quickdish.api.promotion;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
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

/** Strict request records for ADMIN promotion lifecycle operations. */
public final class PromotionRequests {

    private PromotionRequests() {
    }

    interface DraftRequest {
        String name();
        PromotionType type();
        ActivationMode activation();
        String code();
        StackingPolicy stacking();
        int priority();
        Instant startsAt();
        Instant endsAt();
        long minimumSpendCentavos();
        PromotionRewardRequest reward();
        Boolean includeAddOns();
        List<PromotionTargetRequest> targets();
        List<PromotionScheduleRequest> schedules();
        PromotionUsageLimitsRequest usageLimits();
        PromotionComplianceRequest compliance();
    }

    public record CreatePromotionRequest(
            @NotBlank @Size(max = 120) String name,
            @NotNull PromotionType type,
            @NotNull ActivationMode activation,
            @Size(max = 64) String code,
            @NotNull StackingPolicy stacking,
            @Min(0) @Max(1_000_000) int priority,
            @NotNull Instant startsAt,
            @NotNull Instant endsAt,
            @PositiveOrZero long minimumSpendCentavos,
            @NotNull @Valid PromotionRewardRequest reward,
            @NotNull Boolean includeAddOns,
            @NotNull @Size(max = 500) List<@Valid PromotionTargetRequest> targets,
            @NotNull @Size(max = 100) List<@Valid PromotionScheduleRequest> schedules,
            @NotNull @Valid PromotionUsageLimitsRequest usageLimits,
            @NotNull @Valid PromotionComplianceRequest compliance) implements DraftRequest {
    }

    public record UpdatePromotionRequest(
            @NotBlank @Size(max = 120) String name,
            @NotNull PromotionType type,
            @NotNull ActivationMode activation,
            @Size(max = 64) String code,
            @NotNull StackingPolicy stacking,
            @Min(0) @Max(1_000_000) int priority,
            @NotNull Instant startsAt,
            @NotNull Instant endsAt,
            @PositiveOrZero long minimumSpendCentavos,
            @NotNull @Valid PromotionRewardRequest reward,
            @NotNull Boolean includeAddOns,
            @NotNull @Size(max = 500) List<@Valid PromotionTargetRequest> targets,
            @NotNull @Size(max = 100) List<@Valid PromotionScheduleRequest> schedules,
            @NotNull @Valid PromotionUsageLimitsRequest usageLimits,
            @NotNull @Valid PromotionComplianceRequest compliance,
            @NotNull @PositiveOrZero Long expectedVersion) implements DraftRequest {
    }

    public record PromotionVersionRequest(@NotNull @PositiveOrZero Long expectedVersion) {
    }

    /**
     * The reward of one campaign. Exactly the fields of its type are sent: a rate, a fixed amount, a Buy X Get Y
     * rule, or a free item.
     *
     * @param buyQuantity how many qualifying units a Buy X Get Y campaign requires
     * @param qualifierScope which units may satisfy that requirement
     * @param rewardQuantity how many reward units are given
     * @param rewardProductId the product given, or null for the cheapest qualifying unit of the cart
     * @param rewardDiscountBasisPoints how much of a reward unit is given away; 10000 is free
     */
    public record PromotionRewardRequest(
            @Min(1) @Max(10_000) Integer percentageBasisPoints,
            @PositiveOrZero Long fixedDiscountCentavos,
            @PositiveOrZero Long maximumDiscountCentavos,
            @Min(1) @Max(99) Integer buyQuantity,
            QualifierScope qualifierScope,
            @Min(1) @Max(99) Integer rewardQuantity,
            UUID rewardProductId,
            @Min(1) @Max(10_000) Integer rewardDiscountBasisPoints,
            @PositiveOrZero Long bundlePriceCentavos,
            @Size(max = PromotionDefinition.MAX_BUNDLE_GROUPS) List<@Valid PromotionBundleGroupRequest>
                    bundleGroups) {

        /** Compatibility constructor for the rewards that predate bundles. */
        public PromotionRewardRequest(Integer percentageBasisPoints, Long fixedDiscountCentavos,
                Long maximumDiscountCentavos, Integer buyQuantity, QualifierScope qualifierScope,
                Integer rewardQuantity, UUID rewardProductId, Integer rewardDiscountBasisPoints) {
            this(percentageBasisPoints, fixedDiscountCentavos, maximumDiscountCentavos, buyQuantity,
                    qualifierScope, rewardQuantity, rewardProductId, rewardDiscountBasisPoints, null, null);
        }

        /** The bundle's groups in merchant order, or empty when the campaign is not a bundle. */
        public List<PromotionBundleGroupRequest> groups() {
            return bundleGroups == null ? List.of() : bundleGroups;
        }
    }

    /**
     * One choice of a bundle, in the order the merchant arranged it. A group with one product target is a fixed
     * part of the bundle; a group with several lets the diner choose.
     */
    public record PromotionBundleGroupRequest(
            @NotBlank @Size(max = 80) String name,
            @NotNull @Min(1) @Max(99) Integer requiredQuantity,
            @NotNull @Size(min = 1, max = 200) List<@Valid PromotionBundleTargetRequest> targets) {
    }

    /** One product or category a bundle group allows. */
    public record PromotionBundleTargetRequest(@NotNull TargetType type, @NotNull UUID targetId) {
    }

    public record PromotionTargetRequest(
            @NotNull TargetPurpose purpose,
            @NotNull TargetType type,
            @NotNull UUID targetId) {
    }

    public record PromotionScheduleRequest(
            @NotNull DayOfWeek dayOfWeek,
            @NotNull LocalTime startsAt,
            @NotNull LocalTime endsAt) {
    }

    public record PromotionUsageLimitsRequest(
            @Positive Long maximumRedemptions,
            @PositiveOrZero Long maximumBudgetCentavos) {
    }

    public record PromotionComplianceRequest(
            @NotNull PermitRequirement permitRequirement,
            @Size(max = 80) String agency,
            @Size(max = 120) String permitNumber,
            LocalDate validFrom,
            LocalDate validUntil) {
    }
}
