package ph.quickdish.api.promotion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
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
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.discount.StatutoryClaimType;
import ph.quickdish.api.discount.StatutoryDiscountService;
import ph.quickdish.api.ordering.CheckoutItems;
import ph.quickdish.api.ordering.CheckoutItems.Line;
import ph.quickdish.api.ordering.CheckoutRequest;
import ph.quickdish.api.ordering.CheckoutService;
import ph.quickdish.api.ordering.PayableOrder;
import ph.quickdish.api.ordering.PayableOrderService;
import ph.quickdish.api.ordering.PendingCheckout;
import ph.quickdish.api.ordering.StartCheckoutCommand;
import ph.quickdish.api.ordering.ZeroPayOrderRelease;
import ph.quickdish.api.payment.PaymentCheckoutService;
import ph.quickdish.api.testing.StaffTestTokens;
import tools.jackson.databind.json.JsonMapper;

/**
 * Merchant promotions at checkout against a real PostgreSQL: what the order stores, what reconciles, what a code
 * does, what a replay must never re-evaluate, where the statutory layer sits, and what a zero-pay order costs.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
@Import(PromotionCheckoutIT.FixedClockConfig.class)
class PromotionCheckoutIT {

    private static final String PROMOTIONS = "/api/staff/v1/promotions";
    /** A Tuesday, 14:00 in Manila, so a recurring happy-hour window is expressible. */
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
    private CheckoutService checkout;
    @Autowired
    private StatutoryDiscountService discounts;
    @Autowired
    private PayableOrderService payableOrders;
    @Autowired
    private ZeroPayOrderRelease zeroPay;
    @Autowired
    private PaymentCheckoutService payments;
    @Autowired
    private PromotionReservationService reservations;
    @Autowired
    private JwtService jwtService;
    @LocalServerPort
    private int port;

    private Api api;
    private UUID casaId;
    private UUID azulId;
    private TableResolution casaTable;
    private UUID mains;
    private UUID drinks;
    private UUID sisig;
    private UUID adobo;
    private UUID icedTea;
    private UUID feast;
    private UUID beer;
    private UUID riceGroup;
    private UUID garlic;
    private String casaAdmin;
    private String azulAdmin;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        api = new Api(port);
        casaId = restaurant("casa-verde", "Casa Verde");
        azulId = restaurant("casa-azul", "Casa Azul");
        casaTable = table(casaId, "Casa Verde", "casa-verde", "Table 7");
        mains = category(casaId, "Mains");
        drinks = category(casaId, "Drinks");
        sisig = product(casaId, mains, "Sisig", 18_000);
        adobo = product(casaId, mains, "Adobo", 15_000);
        icedTea = product(casaId, drinks, "Iced Tea", 5_000);
        feast = product(casaId, mains, "Feast", 100_000);
        beer = notStatutoryEligible(product(casaId, drinks, "Beer", 50_000));
        riceGroup = group(casaId, sisig, "Rice", 1, 1);
        option(casaId, riceGroup, "Plain", 0);
        garlic = option(casaId, riceGroup, "Garlic", 2_500);
        casaAdmin = token(casaId, "ADMIN");
        azulAdmin = token(azulId, "ADMIN");
    }

    // ------------------------------------------------------------------- what a promoted order stores

    @Test
    void anAutomaticPromotionIsStoredAsImmutableApplicationsAdjustmentsAndLineNetAmounts() {
        String promotionId = publish(percentage("Merienda 20", 2_000, null));

        PendingCheckout pending = start("req-automatic", new Line(adobo, 2, null, List.of()));

        assertThat(pending.totalCentavos()).as("what the diner owes, not the catalog gross").isEqualTo(24_000);
        assertThat(pending.calculation().grossCentavos()).isEqualTo(30_000);
        assertThat(pending.calculation().merchantDiscountCentavos()).isEqualTo(6_000);
        assertThat(pending.calculation().postPromotionGrossCentavos()).isEqualTo(24_000);
        assertThat(pending.calculation().payableCentavos()).isEqualTo(24_000);

        Map<String, Object> item = jdbc.queryForMap("select source, line_total_centavos, "
                + "merchant_discount_centavos, net_line_total_centavos from order_items where order_id = ?",
                pending.orderId());
        assertThat(item.get("source")).isEqualTo("CUSTOMER");
        assertThat(((Number) item.get("line_total_centavos")).longValue()).isEqualTo(30_000L);
        assertThat(((Number) item.get("merchant_discount_centavos")).longValue()).isEqualTo(6_000L);
        assertThat(((Number) item.get("net_line_total_centavos")).longValue()).isEqualTo(24_000L);

        Map<String, Object> application = jdbc.queryForMap("select promotion_id, revision_number, name, "
                + "promotion_type, activation_mode, promo_code, discount_centavos, position "
                + "from order_promotion_applications where order_id = ?", pending.orderId());
        assertThat(application.get("promotion_id")).isEqualTo(UUID.fromString(promotionId));
        assertThat(((Number) application.get("revision_number")).intValue()).isOne();
        assertThat(application.get("name")).isEqualTo("Merienda 20");
        assertThat(application.get("promotion_type")).isEqualTo("PERCENTAGE");
        assertThat(application.get("activation_mode")).isEqualTo("AUTOMATIC");
        assertThat(application.get("promo_code")).isNull();
        assertThat(((Number) application.get("discount_centavos")).longValue()).isEqualTo(6_000L);
        assertThat(((Number) application.get("position")).intValue()).isZero();

        assertThat(jdbc.queryForObject("select sum(discount_centavos) from order_promotion_adjustments "
                + "where order_id = ?", Long.class, pending.orderId())).isEqualTo(6_000L);
        assertThat(jdbc.queryForObject("select component_type from order_promotion_adjustments "
                + "where order_id = ?", String.class, pending.orderId())).isEqualTo("BASE");
        assertThat(jdbc.queryForObject("select promotion_policy_version from calculation_snapshots "
                + "where order_id = ?", String.class, pending.orderId())).isEqualTo(PromotionPolicy.VERSION);
        assertThat(jdbc.queryForObject("select calculation_version from calculation_snapshots where order_id = ?",
                String.class, pending.orderId())).isEqualTo("QUICKDISH_CALCULATION_3.0");
    }

    @Test
    void storedApplicationsAndAdjustmentsAreAppendOnly() {
        publish(percentage("Merienda 20", 2_000, null));
        PendingCheckout pending = start("req-immutable", new Line(adobo, 1, null, List.of()));

        assertThatThrownBy(() -> jdbc.update("update order_promotion_applications set discount_centavos = 1 "
                + "where order_id = ?", pending.orderId())).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("delete from order_promotion_applications where order_id = ?",
                pending.orderId())).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("update order_promotion_adjustments set discount_centavos = 1 "
                + "where order_id = ?", pending.orderId())).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("update order_items set merchant_discount_centavos = 0 "
                + "where order_id = ?", pending.orderId())).isInstanceOf(DataAccessException.class);
    }

    @Test
    void aMerchantDiscountThatIsNotFullyAllocatedCannotCommit() {
        publish(percentage("Merienda 20", 2_000, null));
        PendingCheckout pending = start("req-reconcile", new Line(adobo, 1, null, List.of()));

        assertThatThrownBy(() -> jdbc.update("delete from order_promotion_adjustments where order_id = ?",
                pending.orderId())).isInstanceOf(DataAccessException.class);
    }

    @Test
    void theOrderCarriesNoPromotionAtAllWhenTheRestaurantRunsNone() {
        PendingCheckout pending = start("req-none", new Line(adobo, 1, null, List.of()));

        assertThat(pending.totalCentavos()).isEqualTo(15_000);
        assertThat(pending.calculation().merchantDiscountCentavos()).isZero();
        assertThat(count("select count(*) from order_promotion_applications")).isZero();
        assertThat(count("select count(*) from promotion_reservations")).isZero();
        assertThat(count("select count(*) from order_promotion_adjustments")).isZero();
        assertThat(jdbc.queryForObject("select merchant_discount_centavos from calculation_snapshots "
                + "where order_id = ?", Long.class, pending.orderId())).isZero();
    }

    @Test
    void aPausedOrEndedCampaignIsNotAppliedAtCheckout() {
        String id = publish(percentage("Merienda 20", 2_000, null));
        assertThat(api.send("POST", PROMOTIONS + "/" + id + "/pause", casaAdmin,
                Map.of("expectedVersion", 1)).status()).isEqualTo(200);

        PendingCheckout pending = start("req-paused", new Line(adobo, 1, null, List.of()));

        assertThat(pending.calculation().merchantDiscountCentavos()).isZero();
    }

    // -------------------------------------------------------------------------------- codes and replays

    @Test
    void anEnteredCodeIsNormalizedAppliedAndStoredWithItsOrder() {
        publish(fixedCode("Welcome 100", "welcome100", 10_000));

        PendingCheckout pending = startRequest("req-code", " welcome100 ", item(adobo, 1));

        assertThat(pending.calculation().merchantDiscountCentavos()).isEqualTo(10_000);
        assertThat(jdbc.queryForObject("select promo_code from order_promotion_applications "
                + "where order_id = ?", String.class, pending.orderId())).isEqualTo("WELCOME100");
        assertThat(jdbc.queryForObject("select activation_mode from order_promotion_applications "
                + "where order_id = ?", String.class, pending.orderId())).isEqualTo("PROMO_CODE");
    }

    @Test
    void theSameRequestWithTheSameNormalizedCodeReplaysAndNeverEvaluatesAgain() {
        publish(fixedCode("Welcome 100", "WELCOME100", 10_000));
        PendingCheckout first = startRequest("req-replay", "WELCOME100", item(adobo, 1));

        jdbc.update("update products set price_centavos = 99_000 where id = ?", adobo);
        PendingCheckout again = startRequest("req-replay", " welcome100 ", item(adobo, 1));

        assertThat(again.replayed()).isTrue();
        assertThat(again.orderId()).isEqualTo(first.orderId());
        assertThat(again.orderToken()).isEqualTo(first.orderToken());
        assertThat(again.totalCentavos()).isEqualTo(first.totalCentavos());
        assertThat(again.calculation().merchantDiscountCentavos()).isEqualTo(10_000);
        assertThat(count("select count(*) from order_promotion_applications")).isEqualTo(1);
        assertThat(count("select count(*) from promotion_reservations")).isEqualTo(1);
    }

    @Test
    void theSameRequestIdWithAnotherCodeIsAConflict() {
        publish(fixedCode("Welcome 100", "WELCOME100", 10_000));
        startRequest("req-conflict", "WELCOME100", item(adobo, 1));

        assertThat(rejection(() -> startRequest("req-conflict", "SOMETHINGELSE", item(adobo, 1))).status())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(rejection(() -> startRequest("req-conflict", null, item(adobo, 1))).status())
                .as("dropping the code is also another request").isEqualTo(HttpStatus.CONFLICT);
        assertThat(count("select count(*) from orders")).isEqualTo(1);
    }

    @Test
    void aReplayAfterTheCampaignWasPausedStillReturnsTheOriginalOrderAndAmount() {
        String id = publish(percentage("Merienda 20", 2_000, null));
        PendingCheckout first = start("req-pause-replay", new Line(adobo, 1, null, List.of()));
        api.send("POST", PROMOTIONS + "/" + id + "/pause", casaAdmin, Map.of("expectedVersion", 1));

        PendingCheckout again = start("req-pause-replay", new Line(adobo, 1, null, List.of()));

        assertThat(again.replayed()).isTrue();
        assertThat(again.totalCentavos()).isEqualTo(first.totalCentavos());
        assertThat(again.calculation().merchantDiscountCentavos()).isEqualTo(3_000);
        assertThat(count("select count(*) from order_promotion_applications")).isEqualTo(1);
    }

    @Test
    void anotherRestaurantsCodeIsSimplyUnavailableAndDisclosesNothing() {
        publishAs(azulAdmin, fixedCode("Azul Voucher", "AZUL100", 10_000));

        PendingCheckout pending = startRequest("req-foreign-code", "AZUL100", item(adobo, 1));

        assertThat(pending.calculation().merchantDiscountCentavos()).isZero();
        assertThat(count("select count(*) from order_promotion_applications")).isZero();
    }

    @Test
    void anUnknownCodeDoesNotStopTheOrder() {
        PendingCheckout pending = startRequest("req-unknown-code", "NOPE", item(adobo, 1));

        assertThat(pending.totalCentavos()).isEqualTo(15_000);
        assertThat(pending.calculation().merchantDiscountCentavos()).isZero();
    }

    // ------------------------------------------------- one benefit on the eligible amount, never two

    /** V3: the two benefits are alternatives on the same eligible amount, so only one of them is granted. */
    @Test
    void aVerifiedClaimAndAMerchantPromotionGrantExactlyOneBenefitOnTheEligibleAmount() {
        publish(percentage("Merienda 10", 1_000, null));
        PendingCheckout pending = claimed("req-exclusive", StatutoryClaimType.SENIOR_CITIZEN,
                new Line(feast, 1, null, List.of()));

        verify(pending.orderId());

        Map<String, Object> snapshot = finalSnapshot(pending.orderId());
        assertThat(amount(snapshot, "vat_exempt_centavos") + amount(snapshot, "discount_centavos"))
                .as("the statutory benefit was granted").isEqualTo(28_571L);
        assertThat(amount(snapshot, "merchant_discount_centavos"))
                .as("and the campaign's discount is not also in the amount charged").isZero();
        assertThat(amount(snapshot, "eligible_gross_centavos"))
                .as("the benefit is taken from the undiscounted eligible amount").isEqualTo(100_000L);
        assertThat(amount(snapshot, "payable_centavos")).isEqualTo(amount(snapshot, "gross_centavos")
                - amount(snapshot, "merchant_discount_centavos") - amount(snapshot, "vat_exempt_centavos")
                - amount(snapshot, "discount_centavos"));
        Map<String, Object> selection = selection(pending.orderId(), false);
        assertThat(amount(selection, "merchant_discount_forgone_centavos")).isEqualTo(10_000L);
        assertThat(amount(selection, "kept_merchant_discount_centavos")).isZero();
    }

    /** V4, design E1: the deal pays less, so it is kept whole and no statutory benefit is granted. */
    @Test
    void aDealThatPaysLessThanTheStatutoryBenefitIsSelectedAndKeptWhole() {
        String promotionId = publish(percentage("Merienda 30", 3_000, null));
        PendingCheckout pending = claimed("req-merchant-wins", StatutoryClaimType.SENIOR_CITIZEN,
                new Line(feast, 1, null, List.of()));

        StatutoryDiscountService.ClaimView view = verify(pending.orderId());

        Map<String, Object> snapshot = finalSnapshot(pending.orderId());
        assertThat(amount(snapshot, "payable_centavos")).isEqualTo(70_000L);
        assertThat(amount(snapshot, "merchant_discount_centavos")).isEqualTo(30_000L);
        assertThat(amount(snapshot, "vat_exempt_centavos") + amount(snapshot, "discount_centavos")).isZero();
        Map<String, Object> selection = selection(pending.orderId(), false);
        assertThat(selection.get("selected_option")).isEqualTo("MERCHANT");
        assertThat(selection.get("selection_reason")).isEqualTo("MERCHANT_LOWER_PAYABLE");
        assertThat(amount(selection, "merchant_payable_centavos")).isEqualTo(70_000L);
        assertThat(amount(selection, "statutory_payable_centavos")).isEqualTo(71_429L);
        assertThat(amount(selection, "statutory_benefit_forgone_centavos")).isEqualTo(28_571L);
        assertThat(amount(selection, "kept_merchant_discount_centavos"))
                .as("the kept footprint of the statutory candidate, not the snapshot's merchant discount")
                .isZero();
        assertThat(view.selection().merchantPayableCentavos()).isEqualTo(70_000L);
        assertThat(view.selection().statutoryPayableCentavos()).isEqualTo(71_429L);
        assertThat(state(pending.orderId())).as("the campaign still redeems on payment").isEqualTo("RESERVED");
        assertThat(api.send("GET", PROMOTIONS + "/" + promotionId + "/analytics", casaAdmin, null)
                .<Number>json("$.totals.paidOrders").longValue()).isZero();
    }

    /** V5, design E2: the statutory benefit pays less, so the campaign is released rather than redeemed. */
    @Test
    void aSupersededDealIsReleasedWithoutEverBeingRedeemed() {
        String promotionId = publish(percentage("Merienda 10", 1_000, null));
        PendingCheckout pending = claimed("req-statutory-wins", StatutoryClaimType.SENIOR_CITIZEN,
                new Line(feast, 1, null, List.of()));
        assertThat(state(pending.orderId())).as("no capacity moves while the claim is pending")
                .isEqualTo("RESERVED");

        verify(pending.orderId());

        Map<String, Object> snapshot = finalSnapshot(pending.orderId());
        assertThat(amount(snapshot, "payable_centavos")).isEqualTo(71_429L);
        Map<String, Object> selection = selection(pending.orderId(), false);
        assertThat(selection.get("selected_option")).isEqualTo("STATUTORY");
        assertThat(selection.get("selection_reason")).isEqualTo("STATUTORY_LOWER_PAYABLE");
        assertThat(amount(selection, "merchant_payable_centavos")).isEqualTo(90_000L);
        assertThat(amount(selection, "statutory_payable_centavos")).isEqualTo(71_429L);
        Map<String, Object> reservation = jdbc.queryForMap("select state, release_reason, holds_capacity "
                + "from promotion_reservations where order_id = ?", pending.orderId());
        assertThat(reservation.get("state")).isEqualTo("RELEASED");
        assertThat(reservation.get("release_reason")).isEqualTo("SUPERSEDED");
        assertThat(api.send("GET", PROMOTIONS + "/" + promotionId + "/analytics", casaAdmin, null)
                .<Number>json("$.totals.paidOrders").longValue()).as("the order never counts as a redemption")
                .isZero();
        freeze(pending.orderId());
        assertNoFrozenSnapshotGrantsBothBenefits();
    }

    /** V6: equal payables select the statutory benefit, deterministically. */
    @Test
    void equalPayablesSelectTheStatutoryBenefit() {
        publish(fixedAmount("Bawas 285.71", 28_571, feast));
        PendingCheckout pending = claimed("req-tie", StatutoryClaimType.PWD,
                new Line(feast, 1, null, List.of()));

        verify(pending.orderId());

        Map<String, Object> selection = selection(pending.orderId(), false);
        assertThat(amount(selection, "merchant_payable_centavos")).isEqualTo(71_429L);
        assertThat(amount(selection, "statutory_payable_centavos")).isEqualTo(71_429L);
        assertThat(selection.get("selected_option")).isEqualTo("STATUTORY");
        assertThat(selection.get("selection_reason")).isEqualTo("EQUAL_PAYABLE_STATUTORY_PREFERRED");
        assertThat(amount(finalSnapshot(pending.orderId()), "payable_centavos")).isEqualTo(71_429L);
    }

    /** V8, design E3: a deal on a line the benefit cannot reach is kept alongside it. */
    @Test
    void aDealOnANonEligibleLineIsKeptAlongsideTheStatutoryBenefit() {
        publish(fixedAmount("Beer 50", 5_000, beer));
        PendingCheckout pending = claimed("req-per-line", StatutoryClaimType.SENIOR_CITIZEN,
                new Line(feast, 1, null, List.of()), new Line(beer, 1, null, List.of()));

        verify(pending.orderId());

        Map<String, Object> snapshot = finalSnapshot(pending.orderId());
        assertThat(amount(snapshot, "gross_centavos")).isEqualTo(150_000L);
        assertThat(amount(snapshot, "merchant_discount_centavos")).isEqualTo(5_000L);
        assertThat(amount(snapshot, "vat_exempt_centavos")).isEqualTo(10_714L);
        assertThat(amount(snapshot, "discount_centavos")).isEqualTo(17_857L);
        assertThat(amount(snapshot, "payable_centavos")).isEqualTo(116_429L);
        Map<String, Object> selection = selection(pending.orderId(), false);
        assertThat(selection.get("selected_option")).isEqualTo("STATUTORY");
        assertThat(amount(selection, "kept_merchant_discount_centavos"))
                .as("here the kept footprint and the snapshot's merchant discount do coincide")
                .isEqualTo(5_000L);
        assertThat(amount(selection, "merchant_discount_forgone_centavos")).isZero();
        assertThat(state(pending.orderId())).as("nothing was superseded").isEqualTo("RESERVED");
        freeze(pending.orderId());
        assertNoFrozenSnapshotGrantsBothBenefits();
    }

    /** V9, design E4: a free reward line is out of the benefit's reach, and the purchased line still gets it. */
    @Test
    void aFreeRewardLineIsExcludedAndTheStatutoryBenefitStillApplies() {
        publish(freeItem("Free Iced Tea", icedTea, 1, 20_000));
        PendingCheckout pending = claimed("req-free-reward", StatutoryClaimType.SENIOR_CITIZEN,
                new Line(feast, 1, null, List.of()));

        verify(pending.orderId());

        Map<String, Object> snapshot = finalSnapshot(pending.orderId());
        assertThat(amount(snapshot, "gross_centavos")).isEqualTo(105_000L);
        assertThat(amount(snapshot, "merchant_discount_centavos")).as("the free item stays free").isEqualTo(5_000L);
        assertThat(amount(snapshot, "payable_centavos")).isEqualTo(71_429L);
        Map<String, Object> selection = selection(pending.orderId(), false);
        assertThat(selection.get("selected_option")).isEqualTo("STATUTORY");
        assertThat(((Number) selection.get("excluded_reward_line_count")).intValue()).isOne();
        assertThat(state(pending.orderId())).as("its capacity still redeems").isEqualTo("RESERVED");
    }

    /** V9, design E5: a Buy X Get Y on the only eligible line leaves no statutory benefit to grant. */
    @Test
    void aBuyOneGetOneOnTheOnlyEligibleLineLeavesNoStatutoryBenefit() {
        publish(buyXGetY("Pizza Tuesday", adobo, 1, 1, "REWARD_PRODUCT", 10_000));
        PendingCheckout pending = claimed("req-bogo-claim", StatutoryClaimType.PWD,
                new Line(adobo, 2, null, List.of()));

        verify(pending.orderId());

        Map<String, Object> snapshot = finalSnapshot(pending.orderId());
        assertThat(amount(snapshot, "merchant_discount_centavos")).isEqualTo(15_000L);
        assertThat(amount(snapshot, "vat_exempt_centavos") + amount(snapshot, "discount_centavos")).isZero();
        assertThat(amount(snapshot, "payable_centavos")).isEqualTo(15_000L);
        Map<String, Object> selection = selection(pending.orderId(), false);
        assertThat(selection.get("selected_option")).isEqualTo("MERCHANT");
        assertThat(selection.get("selection_reason")).isEqualTo("NO_STATUTORY_BENEFIT");
        assertThat(((Number) selection.get("excluded_reward_line_count")).intValue()).isOne();
        assertThat(amount(selection, "statutory_benefit_forgone_centavos"))
                .as("there was no benefit to forgo").isZero();
        assertThat(state(pending.orderId())).isEqualTo("RESERVED");
    }

    /** V26: both snapshot writers name the promotion policy that priced the order. */
    @Test
    void bothSnapshotWritersNameThePromotionPolicyOfAPromotedClaimedOrder() {
        publish(fixedAmount("Beer 50", 5_000, beer));
        PendingCheckout pending = claimed("req-policy-named", StatutoryClaimType.SENIOR_CITIZEN,
                new Line(feast, 1, null, List.of()), new Line(beer, 1, null, List.of()));

        verify(pending.orderId());

        List<Map<String, Object>> snapshots = jdbc.queryForList("select provisional, "
                + "promotion_policy_version, merchant_discount_centavos from calculation_snapshots "
                + "where order_id = ? and claim_id is not null order by provisional desc", pending.orderId());
        assertThat(snapshots).hasSize(2);
        assertThat(snapshots).allSatisfy(snapshot -> {
            assertThat(snapshot.get("promotion_policy_version")).isEqualTo(PromotionPolicy.VERSION);
            assertThat(((Number) snapshot.get("merchant_discount_centavos")).longValue()).isEqualTo(5_000L);
        });
        assertThat(count("select count(*) from order_discount_selections where order_id = ?",
                pending.orderId())).isEqualTo(2);
    }

    /** V26: and a claimed order with no campaign at all names none, on either snapshot. */
    @Test
    void neitherSnapshotOfAnUnpromotedClaimedOrderNamesAPromotionPolicy() {
        PendingCheckout pending = claimed("req-no-policy", StatutoryClaimType.PWD,
                new Line(feast, 1, null, List.of()));

        verify(pending.orderId());

        List<Map<String, Object>> snapshots = jdbc.queryForList("select promotion_policy_version, "
                + "merchant_discount_centavos from calculation_snapshots where order_id = ? "
                + "and claim_id is not null", pending.orderId());
        assertThat(snapshots).hasSize(2);
        assertThat(snapshots).allSatisfy(snapshot -> {
            assertThat(snapshot.get("promotion_policy_version")).isNull();
            assertThat(((Number) snapshot.get("merchant_discount_centavos")).longValue()).isZero();
        });
        assertThat(amount(finalSnapshot(pending.orderId()), "payable_centavos")).isEqualTo(71_429L);
    }

    @Test
    void rejectingAStatutoryClaimRemovesOnlyTheStatutoryBenefit() {
        publish(percentage("Merienda 20", 2_000, null));
        StartCheckoutCommand.StatutoryClaim claim = new StartCheckoutCommand.StatutoryClaim(
                StatutoryClaimType.PWD, "Maria Santos", "PWD_ID", "PWD-87654321");
        PendingCheckout pending = checkout.start(new StartCheckoutCommand(casaTable, key("req-rejected"),
                new CheckoutItems(List.of(new Line(adobo, 1, null, List.of()))), claim));
        UUID claimId = jdbc.queryForObject("select id from statutory_claims where order_id = ?", UUID.class,
                pending.orderId());

        discounts.reject(new TenantId(casaId), claimId, 0, UUID.randomUUID(), "ID could not be verified");

        Map<String, Object> snapshot = jdbc.queryForMap("select gross_centavos, merchant_discount_centavos, "
                + "post_promotion_gross_centavos, vat_exempt_centavos, discount_centavos, payable_centavos, "
                + "promotion_policy_version from calculation_snapshots where order_id = ? "
                + "and claim_status = 'REJECTED'", pending.orderId());
        assertThat(((Number) snapshot.get("gross_centavos")).longValue()).isEqualTo(15_000L);
        assertThat(((Number) snapshot.get("merchant_discount_centavos")).longValue()).isEqualTo(3_000L);
        assertThat(((Number) snapshot.get("post_promotion_gross_centavos")).longValue()).isEqualTo(12_000L);
        assertThat(((Number) snapshot.get("vat_exempt_centavos")).longValue()).isZero();
        assertThat(((Number) snapshot.get("discount_centavos")).longValue()).isZero();
        assertThat(((Number) snapshot.get("payable_centavos")).longValue()).isEqualTo(12_000L);
        assertThat(snapshot.get("promotion_policy_version")).isEqualTo(PromotionPolicy.VERSION);
        assertThat(count("select count(*) from order_promotion_applications where order_id = ?",
                pending.orderId())).isEqualTo(1);
        // V7: rejection grants the campaign the order was sold with, in full, and releases nothing.
        assertThat(state(pending.orderId())).isEqualTo("RESERVED");
        Map<String, Object> selection = selection(pending.orderId(), false);
        assertThat(selection.get("selected_option")).isEqualTo("MERCHANT");
        assertThat(selection.get("selection_reason")).isEqualTo("CLAIM_REJECTED");
        assertThat(amount(selection, "merchant_discount_forgone_centavos")).isZero();
    }

    @Test
    void aPromotedOrderIsSentToTheProviderAsOnePositiveAggregateLine() {
        publish(percentage("Merienda 20", 2_000, null));
        PendingCheckout pending = start("req-provider", new Line(sisig, 1, null, List.of(garlic)),
                new Line(adobo, 1, null, List.of()));

        PayableOrder payable = payableOrders.freezeForPayment(new TenantId(casaId), pending.orderId())
                .orElseThrow();

        assertThat(payable.totalCentavos()).isEqualTo(payable.lines().stream()
                .mapToLong(line -> line.unitAmountCentavos() * line.quantity()).sum());
        assertThat(payable.lines()).singleElement().satisfies(line -> {
            assertThat(line.quantity()).isOne();
            assertThat(line.unitAmountCentavos()).isPositive().isEqualTo(payable.totalCentavos());
        });
        assertThat(payable.merchantDiscountCentavos()).isPositive();
    }

    // --------------------------------------------------------------------------------- reward lines

    @Test
    void aFreeItemRewardIsStoredAsItsOwnLabelledLineAndGivenAway() {
        String id = publish(freeItem("Free Iced Tea", icedTea, 1, 20_000));

        PendingCheckout pending = start("req-free-item", new Line(adobo, 2, null, List.of()));

        assertThat(pending.totalCentavos()).as("the free item costs the diner nothing").isEqualTo(30_000);
        assertThat(pending.calculation().grossCentavos()).isEqualTo(35_000);
        assertThat(pending.calculation().merchantDiscountCentavos()).isEqualTo(5_000);
        assertThat(pending.calculation().payableCentavos()).isEqualTo(30_000);
        List<Map<String, Object>> items = jdbc.queryForList("select source, product_id, quantity, "
                + "line_total_centavos, merchant_discount_centavos, net_line_total_centavos, "
                + "reward_promotion_id, reward_promotion_name from order_items where order_id = ? "
                + "order by position", pending.orderId());
        assertThat(items).hasSize(2);
        Map<String, Object> reward = items.get(1);
        assertThat(reward.get("source")).isEqualTo("PROMOTION_REWARD");
        assertThat(reward.get("product_id")).isEqualTo(icedTea);
        assertThat(((Number) reward.get("line_total_centavos")).longValue()).isEqualTo(5_000L);
        assertThat(((Number) reward.get("merchant_discount_centavos")).longValue()).isEqualTo(5_000L);
        assertThat(((Number) reward.get("net_line_total_centavos")).longValue()).isZero();
        assertThat(reward.get("reward_promotion_id")).isEqualTo(UUID.fromString(id));
        assertThat(reward.get("reward_promotion_name")).isEqualTo("Free Iced Tea");
    }

    @Test
    void aBuyOneGetOneRewardDiscountsTheDinersOwnSecondUnit() {
        publish(buyXGetY("Pizza Tuesday", adobo, 1, 1, "REWARD_PRODUCT", 10_000));

        PendingCheckout pending = start("req-bogo", new Line(adobo, 2, null, List.of()));

        assertThat(pending.totalCentavos()).isEqualTo(15_000);
        assertThat(pending.calculation().grossCentavos()).isEqualTo(30_000);
        assertThat(pending.calculation().merchantDiscountCentavos()).isEqualTo(15_000);
        assertThat(count("select count(*) from order_items where order_id = ?", pending.orderId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("select source from order_items where order_id = ?", String.class,
                pending.orderId())).isEqualTo("CUSTOMER");
    }

    // ----------------------------------------------------------------------------------- zero pay

    @Test
    void aPromotionThatCoversTheWholeOrderReleasesItWithoutAnyPayment() {
        publish(percentage("Buong Order", 10_000, null));
        PendingCheckout pending = start("req-zero-pay", new Line(adobo, 1, null, List.of()));

        assertThat(pending.calculation().payableCentavos()).isZero();
        payableOrders.freezeForPayment(new TenantId(casaId), pending.orderId());

        zeroPay.confirm(new TenantId(casaId), pending.orderId());

        assertThat(jdbc.queryForObject("select status from orders where id = ?", String.class, pending.orderId()))
                .isEqualTo("NEW");
        assertThat(jdbc.queryForList("select status from order_status_events where order_id = ? "
                + "order by sequence", String.class, pending.orderId()))
                .containsExactly("AWAITING_PAYMENT", "NEW");
        assertThat(count("select count(*) from payments")).isZero();
        assertThat(jdbc.queryForObject("select state from promotion_reservations where order_id = ?", String.class,
                pending.orderId())).isEqualTo("REDEEMED");

        zeroPay.confirm(new TenantId(casaId), pending.orderId());
        assertThat(jdbc.queryForList("select status from order_status_events where order_id = ?", String.class,
                pending.orderId())).hasSize(2);
        assertThat(count("select count(*) from promotion_reservations where order_id = ? and state = 'REDEEMED'",
                pending.orderId())).isEqualTo(1);
    }

    @Test
    void aCancelledZeroPayOrderIsRefusedByThePaymentStartRatherThanConfirmedAgain() {
        publish(percentage("Buong Order", 10_000, null));
        PendingCheckout pending = start("req-zero-pay-cancelled", new Line(adobo, 1, null, List.of()));
        payableOrders.freezeForPayment(new TenantId(casaId), pending.orderId());
        cancelOrder(pending.orderId());

        // Nothing else would catch it: a zero-pay order has no payment row for the closed-payment branch to read.
        ApiProblemException refused = rejection(() ->
                payments.startExisting(new TenantId(casaId), pending.orderId()));

        assertThat(refused.status()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(refused.problemCode()).isEqualTo("order-cancelled");
        assertThat(jdbc.queryForObject("select status from orders where id = ?", String.class, pending.orderId()))
                .isEqualTo("CANCELLED");
        assertThat(count("select count(*) from payments")).isZero();
        assertThat(jdbc.queryForList("select status from order_status_events where order_id = ? order by sequence",
                String.class, pending.orderId())).containsExactly("AWAITING_PAYMENT", "CANCELLED");
    }

    @Test
    void anOrderThatIsFreeWithoutAnyPromotionIsNotReleasedThroughTheZeroPayPath() {
        UUID water = product(casaId, drinks, "Water", 0);
        PendingCheckout pending = start("req-free-catalog", new Line(water, 1, null, List.of()));
        payableOrders.freezeForPayment(new TenantId(casaId), pending.orderId());

        assertThat(rejection(() -> zeroPay.confirm(new TenantId(casaId), pending.orderId())).status())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(jdbc.queryForObject("select status from orders where id = ?", String.class, pending.orderId()))
                .isEqualTo("AWAITING_PAYMENT");
    }

    // ------------------------------------------------------------------------- limits at checkout

    @Test
    void theLastRedemptionIsHeldByTheOrderThatTookItAndTheNextOrderDoesNotGetIt() {
        String id = publish(limited(percentage("Unang Isa", 2_000, null), 1L, null));

        PendingCheckout first = start("req-limit-1", new Line(adobo, 1, null, List.of()));
        assertThat(first.calculation().merchantDiscountCentavos()).isEqualTo(3_000);

        PendingCheckout second = start("req-limit-2", new Line(adobo, 1, null, List.of()));

        assertThat(second.calculation().merchantDiscountCentavos())
                .as("the hold is counted as used, so the campaign is no longer live").isZero();
        assertThat(count("select count(*) from promotion_reservations")).isEqualTo(1);
        PromotionReservationService.PromotionUsage usage = reservations.usage(new TenantId(casaId),
                UUID.fromString(id));
        assertThat(usage.reservedRedemptions()).isOne();
        assertThat(usage.redeemedRedemptions()).isZero();
        assertThat(usage.reservedDiscountCentavos()).isEqualTo(3_000);
        assertThat(usage.exhausted(1L, null)).isTrue();
    }

    @Test
    void anExhaustedCampaignIsNotEvenOfferedToTheNextDiner() {
        publish(limited(percentage("Unang Isa", 2_000, null), 1L, null));
        start("req-exhausted-1", new Line(adobo, 1, null, List.of()));
        publish(percentage("Always On", 1_000, null));

        PendingCheckout second = start("req-exhausted-2", new Line(adobo, 1, null, List.of()));

        assertThat(second.calculation().merchantDiscountCentavos()).as("only the campaign with room left applies")
                .isEqualTo(1_500);
        assertThat(jdbc.queryForObject("select name from order_promotion_applications where order_id = ?",
                String.class, second.orderId())).isEqualTo("Always On");
    }

    @Test
    void aBudgetCeilingIsCountedInCentavosAndIsNeverOversubscribed() {
        String id = publish(limited(percentage("Budget", 2_000, null), null, 3_000L));

        start("req-budget-1", new Line(adobo, 1, null, List.of()));
        PendingCheckout second = start("req-budget-2", new Line(adobo, 1, null, List.of()));

        assertThat(second.calculation().merchantDiscountCentavos()).isZero();
        assertThat(reservations.usage(new TenantId(casaId), UUID.fromString(id)).reservedDiscountCentavos())
                .isEqualTo(3_000);
    }

    @Test
    void anUnlimitedCampaignStillLeavesACompleteRedemptionLedgerWithoutHoldingCapacity() {
        publish(percentage("Walang Hanggan", 1_000, null));

        PendingCheckout pending = start("req-unlimited", new Line(adobo, 1, null, List.of()));

        Map<String, Object> reservation = jdbc.queryForMap("select state, holds_capacity, discount_centavos "
                + "from promotion_reservations where order_id = ?", pending.orderId());
        assertThat(reservation.get("state")).isEqualTo("RESERVED");
        assertThat(reservation.get("holds_capacity")).isEqualTo(false);
        assertThat(((Number) reservation.get("discount_centavos")).longValue()).isEqualTo(1_500L);
    }

    // ---------------------------------------------------------------------------------- helpers

    private PendingCheckout start(String keyLabel, Line... lines) {
        return checkout.start(new StartCheckoutCommand(casaTable, key(keyLabel), new CheckoutItems(List.of(lines))));
    }

    /** A checkout carrying a statutory claim, which is what makes the order comparable in the first place. */
    private PendingCheckout claimed(String keyLabel, StatutoryClaimType type, Line... lines) {
        StartCheckoutCommand.StatutoryClaim claim = new StartCheckoutCommand.StatutoryClaim(type,
                "Juan Dela Cruz", "NCSC", "NCSC-12345678");
        return checkout.start(new StartCheckoutCommand(casaTable, key(keyLabel),
                new CheckoutItems(List.of(lines)), claim));
    }

    private StatutoryDiscountService.ClaimView verify(UUID orderId) {
        UUID claimId = jdbc.queryForObject("select id from statutory_claims where order_id = ?", UUID.class,
                orderId);
        return discounts.verify(new TenantId(casaId), claimId, 0, UUID.randomUUID());
    }

    /** The non-provisional snapshot a claim decision wrote, which is the one the diner is charged against. */
    private Map<String, Object> finalSnapshot(UUID orderId) {
        return jdbc.queryForMap("select * from calculation_snapshots where order_id = ? and not provisional",
                orderId);
    }

    private Map<String, Object> selection(UUID orderId, boolean provisional) {
        return jdbc.queryForMap("select * from order_discount_selections where order_id = ? and provisional = ?",
                orderId, provisional);
    }

    private static long amount(Map<String, Object> row, String column) {
        return ((Number) row.get(column)).longValue();
    }

    private String state(UUID orderId) {
        return jdbc.queryForObject("select state from promotion_reservations where order_id = ?", String.class,
                orderId);
    }

    private void freeze(UUID orderId) {
        payableOrders.freezeForPayment(new TenantId(casaId), orderId);
    }

    /**
     * Design 17's V21 query: a frozen snapshot that granted a statutory benefit records exactly the merchant
     * discount of the applications that were not superseded. A row here is the stacking this release removes.
     */
    private void assertNoFrozenSnapshotGrantsBothBenefits() {
        assertThat(count("""
                select count(*)
                  from calculation_snapshots s
                  join orders o
                    on o.restaurant_id = s.restaurant_id and o.frozen_calculation_snapshot_id = s.id
                 where s.vat_exempt_centavos + s.discount_centavos > 0
                   and s.merchant_discount_centavos <> (
                       select coalesce(sum(a.discount_centavos), 0)
                         from order_promotion_applications a
                         join promotion_reservations r
                           on r.restaurant_id = a.restaurant_id and r.order_id = a.order_id
                              and r.application_id = a.id
                        where a.restaurant_id = o.restaurant_id and a.order_id = o.id
                          and not (r.state = 'RELEASED' and r.release_reason = 'SUPERSEDED'))
                """)).as("a snapshot that granted a statutory benefit and still counted a superseded deal")
                .isZero();
    }

    /**
     * A checkout as the public route builds it, so the code the diner typed is normalised by the request layer and
     * the stored request fingerprint sees exactly the normalised value.
     */
    private PendingCheckout startRequest(String keyLabel, String promoCode, CheckoutRequest.ItemRequest... items) {
        return checkout.start(new CheckoutRequest(key(keyLabel), List.of(items), null, promoCode)
                .toCommand(casaTable));
    }

    private static CheckoutRequest.ItemRequest item(UUID productId, int quantity) {
        return new CheckoutRequest.ItemRequest(productId, quantity, null, List.of());
    }

    private static UUID key(String label) {
        return UUID.nameUUIDFromBytes(label.getBytes(StandardCharsets.UTF_8));
    }

    private static ApiProblemException rejection(Runnable action) {
        return (ApiProblemException) assertThatThrownBy(action::run).isInstanceOf(ApiProblemException.class)
                .actual();
    }

    private String publish(Map<String, Object> request) {
        return publishAs(casaAdmin, request);
    }

    private String publishAs(String token, Map<String, Object> request) {
        Response created = api.send("POST", PROMOTIONS, token, request);
        assertThat(created.status()).as(created.body()).isEqualTo(201);
        String id = created.json("$.id");
        Response published = api.send("POST", PROMOTIONS + "/" + id + "/publish", token,
                Map.of("expectedVersion", 0));
        assertThat(published.status()).as(published.body()).isEqualTo(200);
        return id;
    }

    private Map<String, Object> draft(String name, String type) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("type", type);
        body.put("activation", "AUTOMATIC");
        body.put("code", null);
        body.put("stacking", "COMPATIBLE");
        body.put("priority", 100);
        body.put("startsAt", NOW.minusSeconds(3_600).toString());
        body.put("endsAt", NOW.plusSeconds(86_400).toString());
        body.put("minimumSpendCentavos", 0);
        body.put("includeAddOns", false);
        body.put("targets", List.of());
        body.put("schedules", List.of());
        body.put("usageLimits", limits(null, null));
        body.put("compliance", compliance());
        return body;
    }

    private Map<String, Object> percentage(String name, int basisPoints, Long maximumDiscount) {
        Map<String, Object> body = draft(name, "PERCENTAGE");
        body.put("reward", reward(reward -> {
            reward.put("percentageBasisPoints", basisPoints);
            reward.put("maximumDiscountCentavos", maximumDiscount);
        }));
        return body;
    }

    /** An automatic fixed-amount campaign aimed at one product, so its discount lands on that line alone. */
    private Map<String, Object> fixedAmount(String name, long amount, UUID targetProductId) {
        Map<String, Object> body = draft(name, "FIXED_AMOUNT");
        body.put("reward", reward(reward -> reward.put("fixedDiscountCentavos", amount)));
        body.put("targets", List.of(Map.of("purpose", "INCLUDE", "type", "PRODUCT",
                "targetId", targetProductId.toString())));
        return body;
    }

    private Map<String, Object> fixedCode(String name, String code, long amount) {
        Map<String, Object> body = draft(name, "FIXED_AMOUNT");
        body.put("activation", "PROMO_CODE");
        body.put("code", code);
        body.put("reward", reward(reward -> reward.put("fixedDiscountCentavos", amount)));
        return body;
    }

    private Map<String, Object> freeItem(String name, UUID rewardProductId, int quantity, long minimumSpend) {
        Map<String, Object> body = draft(name, "FREE_ITEM");
        body.put("minimumSpendCentavos", minimumSpend);
        body.put("reward", reward(reward -> {
            reward.put("rewardProductId", rewardProductId.toString());
            reward.put("rewardQuantity", quantity);
        }));
        return body;
    }

    private Map<String, Object> buyXGetY(String name, UUID rewardProductId, int buy, int get, String qualifierScope,
            int rewardBasisPoints) {
        Map<String, Object> body = draft(name, "BUY_X_GET_Y");
        body.put("reward", reward(reward -> {
            reward.put("buyQuantity", buy);
            reward.put("qualifierScope", qualifierScope);
            reward.put("rewardQuantity", get);
            reward.put("rewardProductId", rewardProductId == null ? null : rewardProductId.toString());
            reward.put("rewardDiscountBasisPoints", rewardBasisPoints);
        }));
        return body;
    }

    private static Map<String, Object> limited(Map<String, Object> request, Long maximumRedemptions,
            Long maximumBudget) {
        request.put("usageLimits", limits(maximumRedemptions, maximumBudget));
        return request;
    }

    private static Map<String, Object> limits(Long maximumRedemptions, Long maximumBudget) {
        Map<String, Object> limits = new LinkedHashMap<>();
        limits.put("maximumRedemptions", maximumRedemptions);
        limits.put("maximumBudgetCentavos", maximumBudget);
        return limits;
    }

    private static Map<String, Object> reward(java.util.function.Consumer<Map<String, Object>> fields) {
        Map<String, Object> reward = new LinkedHashMap<>();
        reward.put("percentageBasisPoints", null);
        reward.put("fixedDiscountCentavos", null);
        reward.put("maximumDiscountCentavos", null);
        reward.put("buyQuantity", null);
        reward.put("qualifierScope", null);
        reward.put("rewardQuantity", null);
        reward.put("rewardProductId", null);
        reward.put("rewardDiscountBasisPoints", null);
        reward.put("bundlePriceCentavos", null);
        reward.put("bundleGroups", null);
        fields.accept(reward);
        return reward;
    }

    private static Map<String, Object> compliance() {
        Map<String, Object> compliance = new LinkedHashMap<>();
        compliance.put("permitRequirement", "NOT_SURE");
        compliance.put("agency", null);
        compliance.put("permitNumber", null);
        compliance.put("validFrom", null);
        compliance.put("validUntil", null);
        return compliance;
    }

    private int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    /** Cancels one order the way the staff route leaves it: the status and one more timeline entry. */
    private void cancelOrder(UUID orderId) {
        jdbc.update("update orders set status = 'CANCELLED', version = version + 1, updated_at = now() "
                + "where id = ?", orderId);
        jdbc.update("insert into order_status_events (id, restaurant_id, order_id, sequence, status, occurred_at) "
                + "select ?, restaurant_id, id, (select count(*) + 1 from order_status_events where order_id = ?), "
                + "'CANCELLED', now() from orders where id = ?", UUID.randomUUID(), orderId, orderId);
    }

    private UUID restaurant(String slug, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, ?, true)", id, slug, name);
        return id;
    }

    private TableResolution table(UUID restaurantId, String restaurantName, String slug, String label) {
        UUID tableId = UUID.randomUUID();
        jdbc.update("insert into dining_tables (id, restaurant_id, label, scene_token_hash, "
                + "scene_token_key_version, scene_token_nonce, scene_token_ciphertext) "
                + "values (?, ?, ?, sha256(gen_random_uuid()::text::bytea), 1, "
                + "decode('000000000000000000000000', 'hex'), '\\x01'::bytea)", tableId, restaurantId, label);
        UUID chairId = UUID.randomUUID();
        jdbc.update("insert into dining_chairs (id, restaurant_id, table_id, label, display_order, "
                + "ordering_enabled, scene_token_hash, scene_token_key_version, scene_token_nonce, "
                + "scene_token_ciphertext, scene_token_issued_at) values (?, ?, ?, 'Chair 01', 0, true, "
                + "sha256(gen_random_uuid()::text::bytea), 1, decode('000000000000000000000000', 'hex'), "
                + "'\\x01'::bytea, now())", chairId, restaurantId, tableId);
        return new TableResolution(new TenantId(restaurantId), tableId, label, chairId, "Chair 01", true,
                restaurantName, slug);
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

    /** A product no statutory benefit reaches, so a deal on its line competes with nothing. */
    private UUID notStatutoryEligible(UUID productId) {
        jdbc.update("update products set statutory_discount_eligible = false where id = ?", productId);
        return productId;
    }

    private UUID group(UUID restaurantId, UUID productId, String name, int min, int max) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into modifier_groups (id, restaurant_id, product_id, name, min_selections, "
                + "max_selections, display_position) values (?, ?, ?, ?, ?, ?, 0)",
                id, restaurantId, productId, name, min, max);
        return id;
    }

    private UUID option(UUID restaurantId, UUID groupId, String name, long delta) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into modifier_options (id, restaurant_id, group_id, name, price_delta_centavos, "
                + "display_position, available) values (?, ?, ?, ?, ?, 0, true)",
                id, restaurantId, groupId, name, delta);
        return id;
    }

    private String token(UUID restaurantId, String... roles) {
        return StaffTestTokens.issueFor(jwtService, jdbc, restaurantId, List.of(roles));
    }

    private record Response(int status, String body) {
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

        private Response send(String method, String path, String token, Object body) {
            try {
                String json = body == null ? null : JSON.writeValueAsString(body);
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
                return new Response(response.statusCode(), response.body());
            } catch (Exception exception) {
                throw new IllegalStateException(exception);
            }
        }
    }
}
