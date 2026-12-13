package ph.quickdish.api.promotion;

import static org.assertj.core.api.Assertions.assertThat;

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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.ordering.CheckoutItems;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.ordering.CheckoutItems.Line;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.ordering.CheckoutService;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.ordering.OrderPaymentRelease;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.ordering.PayableOrderService;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.ordering.PendingCheckout;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.ordering.StartCheckoutCommand;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.ordering.ZeroPayOrderRelease;
import tools.jackson.databind.json.JsonMapper;

/**
 * Attributable promotion analytics against a real PostgreSQL: which orders count, which never do, how the merchant
 * and statutory layers stay apart, what reconciles, and what one restaurant may never see of another's.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
@Import(PromotionAnalyticsIT.FixedClockConfig.class)
class PromotionAnalyticsIT {

    private static final String PROMOTIONS = "/api/staff/v1/promotions";
    /** 2026-12-01T14:00 in Manila, so a local day window is unambiguous. */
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
    private PayableOrderService payableOrders;
    @Autowired
    private ZeroPayOrderRelease zeroPay;
    @Autowired
    private ph.quickdish.api.discount.StatutoryDiscountService discounts;
    @Autowired
    private OrderPaymentRelease release;
    @Autowired
    private PromotionReservationService reservations;
    @Autowired
    private TransactionTemplate transaction;
    @Autowired
    private JwtService jwtService;
    @LocalServerPort
    private int port;

    private Api api;
    private UUID casaId;
    private UUID azulId;
    private TableResolution casaTable;
    private TableResolution otherTable;
    private UUID mains;
    private UUID adobo;
    private UUID sisig;
    private UUID feast;
    private UUID beer;
    private String casaAdmin;
    private String casaKitchen;
    private String azulAdmin;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        api = new Api(port);
        casaId = restaurant("casa-verde", "Casa Verde");
        azulId = restaurant("casa-azul", "Casa Azul");
        casaTable = table(casaId, "Casa Verde", "casa-verde", "Table 7");
        otherTable = table(casaId, "Casa Verde", "casa-verde", "Table 8");
        mains = category(casaId, "Mains");
        adobo = product(casaId, mains, "Adobo", 15_000);
        sisig = product(casaId, mains, "Sisig", 18_000);
        feast = product(casaId, mains, "Feast", 100_000);
        beer = notStatutoryEligible(product(casaId, mains, "Beer", 50_000));
        casaAdmin = token(casaId, "ADMIN");
        casaKitchen = token(casaId, "KITCHEN");
        azulAdmin = token(azulId, "ADMIN");
    }

    @Test
    void anUnusedCampaignReportsZeroesRatherThanFailing() {
        String id = publish(percentage("Merienda 20", 2_000));

        Response analytics = api.get(PROMOTIONS + "/" + id + "/analytics", casaAdmin);

        assertThat(analytics.status()).as(analytics.body()).isEqualTo(200);
        assertThat(analytics.header("Cache-Control")).contains("no-store");
        assertThat(analytics.<String>json("$.name")).isEqualTo("Merienda 20");
        assertThat(analytics.<Number>json("$.totals.paidOrders").longValue()).isZero();
        assertThat(analytics.<Number>json("$.totals.catalogGrossCentavos").longValue()).isZero();
        assertThat(analytics.<Number>json("$.totals.averagePaidOrderCentavos").longValue()).isZero();
        assertThat(analytics.<List<Object>>json("$.revisions")).isEmpty();
        assertThat(analytics.<List<Object>>json("$.products")).isEmpty();
        assertThat(analytics.<List<Object>>json("$.tables")).isEmpty();
    }

    @Test
    void onlyRedeemedOrdersCountAndEveryTotalReconciles() {
        String id = publish(percentage("Merienda 20", 2_000));
        payAndRedeem(start("req-paid-1", casaTable, new Line(adobo, 2, null, List.of())));
        payAndRedeem(start("req-paid-2", otherTable, new Line(sisig, 1, null, List.of())));
        // Still holding capacity: a checkout nobody paid for is invisible here.
        start("req-unpaid", casaTable, new Line(adobo, 1, null, List.of()));

        Response analytics = api.get(PROMOTIONS + "/" + id + "/analytics", casaAdmin);

        assertThat(analytics.<Number>json("$.totals.paidOrders").longValue()).isEqualTo(2L);
        long catalogGross = 30_000 + 18_000;
        long merchantDiscount = 6_000 + 3_600;
        assertThat(analytics.<Number>json("$.totals.catalogGrossCentavos").longValue()).isEqualTo(catalogGross);
        assertThat(analytics.<Number>json("$.totals.promotionDiscountCentavos").longValue())
                .isEqualTo(merchantDiscount);
        assertThat(analytics.<Number>json("$.totals.merchantDiscountCentavos").longValue())
                .isEqualTo(merchantDiscount);
        assertThat(analytics.<Number>json("$.totals.salesAfterMerchantPromotionCentavos").longValue())
                .isEqualTo(catalogGross - merchantDiscount);
        assertThat(analytics.<Number>json("$.totals.statutoryDiscountCentavos").longValue()).isZero();
        assertThat(analytics.<Number>json("$.totals.paidSalesCentavos").longValue())
                .isEqualTo(catalogGross - merchantDiscount);
        assertThat(analytics.<Number>json("$.totals.averagePaidOrderCentavos").longValue())
                .isEqualTo((catalogGross - merchantDiscount) / 2);
        assertThat(analytics.<List<Integer>>json("$.revisions[*].revision")).containsExactly(1);
        assertThat(analytics.<Number>json("$.revisions[0].paidOrders").longValue()).isEqualTo(2L);
        assertThat(analytics.<String>json("$.revisions[0].name")).isEqualTo("Merienda 20");
        assertThat(analytics.<List<String>>json("$.products[*].name")).containsExactly("Adobo", "Sisig");
        assertThat(analytics.<Number>json("$.products[0].quantity").longValue()).isEqualTo(2L);
        assertThat(analytics.<Number>json("$.products[0].promotionDiscountCentavos").longValue())
                .isEqualTo(6_000L);
        assertThat(analytics.<List<String>>json("$.tables[*].label"))
                .containsExactlyInAnyOrder("Table 7", "Table 8");
        assertThat(analytics.<Number>json("$.tables[0].paidOrders").longValue()).isOne();
    }

    @Test
    void anAverageOfWholeCentavosIsRoundedHalfUp() {
        String id = publish(percentage("Odd Split", 1_000));
        payAndRedeem(start("req-odd-1", casaTable, new Line(adobo, 1, null, List.of())));
        payAndRedeem(start("req-odd-2", casaTable, new Line(sisig, 1, null, List.of())));

        Response analytics = api.get(PROMOTIONS + "/" + id + "/analytics", casaAdmin);

        long paidSales = 13_500 + 16_200;
        assertThat(analytics.<Number>json("$.totals.paidSalesCentavos").longValue()).isEqualTo(paidSales);
        assertThat(analytics.<Number>json("$.totals.averagePaidOrderCentavos").longValue())
                .isEqualTo(Math.round(paidSales / 2.0));
    }

    @Test
    void aZeroPayOrderIsAPaidOrderWithNothingPaid() {
        String id = publish(percentage("Buong Order", 10_000));
        PendingCheckout pending = start("req-zero", casaTable, new Line(adobo, 1, null, List.of()));
        payableOrders.freezeForPayment(new TenantId(casaId), pending.orderId());
        zeroPay.confirm(new TenantId(casaId), pending.orderId());

        Response analytics = api.get(PROMOTIONS + "/" + id + "/analytics", casaAdmin);

        assertThat(analytics.<Number>json("$.totals.paidOrders").longValue()).isOne();
        assertThat(analytics.<Number>json("$.totals.catalogGrossCentavos").longValue()).isEqualTo(15_000L);
        assertThat(analytics.<Number>json("$.totals.promotionDiscountCentavos").longValue()).isEqualTo(15_000L);
        assertThat(analytics.<Number>json("$.totals.paidSalesCentavos").longValue()).isZero();
        assertThat(analytics.<Number>json("$.totals.averagePaidOrderCentavos").longValue()).isZero();
    }

    @Test
    void anExpiredHoldIsNotASale() {
        String id = publish(percentage("Merienda 20", 2_000));
        PendingCheckout pending = start("req-expired", casaTable, new Line(adobo, 1, null, List.of()));
        transaction.executeWithoutResult(status -> reservations.release(new TenantId(casaId), pending.orderId(),
                PromotionReservationService.ReleaseReason.EXPIRED, NOW));

        assertThat(api.get(PROMOTIONS + "/" + id + "/analytics", casaAdmin)
                .<Number>json("$.totals.paidOrders").longValue()).isZero();
        assertThat(jdbc.queryForObject("select state from promotion_reservations where order_id = ?", String.class,
                pending.orderId())).isEqualTo("RELEASED");
    }

    /**
     * A campaign on a line no statutory benefit reaches is kept alongside the benefit, so the one order grants
     * both layers and the report has to keep them apart.
     */
    @Test
    void theMerchantAndStatutoryLayersAreReportedApart() {
        String id = publish(fixedAmount("Beer 50", 5_000, beer));
        PendingCheckout pending = claimed("req-statutory", new Line(feast, 1, null, List.of()),
                new Line(beer, 1, null, List.of()));
        verify(pending.orderId());
        payAndRedeem(pending);

        Response analytics = api.get(PROMOTIONS + "/" + id + "/analytics", casaAdmin);

        assertThat(analytics.<Number>json("$.totals.paidOrders").longValue()).isOne();
        assertThat(analytics.<Number>json("$.totals.catalogGrossCentavos").longValue()).isEqualTo(150_000L);
        assertThat(analytics.<Number>json("$.totals.merchantDiscountCentavos").longValue()).isEqualTo(5_000L);
        assertThat(analytics.<Number>json("$.totals.statutoryDiscountCentavos").longValue())
                .as("the Senior Citizen VAT exemption plus discount, apart from the merchant layer")
                .isEqualTo(10_714L + 17_857L);
        assertThat(analytics.<Number>json("$.totals.paidSalesCentavos").longValue())
                .isEqualTo(150_000L - 5_000L - 10_714L - 17_857L);
    }

    /**
     * And a campaign the statutory benefit superseded was never granted, so the order it was held for is not a
     * sale of that campaign at all.
     */
    @Test
    void aSupersededCampaignReportsNoSale() {
        String id = publish(percentage("Merienda 20", 2_000));
        PendingCheckout pending = claimed("req-superseded", new Line(adobo, 1, null, List.of()));
        verify(pending.orderId());
        payAndRedeem(pending);

        Response analytics = api.get(PROMOTIONS + "/" + id + "/analytics", casaAdmin);

        assertThat(analytics.<Number>json("$.totals.paidOrders").longValue()).isZero();
        assertThat(analytics.<Number>json("$.totals.catalogGrossCentavos").longValue()).isZero();
        assertThat(analytics.<Number>json("$.totals.merchantDiscountCentavos").longValue()).isZero();
        assertThat(jdbc.queryForObject("select state || '/' || release_reason from promotion_reservations "
                + "where order_id = ?", String.class, pending.orderId())).isEqualTo("RELEASED/SUPERSEDED");
    }

    @Test
    void aLocalDayWindowIsReadInManila() {
        String id = publish(percentage("Merienda 20", 2_000));
        payAndRedeem(start("req-window", casaTable, new Line(adobo, 1, null, List.of())));

        assertThat(api.get(PROMOTIONS + "/" + id + "/analytics?from=2026-12-01&to=2026-12-01", casaAdmin)
                .<Number>json("$.totals.paidOrders").longValue()).as("the Manila day of the sale").isOne();
        assertThat(api.get(PROMOTIONS + "/" + id + "/analytics?from=2026-12-02", casaAdmin)
                .<Number>json("$.totals.paidOrders").longValue()).isZero();
        assertThat(api.get(PROMOTIONS + "/" + id + "/analytics?to=2026-11-30", casaAdmin)
                .<Number>json("$.totals.paidOrders").longValue()).isZero();
        assertThat(api.get(PROMOTIONS + "/" + id + "/analytics?from=2026-12-02&to=2026-12-01", casaAdmin)
                .status()).isEqualTo(400);
    }

    @Test
    void aSecondRevisionIsRolledUpUnderTheNameItWasPublishedWith() {
        String id = publish(percentage("Merienda 20", 2_000));
        payAndRedeem(start("req-rev1", casaTable, new Line(adobo, 1, null, List.of())));

        Map<String, Object> edit = percentage("Merienda 25", 2_500);
        edit.put("expectedVersion", 1);
        assertThat(api.send("PUT", PROMOTIONS + "/" + id, casaAdmin, edit).status()).isEqualTo(200);
        assertThat(api.send("POST", PROMOTIONS + "/" + id + "/publish", casaAdmin,
                Map.of("expectedVersion", 2)).status()).isEqualTo(200);
        payAndRedeem(start("req-rev2", casaTable, new Line(adobo, 1, null, List.of())));

        Response analytics = api.get(PROMOTIONS + "/" + id + "/analytics", casaAdmin);

        assertThat(analytics.<List<Integer>>json("$.revisions[*].revision")).containsExactly(1, 2);
        assertThat(analytics.<List<String>>json("$.revisions[*].name"))
                .containsExactly("Merienda 20", "Merienda 25");
        assertThat(analytics.<Number>json("$.revisions[0].promotionDiscountCentavos").longValue())
                .isEqualTo(3_000L);
        assertThat(analytics.<Number>json("$.revisions[1].promotionDiscountCentavos").longValue())
                .isEqualTo(3_750L);
        assertThat(analytics.<Number>json("$.totals.paidOrders").longValue()).isEqualTo(2L);
    }

    @Test
    void anotherRestaurantsCampaignAnswersExactlyLikeAnUnknownOne() {
        String id = publish(percentage("Merienda 20", 2_000));

        Response foreign = api.get(PROMOTIONS + "/" + id + "/analytics", azulAdmin);
        Response missing = api.get(PROMOTIONS + "/" + UUID.randomUUID() + "/analytics", azulAdmin);

        assertThat(foreign.status()).isEqualTo(404);
        assertThat(missing.status()).isEqualTo(404);
        assertThat(foreign.<String>json("$.detail")).isEqualTo(missing.<String>json("$.detail"));
        assertThat(foreign.body()).doesNotContain("Merienda").doesNotContain(casaId.toString());
    }

    @Test
    void analyticsAreAdminOnlyAndCarryNoCustomerIdentity() {
        String id = publish(percentage("Merienda 20", 2_000));
        StartCheckoutCommand.StatutoryClaim claim = new StartCheckoutCommand.StatutoryClaim(
                ph.quickdish.api.discount.StatutoryClaimType.PWD, "Maria Santos", "PWD_ID", "PWD-87654321");
        PendingCheckout pending = checkout.start(new StartCheckoutCommand(casaTable, key("req-identity"),
                new CheckoutItems(List.of(new Line(adobo, 1, null, List.of()))), claim));
        UUID claimId = jdbc.queryForObject("select id from statutory_claims where order_id = ?", UUID.class,
                pending.orderId());
        discounts.verify(new TenantId(casaId), claimId, 0, UUID.randomUUID());
        payAndRedeem(pending);

        assertThat(api.get(PROMOTIONS + "/" + id + "/analytics", null).status()).isEqualTo(401);
        assertThat(api.get(PROMOTIONS + "/" + id + "/analytics", casaKitchen).status()).isEqualTo(403);
        Response analytics = api.get(PROMOTIONS + "/" + id + "/analytics", casaAdmin);
        assertThat(analytics.status()).isEqualTo(200);
        assertThat(analytics.body())
                .doesNotContain("Maria Santos").doesNotContain("PWD-87654321")
                .doesNotContain("customer").doesNotContain("redemptionRate").doesNotContain("Revenue");
    }

    // ---------------------------------------------------------------------------------------- helpers

    /**
     * Pays one order the way {@code PaymentSettlement} does: freeze the calculation, release the order to the
     * kitchen, and redeem the capacity its promotions were holding in that same transaction.
     */
    private void payAndRedeem(PendingCheckout pending) {
        TenantId tenant = new TenantId(casaId);
        long payable = payableOrders.freezeForPayment(tenant, pending.orderId()).orElseThrow().totalCentavos();
        transaction.executeWithoutResult(status -> {
            assertThat(release.release(tenant, pending.orderId(), pending.orderNumber(), payable))
                    .isEqualTo(OrderPaymentRelease.Result.RELEASED);
            reservations.redeem(tenant, pending.orderId(), NOW);
        });
    }

    private PendingCheckout start(String keyLabel, TableResolution table, Line... lines) {
        return checkout.start(new StartCheckoutCommand(table, key(keyLabel), new CheckoutItems(List.of(lines))));
    }

    /** A checkout carrying a statutory claim, which is what makes the order's two layers comparable. */
    private PendingCheckout claimed(String keyLabel, Line... lines) {
        StartCheckoutCommand.StatutoryClaim claim = new StartCheckoutCommand.StatutoryClaim(
                ph.quickdish.api.discount.StatutoryClaimType.SENIOR_CITIZEN, "Juan Dela Cruz", "NCSC",
                "NCSC-12345678");
        return checkout.start(new StartCheckoutCommand(casaTable, key(keyLabel),
                new CheckoutItems(List.of(lines)), claim));
    }

    private void verify(UUID orderId) {
        UUID claimId = jdbc.queryForObject("select id from statutory_claims where order_id = ?", UUID.class,
                orderId);
        discounts.verify(new TenantId(casaId), claimId, 0, UUID.randomUUID());
    }

    private static UUID key(String label) {
        return UUID.nameUUIDFromBytes(label.getBytes(StandardCharsets.UTF_8));
    }

    private String publish(Map<String, Object> request) {
        Response created = api.send("POST", PROMOTIONS, casaAdmin, request);
        assertThat(created.status()).as(created.body()).isEqualTo(201);
        String id = created.json("$.id");
        assertThat(api.send("POST", PROMOTIONS + "/" + id + "/publish", casaAdmin,
                Map.of("expectedVersion", 0)).status()).isEqualTo(200);
        return id;
    }

    /** An automatic fixed-amount campaign aimed at one product, so its discount lands on that line alone. */
    private Map<String, Object> fixedAmount(String name, long amount, UUID targetProductId) {
        Map<String, Object> body = percentage(name, 1_000);
        body.put("name", name);
        body.put("type", "FIXED_AMOUNT");
        body.put("targets", List.of(Map.of("purpose", "INCLUDE", "type", "PRODUCT",
                "targetId", targetProductId.toString())));
        Map<String, Object> reward = new LinkedHashMap<>();
        reward.put("percentageBasisPoints", null);
        reward.put("fixedDiscountCentavos", amount);
        reward.put("maximumDiscountCentavos", null);
        body.put("reward", reward);
        return body;
    }

    private Map<String, Object> percentage(String name, int basisPoints) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("type", "PERCENTAGE");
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
        Map<String, Object> reward = new LinkedHashMap<>();
        reward.put("percentageBasisPoints", basisPoints);
        reward.put("fixedDiscountCentavos", null);
        reward.put("maximumDiscountCentavos", null);
        body.put("reward", reward);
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

    private String token(UUID restaurantId, String... roles) {
        return StaffTestTokens.issueFor(jwtService, jdbc, restaurantId, List.of(roles));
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

        private Response get(String path, String token) {
            return send("GET", path, token, null);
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
                return new Response(response.statusCode(), response.body(), response.headers());
            } catch (Exception exception) {
                throw new IllegalStateException(exception);
            }
        }
    }
}
