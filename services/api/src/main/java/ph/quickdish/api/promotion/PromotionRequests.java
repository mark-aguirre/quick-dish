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

    public record PromotionRewardRequest(
            @Min(1) @Max(10_000) Integer percentageBasisPoints,
            @PositiveOrZero Long fixedDiscountCentavos,
            @PositiveOrZero Long maximumDiscountCentavos) {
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
