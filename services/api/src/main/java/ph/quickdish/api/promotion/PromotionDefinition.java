package ph.quickdish.api.promotion;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * One immutable, tenant-owned promotion revision consumed by pricing. Times are evaluated in Manila and monetary
 * values are whole PHP centavos.
 */
public record PromotionDefinition(
        TenantId tenantId,
        UUID promotionId,
        int revisionNumber,
        String name,
        PromotionType type,
        ActivationMode activationMode,
        String normalizedCode,
        StackingPolicy stackingPolicy,
        int priority,
        PromotionWindow window,
        PromotionScope scope,
        long minimumSpendCentavos,
        Reward reward,
        UsageLimits usageLimits,
        Compliance compliance) {

    public static final ZoneId MANILA = ZoneId.of("Asia/Manila");

    public PromotionDefinition {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(promotionId, "promotionId");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(activationMode, "activationMode");
        Objects.requireNonNull(stackingPolicy, "stackingPolicy");
        Objects.requireNonNull(window, "window");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(reward, "reward");
        Objects.requireNonNull(usageLimits, "usageLimits");
        Objects.requireNonNull(compliance, "compliance");
        if (revisionNumber < 1 || priority < 0 || minimumSpendCentavos < 0) {
            throw new IllegalArgumentException("Revision, priority, and minimum spend must not be negative");
        }
        if (type != reward.type()) {
            throw new IllegalArgumentException("Reward must match promotion type");
        }
        if ((activationMode == ActivationMode.PROMO_CODE) != (normalizedCode != null)) {
            throw new IllegalArgumentException("Promo-code activation requires exactly one normalized code");
        }
    }

    public enum PromotionType {
        PERCENTAGE,
        FIXED_AMOUNT
    }

    public enum ActivationMode {
        AUTOMATIC,
        PROMO_CODE
    }

    public enum StackingPolicy {
        EXCLUSIVE,
        COMPATIBLE
    }

    public enum TargetPurpose {
        INCLUDE,
        EXCLUDE
    }

    public enum TargetType {
        PRODUCT,
        CATEGORY,
        TABLE
    }

    public enum PermitRequirement {
        YES,
        NO,
        NOT_SURE
    }

    public record PromotionWindow(
            Instant startsAtInclusive,
            Instant endsAtExclusive,
            List<RecurringWindow> recurringWindows) {

        public PromotionWindow {
            Objects.requireNonNull(startsAtInclusive, "startsAtInclusive");
            Objects.requireNonNull(endsAtExclusive, "endsAtExclusive");
            recurringWindows = List.copyOf(recurringWindows);
            if (!startsAtInclusive.isBefore(endsAtExclusive)) {
                throw new IllegalArgumentException("Promotion end must be after start");
            }
        }
    }

    public record RecurringWindow(DayOfWeek dayOfWeek, LocalTime startsAtInclusive, LocalTime endsAtExclusive) {

        public RecurringWindow {
            Objects.requireNonNull(dayOfWeek, "dayOfWeek");
            Objects.requireNonNull(startsAtInclusive, "startsAtInclusive");
            Objects.requireNonNull(endsAtExclusive, "endsAtExclusive");
            if (!startsAtInclusive.isBefore(endsAtExclusive)) {
                throw new IllegalArgumentException("Recurring promotion windows cannot be overnight or empty");
            }
        }
    }

    public record PromotionScope(List<Target> targets, boolean includeAddOns) {

        public PromotionScope {
            targets = List.copyOf(targets);
        }
    }

    public record Target(TargetPurpose purpose, TargetType type, UUID targetId) {

        public Target {
            Objects.requireNonNull(purpose, "purpose");
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(targetId, "targetId");
        }
    }

    public sealed interface Reward permits PercentageReward, FixedAmountReward {
        PromotionType type();
    }

    public record PercentageReward(int basisPoints, Long maximumDiscountCentavos) implements Reward {

        public PercentageReward {
            if (basisPoints < 1 || basisPoints > 10_000) {
                throw new IllegalArgumentException("Percentage basis points must be between 1 and 10000");
            }
            if (maximumDiscountCentavos != null && maximumDiscountCentavos < 0) {
                throw new IllegalArgumentException("Maximum discount must not be negative");
            }
        }

        @Override
        public PromotionType type() {
            return PromotionType.PERCENTAGE;
        }
    }

    public record FixedAmountReward(long discountCentavos) implements Reward {

        public FixedAmountReward {
            if (discountCentavos < 0) {
                throw new IllegalArgumentException("Fixed discount must not be negative");
            }
        }

        @Override
        public PromotionType type() {
            return PromotionType.FIXED_AMOUNT;
        }
    }

    public record UsageLimits(Long maximumRedemptions, Long maximumBudgetCentavos) {

        public UsageLimits {
            if (maximumRedemptions != null && maximumRedemptions < 1) {
                throw new IllegalArgumentException("Maximum redemptions must be positive");
            }
            if (maximumBudgetCentavos != null && maximumBudgetCentavos < 0) {
                throw new IllegalArgumentException("Maximum budget must not be negative");
            }
        }
    }

    public record Compliance(
            PermitRequirement permitRequirement,
            String agency,
            String permitNumber,
            LocalDate validFrom,
            LocalDate validUntil) {

        public Compliance {
            Objects.requireNonNull(permitRequirement, "permitRequirement");
            if (validFrom != null && validUntil != null && validFrom.isAfter(validUntil)) {
                throw new IllegalArgumentException("Permit validity end must not precede its start");
            }
        }
    }
}
