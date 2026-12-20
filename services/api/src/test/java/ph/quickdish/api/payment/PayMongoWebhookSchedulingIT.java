package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static ph.quickdish.api.payment.WebhookTestSupport.header;
import static ph.quickdish.api.payment.WebhookTestSupport.paidEvent;

import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.diningtable.SceneTokenService;
import ph.quickdish.api.payment.WebhookTestSupport.Response;
import ph.quickdish.api.payment.WebhookTestSupport.SeededOrder;
import ph.quickdish.api.tenant.PaymentCredentialService;
import ph.quickdish.api.tenant.PaymentEnvironment;
import ph.quickdish.api.tenant.StorePaymentCredentialsCommand;

/**
 * With the timers on (the deployment default), a verified paid event is released by the worker with nobody calling it:
 * the request returns first, and the order becomes NEW shortly after.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class PayMongoWebhookSchedulingIT {

    private static final String SECRET = "whsk_SchedulingWebhookSecret0001";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @DynamicPropertySource
    static void timers(DynamicPropertyRegistry registry) {
        registry.add("quickdish.payment.webhook.scheduling", () -> "true");
        registry.add("quickdish.payment.webhook.worker.poll-interval", () -> "PT0.2S");
        registry.add("quickdish.payment.webhook.worker.initial-delay", () -> "PT0S");
    }

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private SceneTokenService scenes;
    @Autowired
    private PaymentCredentialService credentials;
    @LocalServerPort
    private int port;

    @Test
    void theWorkerReleasesAStoredEventOnItsOwnAfterTheRequestHasReturned() {
        // No truncate here, unlike every other webhook test: this is the one class whose worker timer is on, and its
        // container is this class's own, so there is nothing to clear and a truncate would only race the worker's
        // poll for the locks the cascade needs (observed as a deadlock).
        UUID restaurantId = WebhookTestSupport.restaurant(jdbc, "casa-verde", "Casa Verde");
        UUID tableId = WebhookTestSupport.table(jdbc, scenes, restaurantId, "Table 7");
        credentials.store(new StorePaymentCredentialsCommand(restaurantId, "TEST", "sk_test_SchedulingKey000000001",
                "hook_sched1", SECRET, List.of("card")));
        SeededOrder order = WebhookTestSupport.order(jdbc, restaurantId, tableId, 1, 12_500, PaymentEnvironment.TEST,
                "PENDING");
        byte[] body = paidEvent("evt_Scheduled00000000001", order.sessionId(), order.orderNumber(), 12_500, "PHP",
                false);

        Response response = WebhookTestSupport.post(HttpClient.newHttpClient(), port,
                "/api/webhooks/paymongo/test", body, header(body, SECRET, Instant.now(), PaymentEnvironment.TEST),
                "application/json");

        assertThat(response.status()).isEqualTo(200);
        Awaitility.await().atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(100)).untilAsserted(() ->
                assertThat(jdbc.queryForObject("select status from orders where id = ?", String.class,
                        order.orderId())).isEqualTo("NEW"));
        assertThat(jdbc.queryForObject("select status from payments where order_id = ?", String.class,
                order.orderId())).isEqualTo("PAID");
        assertThat(jdbc.queryForObject("select count(*) from order_status_events where order_id = ? and status = 'NEW'",
                Integer.class, order.orderId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("select result_code from payment_webhook_events", String.class))
                .isEqualTo("RELEASED");
    }
}
