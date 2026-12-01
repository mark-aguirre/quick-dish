package ph.quickdish.api.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import ph.quickdish.api.catalog.CatalogPricingService;
import ph.quickdish.api.catalog.OrderableProduct;
import ph.quickdish.api.catalog.OrderableProduct.OrderableGroup;
import ph.quickdish.api.catalog.OrderableProduct.OrderableOption;
import ph.quickdish.api.catalog.TaxTreatment;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.ordering.CheckoutItems.Line;

/**
 * The money and tampering rules of order pricing. The catalog is a stub: what the catalog says is the only price
 * source, so these tests prove how the total is built and what is refused, not what the catalog stores.
 */
class OrderPricingTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final TableResolution TABLE =
            new TableResolution(TENANT, UUID.randomUUID(), "Table 7", "Casa Verde", "casa-verde");

    private final UUID sisigId = UUID.randomUUID();
    private final UUID sisigCategoryId = UUID.randomUUID();
    private final UUID adoboId = UUID.randomUUID();
    private final UUID adoboCategoryId = UUID.randomUUID();
    private final UUID plainId = UUID.randomUUID();
    private final UUID garlicId = UUID.randomUUID();
    private final UUID eggId = UUID.randomUUID();
    private final UUID baconId = UUID.randomUUID();
    private final UUID riceGroupId = UUID.randomUUID();
    private final UUID extrasGroupId = UUID.randomUUID();

    private CatalogPricingService catalog;
    private OrderPricingService pricing;
    private OrderableProduct sisig;
    private OrderableProduct adobo;

    @BeforeEach
    void setUp() {
        catalog = mock(CatalogPricingService.class);
        pricing = new OrderPricingService(catalog);
        sisig = new OrderableProduct(sisigId, sisigCategoryId, "Sisig", 18_000L,
                TaxTreatment.VATABLE, true, List.of(
                new OrderableGroup(riceGroupId, "Rice", 1, 1, List.of(
                        new OrderableOption(plainId, "Plain", 0L),
                        new OrderableOption(garlicId, "Garlic", 2_500L))),
                new OrderableGroup(extrasGroupId, "Extras", 0, 2, List.of(
                        new OrderableOption(eggId, "Egg", 1_500L),
                        new OrderableOption(baconId, "Bacon", 3_000L)))));
        adobo = new OrderableProduct(adoboId, adoboCategoryId, "Adobo", 15_000L,
                TaxTreatment.VATABLE, true, List.of());
        stubCatalog(sisig, adobo);
    }

    private void stubCatalog(OrderableProduct... products) {
        when(catalog.orderableProducts(eq(TENANT), any())).thenReturn(
                Arrays.stream(products).collect(java.util.stream.Collectors.toMap(OrderableProduct::id, p -> p)));
    }

    private static Line line(UUID productId, int quantity, String note, UUID... options) {
        return new Line(productId, quantity, note, List.of(options));
    }

    private static CheckoutItems items(Line... lines) {
        return new CheckoutItems(List.of(lines));
    }

    private static ApiProblemException rejection(Runnable action) {
        return (ApiProblemException) assertThatThrownBy(action::run).isInstanceOf(ApiProblemException.class)
                .actual();
    }

    // ------------------------------------------------------------------------------------------ the total

    @Test
    void totalIsTheSumOfQuantityTimesUnitPriceAndSelectedOptionDeltas() {
        PricedOrder priced = pricing.price(TABLE, items(
                line(sisigId, 2, null, garlicId, eggId, baconId),
                line(adoboId, 3, "no onions")));

        // 2 x (18000 + 2500 + 1500 + 3000) + 3 x 15000 = 50000 + 45000
        assertThat(priced.totalCentavos()).isEqualTo(95_000L);
        assertThat(priced.lines()).extracting(PricedOrder.PricedLine::lineTotalCentavos)
                .containsExactly(50_000L, 45_000L);
    }

    @Test
    void everyLineSnapshotsTheNamesAndPricesThatWereCharged() {
        PricedOrder priced = pricing.price(TABLE, items(line(sisigId, 2, " extra spicy ", garlicId, eggId)));

        PricedOrder.PricedLine line = priced.lines().get(0);
        assertThat(line.productId()).isEqualTo(sisigId);
        assertThat(line.categoryId()).isEqualTo(sisigCategoryId);
        assertThat(line.productName()).isEqualTo("Sisig");
        assertThat(line.unitPriceCentavos()).isEqualTo(18_000L);
        assertThat(line.baseTotalCentavos()).isEqualTo(36_000L);
        assertThat(line.modifierTotalCentavos()).isEqualTo(8_000L);
        assertThat(line.quantity()).isEqualTo(2);
        assertThat(line.note()).isEqualTo("extra spicy");
        assertThat(line.modifiers()).extracting(PricedOrder.PricedModifier::optionName)
                .containsExactly("Garlic", "Egg");
        assertThat(line.modifiers()).extracting(PricedOrder.PricedModifier::groupName)
                .containsExactly("Rice", "Extras");
        assertThat(line.modifiers()).extracting(PricedOrder.PricedModifier::priceDeltaCentavos)
                .containsExactly(2_500L, 1_500L);
        assertThat(line.lineTotalCentavos()).isEqualTo(2 * (18_000L + 2_500L + 1_500L));
        assertThat(line.taxTreatment()).isEqualTo(TaxTreatment.VATABLE);
        assertThat(line.statutoryDiscountEligible()).isTrue();
    }

    @Test
    void theSameProductMayAppearOnSeveralLinesWithDifferentChoices() {
        PricedOrder priced = pricing.price(TABLE, items(
                line(sisigId, 1, null, plainId),
                line(sisigId, 1, null, garlicId)));

        assertThat(priced.totalCentavos()).isEqualTo(18_000L + 20_500L);
        assertThat(priced.lines()).hasSize(2);
    }

    @Test
    void thePriceComesOnlyFromTheCatalogOnEveryCall() {
        assertThat(pricing.price(TABLE, items(line(adoboId, 1, null))).totalCentavos()).isEqualTo(15_000L);

        stubCatalog(sisig, new OrderableProduct(adoboId, "Adobo", 16_500L, List.of()));

        assertThat(pricing.price(TABLE, items(line(adoboId, 1, null))).totalCentavos()).isEqualTo(16_500L);
    }

    @Test
    void theCatalogIsAskedForTheTableTenantAndTheDistinctRequestedProductsOnly() {
        pricing.price(TABLE, items(line(sisigId, 1, null, plainId), line(sisigId, 2, null, garlicId),
                line(adoboId, 1, null)));

        verify(catalog).orderableProducts(TENANT, java.util.Set.of(sisigId, adoboId));
    }

    @Test
    void aLineCannotCarryAClientPrice() {
        // A client can only name products, quantities, notes and option ids. There is nothing to put a price in.
        assertThat(Arrays.stream(Line.class.getRecordComponents()).map(RecordComponent::getName))
                .containsExactly("productId", "quantity", "note", "optionIds");
        assertThat(Arrays.stream(CheckoutItems.class.getRecordComponents()).map(RecordComponent::getName))
                .containsExactly("lines");
    }

    // ------------------------------------------------------------------------------- quantity and note

    @Test
    void quantityMustBeBetweenOneAndNinetyNine() {
        assertThat(line(adoboId, 1, null).quantity()).isEqualTo(1);
        assertThat(line(adoboId, 99, null).quantity()).isEqualTo(99);
        for (int bad : new int[] {0, -1, 100, Integer.MAX_VALUE, Integer.MIN_VALUE}) {
            ApiProblemException problem = rejection(() -> line(adoboId, bad, null));
            assertThat(problem.status()).as("quantity %d", bad).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(problem.getMessage()).contains("quantity");
        }
    }

    @Test
    void noteMayBeEmptyUpToFiveHundredCharactersAndIsTrimmed() {
        assertThat(line(adoboId, 1, null).note()).isEmpty();
        assertThat(line(adoboId, 1, "").note()).isEmpty();
        assertThat(line(adoboId, 1, "   ").note()).isEmpty();
        assertThat(line(adoboId, 1, "x".repeat(500)).note()).hasSize(500);
        assertThat(line(adoboId, 1, "  a\nb  ").note()).isEqualTo("a\nb");

        ApiProblemException problem = rejection(() -> line(adoboId, 1, "x".repeat(501)));
        assertThat(problem.status()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(problem.getMessage()).contains("note").doesNotContain("xxxx");
    }

    @Test
    void noteLengthCountsCharactersNotUtf16Units() {
        String emoji = "\uD83C\uDF5B"; // one character, two UTF-16 units
        assertThat(line(adoboId, 1, emoji.repeat(500)).note()).isNotEmpty();
        assertThat(rejection(() -> line(adoboId, 1, emoji.repeat(501))).status()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void noteRejectsControlCharactersOtherThanLineFeed() {
        assertThat(rejection(() -> line(adoboId, 1, "bad\u0000note")).status()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(rejection(() -> line(adoboId, 1, "bad\u001bnote")).status()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void anOrderNeedsBetweenOneAndFiftyLines() {
        assertThat(rejection(() -> new CheckoutItems(List.of())).status()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(rejection(() -> new CheckoutItems(null)).status()).isEqualTo(HttpStatus.BAD_REQUEST);
        List<Line> fifty = IntStream.range(0, 50).mapToObj(i -> line(adoboId, 1, null)).toList();
        assertThat(new CheckoutItems(fifty).lines()).hasSize(50);
        List<Line> fiftyOne = IntStream.range(0, 51).mapToObj(i -> line(adoboId, 1, null)).toList();
        assertThat(rejection(() -> new CheckoutItems(fiftyOne)).status()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    // ------------------------------------------------------------------------------------- tampering

    @Test
    void aProductTheCatalogDoesNotOfferIsRefusedWithoutSayingWhy() {
        // Unavailable, deleted, in an unavailable category, unknown and another restaurant's product all look the
        // same to the pricing service: the catalog simply does not return them.
        UUID unknown = UUID.randomUUID();
        ApiProblemException problem = rejection(() -> pricing.price(TABLE, items(line(unknown, 1, null))));
        assertThat(problem.status()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(problem.getMessage()).doesNotContain(unknown.toString());
    }

    @Test
    void oneUnavailableLineRefusesTheWholeOrder() {
        ApiProblemException problem = rejection(() -> pricing.price(TABLE,
                items(line(adoboId, 1, null), line(UUID.randomUUID(), 1, null))));
        assertThat(problem.status()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void anOptionThatIsNotCurrentlyOfferedForTheProductIsRefused() {
        // Not in the product's live and available options: unknown, deleted, unavailable, from another product,
        // or from another restaurant. The catalog result contains none of them.
        for (UUID stale : List.of(UUID.randomUUID(), UUID.randomUUID())) {
            ApiProblemException problem = rejection(() -> pricing.price(TABLE,
                    items(line(sisigId, 1, null, plainId, stale))));
            assertThat(problem.status()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(problem.getMessage()).doesNotContain(stale.toString());
        }
    }

    @Test
    void anOptionOfAnotherProductIsRefused() {
        UUID friedEggId = UUID.randomUUID();
        OrderableProduct rice = new OrderableProduct(UUID.randomUUID(), "Rice", 3_000L, List.of(
                new OrderableGroup(UUID.randomUUID(), "Side", 0, 1,
                        List.of(new OrderableOption(friedEggId, "Fried egg", 1_000L)))));
        stubCatalog(sisig, adobo, rice);

        ApiProblemException problem = rejection(() -> pricing.price(TABLE,
                items(line(sisigId, 1, null, plainId, friedEggId))));

        assertThat(problem.status()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void aRequiredGroupWithoutASelectionIsRefused() {
        ApiProblemException problem = rejection(() -> pricing.price(TABLE, items(line(sisigId, 1, null, eggId))));

        assertThat(problem.status()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(problem.getMessage()).contains("Rice");
    }

    @Test
    void anOrderWithNoOptionsAtAllStillNeedsEveryRequiredGroup() {
        assertThat(rejection(() -> pricing.price(TABLE, items(line(sisigId, 1, null)))).status())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void moreSelectionsThanTheGroupAllowsAreRefused() {
        ApiProblemException problem = rejection(() -> pricing.price(TABLE,
                items(line(sisigId, 1, null, plainId, garlicId))));

        assertThat(problem.status()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(problem.getMessage()).contains("Rice");
    }

    @Test
    void aGroupWithMaxAboveItsOptionCountNeverAllowsMoreSelectionsThanItHasOptions() {
        // Configured max 5 but only the two options below exist: picking both is fine, and nothing can exceed two.
        OrderableProduct wide = new OrderableProduct(sisigId, "Sisig", 18_000L, List.of(
                new OrderableGroup(extrasGroupId, "Extras", 0, 5, List.of(
                        new OrderableOption(eggId, "Egg", 1_500L),
                        new OrderableOption(baconId, "Bacon", 3_000L)))));
        stubCatalog(wide, adobo);

        assertThat(pricing.price(TABLE, items(line(sisigId, 1, null, eggId, baconId))).totalCentavos())
                .isEqualTo(22_500L);
        UUID third = UUID.randomUUID();
        assertThat(rejection(() -> pricing.price(TABLE, items(line(sisigId, 1, null, eggId, baconId, third))))
                .status()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void anOptionSelectedTwiceIsRefused() {
        ApiProblemException problem = rejection(() -> line(sisigId, 1, null, plainId, plainId));

        assertThat(problem.status()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(problem.getMessage()).contains("once");
    }

    @Test
    void theOptionListOfALineIsDefensivelyCopiedAndNeverNull() {
        assertThat(new Line(adoboId, 1, null, null).optionIds()).isEmpty();
        List<UUID> mutable = new java.util.ArrayList<>(List.of(plainId));
        Line line = new Line(sisigId, 1, null, mutable);
        mutable.add(garlicId);
        assertThat(line.optionIds()).containsExactly(plainId);
        assertThat(rejection(() -> new Line(null, 1, null, List.of())).status()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(rejection(() -> new Line(adoboId, 1, null, java.util.Arrays.asList(plainId, null))).status())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void theLargestPossibleOrderIsPricedExactlyInLongArithmetic() {
        long huge = 100_000_000L; // the catalog maximum for one price
        OrderableProduct dear = new OrderableProduct(adoboId, "Dear", huge, List.of());
        stubCatalog(dear);
        List<Line> lines = IntStream.range(0, 50).mapToObj(i -> line(adoboId, 99, null)).toList();

        PricedOrder priced = pricing.price(TABLE, new CheckoutItems(lines));

        assertThat(priced.totalCentavos()).isEqualTo(50L * 99L * huge);
    }
}
