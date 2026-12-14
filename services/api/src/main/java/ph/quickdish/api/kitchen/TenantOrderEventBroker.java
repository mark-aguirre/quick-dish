package ph.quickdish.api.kitchen;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import ph.quickdish.api.common.observability.QuickDishMetrics;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.TooManyRequestsException;
import ph.quickdish.api.identity.StaffAccessRevokedEvent;
import ph.quickdish.api.ordering.OrderAmendedEvent;
import ph.quickdish.api.ordering.OrderReleasedEvent;
import ph.quickdish.api.ordering.OrderStatus;
import ph.quickdish.api.ordering.OrderStatusChangedEvent;

/**
 * Pushes committed order changes to the kitchen screens of the restaurant they belong to, and to nobody else.
 *
 * <p><b>One replica.</b> The clients live in this JVM's memory, so this is correct only while the API runs as a
 * single instance, which is the V1 deployment. It is safe to be this simple because the stream carries hints, not
 * data: every connection starts with {@code snapshot-required} and the client then reads the board again, so a
 * reconnect, a restart, a dropped slow client or a missed event can never lose an order, which is always read from the
 * database. Running more than one replica would need a shared fan-out (Redis pub/sub or Postgres LISTEN/NOTIFY) behind
 * {@link #publish(TenantId, KitchenEvent)}; nothing else here would change.
 *
 * <p><b>After commit only.</b> The two domain events are consumed with {@code AFTER_COMMIT}, so a rolled-back release or
 * transition, and an order still awaiting payment, are never announced. A failure to send never reaches the writer:
 * the order is already committed, and a client that cannot be written to is dropped (it reconnects and refetches).
 *
 * <p><b>Delivery.</b> Each client has its own bounded queue and is written by at most one task at a time (in order),
 * on a virtual thread, so a slow screen delays only itself. A client whose queue overflows, whose write fails or whose
 * connection reaches its maximum age is removed. The tenant is rebound explicitly on every delivery task; nothing relies
 * on a thread-local inherited from the thread that published the event. Every restaurant may hold a bounded number of
 * clients.
 */
@Component
class TenantOrderEventBroker {

    private static final Logger LOG = LoggerFactory.getLogger(TenantOrderEventBroker.class);
    private static final String HEARTBEAT_COMMENT = "heartbeat";
    private static final long RETRY_AFTER_SECONDS = 30;
    /** Marks a queue slot as "write a heartbeat comment" instead of an event; compared by identity. */
    private static final KitchenEvent HEARTBEAT = new KitchenEvent("heartbeat", "heartbeat", null, null, null, null,
            null, null);

    /** Where one client's frames go. The production sink writes to a servlet response through an emitter. */
    interface EventSink {
        void send(KitchenEvent event) throws IOException;

        void heartbeat() throws IOException;

        /** Ends the connection. Must be safe to call more than once and after a failure. */
        void close();
    }

    private final KitchenEventProperties properties;
    private final Clock clock;
    private final QuickDishMetrics metrics;
    private final Map<UUID, Set<Client>> clientsByTenant = new ConcurrentHashMap<>();
    private final ExecutorService delivery =
            Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("kitchen-sse-", 0).factory());
    private final ScheduledExecutorService heartbeats = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "kitchen-sse-heartbeat");
        thread.setDaemon(true);
        return thread;
    });

    @Autowired
    TenantOrderEventBroker(KitchenEventProperties properties, Clock clock, QuickDishMetrics metrics) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        long interval = properties.heartbeatInterval().toMillis();
        heartbeats.scheduleWithFixedDelay(this::heartbeatAll, interval, interval, TimeUnit.MILLISECONDS);
    }

    TenantOrderEventBroker(KitchenEventProperties properties, Clock clock) {
        this(properties, clock, new QuickDishMetrics(new io.micrometer.core.instrument.simple.SimpleMeterRegistry()));
    }

    // ------------------------------------------------------------------------------------------ connecting

    /**
     * Opens a stream for one staff member's screen.
     *
     * @param tenant the restaurant from the verified access token
     * @return the emitter to return from the controller; its first event is {@code snapshot-required}
     * @throws TooManyRequestsException when the restaurant already holds the most clients it may
     */
    SseEmitter connect(TenantId tenant, UUID userId, Instant tokenExpiresAt) {
        SseEmitter emitter = new SseEmitter(connectionTimeout(tokenExpiresAt).toMillis());
        Client client = register(tenant, userId, new EmitterSink(emitter));
        emitter.onCompletion(client::remove);
        emitter.onError(error -> client.remove());
        emitter.onTimeout(emitter::complete);
        return emitter;
    }

    Duration connectionTimeout(Instant tokenExpiresAt) {
        Duration remaining = Duration.between(clock.instant(), Objects.requireNonNull(tokenExpiresAt, "tokenExpiresAt"));
        if (remaining.toMillis() <= 0) {
            throw new BadCredentialsException("The access token has no remaining lifetime.");
        }
        return remaining.compareTo(properties.maxConnectionAge()) < 0 ? remaining : properties.maxConnectionAge();
    }

    /**
     * Registers a client whose staff member is not identified, so a member-specific
     * {@link #disconnect(TenantId, UUID)} does not reach it. Only the broker's own unit tests use this; every
     * real connection comes through {@link #connect(TenantId, UUID, Instant)} with the member from its token.
     */
    Client register(TenantId tenant, EventSink sink) {
        return register(tenant, null, sink);
    }

    /** Registers a client; its first queued event is {@code snapshot-required}, ahead of anything published later. */
    Client register(TenantId tenant, UUID userId, EventSink sink) {
        Objects.requireNonNull(tenant, "tenant");
        Client client = new Client(tenant, userId, sink, properties.clientBuffer());
        client.queue.add(KitchenEvent.snapshotRequired(clock.instant()));
        clientsByTenant.compute(tenant.value(), (id, current) -> {
            Set<Client> clients = current == null ? ConcurrentHashMap.newKeySet() : current;
            if (clients.size() >= properties.maxClientsPerTenant()) {
                throw new TooManyRequestsException("Too many live connections for this restaurant. Close one and "
                        + "try again.", RETRY_AFTER_SECONDS);
            }
            clients.add(client);
            metrics.sseConnected();
            return clients;
        });
        LOG.debug("Kitchen stream connected");
        client.schedule();
        return client;
    }

    /** How many clients the restaurant currently holds. */
    int connectedClients(TenantId tenant) {
        Set<Client> clients = clientsByTenant.get(tenant.value());
        return clients == null ? 0 : clients.size();
    }

    /**
     * Closes every live stream of one staff member of one restaurant, and nobody else's.
     *
     * <p>Called when that member loses access or has their roles changed, so a dismissed cook stops seeing live
     * tickets at once instead of when their access token expires. Their reconnect attempt is refused by the
     * per-request account check.
     *
     * @return how many connections were closed
     */
    int disconnect(TenantId tenant, UUID userId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(userId, "userId");
        Set<Client> clients = clientsByTenant.get(tenant.value());
        if (clients == null) {
            return 0;
        }
        int closed = 0;
        for (Client client : List.copyOf(clients)) {
            if (userId.equals(client.userId)) {
                client.remove();
                closed++;
            }
        }
        return closed;
    }

    /**
     * A staff member lost access or changed roles. Runs only after that transaction committed, so a change that
     * rolled back never closes a screen.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void onStaffAccessRevoked(StaffAccessRevokedEvent event) {
        int closed = disconnect(event.tenantId(), event.userId());
        if (closed > 0) {
            LOG.info("Kitchen streams closed after a staff access change streams={}", closed);
        }
    }

    // ------------------------------------------------------------------------------------------ publishing

    /** A paid order reached the kitchen. Runs only after the releasing transaction committed. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void onOrderReleased(OrderReleasedEvent event) {
        publishSafely(event.tenantId(), () -> KitchenEvent.orderReleased(event.orderId(), event.orderNumber(),
                event.tableLabel(), OrderStatus.NEW, event.version(), event.occurredAt()));
    }

    /** The kitchen moved an order. Runs only after the transition's transaction committed. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void onOrderStatusChanged(OrderStatusChangedEvent event) {
        publishSafely(event.tenantId(), () -> KitchenEvent.orderStatusChanged(event.orderId(), event.orderNumber(),
                event.tableLabel(), event.status(), event.version(), event.occurredAt()));
    }

    /**
     * Units left an order's ticket. Runs only after the amending transaction committed, and publishes a hint with
     * no line data on it: the board refetches, so the cancelled quantity reaches the screen from the board read
     * rather than from the stream.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void onOrderAmended(OrderAmendedEvent event) {
        publishSafely(event.tenantId(), () -> KitchenEvent.orderAmended(event.orderId(), event.orderNumber(),
                event.tableLabel(), event.version(), event.occurredAt()));
    }

    /**
     * Hands an event to every client of the restaurant. This is the single seam a multi-replica fan-out would replace.
     * It never throws: the change it announces is already committed.
     */
    void publish(TenantId tenant, KitchenEvent event) {
        Set<Client> clients = clientsByTenant.get(tenant.value());
        if (clients == null) {
            return;
        }
        for (Client client : List.copyOf(clients)) {
            client.offer(event);
        }
    }

    private void publishSafely(TenantId tenant, Supplier<KitchenEvent> event) {
        try {
            TenantContext.runAs(tenant, () -> {
                publish(tenant, event.get());
                return null;
            });
        } catch (RuntimeException e) {
            // After commit there is nothing to roll back; the screens recover by refetching the board.
            LOG.warn("Kitchen event could not be published cause={}", e.getClass().getSimpleName());
        }
    }

    private void heartbeatAll() {
        try {
            for (Set<Client> clients : clientsByTenant.values()) {
                for (Client client : List.copyOf(clients)) {
                    client.offerHeartbeat();
                }
            }
        } catch (RuntimeException e) {
            LOG.warn("Kitchen heartbeat failed cause={}", e.getClass().getSimpleName());
        }
    }

    @PreDestroy
    void shutdown() {
        heartbeats.shutdownNow();
        List<Client> all = new ArrayList<>();
        clientsByTenant.values().forEach(all::addAll);
        all.forEach(Client::remove);
        delivery.shutdownNow();
    }

    // ------------------------------------------------------------------------------------------ one client

    /** One connected screen: a bounded queue drained, in order, by one task at a time. */
    final class Client {
        private final TenantId tenant;
        /** The staff member watching, or null when the connection was registered without one. */
        private final UUID userId;
        private final EventSink sink;
        private final BlockingQueue<KitchenEvent> queue;
        private final AtomicBoolean running = new AtomicBoolean();
        private final AtomicBoolean closed = new AtomicBoolean();

        private Client(TenantId tenant, UUID userId, EventSink sink, int buffer) {
            this.tenant = tenant;
            this.userId = userId;
            this.sink = sink;
            this.queue = new ArrayBlockingQueue<>(buffer);
        }

        void offer(KitchenEvent event) {
            if (closed.get()) {
                return;
            }
            if (!queue.offer(event)) {
                LOG.warn("Kitchen stream client is too slow and was dropped");
                remove();
                return;
            }
            schedule();
        }

        void offerHeartbeat() {
            if (!closed.get() && queue.isEmpty() && queue.offer(HEARTBEAT)) {
                schedule();
            }
        }

        private void schedule() {
            if (closed.get() || !running.compareAndSet(false, true)) {
                return;
            }
            try {
                delivery.execute(this::drain);
            } catch (RejectedExecutionException e) {
                running.set(false);
                remove();
            }
        }

        private void drain() {
            try {
                // Explicitly rebound: this runs on another thread, which has no tenant of its own.
                TenantContext.runAs(tenant, () -> {
                    KitchenEvent next;
                    while (!closed.get() && (next = queue.poll()) != null) {
                        deliver(next);
                    }
                    return null;
                });
            } finally {
                running.set(false);
                if (!closed.get() && !queue.isEmpty()) {
                    schedule();
                }
            }
        }

        private void deliver(KitchenEvent event) {
            try {
                if (event == HEARTBEAT) {
                    sink.heartbeat();
                } else {
                    sink.send(event);
                }
            } catch (IOException | RuntimeException e) {
                // A disconnected or broken client: forget it. The order change it missed is safe in the database.
                LOG.debug("Kitchen stream write failed cause={}", e.getClass().getSimpleName());
                remove();
            }
        }

        /** Forgets this client and ends its connection. Safe to call from any thread, any number of times. */
        void remove() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            clientsByTenant.computeIfPresent(tenant.value(), (id, clients) -> {
                clients.remove(this);
                metrics.sseDisconnected();
                return clients.isEmpty() ? null : clients;
            });
            queue.clear();
            try {
                sink.close();
            } catch (RuntimeException e) {
                LOG.debug("Kitchen stream close failed cause={}", e.getClass().getSimpleName());
            }
            LOG.debug("Kitchen stream disconnected");
        }
    }

    /** Writes frames to a servlet response through Spring's emitter. */
    private static final class EmitterSink implements EventSink {
        private final SseEmitter emitter;

        private EmitterSink(SseEmitter emitter) {
            this.emitter = emitter;
        }

        @Override
        public void send(KitchenEvent event) throws IOException {
            emitter.send(SseEmitter.event().id(event.eventId()).name(event.type())
                    .data(event, MediaType.APPLICATION_JSON));
        }

        @Override
        public void heartbeat() throws IOException {
            emitter.send(SseEmitter.event().comment(HEARTBEAT_COMMENT));
        }

        @Override
        public void close() {
            emitter.complete();
        }
    }
}
