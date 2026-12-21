package ph.quickdish.api.promotion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.kitchen.StaffHttp;
import ph.quickdish.api.kitchen.StaffHttp.Response;
import ph.quickdish.api.ordering.CheckoutItems;
import ph.quickdish.api.ordering.CheckoutItems.Line;
import ph.quickdish.api.ordering.CheckoutService;
import ph.quickdish.api.ordering.OrderPaymentRelease;
import ph.quickdish.api.ordering.PayableOrderService;
import ph.quickdish.api.ordering.PendingCheckout;
import ph.quickdish.api.ordering.StartCheckoutCommand;
import ph.quickdish.api.payment.CreateRefundCommand;
import ph.quickdish.api.payment.PaymentGateway;
import ph.quickdish.api.payment.PaymentGatewayException;
import ph.quickdish.api.payment.ProviderRefund;
import ph.quickdish.api.payment.RefundStatus;
import ph.quickdish.api.testing.StaffTestTokens;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a refund does to the capacity a campaign was holding: a full refund gives the redemption back and the next
 * checkout gets it, a partial refund gives nothing back, a refund the provider later rejects does not take it back
 * again, and all six usage counters reconcile with their rows after every move — which V27's replaced trigger
 * proves at commit, so a reversal that moved rows without counters would roll the whole refund back.
 *
 * <p>It also holds the two things D48 decided: a campaign's report still describes what the deal sold, in the
 * window the order was <em>paid</em> in, after one of its orders is annulled; and the attribution query still has
 * the partial index its widened filter needs.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
@Import(PromotionRefundReversalIT.FixedClockConfig.class)
class PromotionRefundReversalIT {

    private static final String PROMOTIONS = "/api/staff/v1/promotions";
    private static final String ORDERS = "/api/staff/v1/orders";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    /** 2026-12-01T14:00 in Manila, so a local day window is unambiguous. */
    private static final Instant NOW = Instant.parse("2026-12-01T06:00:00Z");
    /** An hour before that, so every method's refund window is open. */
    private static final Instant PAID_AT = NOW.minus(Duration.ofHours(1));

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfig {

        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }

    @MockitoBean
    private PaymentGateway gateway;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private JwtService jwtService;
    @Autowired
    private CheckoutService checkout;
    @Autowired
    private PayableOrderService payableOrders;
    @Autowired
    private OrderPaymentRelease release;
    @Autowired
    private PromotionReservationService reservations;
    @Autowired
    private PromotionQueryService deals;
    @Autowired
    private TransactionTemplate transaction;
    @LocalServerPort
    private int port;

    private StaffHttp http;
    private UUID casa;
    private TableResolution table;
    private UUID mains;
    private UUID adobo;
    private String admin;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        reset(gateway);
        when(gateway.provider()).thenReturn("FAKE");
        acceptEveryRefund();
        http = new StaffHttp(port);
        casa = restaurant();
        table = table(casa);
        mains = category(casa);
        adobo = product(casa, mains, "Chicken adobo", 30_000);
        admin = StaffTestTokens.issueFor(jwtService, jdbc, casa, List.of("ADMIN"));
    }

    // ------------------------------------------------------------------------------ what a refund frees

    @Test
    void aFullRefundReversesTheRedemptionAndFreesTheSlotForTheNextCheckout() {
        String promotion = publish(limited(percentage("Merienda 20", 2_000), 1L));
        UUID orderId = paid(start("req-paid"));
        assertThat(discountOf("req-probe-before")).as("the only slot is taken").isZero();

        assertThat(refundInFull(orderId).status()).isEqualTo(201);

        assertThat(reservationStates(orderId)).containsExactly("REVERSED");
        assertThat(releaseReasons(orderId)).containsExactly("REFUNDED");
        assertCountersOf(promotion, 0, 0, 0, 0, 1, 6_000);
        // The slot the reversal freed, and no more than one.
        assertThat(discountOf("req-after-1")).isEqualTo(6_000);
        assertThat(discountOf("req-after-2")).isZero();
    }

    @Test
    void aPartialRefundLeavesTheRedemptionAndTheCampaignsCapacityAlone() {
        String promotion = publish(limited(percentage("Merienda 20", 2_000), 1L));
        UUID orderId = paid(start("req-paid"));

        Response response = http.post(ORDERS + "/" + orderId + "/refunds", admin, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"PRICE_DISPUTE","mode":"AMOUNT",
                 "amountCentavos":5000}
                """.formatted(UUID.randomUUID(), versionOf(orderId)));

        assertThat(response.status()).as(response.body()).isEqualTo(201);
        assertThat(reservationStates(orderId)).containsExactly("REDEEMED");
        assertCountersOf(promotion, 0, 0, 1, 6_000, 0, 0);
        assertThat(discountOf("req-after-partial")).isZero();
    }

    @Test
    void aRefundTheProviderRejectsDoesNotTakeTheFreedCapacityBack() {
        String promotion = publish(limited(percentage("Merienda 20", 2_000), 1L));
        UUID orderId = paid(start("req-paid"));
        doThrow(new PaymentGatewayException(PaymentGatewayException.Kind.REJECTED, "REFUND_DECLINED",
                "the provider declined the refund")).when(gateway).createRefund(any());

        // The refund itself is refused, and the order's money is owed again - but the capacity stays free, which
        // is the safe direction: a campaign may admit one more order, never one fewer.
        assertThat(refundInFull(orderId).status()).isEqualTo(409);

        assertThat(jdbc.queryForList("select status from order_refunds where order_id = ?", String.class, orderId))
                .containsExactly("FAILED");
        assertThat(reservationStates(orderId)).containsExactly("REVERSED");
        assertCountersOf(promotion, 0, 0, 0, 0, 1, 6_000);
        assertThat(discountOf("req-after-failed")).isEqualTo(6_000);
    }

    @Test
    void aCancelOfAFullyRefundedOrderFindsTheReversalAlreadyDone() {
        String promotion = publish(limited(percentage("Merienda 20", 2_000), 1L));
        UUID orderId = paid(start("req-paid"));
        assertThat(refundInFull(orderId).status()).isEqualTo(201);

        Response cancel = http.post(ORDERS + "/" + orderId + "/cancel", admin, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"KITCHEN_ERROR"}
                """.formatted(UUID.randomUUID(), versionOf(orderId)));

        assertThat(cancel.status()).isIn(200, 202);
        assertThat(reservationStates(orderId)).containsExactly("REVERSED");
        assertCountersOf(promotion, 0, 0, 0, 0, 1, 6_000);
    }

    // ------------------------------------------------------------------------------------ analytics (D48)

    @Test
    void aReversalLeavesTheCampaignsReportAndTheWindowItWasPaidInUnchanged() {
        String promotion = publish(percentage("Merienda 20", 2_000));
        UUID orderId = paid(start("req-paid"));
        String window = "?from=2026-12-01&to=2026-12-01";
        Map<String, Object> before = totals(promotion, window);
        assertThat(((Number) before.get("paidOrders")).longValue()).isOne();

        assertThat(refundInFull(orderId).status()).isEqualTo(201);

        // The deal still sold what it sold, and the sale stays in the day it was paid in: a reversal does not
        // move settled_at, which is the column the report's window filters on.
        assertThat(totals(promotion, window)).isEqualTo(before);
        assertThat(totals(promotion, "")).isEqualTo(before);
        assertThat(jdbc.queryForObject("select settled_at::date::text from promotion_reservations "
                + "where order_id = ?", String.class, orderId)).isEqualTo("2026-12-01");
    }

    @Test
    void theAttributionQueryStillHasAPartialIndexOverBothSettledStates() {
        publish(percentage("Merienda 20", 2_000));
        UUID orderId = paid(start("req-paid"));
        assertThat(refundInFull(orderId).status()).isEqualTo(201);

        assertThat(indexNames()).contains("promotion_reservations_attributed_idx")
                .doesNotContain("promotion_reservations_redeemed_idx");
        assertThat(jdbc.queryForObject("select indexdef from pg_indexes "
                + "where indexname = 'promotion_reservations_attributed_idx'", String.class))
                .contains("(restaurant_id, promotion_id, settled_at)")
                .contains("WHERE ((state)::text = ANY");
        // The plan V22's own commit justified: with the widened filter the window is still read from an index
        // ending in settled_at, rather than filtered row by row. Sequential scans are turned off for the
        // measurement, because a table this small would be read whole whatever indexes it has.
        String plan = transaction.execute(status -> {
            jdbc.execute("set local enable_seqscan = off");
            return String.join("\n", jdbc.queryForList("""
                    explain select settled_at from promotion_reservations
                     where restaurant_id = ? and promotion_id = ? and state in ('REDEEMED', 'REVERSED')
                     order by settled_at desc
                     limit 1
                    """, String.class, casa, promotionId()));
        });
        assertThat(plan).contains("promotion_reservations_attributed_idx");
    }

    // ----------------------------------------------------------------------------------- the capacity rule

    @Test
    void theFreedSlotIsTakenByTheReserveItselfAndNotOnlyByTheMenu() {
        publish(limited(percentage("Merienda 20", 2_000), 1L));
        UUID orderId = paid(start("req-paid"));
        assertThat(exhausted()).isTrue();
        assertThat(publicBadges()).isEmpty();

        assertThat(refundInFull(orderId).status()).isEqualTo(201);

        // The menu-visibility read and the checkout write both express the same unchanged limit.
        assertThat(exhausted()).isFalse();
        assertThat(publicBadges()).isNotEmpty();
        PendingCheckout next = start("req-next");
        assertThat(next.calculation().merchantDiscountCentavos()).isEqualTo(6_000);
        assertThat(reservationStates(next.orderId())).containsExactly("RESERVED");
        assertThat(exhausted()).isTrue();
    }

    // --------------------------------------------------------------------------------------------- helpers

    private void acceptEveryRefund() {
        doAnswer(call -> {
            CreateRefundCommand command = call.getArgument(0);
            return new ProviderRefund("ref_" + command.refundId().toString().replace("-", ""),
                    RefundStatus.SUCCEEDED, command.amountCentavos(), null);
        }).when(gateway).createRefund(any());
    }

    private Response refundInFull(UUID orderId) {
        return http.post(ORDERS + "/" + orderId + "/refunds", admin, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"WRONG_ORDER","mode":"FULL"}
                """.formatted(UUID.randomUUID(), versionOf(orderId)));
    }

    private PendingCheckout start(String keyLabel) {
        return checkout.start(new StartCheckoutCommand(table, key(keyLabel),
                new CheckoutItems(List.of(new Line(adobo, 1, null, List.of())))));
    }

    /** What the next checkout gets off its order, holding whatever capacity it took, as a diner's would. */
    private long discountOf(String keyLabel) {
        return start(keyLabel).calculation().merchantDiscountCentavos();
    }

    /**
     * Pays one order the way the settlement does - freeze, release, redeem - and seeds the paid payment row it
     * leaves behind, with the provider payment id a refund needs.
     */
    private UUID paid(PendingCheckout pending) {
        TenantId tenant = new TenantId(casa);
        long payable = payableOrders.freezeForPayment(tenant, pending.orderId()).orElseThrow().totalCentavos();
        transaction.executeWithoutResult(status -> {
            assertThat(release.release(tenant, pending.orderId(), pending.orderNumber(), payable).result())
                    .isEqualTo(OrderPaymentRelease.Result.RELEASED);
            reservations.redeem(tenant, pending.orderId(), PAID_AT);
        });
        jdbc.update("insert into payments (id, restaurant_id, order_id, provider, environment, status, "
                + "amount_centavos, provider_session_id, checkout_url, attempt_count, provider_payment_id, "
                + "payment_method, paid_at, created_at, updated_at) values (?, ?, ?, 'FAKE', 'TEST', 'PAID', ?, ?, "
                + "?, 1, ?, 'gcash', ?, ?, ?)", UUID.randomUUID(), casa, pending.orderId(), payable,
                "cs_" + UUID.randomUUID().toString().replace("-", ""),
                "http://localhost:4173/fake-checkout/" + UUID.randomUUID(),
                "pay_" + UUID.randomUUID().toString().replace("-", ""), Timestamp.from(PAID_AT),
                Timestamp.from(PAID_AT), Timestamp.from(PAID_AT));
        return pending.orderId();
    }

    /** The six numbers V27's trigger proves against the rows, read back as they stand. */
    private void assertCountersOf(String promotionId, long reservedRedemptions, long reservedDiscount,
            long redeemedRedemptions, long redeemedDiscount, long reversedRedemptions, long reversedDiscount) {
        Map<String, Object> counters = jdbc.queryForMap("select reserved_redemptions, "
                + "reserved_discount_centavos, redeemed_redemptions, redeemed_discount_centavos, "
                + "reversed_redemptions, reversed_discount_centavos from promotion_usage_counters "
                + "where promotion_id = ?::uuid", promotionId);
        assertThat(counters.values().stream().map(value -> ((Number) value).longValue()).toList())
                .containsExactly(reservedRedemptions, reservedDiscount, redeemedRedemptions, redeemedDiscount,
                        reversedRedemptions, reversedDiscount);
    }

    private List<String> reservationStates(UUID orderId) {
        return jdbc.queryForList("select state from promotion_reservations where order_id = ? "
                + "order by promotion_id", String.class, orderId);
    }

    private List<String> releaseReasons(UUID orderId) {
        return jdbc.queryForList("select release_reason from promotion_reservations where order_id = ? "
                + "order by promotion_id", String.class, orderId);
    }

    private boolean exhausted() {
        return reservations.usage(new TenantId(casa), promotionId()).exhausted(1L, null);
    }

    private List<String> publicBadges() {
        return deals.publicDeals(new TenantId(casa), table.tableId(),
                        List.of(new PromotionQueryService.MenuItem(adobo, mains)))
                .badges(adobo);
    }

    private UUID promotionId() {
        return jdbc.queryForObject("select id from promotions limit 1", UUID.class);
    }

    private List<String> indexNames() {
        return jdbc.queryForList("select indexname from pg_indexes where tablename = 'promotion_reservations'",
                String.class);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> totals(String promotionId, String query) {
        Response analytics = http.get(PROMOTIONS + "/" + promotionId + "/analytics" + query, admin);
        assertThat(analytics.status()).as(analytics.body()).isEqualTo(200);
        return (Map<String, Object>) analytics.json("$.totals");
    }

    private long versionOf(UUID orderId) {
        return jdbc.queryForObject("select version from orders where id = ?", Long.class, orderId);
    }

    private static UUID key(String label) {
        return UUID.nameUUIDFromBytes(label.getBytes(StandardCharsets.UTF_8));
    }

    private String publish(Map<String, Object> request) {
        Response created = http.post(PROMOTIONS, admin, JSON.writeValueAsString(request));
        assertThat(created.status()).as(created.body()).isEqualTo(201);
        String id = created.json("$.id");
        assertThat(http.post(PROMOTIONS + "/" + id + "/publish", admin,
                JSON.writeValueAsString(Map.of("expectedVersion", 0))).status()).isEqualTo(200);
        return id;
    }

    private Map<String, Object> limited(Map<String, Object> body, Long maximumRedemptions) {
        Map<String, Object> limits = new LinkedHashMap<>();
        limits.put("maximumRedemptions", maximumRedemptions);
        limits.put("maximumBudgetCentavos", null);
        body.put("usageLimits", limits);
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

    private UUID restaurant() {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, 'Casa Verde', true)", id,
                "casa-verde-" + id);
        return id;
    }

    private TableResolution table(UUID restaurantId) {
        UUID tableId = UUID.randomUUID();
        jdbc.update("insert into dining_tables (id, restaurant_id, label, scene_token_hash, "
                + "scene_token_key_version, scene_token_nonce, scene_token_ciphertext) "
                + "values (?, ?, 'Table 7', sha256(gen_random_uuid()::text::bytea), 1, "
                + "decode('000000000000000000000000', 'hex'), '\\x01'::bytea)", tableId, restaurantId);
        UUID chairId = UUID.randomUUID();
        jdbc.update("insert into dining_chairs (id, restaurant_id, table_id, label, display_order, "
                + "ordering_enabled, scene_token_hash, scene_token_key_version, scene_token_nonce, "
                + "scene_token_ciphertext, scene_token_issued_at) values (?, ?, ?, 'Chair 01', 0, true, "
                + "sha256(gen_random_uuid()::text::bytea), 1, decode('000000000000000000000000', 'hex'), "
                + "'\\x01'::bytea, now())", chairId, restaurantId, tableId);
        return new TableResolution(new TenantId(restaurantId), tableId, "Table 7", chairId, "Chair 01", true,
                "Casa Verde", "casa-verde");
    }

    private UUID category(UUID restaurantId) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into categories (id, restaurant_id, name, display_position, available) "
                + "values (?, ?, 'Mains', 0, true)", id, restaurantId);
        return id;
    }

    private UUID product(UUID restaurantId, UUID categoryId, String name, long price) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into products (id, restaurant_id, category_id, name, price_centavos, "
                + "display_position, available) values (?, ?, ?, ?, ?, 0, true)", id, restaurantId, categoryId,
                name, price);
        return id;
    }
}
