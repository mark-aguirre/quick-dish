package ph.quickdish.api.promotion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataAccessException;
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
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.discount.StatutoryClaimType;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.discount.StatutoryDiscountService;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.ordering.CheckoutItems;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.ordering.CheckoutItems.Line;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.ordering.CheckoutService;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.ordering.PayableOrderService;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.ordering.PendingCheckout;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.ordering.StartCheckoutCommand;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.ordering.ZeroPayOrderRelease;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.promotion.PromotionReservationService.PromotionUsage;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.promotion.PromotionReservationService.ReleaseReason;
import tools.jackson.databind.json.JsonMapper;

/**
 * Redemption count and budget against a real PostgreSQL: one winner for the last redemption, counters that always
 * equal the rows behind them, a hold that only ever moves forward, and capacity that is given back only once the
 * payment side has confirmed nobody can pay the order any more.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class PromotionReservationIT {

    private static final String PROMOTIONS = "/api/staff/v1/promotions";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private CheckoutService checkout;
    @Autowired
    private PayableOrderService payableOrders;
    @Autowired
    private ZeroPayOrderRelease zeroPay;
    @Autowired
    private PromotionReservationService reservations;
    @Autowired
    private PromotionReservationExpiryJob expiry;
    @Autowired
    private StatutoryDiscountService discounts;
    @Autowired
    private TransactionTemplate transaction;
    @Autowired
    private JwtService jwtService;
    @LocalServerPort
    private int port;

    private Api api;
    private UUID casaId;
    private TableResolution casaTable;
    private UUID adobo;
    private String casaAdmin;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        api = new Api(port);
        casaId = restaurant("casa-verde", "Casa Verde");
        casaTable = table(casaId, "Casa Verde", "casa-verde", "Table 7");
        adobo = product(casaId, category(casaId, "Mains"), "Adobo", 15_000);
        casaAdmin = token(casaId, "ADMIN");
    }

    @Test
    void twoCheckoutsRacingForTheLastRedemptionProduceExactlyOneWinner() throws Exception {
        UUID promotionId = UUID.fromString(publish(limited(1L, null)));

        List<Object> outcomes = runConcurrentlyCapturing(2, index -> () ->
                start("req-race-" + index, new Line(adobo, 1, null, List.of())));

        List<PendingCheckout> winners = outcomes.stream()
                .filter(PendingCheckout.class::isInstance).map(PendingCheckout.class::cast)
                .filter(pending -> pending.calculation().merchantDiscountCentavos() > 0).toList();
        assertThat(winners).as("exactly one order received the last redemption").hasSize(1);
        assertThat(outcomes).filteredOn(Throwable.class::isInstance)
                .allSatisfy(failure -> assertThat(((ApiProblemException) failure).status().value()).isEqualTo(409));
        PromotionUsage usage = reservations.usage(new TenantId(casaId), promotionId);
        assertThat(usage.reservedRedemptions()).isOne();
        assertThat(usage.redeemedRedemptions()).isZero();
        assertThat(count("select count(*) from promotion_reservations where holds_capacity")).isEqualTo(1);
        assertCountersMatchTheirRows();
    }

    @Test
    void twoCheckoutsRacingForTheLastBudgetCentavoNeverOversubscribeIt() throws Exception {
        UUID promotionId = UUID.fromString(publish(limited(null, 3_000L)));

        runConcurrentlyCapturing(2, index -> () -> start("req-budget-" + index,
                new Line(adobo, 1, null, List.of())));

        PromotionUsage usage = reservations.usage(new TenantId(casaId), promotionId);
        assertThat(usage.reservedDiscountCentavos() + usage.redeemedDiscountCentavos()).isLessThanOrEqualTo(3_000);
        assertCountersMatchTheirRows();
    }

    @Test
    void aRefusedCheckoutLeavesNoOrderAndNoHoldBehind() {
        publish(limited(1L, null));
        start("req-first", new Line(adobo, 1, null, List.of()));
        // The campaign is no longer live for a new cart, so the second order simply carries no promotion.
        PendingCheckout second = start("req-second", new Line(adobo, 1, null, List.of()));

        assertThat(second.calculation().merchantDiscountCentavos()).isZero();
        assertThat(count("select count(*) from promotion_reservations")).isEqualTo(1);
        assertCountersMatchTheirRows();
    }

    @Test
    void aQuoteNeverConsumesCapacity() {
        UUID promotionId = UUID.fromString(publish(limited(1L, null)));

        assertThat(reservations.usage(new TenantId(casaId), promotionId)).isEqualTo(PromotionUsage.none());
        assertThat(count("select count(*) from promotion_reservations")).isZero();
        assertThat(count("select count(*) from promotion_usage_counters")).isZero();
    }

    @Test
    void countersAlwaysEqualTheRowsBehindThem() {
        publish(limited(5L, 100_000L));
        start("req-counters", new Line(adobo, 1, null, List.of()));

        assertThatThrownBy(() -> jdbc.update("update promotion_usage_counters "
                + "set reserved_redemptions = reserved_redemptions + 1"))
                .as("a counter that no row supports").isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("update promotion_usage_counters "
                + "set reserved_discount_centavos = 0")).isInstanceOf(DataAccessException.class);
        assertCountersMatchTheirRows();
    }

    @Test
    void aHoldIsNeverDeletedNeverRewrittenAndOnlyMovesForward() {
        publish(limited(5L, null));
        PendingCheckout pending = start("req-guard", new Line(adobo, 1, null, List.of()));
        UUID reservationId = jdbc.queryForObject("select id from promotion_reservations where order_id = ?",
                UUID.class, pending.orderId());

        assertThatThrownBy(() -> jdbc.update("delete from promotion_reservations where id = ?", reservationId))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("update promotion_reservations set discount_centavos = 1 "
                + "where id = ?", reservationId)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("update promotion_reservations set holds_capacity = false "
                + "where id = ?", reservationId)).isInstanceOf(DataAccessException.class);

        transaction.executeWithoutResult(status ->
                reservations.redeem(new TenantId(casaId), pending.orderId(), Instant.now()));
        assertThat(state(pending.orderId())).isEqualTo("REDEEMED");
        assertThatThrownBy(() -> jdbc.update("update promotion_reservations set state = 'RESERVED' where id = ?",
                reservationId)).as("a redemption never goes back to a hold").isInstanceOf(DataAccessException.class);
    }

    @Test
    void redeemingTwiceCountsOneRedemptionAndReleasingARedemptionDoesNothing() {
        UUID promotionId = UUID.fromString(publish(limited(5L, 100_000L)));
        PendingCheckout pending = start("req-idempotent", new Line(adobo, 1, null, List.of()));

        transaction.executeWithoutResult(status -> {
            assertThat(reservations.redeem(new TenantId(casaId), pending.orderId(), Instant.now())).isOne();
            assertThat(reservations.redeem(new TenantId(casaId), pending.orderId(), Instant.now())).isZero();
        });

        assertThat(reservations.release(new TenantId(casaId), pending.orderId(), ReleaseReason.EXPIRED,
                Instant.now())).isZero();
        PromotionUsage usage = reservations.usage(new TenantId(casaId), promotionId);
        assertThat(usage.redeemedRedemptions()).isOne();
        assertThat(usage.redeemedDiscountCentavos()).isEqualTo(3_000);
        assertThat(usage.reservedRedemptions()).isZero();
        assertThat(usage.reservedDiscountCentavos()).isZero();
        assertCountersMatchTheirRows();
    }

    @Test
    void releasingAHoldGivesItsCapacityBackToTheCampaign() {
        UUID promotionId = UUID.fromString(publish(limited(1L, null)));
        PendingCheckout pending = start("req-release", new Line(adobo, 1, null, List.of()));

        assertThat(reservations.release(new TenantId(casaId), pending.orderId(), ReleaseReason.EXPIRED,
                Instant.now())).isOne();

        PromotionUsage usage = reservations.usage(new TenantId(casaId), promotionId);
        assertThat(usage.reservedRedemptions()).isZero();
        assertThat(usage.exhausted(1L, null)).isFalse();
        assertThat(jdbc.queryForObject("select release_reason from promotion_reservations where order_id = ?",
                String.class, pending.orderId())).isEqualTo("EXPIRED");
        PendingCheckout next = start("req-after-release", new Line(adobo, 1, null, List.of()));
        assertThat(next.calculation().merchantDiscountCentavos()).isEqualTo(3_000);
        assertCountersMatchTheirRows();
    }

    @Test
    void aSessionPaidAfterItsHoldWasReleasedIsStillRedeemedExactlyOnce() {
        UUID promotionId = UUID.fromString(publish(limited(5L, null)));
        PendingCheckout pending = start("req-late-payment", new Line(adobo, 1, null, List.of()));
        reservations.release(new TenantId(casaId), pending.orderId(), ReleaseReason.EXPIRED, Instant.now());

        transaction.executeWithoutResult(status ->
                assertThat(reservations.redeem(new TenantId(casaId), pending.orderId(), Instant.now())).isOne());

        assertThat(state(pending.orderId())).isEqualTo("REDEEMED");
        PromotionUsage usage = reservations.usage(new TenantId(casaId), promotionId);
        assertThat(usage.redeemedRedemptions()).isOne();
        assertThat(usage.reservedRedemptions()).isZero();
        assertCountersMatchTheirRows();
    }

    /** V10: a campaign the statutory benefit superseded is never counted, even if the order is then paid. */
    @Test
    void aSupersededHoldIsNeverRedeemedEvenWhenThePaymentArrives() {
        UUID promotionId = UUID.fromString(publish(limited(5L, null)));
        PendingCheckout pending = claimed("req-superseded", new Line(adobo, 1, null, List.of()));
        UUID claimId = jdbc.queryForObject("select id from statutory_claims where order_id = ?", UUID.class,
                pending.orderId());

        discounts.verify(new TenantId(casaId), claimId, 0, UUID.randomUUID());

        assertThat(state(pending.orderId())).isEqualTo("RELEASED");
        assertThat(jdbc.queryForObject("select release_reason from promotion_reservations where order_id = ?",
                String.class, pending.orderId())).isEqualTo("SUPERSEDED");

        transaction.executeWithoutResult(status ->
                assertThat(reservations.redeem(new TenantId(casaId), pending.orderId(), Instant.now()))
                        .as("the payment redeems nothing it was never granted").isZero());

        assertThat(state(pending.orderId())).isEqualTo("RELEASED");
        PromotionUsage usage = reservations.usage(new TenantId(casaId), promotionId);
        assertThat(usage.redeemedRedemptions()).isZero();
        assertThat(usage.redeemedDiscountCentavos()).isZero();
        assertThat(usage.reservedRedemptions()).as("its capacity went back to the campaign").isZero();
        assertCountersMatchTheirRows();
    }

    @Test
    void onlyLapsedHoldsThatReallyHoldCapacityAreLeased() {
        publish(limited(5L, null));
        PendingCheckout limitedOrder = start("req-lapsed", new Line(adobo, 1, null, List.of()));
        Instant reserved = Instant.now();

        assertThat(reservations.leaseDue(reserved, 50, Duration.ofMinutes(5))).isEmpty();
        Instant lapsed = reserved.plus(PromotionReservationService.HOLD).plusSeconds(1);
        List<PromotionReservationService.DueOrder> due = reservations.leaseDue(lapsed, 50, Duration.ofMinutes(5));
        assertThat(due).extracting(PromotionReservationService.DueOrder::orderId)
                .containsExactly(limitedOrder.orderId());
        assertThat(reservations.leaseDue(lapsed, 50, Duration.ofMinutes(5)))
                .as("a leased order is left alone by the next pass").isEmpty();
    }

    @Test
    void anUnlimitedCampaignsHoldIsNeverLeasedSoItsOrderIsNeverClosedForIt() {
        publish(limited(null, null));
        start("req-unlimited", new Line(adobo, 1, null, List.of()));

        Instant lapsed = Instant.now().plus(PromotionReservationService.HOLD).plusSeconds(1);

        assertThat(reservations.leaseDue(lapsed, 50, Duration.ofMinutes(5))).isEmpty();
    }

    @Test
    void theExpiryPassClosesAnAbandonedCheckoutAndGivesTheCapacityBack() {
        UUID promotionId = UUID.fromString(publish(limited(1L, null)));
        PendingCheckout pending = start("req-abandoned", new Line(adobo, 1, null, List.of()));

        PromotionReservationExpiryJob.Summary summary =
                expiry.sweep(Instant.now().plus(PromotionReservationService.HOLD).plusSeconds(1));

        assertThat(summary.examined()).isOne();
        assertThat(summary.released()).isOne();
        assertThat(summary.kept()).isZero();
        assertThat(state(pending.orderId())).isEqualTo("RELEASED");
        assertThat(jdbc.queryForObject("select status from orders where id = ?", String.class, pending.orderId()))
                .isEqualTo("PAYMENT_FAILED");
        assertThat(reservations.usage(new TenantId(casaId), promotionId).reservedRedemptions()).isZero();
        assertCountersMatchTheirRows();
    }

    @Test
    void theExpiryPassLeavesAPaidOrderAlone() {
        UUID promotionId = UUID.fromString(publish(limited(1L, null)));
        PendingCheckout pending = start("req-paid", new Line(adobo, 1, null, List.of()));
        transaction.executeWithoutResult(status ->
                reservations.redeem(new TenantId(casaId), pending.orderId(), Instant.now()));

        PromotionReservationExpiryJob.Summary summary =
                expiry.sweep(Instant.now().plus(PromotionReservationService.HOLD).plusSeconds(1));

        assertThat(summary.examined()).as("a redemption is not a lapsed hold").isZero();
        assertThat(state(pending.orderId())).isEqualTo("REDEEMED");
        assertThat(reservations.usage(new TenantId(casaId), promotionId).redeemedRedemptions()).isOne();
    }

    @Test
    void aZeroPayReleaseRedeemsTheHoldInItsOwnTransaction() {
        UUID promotionId = UUID.fromString(publish(percentageDraft("Buong Order", 10_000, 1L, null)));
        PendingCheckout pending = start("req-zero", new Line(adobo, 1, null, List.of()));
        payableOrders.freezeForPayment(new TenantId(casaId), pending.orderId());

        zeroPay.confirm(new TenantId(casaId), pending.orderId());

        assertThat(state(pending.orderId())).isEqualTo("REDEEMED");
        PromotionUsage usage = reservations.usage(new TenantId(casaId), promotionId);
        assertThat(usage.redeemedRedemptions()).isOne();
        assertThat(usage.redeemedDiscountCentavos()).isEqualTo(15_000);
        assertThat(usage.reservedRedemptions()).isZero();
        assertCountersMatchTheirRows();
    }

    // ---------------------------------------------------------------------------------------- helpers

    /** The counters a campaign reports must be exactly the sum of the holds and redemptions it has. */
    private void assertCountersMatchTheirRows() {
        assertThat(jdbc.queryForList("""
                select c.promotion_id
                  from promotion_usage_counters c
                 where (c.reserved_redemptions, c.reserved_discount_centavos,
                        c.redeemed_redemptions, c.redeemed_discount_centavos) <> (
                       select coalesce(sum(case when r.state = 'RESERVED' and r.holds_capacity
                                                then r.redemptions else 0 end), 0),
                              coalesce(sum(case when r.state = 'RESERVED' and r.holds_capacity
                                                then r.discount_centavos else 0 end), 0),
                              coalesce(sum(case when r.state = 'REDEEMED' then r.redemptions else 0 end), 0),
                              coalesce(sum(case when r.state = 'REDEEMED' then r.discount_centavos else 0 end), 0)
                         from promotion_reservations r
                        where r.restaurant_id = c.restaurant_id and r.promotion_id = c.promotion_id)
                """, UUID.class)).as("counters that disagree with their rows").isEmpty();
    }

    private String state(UUID orderId) {
        return jdbc.queryForObject("select state from promotion_reservations where order_id = ?", String.class,
                orderId);
    }

    private PendingCheckout start(String keyLabel, Line... lines) {
        return checkout.start(new StartCheckoutCommand(casaTable, key(keyLabel), new CheckoutItems(List.of(lines))));
    }

    /** A checkout carrying a statutory claim, so a decision can supersede the campaign it was sold with. */
    private PendingCheckout claimed(String keyLabel, Line... lines) {
        return checkout.start(new StartCheckoutCommand(casaTable, key(keyLabel),
                new CheckoutItems(List.of(lines)), new StartCheckoutCommand.StatutoryClaim(
                        StatutoryClaimType.SENIOR_CITIZEN, "Juan Dela Cruz", "NCSC", "NCSC-12345678")));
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

    private static Map<String, Object> limited(Long maximumRedemptions, Long maximumBudget) {
        return percentageDraft("Limited", 2_000, maximumRedemptions, maximumBudget);
    }

    private static Map<String, Object> percentageDraft(String name, int basisPoints, Long maximumRedemptions,
            Long maximumBudget) {
        Instant now = Instant.now();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("type", "PERCENTAGE");
        body.put("activation", "AUTOMATIC");
        body.put("code", null);
        body.put("stacking", "COMPATIBLE");
        body.put("priority", 100);
        body.put("startsAt", now.minusSeconds(3_600).toString());
        body.put("endsAt", now.plusSeconds(86_400).toString());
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
        limits.put("maximumRedemptions", maximumRedemptions);
        limits.put("maximumBudgetCentavos", maximumBudget);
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

    private <T> List<Object> runConcurrentlyCapturing(int threads, java.util.function.IntFunction<Callable<T>> work)
            throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch ready = new CountDownLatch(threads);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Object>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                Callable<T> task = work.apply(i);
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    try {
                        return task.call();
                    } catch (Throwable failure) {
                        return failure;
                    }
                }));
            }
            ready.await();
            go.countDown();
            List<Object> outcomes = new ArrayList<>();
            for (Future<Object> future : futures) {
                outcomes.add(future.get());
            }
            return outcomes;
        } finally {
            pool.shutdownNow();
        }
    }

    private int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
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
