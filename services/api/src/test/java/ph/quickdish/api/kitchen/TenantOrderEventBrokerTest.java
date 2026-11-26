package ph.quickdish.api.kitchen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.TooManyRequestsException;
import ph.quickdish.api.kitchen.TenantOrderEventBroker.EventSink;
import ph.quickdish.api.ordering.OrderReleasedEvent;
import ph.quickdish.api.ordering.OrderStatus;
import ph.quickdish.api.ordering.OrderStatusChangedEvent;

/** The broker's delivery rules, without a web server: isolation, ordering, bounds, failure handling and tenant binding. */
class TenantOrderEventBrokerTest {

    private static final TenantId CASA = new TenantId(UUID.randomUUID());
    private static final TenantId AZUL = new TenantId(UUID.randomUUID());

    private TenantOrderEventBroker broker = broker(Duration.ofMinutes(1), 2, 3);

    @AfterEach
    void stop() {
        broker.shutdown();
    }

    private static TenantOrderEventBroker broker(Duration heartbeat, int maxClients, int buffer) {
        return new TenantOrderEventBroker(
                new KitchenEventProperties(heartbeat, Duration.ofMinutes(15), maxClients, buffer), Clock.systemUTC());
    }

    @Test
    void everyClientStartsWithSnapshotRequiredEvenWhenEventsArePublishedRightAway() {
        RecordingSink sink = new RecordingSink();
        broker.register(CASA, sink);
        broker.publish(CASA, event("a"));
        broker.publish(CASA, event("b"));

        await(() -> sink.events.size() == 3);

        assertThat(sink.events.getFirst().type()).isEqualTo("snapshot-required");
        assertThat(sink.events.getFirst().orderId()).isNull();
        assertThat(sink.events.stream().skip(1).map(KitchenEvent::orderNumber)).containsExactly("a", "b");
    }

    @Test
    void anEventReachesOnlyTheClientsOfItsOwnRestaurant() {
        RecordingSink casa1 = new RecordingSink();
        RecordingSink casa2 = new RecordingSink();
        RecordingSink azul = new RecordingSink();
        broker.register(CASA, casa1);
        broker.register(CASA, casa2);
        broker.register(AZUL, azul);
        await(() -> casa1.events.size() == 1 && casa2.events.size() == 1 && azul.events.size() == 1);

        broker.publish(CASA, event("casa-order"));
        broker.publish(AZUL, event("azul-order"));

        await(() -> casa1.events.size() == 2 && casa2.events.size() == 2 && azul.events.size() == 2);
        assertThat(casa1.orderNumbers()).containsExactly("casa-order");
        assertThat(casa2.orderNumbers()).containsExactly("casa-order");
        assertThat(azul.orderNumbers()).containsExactly("azul-order");
    }

    @Test
    void eachClientGetsItsEventsInTheOrderTheyWerePublished() {
        TenantOrderEventBroker big = broker(Duration.ofMinutes(1), 2, 500);
        try {
            RecordingSink sink = new RecordingSink();
            big.register(CASA, sink);
            for (int i = 0; i < 200; i++) {
                big.publish(CASA, event(Integer.toString(i)));
            }
            await(() -> sink.events.size() == 201);
            List<String> numbers = sink.orderNumbers();
            for (int i = 0; i < 200; i++) {
                assertThat(numbers.get(i)).isEqualTo(Integer.toString(i));
            }
        } finally {
            big.shutdown();
        }
    }

    @Test
    void deliveryRunsWithTheClientsRestaurantBoundWhateverThreadPublished() {
        RecordingSink casa = new RecordingSink();
        broker.register(CASA, casa);
        await(() -> casa.events.size() == 1);

        // The publishing thread has another restaurant bound; the delivery thread must not inherit it.
        TenantContext.runAs(AZUL, () -> {
            broker.publish(CASA, event("x"));
            return null;
        });
        broker.publish(CASA, event("y"));

        await(() -> casa.events.size() == 3);
        assertThat(casa.tenantsSeen).hasSize(3).containsOnly(CASA);
    }

    @Test
    void aRestaurantCanHoldOnlyAFixedNumberOfClientsAndOthersAreUnaffected() {
        TenantOrderEventBroker.Client first = broker.register(CASA, new RecordingSink());
        broker.register(CASA, new RecordingSink());

        assertThatThrownBy(() -> broker.register(CASA, new RecordingSink()))
                .isInstanceOf(TooManyRequestsException.class);
        assertThat(broker.connectedClients(CASA)).isEqualTo(2);
        assertThatCode(() -> broker.register(AZUL, new RecordingSink())).doesNotThrowAnyException();

        first.remove();
        assertThat(broker.connectedClients(CASA)).isEqualTo(1);
        assertThatCode(() -> broker.register(CASA, new RecordingSink())).doesNotThrowAnyException();
    }

    @Test
    void aClientWhoseWriteFailsIsRemovedAndNobodyElseIsAffected() {
        RecordingSink broken = new RecordingSink();
        broken.failWith = new IOException("connection reset");
        RecordingSink fine = new RecordingSink();
        broker.register(CASA, broken);
        broker.register(CASA, fine);

        await(() -> broker.connectedClients(CASA) == 1);
        assertThatCode(() -> broker.publish(CASA, event("after"))).doesNotThrowAnyException();

        await(() -> fine.events.size() == 2);
        assertThat(broken.closed.get()).isPositive();
        assertThat(fine.orderNumbers()).containsExactly("after");
    }

    @Test
    void aClientThatThrowsUnexpectedlyIsAlsoRemoved() {
        RecordingSink broken = new RecordingSink();
        broken.failWith = new IllegalStateException("emitter already completed");
        broker.register(CASA, broken);

        await(() -> broker.connectedClients(CASA) == 0);
        assertThat(broken.closed.get()).isPositive();
    }

    @Test
    void aSlowClientWhoseQueueOverflowsIsDroppedWithoutBlockingOthers() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        RecordingSink slow = new RecordingSink();
        slow.gate = release;
        RecordingSink fast = new RecordingSink();
        broker.register(CASA, slow);
        broker.register(CASA, fast);
        await(() -> fast.events.size() == 1);

        for (int i = 0; i < 10; i++) {
            broker.publish(CASA, event(Integer.toString(i)));
            int expected = i + 2;
            await(() -> fast.events.size() == expected);
        }

        await(() -> broker.connectedClients(CASA) == 1);
        assertThat(slow.closed.get()).isPositive();
        release.countDown();
    }

    @Test
    void removingAClientIsIdempotentAndEmptiesTheRestaurantEntry() {
        RecordingSink sink = new RecordingSink();
        TenantOrderEventBroker.Client client = broker.register(CASA, sink);

        client.remove();
        client.remove();

        assertThat(broker.connectedClients(CASA)).isZero();
        assertThat(sink.closed.get()).isEqualTo(1);
        assertThatCode(() -> broker.publish(CASA, event("nobody"))).doesNotThrowAnyException();
    }

    @Test
    void idleClientsReceiveHeartbeatsAndBusyOnesDoNotNeedThem() {
        TenantOrderEventBroker quick = broker(Duration.ofMillis(30), 2, 3);
        try {
            RecordingSink sink = new RecordingSink();
            quick.register(CASA, sink);

            await(() -> sink.heartbeats.get() >= 3);
            assertThat(sink.events).hasSize(1);
        } finally {
            quick.shutdown();
        }
    }

    @Test
    void theDomainEventListenersTranslateCommittedChanges() {
        RecordingSink sink = new RecordingSink();
        broker.register(CASA, sink);
        await(() -> sink.events.size() == 1);
        UUID orderId = UUID.randomUUID();
        Instant at = Instant.parse("2026-03-23T02:00:00Z");

        broker.onOrderReleased(new OrderReleasedEvent(CASA, orderId, UUID.randomUUID(), "20260323-0001", "Table 7", 1,
                at));
        broker.onOrderStatusChanged(new OrderStatusChangedEvent(CASA, orderId, "20260323-0001", "Table 7",
                OrderStatus.ACCEPTED, 2, at));

        await(() -> sink.events.size() == 3);
        KitchenEvent released = sink.events.get(1);
        assertThat(released.type()).isEqualTo("order-released");
        assertThat(released.orderId()).isEqualTo(orderId);
        assertThat(released.status()).isEqualTo(OrderStatus.NEW);
        assertThat(released.version()).isEqualTo(1L);
        assertThat(released.tableNumber()).isEqualTo("Table 7");
        assertThat(released.occurredAt()).isEqualTo(at);
        KitchenEvent changed = sink.events.get(2);
        assertThat(changed.type()).isEqualTo("order-status-changed");
        assertThat(changed.status()).isEqualTo(OrderStatus.ACCEPTED);
        assertThat(changed.version()).isEqualTo(2L);
        assertThat(sink.events.stream().map(KitchenEvent::eventId)).doesNotHaveDuplicates();
    }

    @Test
    void connectionTimeoutIsBoundedByTheVerifiedTokensRemainingLifetime() {
        Instant now = Instant.parse("2026-11-23T10:00:00Z");
        TenantOrderEventBroker bounded = new TenantOrderEventBroker(
                new KitchenEventProperties(Duration.ofMinutes(1), Duration.ofMinutes(15), 2, 3),
                Clock.fixed(now, java.time.ZoneOffset.UTC));
        try {
            assertThat(bounded.connectionTimeout(now.plusSeconds(40))).isEqualTo(Duration.ofSeconds(40));
            assertThat(bounded.connectionTimeout(now.plusSeconds(1800))).isEqualTo(Duration.ofMinutes(15));
            assertThatThrownBy(() -> bounded.connectionTimeout(now))
                    .isInstanceOf(BadCredentialsException.class);
            assertThatThrownBy(() -> bounded.connectionTimeout(now.plusNanos(999_999)))
                    .isInstanceOf(BadCredentialsException.class);
        } finally {
            bounded.shutdown();
        }
    }

    @Test
    void controllerPassesTheVerifiedTokenExpiryToTheEmitterAndRejectsExpiredTokens() {
        Instant now = Instant.parse("2026-11-23T10:00:00Z");
        TenantOrderEventBroker bounded = new TenantOrderEventBroker(
                new KitchenEventProperties(Duration.ofMinutes(1), Duration.ofMinutes(15), 2, 3),
                Clock.fixed(now, java.time.ZoneOffset.UTC));
        KitchenEventController controller = new KitchenEventController(bounded);
        try {
            SseEmitter emitter = TenantContext.runAs(CASA,
                    () -> controller.events(jwt(now, now.plusSeconds(40))).getBody());
            assertThat(emitter).isNotNull();
            assertThat(emitter.getTimeout()).isEqualTo(40_000L);
            emitter.complete();

            assertThatThrownBy(() -> TenantContext.runAs(CASA,
                    () -> controller.events(jwt(now.minusSeconds(5), now.minusSeconds(1)))))
                    .isInstanceOf(BadCredentialsException.class);
        } finally {
            bounded.shutdown();
        }
    }

    @Test
    void shutdownEndsEveryConnection() {
        RecordingSink casa = new RecordingSink();
        RecordingSink azul = new RecordingSink();
        broker.register(CASA, casa);
        broker.register(AZUL, azul);

        broker.shutdown();

        assertThat(casa.closed.get()).isEqualTo(1);
        assertThat(azul.closed.get()).isEqualTo(1);
        assertThat(broker.connectedClients(CASA)).isZero();
    }

    // ------------------------------------------------------------------------------------------ helpers

    private static Jwt jwt(Instant issuedAt, Instant expiresAt) {
        return Jwt.withTokenValue("verified-token")
                .header("alg", "HS256")
                .subject(UUID.randomUUID().toString())
                .issuedAt(issuedAt)
                .expiresAt(expiresAt)
                .build();
    }

    private static KitchenEvent event(String orderNumber) {
        return KitchenEvent.orderStatusChanged(UUID.randomUUID(), orderNumber, "Table 7", OrderStatus.ACCEPTED, 1,
                Instant.now());
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        throw new AssertionError("condition not met in time");
    }

    /** Records what it is given, with the restaurant bound on the writing thread; can fail or block on demand. */
    private static final class RecordingSink implements EventSink {
        final List<KitchenEvent> events = new CopyOnWriteArrayList<>();
        final List<TenantId> tenantsSeen = new CopyOnWriteArrayList<>();
        final AtomicInteger heartbeats = new AtomicInteger();
        final AtomicInteger closed = new AtomicInteger();
        volatile Exception failWith;
        volatile CountDownLatch gate;

        @Override
        public void send(KitchenEvent event) throws IOException {
            tenantsSeen.add(TenantContext.requireTenantId());
            if (gate != null) {
                try {
                    gate.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            fail();
            events.add(event);
        }

        @Override
        public void heartbeat() throws IOException {
            fail();
            heartbeats.incrementAndGet();
        }

        @Override
        public void close() {
            closed.incrementAndGet();
        }

        private void fail() throws IOException {
            Exception failure = failWith;
            if (failure instanceof IOException io) {
                throw io;
            }
            if (failure instanceof RuntimeException runtime) {
                throw runtime;
            }
        }

        List<String> orderNumbers() {
            return events.stream().skip(1).map(KitchenEvent::orderNumber).toList();
        }
    }
}
