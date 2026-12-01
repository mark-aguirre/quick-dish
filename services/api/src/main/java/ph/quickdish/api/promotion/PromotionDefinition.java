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

    /** The ceiling an order line quantity has, which a generated reward line also obeys. */
    public static final int MAX_LINE_QUANTITY = 99;

    /** How many groups one bundle may ask a diner to fill. */
    public static final int MAX_BUNDLE_GROUPS = 10;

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
        FIXED_AMOUNT,
        BUY_X_GET_Y,
        FREE_ITEM,
        BUNDLE
    }

    /** Which units of a cart may satisfy a Buy X Get Y purchase requirement. */
    public enum QualifierScope {
        /** Every unit the promotion's product and category targets cover. */
        SCOPE_TARGETS,
        /** Only units of the named reward product, which is the classic same-item offer. */
        REWARD_PRODUCT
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

    public sealed interface Reward
            permits PercentageReward, FixedAmountReward, BuyXGetYReward, FreeItemReward, BundleReward {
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

    /**
     * Buy a number of qualifying units, get a number of units of one product cheaper or free.
     *
     * @param buyQuantity how many units the diner must pay for before one reward unit is given
     * @param qualifierScope which units of the cart may satisfy that requirement
     * @param rewardQuantity how many reward units each completed group gives
     * @param rewardProductId the product given, or null to give the cheapest qualifying unit of the cart itself
     * @param rewardDiscountBasisPoints how much of a reward unit's base price the campaign gives away;
     *        {@code 10000} is a free unit and {@code 5000} is the second one at half price
     */
    public record BuyXGetYReward(
            int buyQuantity,
            QualifierScope qualifierScope,
            int rewardQuantity,
            UUID rewardProductId,
            int rewardDiscountBasisPoints) implements Reward {

        public BuyXGetYReward {
            Objects.requireNonNull(qualifierScope, "qualifierScope");
            if (buyQuantity < 1 || buyQuantity > MAX_LINE_QUANTITY
                    || rewardQuantity < 1 || rewardQuantity > MAX_LINE_QUANTITY) {
                throw new IllegalArgumentException("Buy and reward quantities must be between 1 and 99");
            }
            if (rewardDiscountBasisPoints < 1 || rewardDiscountBasisPoints > 10_000) {
                throw new IllegalArgumentException("Reward basis points must be between 1 and 10000");
            }
            if (qualifierScope == QualifierScope.REWARD_PRODUCT && rewardProductId == null) {
                throw new IllegalArgumentException("Qualifying by the reward product requires a reward product");
            }
        }

        @Override
        public PromotionType type() {
            return PromotionType.BUY_X_GET_Y;
        }
    }

    /** One product given with a qualifying order; the quantity is the whole reward. */
    public record FreeItemReward(UUID rewardProductId, int quantity) implements Reward {

        public FreeItemReward {
            Objects.requireNonNull(rewardProductId, "rewardProductId");
            if (quantity < 1 || quantity > MAX_LINE_QUANTITY) {
                throw new IllegalArgumentException("A free item quantity must be between 1 and 99");
            }
        }

        @Override
        public PromotionType type() {
            return PromotionType.FREE_ITEM;
        }
    }

    /**
     * One fixed price for a set of groups the diner fills. A fixed bundle gives each group exactly one allowed
     * product; a choose-your-own bundle gives a group several. The price covers the base price of the chosen
     * products only, so a selected modifier is still charged on top of it.
     *
     * @param bundlePriceCentavos what the whole bundle costs, whatever its items normally cost
     * @param groups the groups a diner must fill, in the order the merchant arranged them
     */
    public record BundleReward(long bundlePriceCentavos, List<BundleGroup> groups) implements Reward {

        public BundleReward {
            groups = List.copyOf(groups);
            if (bundlePriceCentavos < 0) {
                throw new IllegalArgumentException("A bundle price must not be negative");
            }
            if (groups.isEmpty() || groups.size() > MAX_BUNDLE_GROUPS) {
                throw new IllegalArgumentException("A bundle needs 1 to %d groups".formatted(MAX_BUNDLE_GROUPS));
            }
        }

        /** The group at one position, or null when the bundle has no such group. */
        public BundleGroup group(int position) {
            return groups.stream().filter(group -> group.position() == position).findFirst().orElse(null);
        }

        @Override
        public PromotionType type() {
            return PromotionType.BUNDLE;
        }
    }

    /**
     * One choice a bundle asks the diner to make, such as "1 Main" or "4 Drinks".
     *
     * @param position the group's place in the bundle, which is also how a selection names it
     * @param requiredQuantity how many units of this group the bundle includes; the diner must choose exactly that
     * @param targets the products and categories this group allows; a group with one product target is fixed
     */
    public record BundleGroup(int position, String name, int requiredQuantity, List<BundleGroupTarget> targets) {

        public BundleGroup {
            Objects.requireNonNull(name, "name");
            targets = List.copyOf(targets);
            if (position < 0) {
                throw new IllegalArgumentException("A bundle group position must not be negative");
            }
            if (requiredQuantity < 1 || requiredQuantity > MAX_LINE_QUANTITY) {
                throw new IllegalArgumentException("A bundle group quantity must be between 1 and 99");
            }
            if (targets.isEmpty()) {
                throw new IllegalArgumentException("A bundle group must allow at least one product or category");
            }
        }
    }

    /** One product or category a bundle group allows. */
    public record BundleGroupTarget(TargetType type, UUID targetId) {

        public BundleGroupTarget {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(targetId, "targetId");
            if (type == TargetType.TABLE) {
                throw new IllegalArgumentException("A bundle group allows products and categories only");
            }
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
