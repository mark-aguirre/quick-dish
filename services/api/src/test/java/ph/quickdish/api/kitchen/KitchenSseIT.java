package ph.quickdish.api.kitchen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.kitchen.KitchenFixtures.Seeded;
import ph.quickdish.api.kitchen.StaffHttp.Frame;
import ph.quickdish.api.kitchen.StaffHttp.SseStream;
import ph.quickdish.api.ordering.OrderPaymentRelease;
import ph.quickdish.api.payment.CreateRefundCommand;
import ph.quickdish.api.payment.PaymentGateway;
import ph.quickdish.api.payment.ProviderRefund;
import ph.quickdish.api.payment.RefundStatus;
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * The live kitchen stream over a real socket: it needs a staff role, starts with {@code snapshot-required}, sends only
 * the signed-in restaurant's committed changes, keeps idle connections alive with comments, and lets go of clients that
 * disconnect, time out or exceed the per-restaurant bound.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "quickdish.kitchen.events.heartbeat-interval=PT0.2S",
        "quickdish.kitchen.events.max-clients-per-tenant=3",
        "quickdish.kitchen.events.max-connection-age=PT8S"})
@ActiveProfiles("test")
@Testcontainers
class KitchenSseIT {

    private static final String EVENTS = "/api/staff/v1/kitchen/events";
    private static final Duration WAIT = Duration.ofSeconds(5);
    private static final Duration QUIET = Duration.ofMillis(1200);
    private static final Instant BASE = Instant.parse("2026-03-23T02:00:00Z");

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @MockitoBean
    private PaymentGateway gateway;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private JwtService jwtService;
    @Autowired
    private OrderPaymentRelease release;
    @Autowired
    private PlatformTransactionManager transactions;
    @Autowired
    private TenantOrderEventBroker broker;
    @LocalServerPort
    private int port;

    private final List<SseStream> open = new ArrayList<>();
    private StaffHttp http;
    private UUID casaId;
    private UUID azulId;
    private UUID casaTable;
    private UUID azulTable;
    private String casaKitchen;
    private String casaAdmin;
    private String azulKitchen;
    private int sequence;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        http = new StaffHttp(port);
        reset(gateway);
        when(gateway.provider()).thenReturn("PAYMONGO");
        doAnswer(call -> {
            CreateRefundCommand command = call.getArgument(0);
            return new ProviderRefund("ref_" + command.refundId().toString().replace("-", ""),
                    RefundStatus.SUCCEEDED, command.amountCentavos(), null);
        }).when(gateway).createRefund(any());
        casaId = KitchenFixtures.restaurant(jdbc, "casa-verde");
        azulId = KitchenFixtures.restaurant(jdbc, "casa-azul");
        casaTable = KitchenFixtures.table(jdbc, casaId, "Table 7");
        azulTable = KitchenFixtures.table(jdbc, azulId, "Table 9");
        casaKitchen = token(casaId, "KITCHEN");
        casaAdmin = token(casaId, "ADMIN");
        azulKitchen = token(azulId, "KITCHEN");
        sequence = 0;
        awaitTrue(() -> broker.connectedClients(new TenantId(casaId)) == 0
                && broker.connectedClients(new TenantId(azulId)) == 0);
    }

    @AfterEach
    void closeStreams() {
        open.forEach(SseStream::close);
        open.clear();
    }

    // ------------------------------------------------------------------------------------ connecting

    @Test
    void theStreamNeedsAStaffTokenAndAnswersAProblemDocumentOtherwise() {
        SseStream anonymous = track(http.stream(EVENTS, null));
        assertThat(anonymous.status()).isEqualTo(401);
        assertThat(anonymous.header("Content-Type")).contains("problem+json");
        assertThat(anonymous.body()).contains("\"status\":401");

        SseStream garbage = track(http.stream(EVENTS, "not.a.token"));
        assertThat(garbage.status()).isEqualTo(401);
    }

    @Test
    void kitchenAndAdminStaffGetAnEventStreamThatStartsWithSnapshotRequired() {
        for (String token : List.of(casaKitchen, casaAdmin)) {
            SseStream stream = track(http.stream(EVENTS, token));

            assertThat(stream.status()).isEqualTo(200);
            assertThat(stream.header("Content-Type")).startsWith("text/event-stream");
            assertThat(stream.header("Cache-Control")).containsAnyOf("no-cache", "no-store");
            assertThat(stream.header("X-Accel-Buffering")).isEqualTo("no");
            Frame first = stream.nextEvent(WAIT);
            assertThat(first).isNotNull();
            assertThat(first.event()).isEqualTo("snapshot-required");
            assertThat(first.id()).isNotBlank();
            assertThat((String) first.json("$.type")).isEqualTo("snapshot-required");
            assertThat((String) first.json("$.eventId")).isEqualTo(first.id());
            assertThat((String) first.json("$.occurredAt")).isNotBlank();
            // Exactly the contract's fields, the order ones empty.
            assertThat(JsonKeys.of(first.data())).containsExactlyInAnyOrder("eventId", "type", "orderId",
                    "orderNumber", "tableNumber", "status", "version", "occurredAt");
            assertThat((Object) first.json("$.orderId")).isNull();
            assertThat((Object) first.json("$.version")).isNull();
        }
    }

    @Test
    void everyReconnectStartsWithSnapshotRequiredAndReplaysNothing() {
        Seeded order = pending();
        SseStream first = track(http.stream(EVENTS, casaKitchen));
        assertThat(first.nextEvent(WAIT).event()).isEqualTo("snapshot-required");
        releaseInTransaction(order);
        assertThat(first.nextEvent(WAIT).event()).isEqualTo("order-released");
        first.close();

        SseStream again = track(http.stream(EVENTS, casaKitchen));
        Frame snapshot = again.nextEvent(WAIT);
        assertThat(snapshot.event()).isEqualTo("snapshot-required");
        assertThat(again.nextEvent(QUIET)).as("no replay of missed or old events").isNull();
    }

    @Test
    void anIdleConnectionReceivesHeartbeatComments() {
        SseStream stream = track(http.stream(EVENTS, casaKitchen));
        assertThat(stream.nextEvent(WAIT).event()).isEqualTo("snapshot-required");

        List<String> comments = new ArrayList<>();
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (comments.size() < 2 && System.nanoTime() < deadline) {
            Frame frame = stream.next(Duration.ofMillis(500));
            if (frame != null && frame.event() == null) {
                comments.addAll(frame.comments());
            }
        }
        assertThat(comments).hasSizeGreaterThanOrEqualTo(2).allMatch("heartbeat"::equals);
    }

    // ------------------------------------------------------------------------------------ delivering

    @Test
    void aPaidReleaseIsPushedOnlyToTheRestaurantItBelongsTo() {
        SseStream casa = track(http.stream(EVENTS, casaKitchen));
        SseStream casaToo = track(http.stream(EVENTS, casaAdmin));
        SseStream azul = track(http.stream(EVENTS, azulKitchen));
        for (SseStream stream : List.of(casa, casaToo, azul)) {
            assertThat(stream.nextEvent(WAIT).event()).isEqualTo("snapshot-required");
        }
        Seeded order = pending();

        releaseInTransaction(order);

        for (SseStream stream : List.of(casa, casaToo)) {
            Frame frame = stream.nextEvent(WAIT);
            assertThat(frame).isNotNull();
            assertThat(frame.event()).isEqualTo("order-released");
            assertThat((String) frame.json("$.type")).isEqualTo("order-released");
            assertThat((String) frame.json("$.orderId")).isEqualTo(order.orderId().toString());
            assertThat((String) frame.json("$.orderNumber")).isEqualTo(order.orderNumber());
            assertThat((String) frame.json("$.tableNumber")).isEqualTo("Table 7");
            assertThat((String) frame.json("$.status")).isEqualTo("NEW");
            assertThat(((Number) frame.json("$.version")).longValue()).isEqualTo(1L);
            assertThat(Instant.parse(frame.json("$.occurredAt"))).isNotNull();
            assertThat(JsonKeys.of(frame.data())).containsExactlyInAnyOrder("eventId", "type", "orderId",
                    "orderNumber", "tableNumber", "status", "version", "occurredAt");
            assertThat(frame.data()).doesNotContain(casaId.toString()).doesNotContainIgnoringCase("token")
                    .doesNotContain(order.publicId().toString());
        }
        assertThat(azul.nextEvent(QUIET)).as("another restaurant's stream").isNull();
    }

    @Test
    void aTransitionIsPushedToItsRestaurantWithTheNewStatusAndVersion() {
        Seeded order = KitchenFixtures.order(jdbc, casaId, casaTable, "Table 7", ++sequence, "NEW", 31_000, BASE);
        Seeded foreign = KitchenFixtures.order(jdbc, azulId, azulTable, "Table 9", ++sequence, "NEW", 31_000, BASE);
        SseStream casa = track(http.stream(EVENTS, casaKitchen));
        SseStream azul = track(http.stream(EVENTS, azulKitchen));
        casa.nextEvent(WAIT);
        azul.nextEvent(WAIT);

        var response = http.post("/api/staff/v1/kitchen/orders/%s/transitions".formatted(order.orderId()), casaKitchen,
                "{\"expectedVersion\":%d,\"targetStatus\":\"PREPARING\"}".formatted(order.version()));
        assertThat(response.status()).isEqualTo(200);

        Frame frame = casa.nextEvent(WAIT);
        assertThat(frame).isNotNull();
        assertThat(frame.event()).isEqualTo("order-status-changed");
        assertThat((String) frame.json("$.orderId")).isEqualTo(order.orderId().toString());
        assertThat((String) frame.json("$.status")).isEqualTo("PREPARING");
        assertThat(((Number) frame.json("$.version")).longValue()).isEqualTo(order.version() + 1);
        assertThat((String) frame.json("$.tableNumber")).isEqualTo("Table 7");
        assertThat(azul.nextEvent(QUIET)).isNull();

        // A tenant cannot make events about another tenant's order: that is a 404 and says nothing to anyone.
        var refused = http.post("/api/staff/v1/kitchen/orders/%s/transitions".formatted(foreign.orderId()),
                casaKitchen, "{\"expectedVersion\":%d,\"targetStatus\":\"PREPARING\"}".formatted(foreign.version()));
        assertThat(refused.status()).isEqualTo(404);
        assertThat(casa.nextEvent(QUIET)).isNull();
        assertThat(azul.nextEvent(QUIET)).isNull();
    }

    @Test
    void aRefusedTransitionPushesNothing() {
        Seeded order = KitchenFixtures.order(jdbc, casaId, casaTable, "Table 7", ++sequence, "NEW", 31_000, BASE);
        SseStream casa = track(http.stream(EVENTS, casaKitchen));
        casa.nextEvent(WAIT);

        String url = "/api/staff/v1/kitchen/orders/%s/transitions".formatted(order.orderId());
        assertThat(http.post(url, casaKitchen, "{\"expectedVersion\":0,\"targetStatus\":\"READY\"}").status())
                .isEqualTo(409);
        assertThat(http.post(url, casaKitchen, "{\"expectedVersion\":9,\"targetStatus\":\"PREPARING\"}").status())
                .isEqualTo(409);

        assertThat(casa.nextEvent(QUIET)).isNull();
    }

    @Test
    void nothingIsPushedBeforeTheReleaseCommitsOrWhenItRollsBack() {
        SseStream casa = track(http.stream(EVENTS, casaKitchen));
        casa.nextEvent(WAIT);
        Seeded committed = pending();
        Seeded rolledBack = pending();
        TransactionTemplate tx = new TransactionTemplate(transactions);

        tx.executeWithoutResult(status -> {
            release.release(new TenantId(casaId), committed.orderId(), committed.orderNumber(), 31_000);
            assertThat(casa.nextEvent(QUIET)).as("before commit").isNull();
        });
        Frame frame = casa.nextEvent(WAIT);
        assertThat(frame).as("after commit").isNotNull();
        assertThat((String) frame.json("$.orderId")).isEqualTo(committed.orderId().toString());

        tx.executeWithoutResult(status -> {
            release.release(new TenantId(casaId), rolledBack.orderId(), rolledBack.orderNumber(), 31_000);
            status.setRollbackOnly();
        });
        assertThat(casa.nextEvent(QUIET)).as("after rollback").isNull();
        assertThat(jdbc.queryForObject("select status from orders where id = ?", String.class, rolledBack.orderId()))
                .isEqualTo("AWAITING_PAYMENT");
    }

    @Test
    void anOrderStillAwaitingPaymentNeverReachesTheKitchenStream() {
        SseStream casa = track(http.stream(EVENTS, casaKitchen));
        casa.nextEvent(WAIT);
        Seeded unpaid = pending();
        // A release that is refused (wrong amount) changes nothing and publishes nothing.
        new TransactionTemplate(transactions).executeWithoutResult(status ->
                release.release(new TenantId(casaId), unpaid.orderId(), unpaid.orderNumber(), 1));

        assertThat(casa.nextEvent(QUIET)).isNull();
    }

    // ------------------------------------------------------------------------------------ lifecycle

    @Test
    void aDisconnectedClientIsRemovedAndDoesNotAffectPersistedStateOrOtherClients() {
        Seeded order = KitchenFixtures.order(jdbc, casaId, casaTable, "Table 7", ++sequence, "NEW", 31_000, BASE);
        TenantId casa = new TenantId(casaId);
        SseStream gone = track(http.stream(EVENTS, casaKitchen));
        SseStream stays = track(http.stream(EVENTS, casaAdmin));
        gone.nextEvent(WAIT);
        stays.nextEvent(WAIT);
        assertThat(broker.connectedClients(casa)).isEqualTo(2);

        gone.close();
        awaitTrue(() -> broker.connectedClients(casa) == 1);

        var response = http.post("/api/staff/v1/kitchen/orders/%s/transitions".formatted(order.orderId()),
                casaKitchen, "{\"expectedVersion\":%d,\"targetStatus\":\"PREPARING\"}".formatted(order.version()));
        assertThat(response.status()).isEqualTo(200);
        assertThat(jdbc.queryForObject("select status from orders where id = ?", String.class, order.orderId()))
                .isEqualTo("PREPARING");
        assertThat(stays.nextEvent(WAIT).event()).isEqualTo("order-status-changed");
    }

    @Test
    void aConnectionEndsAtItsMaximumAgeAndIsRemoved() {
        TenantId casa = new TenantId(casaId);
        SseStream stream = track(http.stream(EVENTS, casaKitchen));
        stream.nextEvent(WAIT);
        assertThat(broker.connectedClients(casa)).isEqualTo(1);

        awaitTrue(stream::ended, Duration.ofSeconds(15));
        awaitTrue(() -> broker.connectedClients(casa) == 0);
    }

    @Test
    void eachRestaurantHasABoundedNumberOfClientsAndOthersAreUnaffected() {
        TenantId casa = new TenantId(casaId);
        List<SseStream> streams = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            SseStream stream = track(http.stream(EVENTS, casaKitchen));
            assertThat(stream.status()).isEqualTo(200);
            streams.add(stream);
        }

        SseStream refused = track(http.stream(EVENTS, casaKitchen));
        assertThat(refused.status()).isEqualTo(429);
        assertThat(refused.header("Retry-After")).isNotBlank();
        assertThat(refused.body()).contains("\"status\":429");
        assertThat(broker.connectedClients(casa)).isEqualTo(3);

        SseStream other = track(http.stream(EVENTS, azulKitchen));
        assertThat(other.status()).isEqualTo(200);

        streams.getFirst().close();
        awaitTrue(() -> broker.connectedClients(casa) == 2);
        SseStream replacement = track(http.stream(EVENTS, casaKitchen));
        assertThat(replacement.status()).isEqualTo(200);
    }

    @Test
    void everyEventHasItsOwnId() {
        SseStream casa = track(http.stream(EVENTS, casaKitchen));
        Set<String> ids = new HashSet<>();
        ids.add(casa.nextEvent(WAIT).id());
        for (int i = 0; i < 3; i++) {
            Seeded order = pending();
            releaseInTransaction(order);
            Frame frame = casa.nextEvent(WAIT);
            assertThat(frame).isNotNull();
            ids.add(frame.id());
        }
        assertThat(ids).hasSize(4);
    }

    // ---------------------------------------------------------------------- the money actions (§6.1, D33)

    @Test
    void aCancelClosesTheTicketForEveryConnectedScreen() {
        Seeded order = paidOrder();
        SseStream casa = track(http.stream(EVENTS, casaKitchen));
        SseStream azul = track(http.stream(EVENTS, azulKitchen));
        casa.nextEvent(WAIT);
        azul.nextEvent(WAIT);

        var response = http.post("/api/staff/v1/orders/%s/cancel".formatted(order.orderId()), casaAdmin, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"KITCHEN_ERROR"}
                """.formatted(UUID.randomUUID(), order.version()));
        assertThat(response.status()).as(response.body()).isIn(200, 202);

        Frame frame = casa.nextEvent(WAIT);
        assertThat(frame).isNotNull();
        assertThat(frame.event()).isEqualTo("order-status-changed");
        assertThat((String) frame.json("$.orderId")).isEqualTo(order.orderId().toString());
        assertThat((String) frame.json("$.status")).isEqualTo("CANCELLED");
        assertThat(casa.nextEvent(QUIET)).as("only the one frame").isNull();
        assertThat(azul.nextEvent(QUIET)).as("another restaurant's stream").isNull();
    }

    @Test
    void aLineVoidPushesExactlyOneAmendmentAndNoStatusChange() {
        Seeded order = paidOrder();
        UUID itemId = jdbc.queryForObject("select id from order_items where order_id = ? order by position limit 1",
                UUID.class, order.orderId());
        SseStream casa = track(http.stream(EVENTS, casaKitchen));
        SseStream azul = track(http.stream(EVENTS, azulKitchen));
        casa.nextEvent(WAIT);
        azul.nextEvent(WAIT);

        var response = http.post("/api/staff/v1/orders/%s/refunds".formatted(order.orderId()), casaAdmin, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"ITEM_UNAVAILABLE","mode":"LINES",
                 "lines":[{"orderItemId":"%s","quantity":1}]}
                """.formatted(UUID.randomUUID(), order.version(), itemId));
        assertThat(response.status()).as(response.body()).isEqualTo(201);

        // The board refetches on a hint: one amendment frame, naming the order and nothing of the lines.
        Frame frame = casa.nextEvent(WAIT);
        assertThat(frame).isNotNull();
        assertThat(frame.event()).isEqualTo("order-amended");
        assertThat((String) frame.json("$.orderId")).isEqualTo(order.orderId().toString());
        assertThat(JsonKeys.of(frame.data())).doesNotContain("lines", "items", "amountCentavos");
        // An amendment is not a transition: the status path was not reused for it.
        assertThat(casa.nextEvent(QUIET)).as("no second frame of any kind").isNull();
        assertThat(azul.nextEvent(QUIET)).as("another restaurant's stream").isNull();
        assertThat(jdbc.queryForObject("select status from orders where id = ?", String.class, order.orderId()))
                .isEqualTo("NEW");
    }

    // ------------------------------------------------------------------------------------------ helpers

    /** A paid order a money action can be taken on: the charged snapshot, and a payment the provider named. */
    private Seeded paidOrder() {
        Seeded order = KitchenFixtures.order(jdbc, casaId, casaTable, "Table 7", ++sequence, "NEW", 31_000, BASE);
        KitchenFixtures.payment(jdbc, order, "TEST", "PAID", 31_000, BASE);
        // Paid an hour ago under a method with an open window, whatever the seeded order's own date is.
        jdbc.update("update payments set payment_method = 'gcash', paid_at = now() - interval '1 hour' "
                + "where order_id = ?", order.orderId());
        UUID snapshotId = UUID.randomUUID();
        jdbc.update("""
                insert into calculation_snapshots (id, restaurant_id, order_id, calculation_version, policy_version,
                                                   provisional, gross_centavos, merchant_discount_centavos,
                                                   eligible_gross_centavos, eligible_base_centavos,
                                                   vat_exempt_centavos, discount_centavos, non_eligible_centavos,
                                                   payable_centavos, created_at)
                values (?, ?, ?, 'QUICKDISH_CALCULATION_3.0', 'PH_STATUTORY_DISCOUNT_1.0', false, 31000, 0, 0, 0, 0,
                        0, 31000, 31000, now())
                """, snapshotId, casaId, order.orderId());
        jdbc.update("update orders set current_calculation_snapshot_id = ?, frozen_calculation_snapshot_id = ?, "
                + "calculation_frozen_at = now() where id = ?", snapshotId, snapshotId, order.orderId());
        return order;
    }

    private Seeded pending() {
        return KitchenFixtures.order(jdbc, casaId, casaTable, "Table 7", ++sequence, "AWAITING_PAYMENT", 31_000,
                BASE.plusSeconds(sequence));
    }

    private void releaseInTransaction(Seeded order) {
        new TransactionTemplate(transactions).executeWithoutResult(status ->
                release.release(new TenantId(order.restaurantId()), order.orderId(), order.orderNumber(), 31_000));
    }

    private SseStream track(SseStream stream) {
        open.add(stream);
        return stream;
    }

    private String token(UUID restaurantId, String... roles) {
        return StaffTestTokens.issueFor(jwtService, jdbc, restaurantId, List.of(roles));
    }

    private static void awaitTrue(BooleanSupplier condition) {
        awaitTrue(condition, Duration.ofSeconds(10));
    }

    private static void awaitTrue(BooleanSupplier condition, Duration limit) {
        long deadline = System.nanoTime() + limit.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        throw new AssertionError("condition not met within " + limit);
    }

    /** The top-level property names of a JSON object. */
    private static final class JsonKeys {
        static Set<String> of(String json) {
            return new HashSet<>(com.jayway.jsonpath.JsonPath.<java.util.Map<String, Object>>read(json, "$").keySet());
        }
    }
}
