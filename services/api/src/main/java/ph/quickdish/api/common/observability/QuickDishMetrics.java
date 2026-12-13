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
    private static final Set<String> RATE_LIMIT_CATEGORIES =
            Set.of("public-read", "public-write", "auth", "staff", "other");
    private static final Set<String> EMAIL_KINDS = Set.of("STAFF_INVITE", "STAFF_PASSWORD_RESET");
    private final MeterRegistry registry;
    private final AtomicInteger webhookPending = new AtomicInteger();
    private final AtomicInteger webhookFailed = new AtomicInteger();
    private final AtomicInteger sseConnections = new AtomicInteger();
    private final AtomicInteger rateLimitTrackedKeys = new AtomicInteger();

    public QuickDishMetrics(MeterRegistry registry) {
        this.registry = registry;
        registry.gauge("quickdish.webhook.pending", webhookPending);
        registry.gauge("quickdish.webhook.failed", webhookFailed);
        registry.gauge("quickdish.sse.connections", sseConnections);
        registry.gauge("quickdish.ratelimit.tracked.keys", rateLimitTrackedKeys);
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

    /** One request refused by the rate limiter. The category is the only dimension; no address, tenant or path. */
    public void rateLimitRejected(String category) {
        Counter.builder("quickdish.ratelimit.rejected")
                .tag("category", bounded(category, RATE_LIMIT_CATEGORIES))
                .register(registry).increment();
    }

    /** One request admitted without being counted because a limiter's key table was full: raise its max-keys. */
    public void rateLimitUntracked() {
        Counter.builder("quickdish.ratelimit.untracked").register(registry).increment();
    }

    /** Client keys the limiters are holding, so the bound on their memory is visible. */
    public void rateLimitTrackedKeys(int count) {
        rateLimitTrackedKeys.set(Math.max(0, count));
    }

    /** One message handed to the mail system. The kind is the only dimension; no recipient, tenant or body. */
    public void emailSent(String kind) {
        Counter.builder("quickdish.email.sent")
                .tag("kind", bounded(kind, EMAIL_KINDS))
                .register(registry).increment();
    }

    /** One message the mail system refused. Raise an alert on this: invitations are not arriving. */
    public void emailFailed(String kind) {
        Counter.builder("quickdish.email.failures")
                .tag("kind", bounded(kind, EMAIL_KINDS))
                .register(registry).increment();
    }

    /** One message dropped because the delivery queue was full: the mail server is not keeping up. */
    public void emailRejected() {
        Counter.builder("quickdish.email.rejected").register(registry).increment();
    }

    private static String bounded(String value, Set<String> allowed) {
        return allowed.contains(value) ? value : "other";
    }
}
