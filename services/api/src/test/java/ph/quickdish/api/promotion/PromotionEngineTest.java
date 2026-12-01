package ph.quickdish.api.promotion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ph.quickdish.api.catalog.TaxTreatment;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.ordering.PricedOrder.PricedLine;
import ph.quickdish.api.ordering.PricedOrder.PricedModifier;
import ph.quickdish.api.promotion.PromotionContext.Channel;
import ph.quickdish.api.promotion.PromotionDefinition.ActivationMode;
import ph.quickdish.api.promotion.PromotionDefinition.Compliance;
import ph.quickdish.api.promotion.PromotionDefinition.FixedAmountReward;
import ph.quickdish.api.promotion.PromotionDefinition.PercentageReward;
import ph.quickdish.api.promotion.PromotionDefinition.PermitRequirement;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionScope;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionType;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionWindow;
import ph.quickdish.api.promotion.PromotionDefinition.RecurringWindow;
import ph.quickdish.api.promotion.PromotionDefinition.StackingPolicy;
import ph.quickdish.api.promotion.PromotionDefinition.Target;
import ph.quickdish.api.promotion.PromotionDefinition.TargetPurpose;
import ph.quickdish.api.promotion.PromotionDefinition.TargetType;
import ph.quickdish.api.promotion.PromotionDefinition.UsageLimits;
import ph.quickdish.api.promotion.PromotionEvaluation.CodeOutcome;

class PromotionEngineTest {

    private static final TenantId TENANT = tenant("10000000-0000-0000-0000-000000000001");
    private static final TenantId OTHER_TENANT = tenant("10000000-0000-0000-0000-000000000002");
    private static final UUID TABLE = id("20000000-0000-0000-0000-000000000001");
    private static final UUID OTHER_TABLE = id("20000000-0000-0000-0000-000000000002");
    private static final UUID CATEGORY = id("30000000-0000-0000-0000-000000000001");
    private static final UUID PRODUCT = id("40000000-0000-0000-0000-000000000001");
    private static final UUID OTHER_PRODUCT = id("40000000-0000-0000-0000-000000000002");
    private static final Instant NOW = Instant.parse("2026-12-01T06:00:00Z");
    private static final UUID FIRST_PROMOTION = id("00000000-0000-0000-0000-000000000001");
    private static final UUID SECOND_PROMOTION = id("00000000-0000-0000-0000-000000000002");

    private final PromotionEngine engine = new PromotionEngine();

    @Test
    void percentageUsesHalfUpRoundingOnAggregateCentavos() {
        PromotionEvaluation result = engine.evaluate(context(NOW, null, line(PRODUCT, CATEGORY, 50_001, 1)),
                List.of(percentage(FIRST_PROMOTION, 2_000, null)));

        assertThat(result.grossCentavos()).isEqualTo(50_001);
        assertThat(result.merchantDiscountCentavos()).isEqualTo(10_000);
        assertThat(result.postPromotionSubtotalCentavos()).isEqualTo(40_001);
    }

    @Test
    void fixedDiscountCannotReduceEligibleComponentsBelowZero() {
        PromotionEvaluation result = engine.evaluate(context(NOW, null, line(PRODUCT, CATEGORY, 60_000, 1)),
                List.of(fixed(FIRST_PROMOTION, 100_000)));

        assertThat(result.merchantDiscountCentavos()).isEqualTo(60_000);
        assertThat(result.postPromotionSubtotalCentavos()).isZero();
    }

    @Test
    void minimumSpendUsesCatalogGrossBeforeCompatibleDiscounts() {
        PromotionDefinition first = fixed(FIRST_PROMOTION, 5_000, ActivationMode.AUTOMATIC, null,
                StackingPolicy.COMPATIBLE, 1, allItems(false), 0, always(), TENANT);
        PromotionDefinition second = percentage(SECOND_PROMOTION, 5_000, null, ActivationMode.AUTOMATIC, null,
                StackingPolicy.COMPATIBLE, 2, allItems(false), 10_000, always(), TENANT);

        PromotionEvaluation result = engine.evaluate(context(NOW, null, line(PRODUCT, CATEGORY, 10_000, 1)),
                List.of(second, first));

        assertThat(result.appliedPromotions()).extracting(PromotionEvaluation.AppliedPromotion::promotionId)
                .containsExactly(FIRST_PROMOTION, SECOND_PROMOTION);
        assertThat(result.merchantDiscountCentavos()).isEqualTo(7_500);
    }

    @Test
    void overallAndRecurringEndBoundariesAreExclusive() {
        PromotionWindow overall = new PromotionWindow(NOW.minusSeconds(60), NOW, List.of());
        PromotionWindow recurring = new PromotionWindow(NOW.minusSeconds(86_400), NOW.plusSeconds(86_400),
                List.of(new RecurringWindow(DayOfWeek.TUESDAY, LocalTime.of(13, 0), LocalTime.of(14, 0))));
        PricedLine line = line(PRODUCT, CATEGORY, 10_000, 1);

        assertThat(engine.evaluate(context(NOW, null, line),
                List.of(fixed(FIRST_PROMOTION, 1_000, ActivationMode.AUTOMATIC, null,
                        StackingPolicy.COMPATIBLE, 0, allItems(false), 0, overall, TENANT)))
                .merchantDiscountCentavos()).isZero();
        assertThat(engine.evaluate(context(NOW, null, line),
                List.of(fixed(FIRST_PROMOTION, 1_000, ActivationMode.AUTOMATIC, null,
                        StackingPolicy.COMPATIBLE, 0, allItems(false), 0, recurring, TENANT)))
                .merchantDiscountCentavos()).isZero();
    }

    @Test
    void excludedProductWinsOverIncludedCategory() {
        PromotionScope scope = new PromotionScope(List.of(
                new Target(TargetPurpose.INCLUDE, TargetType.CATEGORY, CATEGORY),
                new Target(TargetPurpose.EXCLUDE, TargetType.PRODUCT, PRODUCT)), false);
        PromotionDefinition offer = fixed(FIRST_PROMOTION, 20_000, ActivationMode.AUTOMATIC, null,
                StackingPolicy.COMPATIBLE, 0, scope, 0, always(), TENANT);

        PromotionEvaluation result = engine.evaluate(context(NOW, null,
                line(PRODUCT, CATEGORY, 10_000, 1), line(OTHER_PRODUCT, CATEGORY, 20_000, 1)), List.of(offer));

        assertThat(result.merchantDiscountCentavos()).isEqualTo(20_000);
        assertThat(result.componentAdjustments()).extracting(PromotionEvaluation.ComponentAdjustment::linePosition)
                .containsOnly(1);
    }

    @Test
    void addOnsRemainPayableWhenScopeExcludesThem() {
        PricedModifier modifier = new PricedModifier(id("50000000-0000-0000-0000-000000000001"), "Size",
                id("60000000-0000-0000-0000-000000000001"), "Large", 5_000);
        PricedLine line = line(PRODUCT, CATEGORY, 10_000, 1, List.of(modifier));

        PromotionEvaluation result = engine.evaluate(context(NOW, null, line),
                List.of(percentage(FIRST_PROMOTION, 5_000, null)));

        assertThat(result.grossCentavos()).isEqualTo(15_000);
        assertThat(result.merchantDiscountCentavos()).isEqualTo(5_000);
        assertThat(result.postPromotionSubtotalCentavos()).isEqualTo(10_000);
        assertThat(result.componentAdjustments()).extracting(PromotionEvaluation.ComponentAdjustment::componentType)
                .containsOnly(PromotionEvaluation.ComponentType.BASE);
    }

    @Test
    void exclusiveCandidatesChooseTheLowestPayableResult() {
        PromotionDefinition percentage = percentage(FIRST_PROMOTION, 1_000, null, ActivationMode.AUTOMATIC, null,
                StackingPolicy.EXCLUSIVE, 0, allItems(false), 0, always(), TENANT);
        PromotionDefinition fixed = fixed(SECOND_PROMOTION, 3_000, ActivationMode.AUTOMATIC, null,
                StackingPolicy.EXCLUSIVE, 0, allItems(false), 0, always(), TENANT);

        PromotionEvaluation result = engine.evaluate(context(NOW, null, line(PRODUCT, CATEGORY, 10_000, 1)),
                List.of(percentage, fixed));

        assertThat(result.merchantDiscountCentavos()).isEqualTo(3_000);
        assertThat(result.appliedPromotions()).extracting(PromotionEvaluation.AppliedPromotion::promotionId)
                .containsExactly(SECOND_PROMOTION);
    }

    @Test
    void compatiblePromotionsApplyByPriorityThenUuidOnRemainingComponents() {
        PromotionDefinition lowerUuid = percentage(FIRST_PROMOTION, 5_000, null, ActivationMode.AUTOMATIC, null,
                StackingPolicy.COMPATIBLE, 10, allItems(false), 0, always(), TENANT);
        PromotionDefinition higherUuid = fixed(SECOND_PROMOTION, 4_000, ActivationMode.AUTOMATIC, null,
                StackingPolicy.COMPATIBLE, 10, allItems(false), 0, always(), TENANT);

        PromotionEvaluation result = engine.evaluate(context(NOW, null, line(PRODUCT, CATEGORY, 10_000, 1)),
                List.of(higherUuid, lowerUuid));

        assertThat(result.appliedPromotions()).extracting(PromotionEvaluation.AppliedPromotion::promotionId)
                .containsExactly(FIRST_PROMOTION, SECOND_PROMOTION);
        assertThat(result.appliedPromotions()).extracting(PromotionEvaluation.AppliedPromotion::discountCentavos)
                .containsExactly(5_000L, 4_000L);
        assertThat(result.postPromotionSubtotalCentavos()).isEqualTo(1_000);
    }

    @Test
    void enteredCodeNeverProducesAHigherPayableTotalThanAutomaticPricing() {
        PromotionDefinition automatic = fixed(FIRST_PROMOTION, 4_000, ActivationMode.AUTOMATIC, null,
                StackingPolicy.EXCLUSIVE, 0, allItems(false), 0, always(), TENANT);
        PromotionDefinition code = fixed(SECOND_PROMOTION, 1_000, ActivationMode.PROMO_CODE, "SAVE10",
                StackingPolicy.EXCLUSIVE, 0, allItems(false), 0, always(), TENANT);

        PromotionEvaluation result = engine.evaluate(context(NOW, "SAVE10", line(PRODUCT, CATEGORY, 10_000, 1)),
                List.of(code, automatic));

        assertThat(result.postPromotionSubtotalCentavos()).isEqualTo(6_000);
        assertThat(result.appliedPromotions()).extracting(PromotionEvaluation.AppliedPromotion::promotionId)
                .containsExactly(FIRST_PROMOTION);
        assertThat(result.codeOutcome()).isEqualTo(CodeOutcome.BETTER_AUTOMATIC_DEAL);
    }

    @Test
    void largestRemainderAllocationReconcilesExactlyWithStableLineTieBreaks() {
        PromotionEvaluation result = engine.evaluate(context(NOW, null,
                line(PRODUCT, CATEGORY, 1, 1),
                line(OTHER_PRODUCT, CATEGORY, 1, 1),
                line(id("40000000-0000-0000-0000-000000000003"), CATEGORY, 1, 1)),
                List.of(fixed(FIRST_PROMOTION, 2)));

        assertThat(result.componentAdjustments()).extracting(PromotionEvaluation.ComponentAdjustment::discountCentavos)
                .containsExactly(1L, 1L);
        assertThat(result.componentAdjustments()).extracting(PromotionEvaluation.ComponentAdjustment::linePosition)
                .containsExactly(0, 1);
        assertThat(result.componentAdjustments().stream()
                .mapToLong(PromotionEvaluation.ComponentAdjustment::discountCentavos).sum())
                .isEqualTo(result.merchantDiscountCentavos());
    }

    @Test
    void largestRemainderAllocatesToLinesBeforeComponents() {
        PricedModifier modifier = new PricedModifier(id("50000000-0000-0000-0000-000000000001"), "Add-on",
                id("60000000-0000-0000-0000-000000000001"), "Extra", 1);
        PromotionEvaluation result = engine.evaluate(context(NOW, null,
                line(PRODUCT, CATEGORY, 1, 1, List.of(modifier)),
                line(OTHER_PRODUCT, CATEGORY, 1, 1)),
                List.of(fixed(FIRST_PROMOTION, 2, ActivationMode.AUTOMATIC, null,
                        StackingPolicy.COMPATIBLE, 0, allItems(true), 0, always(), TENANT)));

        assertThat(result.componentAdjustments()).extracting(PromotionEvaluation.ComponentAdjustment::linePosition)
                .containsExactly(0, 1);
        assertThat(result.componentAdjustments()).extracting(PromotionEvaluation.ComponentAdjustment::discountCentavos)
                .containsExactly(1L, 1L);
    }

    @Test
    void emptyCandidatesReturnCatalogGrossUnchanged() {
        PromotionEvaluation result = engine.evaluate(context(NOW, null, line(PRODUCT, CATEGORY, 12_345, 1)),
                List.of());

        assertThat(result.grossCentavos()).isEqualTo(12_345);
        assertThat(result.merchantDiscountCentavos()).isZero();
        assertThat(result.postPromotionSubtotalCentavos()).isEqualTo(12_345);
        assertThat(result.appliedPromotions()).isEmpty();
        assertThat(result.componentAdjustments()).isEmpty();
        assertThat(result.rewardLines()).isEmpty();
        assertThat(result.codeOutcome()).isEqualTo(CodeOutcome.NOT_ENTERED);
    }

    @Test
    void unknownOrIneligibleEnteredCodeHasOneUnavailableOutcome() {
        PromotionDefinition otherCode = fixed(FIRST_PROMOTION, 1_000, ActivationMode.PROMO_CODE, "OTHER",
                StackingPolicy.EXCLUSIVE, 0, allItems(false), 0, always(), TENANT);

        PromotionEvaluation result = engine.evaluate(context(NOW, "MISSING", line(PRODUCT, CATEGORY, 10_000, 1)),
                List.of(otherCode));

        assertThat(result.merchantDiscountCentavos()).isZero();
        assertThat(result.codeOutcome()).isEqualTo(CodeOutcome.UNAVAILABLE);
    }

    @Test
    void percentageRewardHonorsMaximumDiscount() {
        PromotionEvaluation result = engine.evaluate(context(NOW, null, line(PRODUCT, CATEGORY, 20_000, 1)),
                List.of(percentage(FIRST_PROMOTION, 5_000, 3_000L)));

        assertThat(result.merchantDiscountCentavos()).isEqualTo(3_000);
    }

    @Test
    void tableIncludesAndExcludesControlEligibility() {
        PromotionScope included = new PromotionScope(List.of(
                new Target(TargetPurpose.INCLUDE, TargetType.TABLE, TABLE)), false);
        PromotionScope excluded = new PromotionScope(List.of(
                new Target(TargetPurpose.EXCLUDE, TargetType.TABLE, TABLE)), false);
        PromotionScope anotherTable = new PromotionScope(List.of(
                new Target(TargetPurpose.INCLUDE, TargetType.TABLE, OTHER_TABLE)), false);
        PricedLine line = line(PRODUCT, CATEGORY, 10_000, 1);

        assertThat(evaluate(fixed(FIRST_PROMOTION, 1_000, ActivationMode.AUTOMATIC, null,
                StackingPolicy.COMPATIBLE, 0, included, 0, always(), TENANT), line)).isEqualTo(1_000);
        assertThat(evaluate(fixed(FIRST_PROMOTION, 1_000, ActivationMode.AUTOMATIC, null,
                StackingPolicy.COMPATIBLE, 0, excluded, 0, always(), TENANT), line)).isZero();
        assertThat(evaluate(fixed(FIRST_PROMOTION, 1_000, ActivationMode.AUTOMATIC, null,
                StackingPolicy.COMPATIBLE, 0, anotherTable, 0, always(), TENANT), line)).isZero();
    }

    @Test
    void recurringWindowsUseManilaDayAndExclusiveEnd() {
        Instant mondayMidnightManila = Instant.parse("2026-11-29T16:00:00Z");
        PromotionWindow window = new PromotionWindow(mondayMidnightManila.minusSeconds(60),
                mondayMidnightManila.plusSeconds(7_200),
                List.of(new RecurringWindow(DayOfWeek.MONDAY, LocalTime.MIDNIGHT, LocalTime.of(1, 0))));
        PromotionDefinition offer = fixed(FIRST_PROMOTION, 1_000, ActivationMode.AUTOMATIC, null,
                StackingPolicy.COMPATIBLE, 0, allItems(false), 0, window, TENANT);
        PricedLine line = line(PRODUCT, CATEGORY, 10_000, 1);

        assertThat(engine.evaluate(context(mondayMidnightManila, null, line), List.of(offer))
                .merchantDiscountCentavos()).isEqualTo(1_000);
        assertThat(engine.evaluate(context(mondayMidnightManila.plusSeconds(3_600), null, line), List.of(offer))
                .merchantDiscountCentavos()).isZero();
    }

    @Test
    void componentArithmeticOverflowIsRejectedInsteadOfWrapping() {
        PricedLine impossible = new PricedLine(PRODUCT, CATEGORY, "Huge", Long.MAX_VALUE,
                TaxTreatment.VATABLE, true, 2, "", List.of(), Long.MAX_VALUE);

        assertThatThrownBy(() -> context(NOW, null, impossible))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("overflow");
    }

    @Test
    void candidateFromAnotherTenantIsRejected() {
        PromotionDefinition foreign = fixed(FIRST_PROMOTION, 1_000, ActivationMode.AUTOMATIC, null,
                StackingPolicy.COMPATIBLE, 0, allItems(false), 0, always(), OTHER_TENANT);

        assertThatThrownBy(() -> engine.evaluate(context(NOW, null, line(PRODUCT, CATEGORY, 10_000, 1)),
                List.of(foreign)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tenant");
    }

    private long evaluate(PromotionDefinition promotion, PricedLine line) {
        return engine.evaluate(context(NOW, null, line), List.of(promotion)).merchantDiscountCentavos();
    }

    private static PromotionContext context(Instant now, String code, PricedLine... lines) {
        return new PromotionContext(TENANT, now, Channel.DINE_IN_QR, TABLE, List.of(lines), code);
    }

    private static PricedLine line(UUID product, UUID category, long basePrice, int quantity) {
        return line(product, category, basePrice, quantity, List.of());
    }

    private static PricedLine line(UUID product, UUID category, long basePrice, int quantity,
            List<PricedModifier> modifiers) {
        long modifierTotal = modifiers.stream().mapToLong(PricedModifier::priceDeltaCentavos).sum();
        return new PricedLine(product, category, "Product", basePrice, TaxTreatment.VATABLE, true, quantity, "",
                modifiers, Math.multiplyExact(basePrice + modifierTotal, quantity));
    }

    private static PromotionDefinition percentage(UUID promotionId, int basisPoints, Long maximumDiscount) {
        return percentage(promotionId, basisPoints, maximumDiscount, ActivationMode.AUTOMATIC, null,
                StackingPolicy.COMPATIBLE, 0, allItems(false), 0, always(), TENANT);
    }

    private static PromotionDefinition percentage(UUID promotionId, int basisPoints, Long maximumDiscount,
            ActivationMode activation, String code, StackingPolicy stacking, int priority, PromotionScope scope,
            long minimumSpend, PromotionWindow window, TenantId tenant) {
        return definition(tenant, promotionId, PromotionType.PERCENTAGE, activation, code, stacking, priority,
                scope, minimumSpend, new PercentageReward(basisPoints, maximumDiscount), window);
    }

    private static PromotionDefinition fixed(UUID promotionId, long amount) {
        return fixed(promotionId, amount, ActivationMode.AUTOMATIC, null, StackingPolicy.COMPATIBLE, 0,
                allItems(false), 0, always(), TENANT);
    }

    private static PromotionDefinition fixed(UUID promotionId, long amount, ActivationMode activation, String code,
            StackingPolicy stacking, int priority, PromotionScope scope, long minimumSpend, PromotionWindow window,
            TenantId tenant) {
        return definition(tenant, promotionId, PromotionType.FIXED_AMOUNT, activation, code, stacking, priority,
                scope, minimumSpend, new FixedAmountReward(amount), window);
    }

    private static PromotionDefinition definition(TenantId tenant, UUID promotionId, PromotionType type,
            ActivationMode activation, String code, StackingPolicy stacking, int priority, PromotionScope scope,
            long minimumSpend, PromotionDefinition.Reward reward, PromotionWindow window) {
        return new PromotionDefinition(tenant, promotionId, 1, "Offer", type, activation, code, stacking, priority,
                window, scope, minimumSpend, reward, new UsageLimits(null, null),
                new Compliance(PermitRequirement.NOT_SURE, null, null, (LocalDate) null, null));
    }

    private static PromotionScope allItems(boolean includeAddOns) {
        return new PromotionScope(List.of(), includeAddOns);
    }

    private static PromotionWindow always() {
        return new PromotionWindow(NOW.minusSeconds(86_400), NOW.plusSeconds(86_400), List.of());
    }

    private static TenantId tenant(String value) {
        return new TenantId(id(value));
    }

    private static UUID id(String value) {
        return UUID.fromString(value);
    }
}
