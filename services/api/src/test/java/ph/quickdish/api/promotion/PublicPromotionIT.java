package ph.quickdish.api.promotion;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.web.PublicRateLimitFilter;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.diningtable.SceneToken;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.diningtable.SceneTokenService;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a diner may see and ask: the published deals on a menu, the advisory quote, and everything neither of them
 * may ever disclose about a campaign or another restaurant.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
@Import(PublicPromotionIT.FixedClockConfig.class)
class PublicPromotionIT {

    private static final String PROMOTIONS = "/api/staff/v1/promotions";
    /** 2026-12-01T14:00 in Manila: a Tuesday afternoon, inside a 14:00-17:00 happy hour. */
    private static final Instant NOW = Instant.parse("2026-12-01T06:00:00Z");

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfig {
        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private SceneTokenService scenes;
    @Autowired
    private PublicRateLimitFilter rateLimit;
    @Autowired
    private JwtService jwtService;
    @LocalServerPort
    private int port;

    private Api api;
    private UUID casaId;
    private UUID azulId;
    private String casaScene;
    private String azulScene;
    private UUID casaTableId;
    private UUID otherTableId;
    private String otherScene;
    private UUID mains;
    private UUID drinks;
    private UUID adobo;
    private UUID icedTea;
    private UUID azulDish;
    private String casaAdmin;
    private String azulAdmin;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        rateLimit.reset();
        api = new Api(port);
        casaId = restaurant("casa-verde", "Casa Verde");
        azulId = restaurant("casa-azul", "Casa Azul");
        Table casa = table(casaId, "Table 7");
        casaScene = casa.scene();
        casaTableId = casa.tableId();
        Table other = table(casaId, "Table 8");
        otherScene = other.scene();
        otherTableId = other.tableId();
        azulScene = table(azulId, "Table 1").scene();
        mains = category(casaId, "Mains");
        drinks = category(casaId, "Drinks");
        adobo = product(casaId, mains, "Adobo", 15_000);
        icedTea = product(casaId, drinks, "Iced Tea", 5_000);
        azulDish = product(azulId, category(azulId, "Mains"), "Pancit", 9_000);
        casaAdmin = token(casaId, "ADMIN");
        azulAdmin = token(azulId, "ADMIN");
    }

    // ------------------------------------------------------------------------------- published deals

    @Test
    void theMenuPublishesOnlyLiveAutomaticDealsAndTheBadgesOfTheItemsTheyCover() {
        publish(percentage("Merienda 20", 2_000, target("INCLUDE", "CATEGORY", mains)));
        create(percentage("Draft Deal", 5_000));
        publish(scheduled("Later", NOW.plusSeconds(86_400), NOW.plusSeconds(172_800)));
        publish(ended("Finished"));

        Response menu = api.get("/api/public/v1/tables/" + casaScene + "/menu");

        assertThat(menu.status()).isEqualTo(200);
        assertThat(menu.<List<String>>json("$.promotions[*].name")).containsExactly("Merienda 20");
        assertThat(menu.<String>json("$.promotions[0].offer")).isEqualTo("20% off");
        assertThat(menu.<String>json("$.promotions[0].appliesTo")).isEqualTo("SELECTED_ITEMS");
        assertThat(menu.<Boolean>json("$.promotions[0].activeNow")).isTrue();
        assertThat(menu.body()).doesNotContain("Draft Deal").doesNotContain("Finished");
        assertThat(menu.<List<String>>json("$.categories[?(@.name=='Mains')].products[0].promotionBadges"))
                .isNotEmpty();
        assertThat(menu.<List<Object>>json("$.categories[?(@.name=='Drinks')].products[0].promotionBadges[*]"))
                .as("a deal only badges the items it covers").isEmpty();
    }

    @Test
    void aPromoCodeCampaignIsNeverAdvertisedOnTheMenu() {
        publish(code("Welcome 100", "WELCOME100"));

        Response menu = api.get("/api/public/v1/tables/" + casaScene + "/menu");

        assertThat(menu.<List<Object>>json("$.promotions")).isEmpty();
        assertThat(menu.body()).doesNotContain("WELCOME100");
    }

    @Test
    void aDealCarriesNoIdentifierBudgetOrPermitAndNeverAnotherRestaurantsOffers() {
        String id = publish(withLimitsAndPermit("Merienda 20"));
        publishAs(azulAdmin, percentage("Azul Deal", 3_000));

        Response casaMenu = api.get("/api/public/v1/tables/" + casaScene + "/menu");
        Response azulMenu = api.get("/api/public/v1/tables/" + azulScene + "/menu");

        assertThat(casaMenu.<List<String>>json("$.promotions[*].name")).containsExactly("Merienda 20");
        assertThat(casaMenu.body())
                .doesNotContain(id)
                .doesNotContain("Azul Deal")
                .doesNotContain("DTI-2026-00123")
                .doesNotContain("maximumRedemptions")
                .doesNotContain("maximumBudget")
                .doesNotContain("permit");
        assertThat(azulMenu.<List<String>>json("$.promotions[*].name")).containsExactly("Azul Deal");
    }

    @Test
    void aTableTargetedDealIsOnlyOnThatTablesMenu() {
        publish(percentage("Scan and Dine", 1_000, target("INCLUDE", "TABLE", casaTableId)));

        assertThat(api.get("/api/public/v1/tables/" + casaScene + "/menu")
                .<List<String>>json("$.promotions[*].name")).containsExactly("Scan and Dine");
        assertThat(api.get("/api/public/v1/tables/" + otherScene + "/menu")
                .<List<Object>>json("$.promotions")).isEmpty();
        assertThat(otherTableId).isNotEqualTo(casaTableId);
    }

    @Test
    void aScheduleTransitionChangesTheMenuEtagWhileTheCatalogVersionStays() {
        Response before = api.get("/api/public/v1/tables/" + casaScene + "/menu");
        publish(percentage("Merienda 20", 2_000));

        Response after = api.get("/api/public/v1/tables/" + casaScene + "/menu");

        assertThat(after.header("ETag")).isNotEqualTo(before.header("ETag"));
        assertThat(after.<Number>json("$.menuVersion").longValue())
                .as("the catalog did not change, so a cart is not stale")
                .isEqualTo(before.<Number>json("$.menuVersion").longValue());
        assertThat(api.get("/api/public/v1/tables/" + casaScene + "/menu",
                Map.of("If-None-Match", after.header("ETag"))).status()).isEqualTo(304);
    }

    // --------------------------------------------------------------------------------------- quotes

    @Test
    void aQuotePricesTheCartTheWayCheckoutWouldAndCreatesNothing() {
        publish(percentage("Merienda 20", 2_000));

        Response quote = quote(casaScene, body(List.of(item(adobo, 2)), null));

        assertThat(quote.status()).as(quote.body()).isEqualTo(200);
        assertThat(quote.header("Cache-Control")).contains("no-store");
        assertThat(quote.<Number>json("$.grossCentavos").longValue()).isEqualTo(30_000L);
        assertThat(quote.<Number>json("$.merchantDiscountCentavos").longValue()).isEqualTo(6_000L);
        assertThat(quote.<Number>json("$.postPromotionSubtotalCentavos").longValue()).isEqualTo(24_000L);
        assertThat(quote.<String>json("$.currency")).isEqualTo("PHP");
        assertThat(quote.<List<Integer>>json("$.lines[*].position")).containsExactly(0);
        assertThat(quote.<Number>json("$.lines[0].netCentavos").longValue()).isEqualTo(24_000L);
        assertThat(quote.<List<String>>json("$.promotions[*].name")).containsExactly("Merienda 20");
        assertThat(quote.<String>json("$.promoCode.outcome")).isEqualTo("NOT_ENTERED");
        assertThat(count("select count(*) from orders")).isZero();
        assertThat(count("select count(*) from promotion_reservations")).isZero();
        assertThat(count("select count(*) from order_promotion_applications")).isZero();
        assertThat(quote.header("Set-Cookie")).isEmpty();
        assertThat(quote.body()).doesNotContain("orderAccessToken").doesNotContain("orderPublicId");
    }

    @Test
    void aQuoteNamesItsLinesByPositionAndReconcilesExactly() {
        publish(percentage("Merienda 20", 2_000));

        Response quote = quote(casaScene, body(List.of(item(adobo, 1), item(icedTea, 3)), null));

        long gross = quote.<Number>json("$.grossCentavos").longValue();
        long discount = quote.<Number>json("$.merchantDiscountCentavos").longValue();
        assertThat(gross).isEqualTo(15_000 + 15_000);
        assertThat(quote.<List<Integer>>json("$.lines[*].position")).containsExactly(0, 1);
        List<Number> netAmounts = quote.json("$.lines[*].netCentavos");
        assertThat(netAmounts.stream().mapToLong(Number::longValue).sum()).isEqualTo(gross - discount);
        List<Number> lineDiscounts = quote.json("$.lines[*].merchantDiscountCentavos");
        assertThat(lineDiscounts.stream().mapToLong(Number::longValue).sum()).isEqualTo(discount);
    }

    @Test
    void anEnteredCodeIsAppliedNormalizedOrGenericallyUnavailable() {
        publish(code("Welcome 100", "WELCOME100"));
        publishAs(azulAdmin, code("Azul Voucher", "AZUL100"));

        Response applied = quote(casaScene, body(List.of(item(adobo, 1)), " welcome100 "));
        Response unknown = quote(casaScene, body(List.of(item(adobo, 1)), "NOSUCHCODE"));
        Response foreign = quote(casaScene, body(List.of(item(adobo, 1)), "AZUL100"));

        assertThat(applied.<String>json("$.promoCode.outcome")).isEqualTo("APPLIED");
        assertThat(applied.<String>json("$.promoCode.code")).isEqualTo("WELCOME100");
        assertThat(applied.<Number>json("$.merchantDiscountCentavos").longValue()).isEqualTo(10_000L);
        assertThat(unknown.<String>json("$.promoCode.outcome")).isEqualTo("UNAVAILABLE");
        assertThat(foreign.<String>json("$.promoCode.outcome")).as("a foreign code looks exactly unknown")
                .isEqualTo("UNAVAILABLE");
        assertThat(foreign.body()).isEqualTo(unknown.body());
        assertThat(unknown.<Object>json("$.promoCode.code")).isNull();
    }

    @Test
    void aCodeThatCannotBeatTodaysDealIsReportedWithoutRaisingTheTotal() {
        publish(percentage("Merienda 80", 8_000));
        Map<String, Object> weak = code("Weak Voucher", "WEAK100");
        weak.put("stacking", "EXCLUSIVE");
        publish(weak);

        Response withCode = quote(casaScene, body(List.of(item(adobo, 1)), "WEAK100"));
        Response withoutCode = quote(casaScene, body(List.of(item(adobo, 1)), null));

        assertThat(withCode.<String>json("$.promoCode.outcome")).isEqualTo("BETTER_AUTOMATIC_DEAL");
        assertThat(withCode.<Number>json("$.postPromotionSubtotalCentavos").longValue())
                .isLessThanOrEqualTo(withoutCode.<Number>json("$.postPromotionSubtotalCentavos").longValue());
    }

    @Test
    void aQuoteRefusesEveryClientOwnedAmountAndEveryForeignOrUnsellableItem() {
        publish(percentage("Merienda 20", 2_000));

        assertThat(quote(casaScene, "{\"items\":[{\"productId\":\"" + adobo + "\",\"quantity\":1}],"
                + "\"grossCentavos\":1}").status()).as("a client price field").isEqualTo(400);
        assertThat(quote(casaScene, "{\"items\":[{\"productId\":\"" + adobo + "\",\"quantity\":1,"
                + "\"unitPriceCentavos\":1}]}").status()).isEqualTo(400);
        assertThat(quote(casaScene, body(List.of(), null)).status()).as("an empty cart").isEqualTo(400);
        assertThat(quote(casaScene, body(List.of(item(adobo, 0)), null)).status()).isEqualTo(400);
        assertThat(quote(casaScene, body(List.of(item(azulDish, 1)), null)).status())
                .as("another restaurant's product").isEqualTo(409);
        assertThat(quote(casaScene, body(List.of(item(UUID.randomUUID(), 1)), null)).status()).isEqualTo(409);
        assertThat(count("select count(*) from orders")).isZero();
    }

    @Test
    void anUnusableSceneAnswersExactlyLikeTheMenuAndChecksoutRoutes() {
        Response menu = api.get("/api/public/v1/tables/" + randomScene() + "/menu");
        Response quote = quote(randomScene(), body(List.of(item(adobo, 1)), null));

        assertThat(quote.status()).isEqualTo(404);
        assertThat(quote.<String>json("$.detail")).isEqualTo(menu.<String>json("$.detail"));
        assertThat(quote.body()).doesNotContain(casaId.toString()).doesNotContain("Casa");
    }

    @Test
    void anotherRestaurantsSceneNeverPricesThisRestaurantsCart() {
        publish(percentage("Merienda 20", 2_000));

        Response quote = quote(azulScene, body(List.of(item(adobo, 1)), null));

        assertThat(quote.status()).isEqualTo(409);
        assertThat(quote.body()).doesNotContain("Merienda").doesNotContain(adobo.toString());
    }

    @Test
    void anExhaustedCampaignIsNeitherOfferedNorQuoted() {
        String id = publish(limited("Unang Isa", 1L));
        assertThat(api.get("/api/public/v1/tables/" + casaScene + "/menu")
                .<List<String>>json("$.promotions[*].name")).containsExactly("Unang Isa");

        // Spend the one redemption the campaign has by hand through its own counters.
        jdbc.update("""
                insert into promotion_usage_counters
                  (restaurant_id, promotion_id, redeemed_redemptions, redeemed_discount_centavos, updated_at)
                values (?, ?::uuid, 1, 3000, now())
                """, casaId, id);

        assertThat(api.get("/api/public/v1/tables/" + casaScene + "/menu")
                .<List<Object>>json("$.promotions")).isEmpty();
        assertThat(quote(casaScene, body(List.of(item(adobo, 1)), null))
                .<Number>json("$.merchantDiscountCentavos").longValue()).isZero();
    }

    // ------------------------------------------------------- the quote and the checkout are one rule

    /**
     * Design 9.8: the advisory adapter and the checkout selection are the same rule run on the same cart, so the
     * recommendation a diner is shown before checkout is the selection their order records. A disagreement would
     * mean a stale cart, which writes no selection row and lets the checkout answer win, so this asserts
     * agreement on a cart that did not change between the two calls.
     */
    @Test
    void theQuoteComparisonAgreesWithTheCheckoutSelectionForTheSameCart() {
        publish(percentage("Merienda 40", 4_000));

        Response quote = quote(casaScene, body(List.of(item(adobo, 1)), null, "SENIOR_CITIZEN"));
        Response checkout = checkout(casaScene, List.of(item(adobo, 1)), claim(null));

        // Adobo 15000 with a 40% deal: the deal pays 9000, the statutory benefit 10714, so the deal wins and
        // may lawfully be kept.
        assertThat(quote.<Number>json("$.statutoryComparison.merchantPayableCentavos").longValue())
                .isEqualTo(9_000L);
        assertThat(quote.<Number>json("$.statutoryComparison.statutoryPayableCentavos").longValue())
                .isEqualTo(10_714L);
        assertThat(quote.<String>json("$.statutoryComparison.recommendedOption")).isEqualTo("MERCHANT");
        assertThat(quote.<Boolean>json("$.statutoryComparison.merchantSelectable")).isTrue();
        assertThat(quote.<Number>json("$.statutoryComparison.excludedRewardLineCount").intValue()).isZero();

        assertThat(checkout.status()).as(checkout.body()).isEqualTo(201);
        assertThat(checkout.<String>json("$.state")).isEqualTo("AWAITING_VERIFICATION");
        assertThat(checkout.<String>json("$.calculation.selection.selectedOption"))
                .isEqualTo(quote.<String>json("$.statutoryComparison.recommendedOption"));
        assertThat(checkout.<Number>json("$.calculation.selection.merchantPayableCentavos").longValue())
                .isEqualTo(quote.<Number>json("$.statutoryComparison.merchantPayableCentavos").longValue());
        assertThat(checkout.<Number>json("$.calculation.selection.statutoryPayableCentavos").longValue())
                .isEqualTo(quote.<Number>json("$.statutoryComparison.statutoryPayableCentavos").longValue());
        assertThat(checkout.<Number>json("$.calculation.selection.excludedRewardLineCount").intValue())
                .isEqualTo(quote.<Number>json("$.statutoryComparison.excludedRewardLineCount").intValue());
        assertThat(checkout.<String>json("$.calculation.selection.reason")).isEqualTo("MERCHANT_LOWER_PAYABLE");
        assertThat(checkout.<String>json("$.calculation.selection.customerPreference")).isEqualTo("BEST");

        // The quote itself stored nothing: the only selection row is the one the checkout wrote.
        assertThat(count("select count(*) from order_discount_selections")).isEqualTo(1);
        assertThat(quote(casaScene, body(List.of(item(adobo, 1)), null)).<Object>json("$.statutoryComparison"))
                .as("a cart with no claim intent is still the merchant-only answer").isNull();
    }

    /**
     * The release-2 preference, both ways round: the quote says the deal may not be kept when it costs more than
     * the benefit, and the checkout refuses that preference with the {@code 422} the quote predicted, naming the
     * statutory payable of the diner's own order. Asking for the statutory option instead succeeds and records
     * whose choice it was.
     */
    @Test
    void theQuoteSaysWhenTheDealMayNotBeKeptAndTheCheckoutRefusesThatPreference() {
        publish(percentage("Merienda 10", 1_000));

        Response quote = quote(casaScene, body(List.of(item(adobo, 1)), null, "SENIOR_CITIZEN"));

        assertThat(quote.<Number>json("$.statutoryComparison.merchantPayableCentavos").longValue())
                .isEqualTo(13_500L);
        assertThat(quote.<Number>json("$.statutoryComparison.statutoryPayableCentavos").longValue())
                .isEqualTo(10_714L);
        assertThat(quote.<String>json("$.statutoryComparison.recommendedOption")).isEqualTo("STATUTORY");
        assertThat(quote.<Boolean>json("$.statutoryComparison.merchantSelectable"))
                .as("keeping the deal would cost the diner more, so the server would refuse it").isFalse();

        Response refused = checkout(casaScene, List.of(item(adobo, 1)), claim("MERCHANT"));

        assertThat(refused.status()).as(refused.body()).isEqualTo(422);
        assertThat(refused.<String>json("$.detail")).contains("107.14");
        assertThat(count("select count(*) from orders")).isZero();
        assertThat(count("select count(*) from statutory_claims")).isZero();

        Response chosen = checkout(casaScene, List.of(item(adobo, 1)), claim("STATUTORY"));

        assertThat(chosen.status()).as(chosen.body()).isEqualTo(201);
        assertThat(chosen.<Number>json("$.calculation.payableCentavos").longValue()).isEqualTo(10_714L);
        assertThat(chosen.<String>json("$.calculation.selection.reason"))
                .isEqualTo("CUSTOMER_SELECTED_STATUTORY");
        assertThat(chosen.<String>json("$.calculation.selection.customerPreference")).isEqualTo("STATUTORY");
        assertThat(jdbc.queryForObject("select customer_preference from order_discount_selections", String.class))
                .isEqualTo("STATUTORY");
    }

    /**
     * Design 9.8's riskiest mapping, on the cart shape that exercises it: a campaign that adds a reward line.
     * The adapter reads that line from {@code evaluation.rewardLines()} and its tax treatment and eligibility
     * from {@code context.rewardProducts()}, while the checkout reader reads the stored {@code source} column of
     * the line the order actually carries — two different sources for one classification, which is why 9.8 calls
     * the parity testable rather than aspirational. So the excluded-line count must be the same positive number
     * on both sides, and the benefit must still be granted on the purchased line (design E4).
     */
    @Test
    void theQuoteAndTheCheckoutCountTheSameRewardLineOutOfTheBenefitsReach() {
        publish(freeItem("Free Iced Tea", icedTea, 1, 10_000));

        Response quote = quote(casaScene, body(List.of(item(adobo, 1)), null, "SENIOR_CITIZEN"));
        Response checkout = checkout(casaScene, List.of(item(adobo, 1)), claim(null));

        // Adobo 15000 plus a free Iced Tea 5000: the free line keeps its deal on both candidates, so the deal
        // pays 15000 and the benefit on the purchased line alone pays 10714.
        assertThat(quote.<Number>json("$.statutoryComparison.excludedRewardLineCount").intValue())
                .as("the free line is priced by a deal, so the benefit cannot reach it").isOne();
        assertThat(quote.<Number>json("$.statutoryComparison.merchantPayableCentavos").longValue())
                .isEqualTo(15_000L);
        assertThat(quote.<Number>json("$.statutoryComparison.statutoryPayableCentavos").longValue())
                .isEqualTo(10_714L);
        assertThat(quote.<String>json("$.statutoryComparison.recommendedOption")).isEqualTo("STATUTORY");
        assertThat(quote.<Boolean>json("$.statutoryComparison.merchantSelectable")).isFalse();

        assertThat(checkout.status()).as(checkout.body()).isEqualTo(201);
        assertThat(checkout.<Number>json("$.calculation.selection.excludedRewardLineCount").intValue())
                .as("the stored line classification agrees with the adapter's")
                .isEqualTo(quote.<Number>json("$.statutoryComparison.excludedRewardLineCount").intValue());
        assertThat(checkout.<String>json("$.calculation.selection.selectedOption"))
                .isEqualTo(quote.<String>json("$.statutoryComparison.recommendedOption"));
        assertThat(checkout.<Number>json("$.calculation.selection.merchantPayableCentavos").longValue())
                .isEqualTo(quote.<Number>json("$.statutoryComparison.merchantPayableCentavos").longValue());
        assertThat(checkout.<Number>json("$.calculation.selection.statutoryPayableCentavos").longValue())
                .isEqualTo(quote.<Number>json("$.statutoryComparison.statutoryPayableCentavos").longValue());
        assertThat(checkout.<String>json("$.calculation.selection.reason")).isEqualTo("STATUTORY_LOWER_PAYABLE");
        assertThat(checkout.<Number>json("$.calculation.payableCentavos").longValue()).isEqualTo(10_714L);
    }

    // ---------------------------------------------------------------------------------------- helpers

    private Response quote(String scene, Object body) {
        return api.send("POST", "/api/public/v1/tables/" + scene + "/quote", null, body);
    }

    private Response checkout(String scene, List<Map<String, Object>> items, Map<String, Object> claim) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("clientRequestId", UUID.randomUUID().toString());
        body.put("items", items);
        body.put("statutoryClaim", claim);
        return api.send("POST", "/api/public/v1/tables/" + scene + "/checkout", null, body);
    }

    /** One Senior Citizen claim as the browser sends it, with the preference it asks for or none at all. */
    private static Map<String, Object> claim(String preference) {
        Map<String, Object> claim = new LinkedHashMap<>();
        claim.put("type", "SENIOR_CITIZEN");
        claim.put("preference", preference);
        claim.put("customerName", "Juan Dela Cruz");
        claim.put("idType", "NCSC");
        claim.put("idReference", "NCSC-12345678");
        return claim;
    }

    private static Map<String, Object> body(List<Map<String, Object>> items, String promoCode) {
        return body(items, promoCode, null);
    }

    private static Map<String, Object> body(List<Map<String, Object>> items, String promoCode,
            String statutoryClaimIntent) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        body.put("promoCode", promoCode);
        body.put("statutoryClaimIntent", statutoryClaimIntent);
        return body;
    }

    private static Map<String, Object> item(UUID productId, int quantity) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("productId", productId.toString());
        item.put("quantity", quantity);
        item.put("note", null);
        item.put("modifierOptionIds", List.of());
        return item;
    }

    private String randomScene() {
        return scenes.issue().value();
    }

    private Response create(Map<String, Object> request) {
        Response created = api.send("POST", PROMOTIONS, casaAdmin, request);
        assertThat(created.status()).as(created.body()).isEqualTo(201);
        return created;
    }

    private String publish(Map<String, Object> request) {
        return publishAs(casaAdmin, request);
    }

    private String publishAs(String token, Map<String, Object> request) {
        Response created = api.send("POST", PROMOTIONS, token, request);
        assertThat(created.status()).as(created.body()).isEqualTo(201);
        String id = created.json("$.id");
        assertThat(api.send("POST", PROMOTIONS + "/" + id + "/publish", token,
                Map.of("expectedVersion", 0)).status()).isEqualTo(200);
        return id;
    }

    @SafeVarargs
    private static Map<String, Object> percentage(String name, int basisPoints,
            Map<String, Object>... targets) {
        Map<String, Object> body = draft(name, NOW.minusSeconds(3_600), NOW.plusSeconds(86_400));
        body.put("targets", List.of(targets));
        Map<String, Object> reward = new LinkedHashMap<>();
        reward.put("percentageBasisPoints", basisPoints);
        reward.put("fixedDiscountCentavos", null);
        reward.put("maximumDiscountCentavos", null);
        body.put("reward", reward);
        return body;
    }

    private static Map<String, Object> scheduled(String name, Instant startsAt, Instant endsAt) {
        Map<String, Object> body = percentage(name, 1_000);
        body.put("startsAt", startsAt.toString());
        body.put("endsAt", endsAt.toString());
        return body;
    }

    private static Map<String, Object> ended(String name) {
        return scheduled(name, NOW.minusSeconds(86_400), NOW);
    }

    private static Map<String, Object> code(String name, String codeValue) {
        Map<String, Object> body = draft(name, NOW.minusSeconds(3_600), NOW.plusSeconds(86_400));
        body.put("activation", "PROMO_CODE");
        body.put("code", codeValue);
        body.put("targets", List.of());
        Map<String, Object> reward = new LinkedHashMap<>();
        reward.put("percentageBasisPoints", null);
        reward.put("fixedDiscountCentavos", 10_000L);
        reward.put("maximumDiscountCentavos", null);
        body.put("reward", reward);
        body.put("type", "FIXED_AMOUNT");
        return body;
    }

    /** An automatic campaign that adds a reward line of its own once the cart reaches the minimum spend. */
    private static Map<String, Object> freeItem(String name, UUID rewardProductId, int quantity,
            long minimumSpend) {
        Map<String, Object> body = draft(name, NOW.minusSeconds(3_600), NOW.plusSeconds(86_400));
        body.put("type", "FREE_ITEM");
        body.put("minimumSpendCentavos", minimumSpend);
        body.put("targets", List.of());
        Map<String, Object> reward = new LinkedHashMap<>();
        reward.put("rewardProductId", rewardProductId.toString());
        reward.put("rewardQuantity", quantity);
        body.put("reward", reward);
        return body;
    }

    private static Map<String, Object> limited(String name, Long maximumRedemptions) {
        Map<String, Object> body = percentage(name, 2_000);
        Map<String, Object> limits = new LinkedHashMap<>();
        limits.put("maximumRedemptions", maximumRedemptions);
        limits.put("maximumBudgetCentavos", null);
        body.put("usageLimits", limits);
        return body;
    }

    private static Map<String, Object> withLimitsAndPermit(String name) {
        Map<String, Object> body = limited(name, 100L);
        Map<String, Object> compliance = new LinkedHashMap<>();
        compliance.put("permitRequirement", "YES");
        compliance.put("agency", "DTI");
        compliance.put("permitNumber", "DTI-2026-00123");
        compliance.put("validFrom", "2026-11-01");
        compliance.put("validUntil", "2026-12-31");
        body.put("compliance", compliance);
        return body;
    }

    private static Map<String, Object> draft(String name, Instant startsAt, Instant endsAt) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("type", "PERCENTAGE");
        body.put("activation", "AUTOMATIC");
        body.put("code", null);
        body.put("stacking", "COMPATIBLE");
        body.put("priority", 100);
        body.put("startsAt", startsAt.toString());
        body.put("endsAt", endsAt.toString());
        body.put("minimumSpendCentavos", 0);
        body.put("includeAddOns", false);
        body.put("targets", List.of());
        body.put("schedules", List.of());
        Map<String, Object> limits = new LinkedHashMap<>();
        limits.put("maximumRedemptions", null);
        limits.put("maximumBudgetCentavos", null);
        body.put("usageLimits", limits);
        Map<String, Object> compliance = new LinkedHashMap<>();
        compliance.put("permitRequirement", "NOT_SURE");
        compliance.put("agency", null);
        compliance.put("permitNumber", null);
        compliance.put("validFrom", null);
        compliance.put("validUntil", null);
        body.put("compliance", compliance);
        return body;
    }

    private static Map<String, Object> target(String purpose, String type, UUID targetId) {
        return Map.of("purpose", purpose, "type", type, "targetId", targetId.toString());
    }

    private int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    private UUID restaurant(String slug, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, ?, true)", id, slug, name);
        return id;
    }

    private Table table(UUID restaurantId, String label) {
        SceneToken token = scenes.issue();
        UUID tableId = UUID.randomUUID();
        jdbc.update("insert into dining_tables (id, restaurant_id, label, scene_token_hash, "
                + "scene_token_key_version, scene_token_nonce, scene_token_ciphertext) "
                + "values (?, ?, ?, ?, 1, decode('000000000000000000000000', 'hex'), '\\x01'::bytea)",
                tableId, restaurantId, label, token.hash());
        jdbc.update("insert into dining_chairs (id, restaurant_id, table_id, label, display_order, "
                + "ordering_enabled, scene_token_hash, scene_token_key_version, scene_token_nonce, "
                + "scene_token_ciphertext, scene_token_issued_at) values (?, ?, ?, 'Chair 01', 0, true, ?, 1, "
                + "decode('000000000000000000000000', 'hex'), '\\x01'::bytea, now())",
                UUID.randomUUID(), restaurantId, tableId, token.hash());
        return new Table(tableId, token.value());
    }

    private UUID category(UUID restaurantId, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into categories (id, restaurant_id, name, display_position, available) "
                + "values (?, ?, ?, 0, true)", id, restaurantId, name);
        return id;
    }

    private UUID product(UUID restaurantId, UUID categoryId, String name, long price) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into products (id, restaurant_id, category_id, name, price_centavos, "
                + "display_position, available) values (?, ?, ?, ?, ?, 0, true)",
                id, restaurantId, categoryId, name, price);
        return id;
    }

    private String token(UUID restaurantId, String... roles) {
        return StaffTestTokens.issueFor(jwtService, jdbc, restaurantId, List.of(roles));
    }

    private record Table(UUID tableId, String scene) {
    }

    private record Response(int status, String body, java.net.http.HttpHeaders headers) {
        String header(String name) {
            return headers.firstValue(name).orElse("");
        }

        <T> T json(String path) {
            return JsonPath.read(body, path);
        }
    }

    private static final class Api {
        private static final JsonMapper JSON = JsonMapper.builder().build();
        private final HttpClient client = HttpClient.newHttpClient();
        private final int port;

        private Api(int port) {
            this.port = port;
        }

        private Response get(String path) {
            return get(path, Map.of());
        }

        private Response get(String path, Map<String, String> headers) {
            try {
                HttpRequest.Builder request = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:%d%s".formatted(port, path)));
                headers.forEach(request::header);
                HttpResponse<String> response = client.send(request.GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                return new Response(response.statusCode(), response.body(), response.headers());
            } catch (Exception exception) {
                throw new IllegalStateException(exception);
            }
        }

        private Response send(String method, String path, String token, Object body) {
            try {
                String json = body == null ? null
                        : body instanceof String text ? text : JSON.writeValueAsString(body);
                HttpRequest.Builder request = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:%d%s".formatted(port, path)));
                if (token != null) {
                    request.header("Authorization", "Bearer " + token);
                }
                if (json != null) {
                    request.header("Content-Type", "application/json");
                }
                request.method(method, json == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(json));
                HttpResponse<String> response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
                return new Response(response.statusCode(), response.body(), response.headers());
            } catch (Exception exception) {
                throw new IllegalStateException(exception);
            }
        }
    }
}
