package ph.quickdish.api.kitchen;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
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
import ph.quickdish.api.kitchen.KitchenFixtures.Seeded;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.kitchen.StaffHttp.Response;

/**
 * The kitchen board and the order workflow over real HTTP and a real database: the only legal chain, optimistic
 * concurrency, paid-only orders, role rules and tenant isolation.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class OrderTransitionIT {

    private static final List<String> ALL = List.of(
            "AWAITING_PAYMENT", "PAYMENT_FAILED", "NEW", "ACCEPTED", "PREPARING", "READY", "COMPLETED");
    private static final Map<String, String> NEXT = Map.of(
            "NEW", "PREPARING", "ACCEPTED", "COMPLETED", "PREPARING", "COMPLETED", "READY", "COMPLETED");
    private static final Instant BASE = Instant.parse("2026-03-23T02:00:00Z");

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private JwtService jwtService;
    @LocalServerPort
    private int port;

    private StaffHttp http;
    private UUID casaId;
    private UUID azulId;
    private UUID casaTable;
    private UUID azulTable;
    private String casaAdmin;
    private String casaKitchen;
    private String azulKitchen;
    private int sequence;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        http = new StaffHttp(port);
        casaId = KitchenFixtures.restaurant(jdbc, "casa-verde");
        azulId = KitchenFixtures.restaurant(jdbc, "casa-azul");
        casaTable = KitchenFixtures.table(jdbc, casaId, "Table 7");
        azulTable = KitchenFixtures.table(jdbc, azulId, "Table 9");
        casaAdmin = token(casaId, "ADMIN");
        casaKitchen = token(casaId, "KITCHEN");
        azulKitchen = token(azulId, "KITCHEN");
        sequence = 0;
    }

    // ------------------------------------------------------------------------------------------- the chain

    @Test
    void anOrderWalksNewPreparingCompletedAndEachActionAppendsOneTimelineEntry() {
        Seeded order = casaOrder("NEW");
        String[] actors = {casaKitchen, casaAdmin};
        String[] path = {"PREPARING", "COMPLETED"};
        long version = order.version();
        int timeline = timelineSize(order);
        for (int i = 0; i < path.length; i++) {
            Instant before = Instant.now();
            Response response = transition(actors[i], order.orderId(), version, path[i]);
            assertThat(response.status()).as(path[i]).isEqualTo(200);
            assertThat((String) response.json("$.status")).isEqualTo(path[i]);
            assertThat(((Number) response.json("$.version")).longValue()).isEqualTo(version + 1);
            assertThat(response.header("Cache-Control")).contains("no-store");
            version++;
            timeline++;
            assertThat(timelineSize(order)).isEqualTo(timeline);
            Map<String, Object> last = jdbc.queryForMap("select status, sequence, occurred_at from "
                    + "order_status_events where order_id = ? order by sequence desc limit 1", order.orderId());
            assertThat(last.get("status")).isEqualTo(path[i]);
            assertThat(((Number) last.get("sequence")).intValue()).isEqualTo(timeline);
            assertThat(((java.sql.Timestamp) last.get("occurred_at")).toInstant()).isAfterOrEqualTo(before.minusSeconds(1));
            assertThat(orderStatus(order)).isEqualTo(path[i]);
            assertThat(orderVersion(order)).isEqualTo(version);
        }
    }

    @Test
    void legacyAcceptedAndReadyOrdersCanCompleteInOneTransition() {
        for (String legacy : List.of("ACCEPTED", "READY")) {
            Seeded order = casaOrder(legacy);
            int timeline = timelineSize(order);

            Response response = transition(casaKitchen, order.orderId(), order.version(), "COMPLETED");

            assertThat(response.status()).as(legacy).isEqualTo(200);
            assertThat((String) response.json("$.status")).isEqualTo("COMPLETED");
            assertThat(((Number) response.json("$.version")).longValue()).isEqualTo(order.version() + 1);
            assertThat(orderStatus(order)).isEqualTo("COMPLETED");
            assertThat(orderVersion(order)).isEqualTo(order.version() + 1);
            assertThat(timelineSize(order)).isEqualTo(timeline + 1);
        }
    }

    @Test
    void everyOtherTransitionIsRefusedAndChangesNothing() {
        List<String> failures = new ArrayList<>();
        for (String current : ALL) {
            for (String target : ALL) {
                if (target.equals(NEXT.get(current))) {
                    continue;
                }
                Seeded order = casaOrder(current);
                int timeline = timelineSize(order);
                Response response = transition(casaKitchen, order.orderId(), order.version(), target);
                boolean unchanged = orderStatus(order).equals(current) && orderVersion(order) == order.version()
                        && timelineSize(order) == timeline;
                if (response.status() != 409 || !unchanged) {
                    failures.add(current + " -> " + target + " answered " + response.status()
                            + (unchanged ? "" : " and CHANGED the order"));
                }
            }
        }
        assertThat(failures).isEmpty();
    }

    @Test
    void ordersThatAreNotPaidCannotBeTransitionedEvenToTheirNominalNextState() {
        for (String unpaid : List.of("AWAITING_PAYMENT", "PAYMENT_FAILED")) {
            Seeded order = casaOrder(unpaid);
            for (String target : List.of("NEW", "ACCEPTED", "PREPARING", "READY", "COMPLETED")) {
                Response response = transition(casaAdmin, order.orderId(), order.version(), target);
                assertThat(response.status()).as(unpaid + " -> " + target).isEqualTo(409);
            }
            assertThat(orderStatus(order)).isEqualTo(unpaid);
            assertThat(orderVersion(order)).isEqualTo(order.version());
        }
    }

    @Test
    void aStaleExpectedVersionIsAConflictAndReportsAnotherChangeNotAnIllegalMove() {
        Seeded order = casaOrder("NEW");
        assertThat(transition(casaKitchen, order.orderId(), order.version(), "PREPARING").status()).isEqualTo(200);

        Response stale = transition(casaKitchen, order.orderId(), order.version(), "COMPLETED");
        assertThat(stale.status()).isEqualTo(409);
        assertThat((String) stale.json("$.detail")).containsIgnoringCase("refresh");
        Response ahead = transition(casaKitchen, order.orderId(), order.version() + 5, "COMPLETED");
        assertThat(ahead.status()).isEqualTo(409);

        assertThat(orderStatus(order)).isEqualTo("PREPARING");
        assertThat(orderVersion(order)).isEqualTo(order.version() + 1);
    }

    // ------------------------------------------------------------------------------------- concurrency

    @Test
    void twoRequestsWithTheSameExpectedVersionOneWinsOneConflictsAndTheOrderAdvancesOnce() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 12; round++) {
                Seeded order = casaOrder("NEW");
                int timeline = timelineSize(order);
                CountDownLatch start = new CountDownLatch(1);
                List<Callable<Response>> calls = List.of(
                        () -> {
                            start.await();
                            return transition(casaKitchen, order.orderId(), order.version(), "PREPARING");
                        },
                        () -> {
                            start.await();
                            return transition(casaAdmin, order.orderId(), order.version(), "PREPARING");
                        });
                List<Future<Response>> results = new ArrayList<>();
                calls.forEach(call -> results.add(pool.submit(call)));
                start.countDown();
                List<Integer> statuses = new ArrayList<>();
                for (Future<Response> result : results) {
                    statuses.add(result.get(30, TimeUnit.SECONDS).status());
                }
                assertThat(statuses).as("round " + round).containsExactlyInAnyOrder(200, 409);
                assertThat(orderStatus(order)).isEqualTo("PREPARING");
                assertThat(orderVersion(order)).isEqualTo(order.version() + 1);
                assertThat(timelineSize(order)).isEqualTo(timeline + 1);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // ----------------------------------------------------------------------------- auth and isolation

    @Test
    void anotherRestaurantsOrderAnswersTheSame404AsAnOrderThatDoesNotExist() {
        Seeded casa = casaOrder("NEW");
        Response foreign = transition(azulKitchen, casa.orderId(), casa.version(), "PREPARING");
        Response missing = transition(azulKitchen, UUID.randomUUID(), 0, "PREPARING");

        assertThat(foreign.status()).isEqualTo(404);
        assertThat(missing.status()).isEqualTo(404);
        assertThat((String) foreign.json("$.detail")).isEqualTo(missing.json("$.detail"));
        assertThat((String) foreign.json("$.type")).isEqualTo(missing.json("$.type"));
        assertThat((String) foreign.json("$.title")).isEqualTo(missing.json("$.title"));
        assertThat(orderStatus(casa)).isEqualTo("NEW");
        assertThat(orderVersion(casa)).isEqualTo(casa.version());
    }

    @Test
    void theRestaurantComesFromTheTokenNeverFromTheRequest() {
        Seeded casa = casaOrder("NEW");
        String body = "{\"expectedVersion\":%d,\"targetStatus\":\"PREPARING\",\"restaurantId\":\"%s\"}"
                .formatted(casa.version(), casaId);
        Response response = http.post(path(casa.orderId()), azulKitchen, body);
        assertThat(response.status()).isEqualTo(400);

        Response viaParameter = http.post(path(casa.orderId()) + "?restaurantId=" + casaId, azulKitchen,
                request(casa.version(), "PREPARING"));
        assertThat(viaParameter.status()).isEqualTo(404);
        assertThat(orderStatus(casa)).isEqualTo("NEW");
    }

    @Test
    void anAnonymousOrForgedCallerGets401AndNothingChanges() {
        Seeded order = casaOrder("NEW");
        assertThat(http.post(path(order.orderId()), null, request(order.version(), "PREPARING")).status())
                .isEqualTo(401);
        assertThat(http.get("/api/staff/v1/kitchen/orders", null).status()).isEqualTo(401);
        assertThat(http.post(path(order.orderId()), "not.a.token", request(order.version(), "PREPARING")).status())
                .isEqualTo(401);
        assertThat(http.get("/api/staff/v1/kitchen/orders", "not.a.token").status()).isEqualTo(401);
        assertThat(orderStatus(order)).isEqualTo("NEW");
    }

    @Test
    void invalidBodiesAreRejectedBeforeAnyChange() {
        Seeded order = casaOrder("NEW");
        String url = path(order.orderId());
        for (String body : List.of(
                "{}", "{\"expectedVersion\":0}", "{\"targetStatus\":\"PREPARING\"}",
                "{\"expectedVersion\":\"x\",\"targetStatus\":\"PREPARING\"}",
                "{\"expectedVersion\":-1,\"targetStatus\":\"PREPARING\"}",
                "{\"expectedVersion\":0,\"targetStatus\":\"SHIPPED\"}",
                "{\"expectedVersion\":0,\"targetStatus\":null}",
                "{\"expectedVersion\":0,\"targetStatus\":\"PREPARING\",\"extra\":1}", "[]", "not json")) {
            Response response = http.post(url, casaKitchen, body);
            assertThat(response.status()).as(body).isEqualTo(400);
            assertThat(response.header("Content-Type")).contains("problem+json");
        }
        assertThat(http.post("/api/staff/v1/kitchen/orders/not-a-uuid/transitions", casaKitchen,
                request(0, "PREPARING")).status()).isEqualTo(400);
        assertThat(orderStatus(order)).isEqualTo("NEW");
    }

    // ----------------------------------------------------------------------------------------- the board

    @Test
    void theBoardListsOnlyThisRestaurantsPaidOperationalOrdersOldestReleaseFirst() {
        Seeded ready = casaOrder("READY", BASE);
        Seeded fresh = casaOrder("NEW", BASE.plusSeconds(3600));
        Seeded preparing = casaOrder("PREPARING", BASE.plusSeconds(1800));
        Seeded accepted = casaOrder("ACCEPTED", BASE.plusSeconds(1800));
        casaOrder("AWAITING_PAYMENT", BASE.plusSeconds(10));
        casaOrder("PAYMENT_FAILED", BASE.plusSeconds(20));
        casaOrder("COMPLETED", BASE.plusSeconds(30));
        KitchenFixtures.order(jdbc, azulId, azulTable, "Table 9", 1, "NEW", 5_000, BASE);

        Response response = http.get("/api/staff/v1/kitchen/orders", casaKitchen);

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.header("Cache-Control")).contains("no-store");
        assertThat((Boolean) response.json("$.truncated")).isFalse();
        List<String> numbers = response.json("$.orders[*].orderNumber");
        // Ordered by when each order reached the kitchen (its NEW timeline entry), then by order number.
        assertThat(numbers).containsExactly(ready.orderNumber(), preparing.orderNumber(), accepted.orderNumber(),
                fresh.orderNumber()).hasSize(4);
        // The same order for the other role and on a repeat read: the order is deterministic.
        assertThat(http.get("/api/staff/v1/kitchen/orders", casaAdmin).<List<String>>json("$.orders[*].orderNumber"))
                .isEqualTo(numbers);
    }

    @Test
    void theBoardReportsWhenMoreThanThreeHundredOrdersWereTruncated() {
        for (int i = 0; i < 301; i++) {
            casaOrder("NEW", BASE.plusSeconds(i));
        }

        Response response = http.get("/api/staff/v1/kitchen/orders", casaKitchen);

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.<List<String>>json("$.orders[*].id")).hasSize(300);
        assertThat((Boolean) response.json("$.truncated")).isTrue();
    }

    @Test
    void aBoardOrderCarriesTableItemsModifiersNotesAndThePaidTotalAndNothingInternal() {
        Seeded order = casaOrder("NEW", BASE);

        Response response = http.get("/api/staff/v1/kitchen/orders", casaKitchen);

        assertThat((String) response.json("$.orders[0].id")).isEqualTo(order.orderId().toString());
        assertThat((String) response.json("$.orders[0].tableNumber")).isEqualTo("Table 7");
        assertThat((String) response.json("$.orders[0].chairNumber")).isEqualTo("Chair 01");
        assertThat((String) response.json("$.orders[0].status")).isEqualTo("NEW");
        assertThat(((Number) response.json("$.orders[0].version")).longValue()).isEqualTo(order.version());
        assertThat(((Number) response.json("$.orders[0].totalCentavos")).longValue()).isEqualTo(31_000L);
        assertThat((String) response.json("$.orders[0].currency")).isEqualTo("PHP");
        assertThat((String) response.json("$.orders[0].items[0].name")).isEqualTo("Sinigang");
        assertThat(((Number) response.json("$.orders[0].items[0].quantity")).intValue()).isEqualTo(2);
        assertThat((String) response.json("$.orders[0].items[0].note")).isEqualTo("no onions");
        assertThat((String) response.json("$.orders[0].items[0].modifiers[0].group")).isEqualTo("Spice");
        assertThat((String) response.json("$.orders[0].items[0].modifiers[0].name")).isEqualTo("Extra hot");
        assertThat((Object) response.json("$.orders[0].items[1].note")).isNull();
        assertThat(response.body())
                .doesNotContain(order.token()).doesNotContain(casaId.toString()).doesNotContain("restaurantId")
                .doesNotContain("publicId").doesNotContain(order.publicId().toString())
                .doesNotContainIgnoringCase("token").doesNotContainIgnoringCase("hash")
                .doesNotContainIgnoringCase("checkout").doesNotContainIgnoringCase("payload")
                .doesNotContainIgnoringCase("secret");
    }

    @Test
    void aPreparingOrderLeavesTheBoardOnceCompleted() {
        Seeded order = casaOrder("PREPARING");
        assertThat(http.get("/api/staff/v1/kitchen/orders", casaKitchen).<List<String>>json("$.orders[*].status"))
                .containsExactly("PREPARING");

        assertThat(transition(casaKitchen, order.orderId(), order.version(), "COMPLETED").status()).isEqualTo(200);

        assertThat(http.get("/api/staff/v1/kitchen/orders", casaKitchen).<List<String>>json("$.orders[*].id"))
                .isEmpty();
    }

    // ------------------------------------------------------------------------------------------- helpers

    private Seeded casaOrder(String status) {
        return casaOrder(status, BASE.plusSeconds(100L * sequence));
    }

    private Seeded casaOrder(String status, Instant createdAt) {
        return KitchenFixtures.order(jdbc, casaId, casaTable, "Table 7", ++sequence, status, 31_000, createdAt);
    }

    private Response transition(String token, UUID orderId, long expectedVersion, String target) {
        return http.post(path(orderId), token, request(expectedVersion, target));
    }

    private static String path(UUID orderId) {
        return "/api/staff/v1/kitchen/orders/%s/transitions".formatted(orderId);
    }

    private static String request(long expectedVersion, String target) {
        return "{\"expectedVersion\":%d,\"targetStatus\":\"%s\"}".formatted(expectedVersion, target);
    }

    private String token(UUID restaurantId, String... roles) {
        return StaffTestTokens.issueFor(jwtService, jdbc, restaurantId, List.of(roles));
    }

    private String orderStatus(Seeded order) {
        return jdbc.queryForObject("select status from orders where id = ?", String.class, order.orderId());
    }

    private long orderVersion(Seeded order) {
        return jdbc.queryForObject("select version from orders where id = ?", Long.class, order.orderId());
    }

    private int timelineSize(Seeded order) {
        return jdbc.queryForObject("select count(*) from order_status_events where order_id = ?", Integer.class,
                order.orderId());
    }
}
