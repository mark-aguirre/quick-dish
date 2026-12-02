package ph.quickdish.api.promotion;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ph.quickdish.api.catalog.OrderableProduct;
import ph.quickdish.api.catalog.OrderableProduct.OrderableGroup;
import ph.quickdish.api.catalog.OrderableProduct.OrderableOption;
import ph.quickdish.api.catalog.TaxTreatment;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.ordering.PricedOrder.PricedLine;
import ph.quickdish.api.ordering.PricedOrder.PricedModifier;
import ph.quickdish.api.promotion.PromotionContext.Channel;
import ph.quickdish.api.promotion.PromotionDefinition.ActivationMode;
import ph.quickdish.api.promotion.PromotionDefinition.BuyXGetYReward;
import ph.quickdish.api.promotion.PromotionDefinition.Compliance;
import ph.quickdish.api.promotion.PromotionDefinition.FixedAmountReward;
import ph.quickdish.api.promotion.PromotionDefinition.FreeItemReward;
import ph.quickdish.api.promotion.PromotionDefinition.PercentageReward;
import ph.quickdish.api.promotion.PromotionDefinition.PermitRequirement;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionScope;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionType;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionWindow;
import ph.quickdish.api.promotion.PromotionDefinition.QualifierScope;
import ph.quickdish.api.promotion.PromotionDefinition.Reward;
import ph.quickdish.api.promotion.PromotionDefinition.StackingPolicy;
import ph.quickdish.api.promotion.PromotionDefinition.Target;
import ph.quickdish.api.promotion.PromotionDefinition.TargetPurpose;
import ph.quickdish.api.promotion.PromotionDefinition.TargetType;
import ph.quickdish.api.promotion.PromotionDefinition.UsageLimits;
import ph.quickdish.api.promotion.PromotionEvaluation.CodeOutcome;
import ph.quickdish.api.promotion.PromotionEvaluation.RewardLine;

/**
 * Buy X Get Y and free-item rewards in the pure engine: which units qualify, which unit is given away, what a
 * selected modifier still costs, when a product is added to the order instead, and what a reward line may never do.
 */
class ItemRewardPromotionTest {

    private static final TenantId TENANT = new TenantId(id("10000000-0000-0000-0000-000000000001"));
    private static final UUID TABLE = id("20000000-0000-0000-0000-000000000001");
    private static final UUID PIZZA_CATEGORY = id("30000000-0000-0000-0000-000000000001");
    private static final UUID DRINK_CATEGORY = id("30000000-0000-0000-0000-000000000002");
    private static final UUID BURGER = id("40000000-0000-0000-0000-000000000001");
    private static final UUID PIZZA = id("40000000-0000-0000-0000-000000000002");
    private static final UUID CHEAP_PIZZA = id("40000000-0000-0000-0000-000000000003");
    private static final UUID ICED_TEA = id("40000000-0000-0000-0000-000000000004");
    private static final UUID SIZED_DRINK = id("40000000-0000-0000-0000-000000000005");
    private static final UUID FIRST = id("00000000-0000-0000-0000-000000000001");
    private static final UUID SECOND = id("00000000-0000-0000-0000-000000000002");
    private static final Instant NOW = Instant.parse("2026-12-01T06:00:00Z");

    private final PromotionEngine engine = new PromotionEngine();

    @Test
    void buyOneGetOneGivesTheSecondUnitOfTheSameProductAway() {
        PromotionEvaluation result = engine.evaluate(context(line(BURGER, PIZZA_CATEGORY, 19_900, 2)),
                List.of(buyXGetY(FIRST, 1, 1, BURGER, QualifierScope.REWARD_PRODUCT, 10_000, scopeOf())));

        assertThat(result.grossCentavos()).isEqualTo(39_800);
        assertThat(result.merchantDiscountCentavos()).isEqualTo(19_900);
        assertThat(result.postPromotionSubtotalCentavos()).isEqualTo(19_900);
        assertThat(result.rewardLines()).isEmpty();
        assertThat(result.componentAdjustments()).extracting(PromotionEvaluation.ComponentAdjustment::linePosition)
                .containsExactly(0);
    }

    @Test
    void buyTwoGetOneNeedsAWholeGroupAndRepeatsForEveryCompleteGroup() {
        PromotionDefinition offer = buyXGetY(FIRST, 2, 1, BURGER, QualifierScope.REWARD_PRODUCT, 10_000, scopeOf());

        assertThat(discount(offer, line(BURGER, PIZZA_CATEGORY, 8_000, 2))).as("two units is not a group").isZero();
        assertThat(discount(offer, line(BURGER, PIZZA_CATEGORY, 8_000, 3))).isEqualTo(8_000);
        assertThat(discount(offer, line(BURGER, PIZZA_CATEGORY, 8_000, 5))).as("five units is still one group")
                .isEqualTo(8_000);
        assertThat(discount(offer, line(BURGER, PIZZA_CATEGORY, 8_000, 6))).isEqualTo(16_000);
    }

    @Test
    void buyOneGetTheSecondAtHalfPriceUsesTheRewardBasisPoints() {
        assertThat(discount(buyXGetY(FIRST, 1, 1, BURGER, QualifierScope.REWARD_PRODUCT, 5_000, scopeOf()),
                line(BURGER, PIZZA_CATEGORY, 10_000, 2))).isEqualTo(5_000);
    }

    @Test
    void theCheapestQualifyingUnitIsTheOneGivenAway() {
        PromotionDefinition pizzaTuesday = buyXGetY(FIRST, 1, 1, null, QualifierScope.SCOPE_TARGETS, 10_000,
                scopeOf(new Target(TargetPurpose.INCLUDE, TargetType.CATEGORY, PIZZA_CATEGORY)));

        PromotionEvaluation result = engine.evaluate(context(line(PIZZA, PIZZA_CATEGORY, 49_900, 1),
                line(CHEAP_PIZZA, PIZZA_CATEGORY, 29_900, 1)), List.of(pizzaTuesday));

        assertThat(result.merchantDiscountCentavos()).isEqualTo(29_900);
        assertThat(result.componentAdjustments()).extracting(PromotionEvaluation.ComponentAdjustment::linePosition)
                .containsExactly(1);
    }

    @Test
    void aSelectedModifierOnARewardedUnitStaysPayable() {
        PricedModifier extra = new PricedModifier(id("50000000-0000-0000-0000-000000000001"), "Extras",
                id("60000000-0000-0000-0000-000000000001"), "Cheese", 2_500);

        PromotionEvaluation result = engine.evaluate(
                context(line(BURGER, PIZZA_CATEGORY, 10_000, 2, List.of(extra))),
                List.of(buyXGetY(FIRST, 1, 1, BURGER, QualifierScope.REWARD_PRODUCT, 10_000, scopeOf())));

        assertThat(result.grossCentavos()).isEqualTo(25_000);
        assertThat(result.merchantDiscountCentavos()).as("only the base unit price is given away")
                .isEqualTo(10_000);
        assertThat(result.postPromotionSubtotalCentavos()).isEqualTo(15_000);
        assertThat(result.componentAdjustments())
                .extracting(PromotionEvaluation.ComponentAdjustment::componentType)
                .containsOnly(PromotionEvaluation.ComponentType.BASE);
    }

    @Test
    void aDistinctRewardProductIsAddedAsItsOwnLineAtCatalogGross() {
        PromotionDefinition offer = buyXGetY(SECOND, 2, 1, ICED_TEA, QualifierScope.SCOPE_TARGETS, 10_000,
                scopeOf(new Target(TargetPurpose.INCLUDE, TargetType.CATEGORY, PIZZA_CATEGORY)));

        PromotionEvaluation result = engine.evaluate(context(null, rewardProducts(),
                line(PIZZA, PIZZA_CATEGORY, 20_000, 2)), List.of(offer));

        assertThat(result.grossCentavos()).isEqualTo(40_000 + 5_000);
        assertThat(result.merchantDiscountCentavos()).isEqualTo(5_000);
        assertThat(result.postPromotionSubtotalCentavos()).isEqualTo(40_000);
        assertThat(result.rewardLines()).singleElement().satisfies(reward -> {
            assertThat(reward.linePosition()).as("after every line the diner chose").isEqualTo(1);
            assertThat(reward.productId()).isEqualTo(ICED_TEA);
            assertThat(reward.quantity()).isOne();
            assertThat(reward.unitPriceCentavos()).isEqualTo(5_000);
            assertThat(reward.discountCentavos()).isEqualTo(5_000);
            assertThat(reward.sourcePromotionId()).isEqualTo(SECOND);
            assertThat(reward.promotionName()).isEqualTo("Offer");
        });
        assertThat(result.componentAdjustments()).extracting(PromotionEvaluation.ComponentAdjustment::linePosition)
                .containsExactly(1);
    }

    @Test
    void aPartlyDiscountedRewardProductIsNeverAddedAndNeverRaisesTheAmountDue() {
        PromotionDefinition offer = buyXGetY(SECOND, 2, 1, ICED_TEA, QualifierScope.SCOPE_TARGETS, 5_000,
                scopeOf(new Target(TargetPurpose.INCLUDE, TargetType.CATEGORY, PIZZA_CATEGORY)));

        PromotionEvaluation result = engine.evaluate(context(null, rewardProducts(),
                line(PIZZA, PIZZA_CATEGORY, 20_000, 2)), List.of(offer));

        assertThat(result.grossCentavos()).as("the diner's own two pizzas and nothing else").isEqualTo(40_000);
        assertThat(result.postPromotionSubtotalCentavos()).as("never more than the no-promotion price")
                .isEqualTo(40_000);
        assertThat(result.merchantDiscountCentavos()).isZero();
        assertThat(result.rewardLines()).isEmpty();
        assertThat(result.appliedPromotions()).isEmpty();
    }

    @Test
    void aFreeItemIsGivenOnceTheOrderMeetsTheCampaignsOwnConditions() {
        PromotionDefinition offer = definition(FIRST, PromotionType.FREE_ITEM, new FreeItemReward(ICED_TEA, 1),
                ActivationMode.AUTOMATIC, null, StackingPolicy.COMPATIBLE, 0, scopeOf(), 50_000, always());

        assertThat(engine.evaluate(context(null, rewardProducts(), line(PIZZA, PIZZA_CATEGORY, 49_999, 1)),
                List.of(offer)).merchantDiscountCentavos()).as("below the minimum spend").isZero();

        PromotionEvaluation result = engine.evaluate(
                context(null, rewardProducts(), line(PIZZA, PIZZA_CATEGORY, 50_000, 1)), List.of(offer));
        assertThat(result.merchantDiscountCentavos()).isEqualTo(5_000);
        assertThat(result.postPromotionSubtotalCentavos()).isEqualTo(50_000);
        assertThat(result.rewardLines()).extracting(RewardLine::productId).containsExactly(ICED_TEA);
    }

    @Test
    void aRepeatedRewardNeverExceedsTheLineQuantityCeiling() {
        PromotionDefinition offer = buyXGetY(FIRST, 1, 99, ICED_TEA, QualifierScope.SCOPE_TARGETS, 10_000,
                scopeOf(new Target(TargetPurpose.INCLUDE, TargetType.CATEGORY, PIZZA_CATEGORY)));

        PromotionEvaluation result = engine.evaluate(context(null, rewardProducts(),
                line(PIZZA, PIZZA_CATEGORY, 20_000, 2)), List.of(offer));

        assertThat(result.rewardLines()).singleElement()
                .extracting(RewardLine::quantity).isEqualTo(PromotionDefinition.MAX_LINE_QUANTITY);
        assertThat(result.merchantDiscountCentavos()).isEqualTo(99 * 5_000L);
    }

    @Test
    void aRewardProductTheRestaurantNoLongerOffersGivesNothing() {
        PromotionDefinition offer = definition(FIRST, PromotionType.FREE_ITEM, new FreeItemReward(ICED_TEA, 1),
                ActivationMode.AUTOMATIC, null, StackingPolicy.COMPATIBLE, 0, scopeOf(), 0, always());

        PromotionEvaluation result = engine.evaluate(context(null, Map.of(), line(PIZZA, PIZZA_CATEGORY, 50_000, 1)),
                List.of(offer));

        assertThat(result.merchantDiscountCentavos()).isZero();
        assertThat(result.rewardLines()).isEmpty();
        assertThat(result.appliedPromotions()).isEmpty();
    }

    @Test
    void aRewardProductWithARequiredChoiceIsNeverAddedForTheDiner() {
        PromotionDefinition offer = definition(FIRST, PromotionType.FREE_ITEM, new FreeItemReward(SIZED_DRINK, 1),
                ActivationMode.AUTOMATIC, null, StackingPolicy.COMPATIBLE, 0, scopeOf(), 0, always());

        PromotionEvaluation result = engine.evaluate(context(null, rewardProducts(),
                line(PIZZA, PIZZA_CATEGORY, 50_000, 1)), List.of(offer));

        assertThat(result.merchantDiscountCentavos()).isZero();
        assertThat(result.rewardLines()).isEmpty();
    }

    @Test
    void aGeneratedRewardLineIsNeverDiscountedAgainByAnotherCampaign() {
        PromotionDefinition percentage = definition(FIRST, PromotionType.PERCENTAGE,
                new PercentageReward(1_000, null), ActivationMode.AUTOMATIC, null, StackingPolicy.COMPATIBLE, 1,
                scopeOf(), 0, always());
        PromotionDefinition freeItem = definition(SECOND, PromotionType.FREE_ITEM, new FreeItemReward(ICED_TEA, 1),
                ActivationMode.AUTOMATIC, null, StackingPolicy.COMPATIBLE, 2, scopeOf(), 0, always());

        PromotionEvaluation result = engine.evaluate(context(null, rewardProducts(),
                line(PIZZA, PIZZA_CATEGORY, 60_000, 1)), List.of(freeItem, percentage));

        assertThat(result.grossCentavos()).isEqualTo(65_000);
        assertThat(result.merchantDiscountCentavos()).isEqualTo(6_000 + 5_000);
        assertThat(result.appliedPromotions())
                .extracting(PromotionEvaluation.AppliedPromotion::promotionId).containsExactly(FIRST, SECOND);
        assertThat(result.componentAdjustments().stream()
                .filter(adjustment -> adjustment.linePosition() == 1)
                .mapToLong(PromotionEvaluation.ComponentAdjustment::discountCentavos).sum())
                .as("the reward line carries only the reward that created it").isEqualTo(5_000);
    }

    @Test
    void anEnteredCodeThatOnlyAddsAFreeItemIsStillApplied() {
        PromotionDefinition code = definition(FIRST, PromotionType.FREE_ITEM, new FreeItemReward(ICED_TEA, 1),
                ActivationMode.PROMO_CODE, "SALAMAT", StackingPolicy.EXCLUSIVE, 0, scopeOf(), 0, always());

        PromotionEvaluation result = engine.evaluate(context("salamat ", rewardProducts(),
                line(PIZZA, PIZZA_CATEGORY, 60_000, 1)), List.of(code));

        assertThat(result.codeOutcome()).isEqualTo(CodeOutcome.APPLIED);
        assertThat(result.postPromotionSubtotalCentavos()).as("the diner pays no more for entering it")
                .isEqualTo(60_000);
        assertThat(result.rewardLines()).extracting(RewardLine::productId).containsExactly(ICED_TEA);
    }

    @Test
    void anEnteredCodeNeverCostsTheDinerMoreThanTodaysAutomaticDeal() {
        PromotionDefinition automatic = definition(FIRST, PromotionType.FIXED_AMOUNT,
                new FixedAmountReward(10_000), ActivationMode.AUTOMATIC, null, StackingPolicy.EXCLUSIVE, 0,
                scopeOf(), 0, always());
        PromotionDefinition code = definition(SECOND, PromotionType.FREE_ITEM, new FreeItemReward(ICED_TEA, 1),
                ActivationMode.PROMO_CODE, "SALAMAT", StackingPolicy.EXCLUSIVE, 0, scopeOf(), 0, always());

        PromotionEvaluation result = engine.evaluate(context("SALAMAT", rewardProducts(),
                line(PIZZA, PIZZA_CATEGORY, 60_000, 1)), List.of(code, automatic));

        assertThat(result.codeOutcome()).isEqualTo(CodeOutcome.BETTER_AUTOMATIC_DEAL);
        assertThat(result.postPromotionSubtotalCentavos()).isEqualTo(50_000);
        assertThat(result.rewardLines()).isEmpty();
    }

    @Test
    void aRewardOutsideTheCampaignsOwnItemTargetsIsNotEarned() {
        PromotionDefinition drinksOnly = buyXGetY(FIRST, 1, 1, BURGER, QualifierScope.REWARD_PRODUCT, 10_000,
                scopeOf(new Target(TargetPurpose.INCLUDE, TargetType.CATEGORY, DRINK_CATEGORY)));

        assertThat(discount(drinksOnly, line(BURGER, PIZZA_CATEGORY, 19_900, 2))).isZero();
    }

    private long discount(PromotionDefinition definition, PricedLine... lines) {
        return engine.evaluate(context(null, rewardProducts(), lines), List.of(definition))
                .merchantDiscountCentavos();
    }

    private static Map<UUID, OrderableProduct> rewardProducts() {
        return Map.of(
                ICED_TEA, new OrderableProduct(ICED_TEA, DRINK_CATEGORY, "Iced Tea", 5_000,
                        TaxTreatment.VATABLE, true, List.of()),
                SIZED_DRINK, new OrderableProduct(SIZED_DRINK, DRINK_CATEGORY, "Milk Tea", 7_000,
                        TaxTreatment.VATABLE, true, List.of(new OrderableGroup(
                                id("70000000-0000-0000-0000-000000000001"), "Size", 1, 1,
                                List.of(new OrderableOption(id("80000000-0000-0000-0000-000000000001"),
                                        "Large", 0))))));
    }

    private static PromotionContext context(PricedLine... lines) {
        return context(null, rewardProducts(), lines);
    }

    private static PromotionContext context(String code, Map<UUID, OrderableProduct> rewardProducts,
            PricedLine... lines) {
        return new PromotionContext(TENANT, NOW, Channel.DINE_IN_QR, TABLE, List.of(lines), code, rewardProducts);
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

    private static PromotionDefinition buyXGetY(UUID promotionId, int buy, int get, UUID rewardProductId,
            QualifierScope qualifierScope, int rewardBasisPoints, PromotionScope scope) {
        return definition(promotionId, PromotionType.BUY_X_GET_Y,
                new BuyXGetYReward(buy, qualifierScope, get, rewardProductId, rewardBasisPoints),
                ActivationMode.AUTOMATIC, null, StackingPolicy.COMPATIBLE, 0, scope, 0, always());
    }

    private static PromotionDefinition definition(UUID promotionId, PromotionType type, Reward reward,
            ActivationMode activation, String code, StackingPolicy stacking, int priority, PromotionScope scope,
            long minimumSpend, PromotionWindow window) {
        return new PromotionDefinition(TENANT, promotionId, 1, "Offer", type, activation, code, stacking, priority,
                window, scope, minimumSpend, reward, new UsageLimits(null, null),
                new Compliance(PermitRequirement.NOT_SURE, null, null, (LocalDate) null, null));
    }

    private static PromotionScope scopeOf(Target... targets) {
        return new PromotionScope(List.of(targets), false);
    }

    private static PromotionWindow always() {
        return new PromotionWindow(NOW.minusSeconds(86_400), NOW.plusSeconds(86_400), List.of());
    }

    private static UUID id(String value) {
        return UUID.fromString(value);
    }
}
