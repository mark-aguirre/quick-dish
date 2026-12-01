package ph.quickdish.api.promotion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ph.quickdish.api.catalog.TaxTreatment;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.ordering.PricedOrder.PricedLine;
import ph.quickdish.api.ordering.PricedOrder.PricedModifier;
import ph.quickdish.api.promotion.PromotionContext.BundleInstance;
import ph.quickdish.api.promotion.PromotionContext.Channel;
import ph.quickdish.api.promotion.PromotionDefinition.ActivationMode;
import ph.quickdish.api.promotion.PromotionDefinition.BundleGroup;
import ph.quickdish.api.promotion.PromotionDefinition.BundleGroupTarget;
import ph.quickdish.api.promotion.PromotionDefinition.BundleReward;
import ph.quickdish.api.promotion.PromotionDefinition.Compliance;
import ph.quickdish.api.promotion.PromotionDefinition.PercentageReward;
import ph.quickdish.api.promotion.PromotionDefinition.PermitRequirement;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionScope;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionType;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionWindow;
import ph.quickdish.api.promotion.PromotionDefinition.Reward;
import ph.quickdish.api.promotion.PromotionDefinition.StackingPolicy;
import ph.quickdish.api.promotion.PromotionDefinition.TargetType;
import ph.quickdish.api.promotion.PromotionDefinition.UsageLimits;
import ph.quickdish.api.promotion.PromotionEvaluation.ComponentAdjustment;

/**
 * Fixed and choose-your-own bundles in the pure engine: one published price for the chosen base products, selected
 * modifiers still payable on top of it, the saving allocated across the bundle's own lines only, and the rules that
 * keep another campaign out of what the bundle already priced.
 */
class BundlePromotionTest {

    private static final TenantId TENANT = new TenantId(id("10000000-0000-0000-0000-000000000001"));
    private static final UUID TABLE = id("20000000-0000-0000-0000-000000000001");
    private static final UUID MAINS = id("30000000-0000-0000-0000-000000000001");
    private static final UUID DRINKS = id("30000000-0000-0000-0000-000000000002");
    private static final UUID PIZZA = id("40000000-0000-0000-0000-000000000001");
    private static final UUID PASTA = id("40000000-0000-0000-0000-000000000002");
    private static final UUID SODA = id("40000000-0000-0000-0000-000000000003");
    private static final UUID FRIES = id("40000000-0000-0000-0000-000000000004");
    private static final UUID BUNDLE = id("00000000-0000-0000-0000-000000000001");
    private static final UUID OTHER = id("00000000-0000-0000-0000-000000000002");
    private static final Instant NOW = Instant.parse("2026-12-01T06:00:00Z");

    private final PromotionEngine engine = new PromotionEngine();

    @Test
    void aFilledBundleCostsItsPublishedPriceAndTheSavingIsAllocatedAcrossItsLines() {
        PromotionEvaluation result = engine.evaluate(
                context(List.of(instance(99_900, 0, 1)), line(PIZZA, MAINS, 80_000, 1),
                        line(SODA, DRINKS, 40_000, 1)),
                List.of(bundle(99_900)));

        assertThat(result.grossCentavos()).isEqualTo(120_000);
        assertThat(result.merchantDiscountCentavos()).isEqualTo(20_100);
        assertThat(result.postPromotionSubtotalCentavos()).isEqualTo(99_900);
        assertThat(result.componentAdjustments()).extracting(ComponentAdjustment::linePosition,
                ComponentAdjustment::discountCentavos).containsExactly(
                        org.assertj.core.groups.Tuple.tuple(0, 13_400L),
                        org.assertj.core.groups.Tuple.tuple(1, 6_700L));
        assertThat(result.componentAdjustments().stream().mapToLong(ComponentAdjustment::discountCentavos).sum())
                .isEqualTo(result.merchantDiscountCentavos());
    }

    @Test
    void aModifierChosenInsideABundleIsChargedOnTopOfTheBundlePrice() {
        PricedModifier extraCheese = new PricedModifier(id("50000000-0000-0000-0000-000000000001"), "Extras",
                id("60000000-0000-0000-0000-000000000001"), "Extra cheese", 2_500);

        PromotionEvaluation result = engine.evaluate(
                context(List.of(instance(99_900, 0, 1)),
                        line(PIZZA, MAINS, 80_000, 1, List.of(extraCheese)), line(SODA, DRINKS, 40_000, 1)),
                List.of(bundle(99_900)));

        assertThat(result.grossCentavos()).isEqualTo(122_500);
        assertThat(result.merchantDiscountCentavos()).isEqualTo(20_100);
        assertThat(result.postPromotionSubtotalCentavos()).isEqualTo(99_900 + 2_500);
        assertThat(result.componentAdjustments()).extracting(ComponentAdjustment::componentType)
                .containsOnly(PromotionEvaluation.ComponentType.BASE);
    }

    @Test
    void twoOfTheSameBundleInOneOrderArePricedIndependently() {
        PromotionEvaluation result = engine.evaluate(
                context(List.of(instance(99_900, 0, 1), instance(99_900, 2, 3)),
                        line(PIZZA, MAINS, 80_000, 1), line(SODA, DRINKS, 40_000, 1),
                        line(PASTA, MAINS, 70_000, 1), line(SODA, DRINKS, 40_000, 1)),
                List.of(bundle(99_900)));

        assertThat(result.grossCentavos()).isEqualTo(230_000);
        assertThat(result.merchantDiscountCentavos()).isEqualTo(20_100 + 10_100);
        assertThat(result.postPromotionSubtotalCentavos()).isEqualTo(2 * 99_900);
        assertThat(result.appliedPromotions()).singleElement()
                .extracting(PromotionEvaluation.AppliedPromotion::discountCentavos).isEqualTo(30_200L);
    }

    @Test
    void aBundleNeverChargesLessThanItsItemsNormallyCostAndNeverGoesBelowZero() {
        PromotionEvaluation result = engine.evaluate(
                context(List.of(instance(150_000, 0, 1)), line(PIZZA, MAINS, 80_000, 1),
                        line(SODA, DRINKS, 40_000, 1)),
                List.of(bundle(150_000)));

        assertThat(result.merchantDiscountCentavos()).isZero();
        assertThat(result.appliedPromotions()).isEmpty();
        assertThat(result.postPromotionSubtotalCentavos()).isEqualTo(120_000);
    }

    @Test
    void aBundleInstanceOfAnotherRevisionIsNotPricedByThisDefinition() {
        BundleInstance stale = new BundleInstance(UUID.randomUUID(), BUNDLE, 2, "Barkada Meal", 99_900,
                List.of(0, 1));

        PromotionEvaluation result = engine.evaluate(
                context(List.of(stale), line(PIZZA, MAINS, 80_000, 1), line(SODA, DRINKS, 40_000, 1)),
                List.of(bundle(99_900)));

        assertThat(result.merchantDiscountCentavos()).isZero();
    }

    @Test
    void anExclusiveBundleKeepsEveryOtherCampaignOutOfTheLinesItPriced() {
        PromotionDefinition exclusiveBundle = bundle(99_900, StackingPolicy.EXCLUSIVE);
        PromotionDefinition tenPercent = definition(OTHER, PromotionType.PERCENTAGE,
                new PercentageReward(1_000, null), StackingPolicy.COMPATIBLE, 0);

        PromotionEvaluation result = engine.evaluate(
                context(List.of(instance(99_900, 0, 1)), line(PIZZA, MAINS, 80_000, 1),
                        line(SODA, DRINKS, 40_000, 1), line(FRIES, MAINS, 10_000, 1)),
                List.of(exclusiveBundle, tenPercent));

        assertThat(result.merchantDiscountCentavos()).as("the bundle path is the cheapest valid one")
                .isEqualTo(20_100);
        assertThat(result.appliedPromotions()).extracting(PromotionEvaluation.AppliedPromotion::promotionId)
                .containsExactly(BUNDLE);
    }

    @Test
    void aCompatibleBundleLetsACompatibleCampaignDiscountTheSameLines() {
        PromotionDefinition compatibleBundle = bundle(99_900, StackingPolicy.COMPATIBLE);
        PromotionDefinition tenPercent = definition(OTHER, PromotionType.PERCENTAGE,
                new PercentageReward(1_000, null), StackingPolicy.COMPATIBLE, 1);

        PromotionEvaluation result = engine.evaluate(
                context(List.of(instance(99_900, 0, 1)), line(PIZZA, MAINS, 80_000, 1),
                        line(SODA, DRINKS, 40_000, 1)),
                List.of(compatibleBundle, tenPercent));

        assertThat(result.appliedPromotions()).extracting(PromotionEvaluation.AppliedPromotion::promotionId)
                .containsExactly(BUNDLE, OTHER);
        assertThat(result.merchantDiscountCentavos()).isEqualTo(20_100 + 9_990);
        assertThat(result.postPromotionSubtotalCentavos()).isEqualTo(120_000 - 20_100 - 9_990);
    }

    @Test
    void aBundleSelectionCarriesNoPriceAndIsBoundedInEveryDirection() {
        assertThat(new BundleSelection(BUNDLE, 3, List.of(new BundleSelection.GroupSelection(0,
                List.of(new BundleSelection.ItemSelection(PIZZA, 1, null, null))))).groups())
                .singleElement().extracting(BundleSelection.GroupSelection::totalQuantity).isEqualTo(1);
        assertThatThrownBy(() -> new BundleSelection(BUNDLE, 0, List.of(group(0, PIZZA))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("published revision");
        assertThatThrownBy(() -> new BundleSelection(BUNDLE, 1, List.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("1 to 10");
        assertThatThrownBy(() -> new BundleSelection.GroupSelection(0, List.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("at least one item");
        assertThatThrownBy(() -> new BundleSelection.GroupSelection(-1, List.of(
                new BundleSelection.ItemSelection(PIZZA, 1, null, null))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("position");
    }

    @Test
    void aPublishedBundleRewardMustNameAtLeastOneFillableGroupAndNoTableTarget() {
        assertThatThrownBy(() -> new BundleReward(99_900, List.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("1 to 10 groups");
        assertThatThrownBy(() -> new BundleGroup(0, "Main", 0, List.of(new BundleGroupTarget(TargetType.PRODUCT,
                PIZZA)))).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("between 1 and 99");
        assertThatThrownBy(() -> new BundleGroup(0, "Main", 1, List.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("at least one product");
        assertThatThrownBy(() -> new BundleGroupTarget(TargetType.TABLE, TABLE))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("products and categories only");
    }

    @Test
    void aGroupAllowsOnlyTheProductsAndCategoriesItNames() {
        BundleGroup mains = new BundleGroup(0, "Main", 1, List.of(new BundleGroupTarget(TargetType.CATEGORY, MAINS)));
        BundleGroup onePizza = new BundleGroup(1, "Pizza", 1,
                List.of(new BundleGroupTarget(TargetType.PRODUCT, PIZZA)));

        assertThat(PromotionEngine.groupAllows(mains, PASTA, MAINS)).isTrue();
        assertThat(PromotionEngine.groupAllows(mains, SODA, DRINKS)).isFalse();
        assertThat(PromotionEngine.groupAllows(onePizza, PIZZA, MAINS)).isTrue();
        assertThat(PromotionEngine.groupAllows(onePizza, PASTA, MAINS)).isFalse();
    }

    private static BundleSelection.GroupSelection group(int position, UUID productId) {
        return new BundleSelection.GroupSelection(position,
                List.of(new BundleSelection.ItemSelection(productId, 1, null, null)));
    }

    private static BundleInstance instance(long price, int... linePositions) {
        List<Integer> positions = new java.util.ArrayList<>();
        for (int position : linePositions) {
            positions.add(position);
        }
        return new BundleInstance(UUID.randomUUID(), BUNDLE, 1, "Barkada Meal", price, positions);
    }

    private static PromotionContext context(List<BundleInstance> bundles, PricedLine... lines) {
        return new PromotionContext(TENANT, NOW, Channel.DINE_IN_QR, TABLE, List.of(lines), null, Map.of(),
                bundles);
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

    private static PromotionDefinition bundle(long price) {
        return bundle(price, StackingPolicy.EXCLUSIVE);
    }

    private static PromotionDefinition bundle(long price, StackingPolicy stacking) {
        return definition(BUNDLE, PromotionType.BUNDLE, new BundleReward(price, List.of(
                new BundleGroup(0, "Main", 1, List.of(new BundleGroupTarget(TargetType.CATEGORY, MAINS))),
                new BundleGroup(1, "Drink", 1, List.of(new BundleGroupTarget(TargetType.CATEGORY, DRINKS))))),
                stacking, 0);
    }

    private static PromotionDefinition definition(UUID promotionId, PromotionType type, Reward reward,
            StackingPolicy stacking, int priority) {
        return new PromotionDefinition(TENANT, promotionId, 1,
                type == PromotionType.BUNDLE ? "Barkada Meal" : "Offer", type, ActivationMode.AUTOMATIC, null,
                stacking, priority, new PromotionWindow(NOW.minusSeconds(86_400), NOW.plusSeconds(86_400),
                        List.of()),
                new PromotionScope(List.of(), false), 0, reward, new UsageLimits(null, null),
                new Compliance(PermitRequirement.NOT_SURE, null, null, (LocalDate) null, null));
    }

    private static UUID id(String value) {
        return UUID.fromString(value);
    }
}
