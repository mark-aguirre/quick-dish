package ph.quickdish.api.common.observability;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.PatternLayout;
import ch.qos.logback.classic.spi.LoggingEvent;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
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

    @Test
    void productionJsonCaptureRedactsSensitiveValuesAndPreservesRequestCorrelation() {
        String tenantId = "11111111-1111-4111-8111-111111111111";
        String credential = "sk_test_CANARY_CREDENTIAL_123456";
        String token = "eyJhbGciOiJIUzI1NiJ9.CANARY_TOKEN.signature";
        String providerBody = "{\"provider_payload\":\"CANARY_PROVIDER_BODY\"}";
        String scene = "CANARYSCENETOKEN1234567890abcdef";
        String e2eSecret = "CANARY_E2E_SECRET_123456789";
        String requestId = "trace-123_ABC";
        LoggerContext context = new LoggerContext();
        PatternLayout.DEFAULT_CONVERTER_SUPPLIER_MAP.put("redact", SensitiveLogValueConverter::new);
        PatternLayout layout = new PatternLayout();
        layout.setContext(context);
        layout.setPattern("{\"requestId\":\"%X{requestId:-}\",\"message\":\"%redact(%msg)\"}%n");
        layout.start();
        MDC.put("requestId", requestId);
        try {
            LoggingEvent event = new LoggingEvent(ObservabilityTest.class.getName(),
                    context.getLogger("production-capture"), Level.INFO,
                    "tenantId=%s credential=%s authorization=%s providerPayload=%s sceneToken=%s e2eSecret=%s"
                            .formatted(tenantId, credential, token, providerBody, scene, e2eSecret),
                    null, null);
            event.setMDCPropertyMap(MDC.getCopyOfContextMap());
            String captured = new String(layout.doLayout(event).getBytes(StandardCharsets.UTF_8),
                    StandardCharsets.UTF_8);

            assertThat(captured).contains(requestId, "[REDACTED]")
                    .doesNotContain(tenantId, credential, token, "CANARY_PROVIDER_BODY", scene, e2eSecret);
        } finally {
            MDC.clear();
            context.stop();
        }
    }
}
