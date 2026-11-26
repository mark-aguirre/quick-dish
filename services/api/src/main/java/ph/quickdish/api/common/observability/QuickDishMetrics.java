package ph.quickdish.api.common.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

/** Low-cardinality operational metrics. No tenant, token, payload, or provider identifier is a tag. */
@Component
public final class QuickDishMetrics {
    private static final Set<String> PAYMENT_REASONS = Set.of("timeout", "provider", "storage", "other");
    private static final Set<String> TRANSITION_REASONS = Set.of("conflict", "invalid", "missing", "other");
    private final MeterRegistry registry;
    private final AtomicInteger webhookPending = new AtomicInteger();
    private final AtomicInteger webhookFailed = new AtomicInteger();
    private final AtomicInteger sseConnections = new AtomicInteger();

    public QuickDishMetrics(MeterRegistry registry) {
        this.registry = registry;
        registry.gauge("quickdish.webhook.pending", webhookPending);
        registry.gauge("quickdish.webhook.failed", webhookFailed);
        registry.gauge("quickdish.sse.connections", sseConnections);
    }

    public void paymentStartFailed(String reason) {
        Counter.builder("quickdish.payment.start.failures")
                .tag("reason", bounded(reason, PAYMENT_REASONS))
                .register(registry).increment();
    }

    public void webhookPending(int count) {
        webhookPending.set(Math.max(0, count));
    }

    public void webhookBacklog(long pending, long failed) {
        webhookPending.set((int) Math.min(Integer.MAX_VALUE, Math.max(0, pending)));
        webhookFailed.set((int) Math.min(Integer.MAX_VALUE, Math.max(0, failed)));
    }

    public void sseConnected() {
        sseConnections.incrementAndGet();
    }

    public void sseDisconnected() {
        sseConnections.updateAndGet(value -> Math.max(0, value - 1));
    }

    public void transitionRefused(String reason) {
        Counter.builder("quickdish.order.transitions.refused")
                .tag("reason", bounded(reason, TRANSITION_REASONS))
                .register(registry).increment();
    }

    private static String bounded(String value, Set<String> allowed) {
        return allowed.contains(value) ? value : "other";
    }
}
