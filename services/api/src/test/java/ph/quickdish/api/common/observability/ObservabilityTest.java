package ph.quickdish.api.common.observability;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import ph.quickdish.api.common.storage.ObjectStorage;
import ph.quickdish.api.common.storage.ObjectStorageException;

class ObservabilityTest {
    @Test
    void recordsOnlyBoundedOperationalDimensions() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        QuickDishMetrics metrics = new QuickDishMetrics(registry);

        metrics.paymentStartFailed("timeout");
        metrics.webhookPending(3);
        metrics.sseConnected();
        metrics.transitionRefused("conflict");
        metrics.sseDisconnected();

        assertThat(registry.get("quickdish.payment.start.failures").tag("reason", "timeout").counter().count())
                .isEqualTo(1);
        assertThat(registry.get("quickdish.webhook.pending").gauge().value()).isEqualTo(3);
        assertThat(registry.get("quickdish.sse.connections").gauge().value()).isZero();
        assertThat(registry.get("quickdish.order.transitions.refused").tag("reason", "conflict").counter().count())
                .isEqualTo(1);
        assertThat(registry.getMeters()).allSatisfy(meter ->
                assertThat(meter.getId().getTags()).noneMatch(tag -> tag.getKey().contains("tenant")));
    }

    @Test
    void readinessIsDownWhenObjectStorageIsUnavailable() {
        ObjectStorage storage = new ObjectStorage() {
            public void put(String key, byte[] content, String type) { }
            public void delete(String key) { }
            public java.util.Optional<java.io.InputStream> open(String key) { return java.util.Optional.empty(); }
            public void checkHealth() { throw new ObjectStorageException("unavailable", new IllegalStateException()); }
        };

        assertThat(new ObjectStorageHealthIndicator(storage).health().getStatus().getCode()).isEqualTo("DOWN");
    }
}
