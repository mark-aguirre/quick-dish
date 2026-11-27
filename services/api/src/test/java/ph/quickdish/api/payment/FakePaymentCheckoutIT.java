package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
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
import ph.quickdish.api.common.web.PublicRateLimitFilter;
import ph.quickdish.api.diningtable.SceneToken;
import ph.quickdish.api.diningtable.SceneTokenService;

/**
 * The local end-to-end setup: the {@code local-e2e} profile with {@code gateway=fake} and a local checkout base. A
 * checkout answers a URL on that base, the payment row records it as a FAKE session, and no PayMongo account, key or
 * network call is involved. The URL rule that production PayMongo rows follow is tested in
 * {@code PaymentCheckoutIT} and {@code PayMongoGatewayTest}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles({"test", "local-e2e"})
@Testcontainers
class FakePaymentCheckoutIT {

    private static final String FAKE_BASE = "http://localhost:4173/fake-checkout";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @DynamicPropertySource
    static void fake(DynamicPropertyRegistry registry) {
        registry.add("quickdish.payment.gateway", () -> "fake");
        registry.add("quickdish.payment.fake.checkout-base-url", () -> FAKE_BASE);
    }

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private SceneTokenService scenes;

    @Autowired
    private PublicRateLimitFilter rateLimit;

    @Autowired
    private PaymentGateway gateway;

    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();
    private String scene;
    private UUID dish;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        rateLimit.reset();
        UUID restaurantId = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, 'casa-verde', 'Casa Verde', true)",
                restaurantId);
        SceneToken token = scenes.issue();
        UUID tableId = UUID.randomUUID();
        jdbc.update("insert into dining_tables (id, restaurant_id, label, scene_token_hash, scene_token_key_version, "
                + "scene_token_nonce, scene_token_ciphertext) values (?, ?, 'Table 7', ?, 1, "
                + "decode('000000000000000000000000', 'hex'), '\\x01'::bytea)",
                tableId, restaurantId, token.hash());
        jdbc.update("insert into dining_chairs (id, restaurant_id, table_id, label, display_order, ordering_enabled, "
                + "scene_token_hash, scene_token_key_version, scene_token_nonce, scene_token_ciphertext, "
                + "scene_token_issued_at) values (?, ?, ?, 'Chair 01', 0, true, ?, 1, "
                + "decode('000000000000000000000000', 'hex'), '\\x01'::bytea, now())",
                UUID.randomUUID(), restaurantId, tableId, token.hash());
        scene = token.value();
        UUID category = UUID.randomUUID();
        jdbc.update("insert into categories (id, restaurant_id, name, display_position, available) "
                + "values (?, ?, 'Mains', 0, true)", category, restaurantId);
        dish = UUID.randomUUID();
        jdbc.update("insert into products (id, restaurant_id, category_id, name, price_centavos, display_position, "
                + "available) values (?, ?, ?, 'Adobo', 15000, 0, true)", dish, restaurantId, category);
    }

    @Test
    void localE2eUsesTheFakeGatewayAndReturnsTheLocalCheckoutPageOfTheSession() {
        assertThat(gateway).isInstanceOf(FakePaymentGateway.class);

        Result first = checkout("req-1");
        Map<String, Object> payment = jdbc.queryForMap("select * from payments");
        String sessionId = (String) payment.get("provider_session_id");

        assertThat(first.status()).isEqualTo(201);
        assertThat(sessionId).startsWith("cs_fake_");
        assertThat((String) JsonPath.read(first.body(), "$.checkoutUrl")).isEqualTo(FAKE_BASE + "/" + sessionId);
        assertThat(payment.get("checkout_url")).isEqualTo(FAKE_BASE + "/" + sessionId);
        assertThat(payment.get("provider")).isEqualTo("FAKE");
        assertThat(payment.get("status")).isEqualTo("PENDING");
        assertThat(first.body()).doesNotContain("paymongo");
    }

    @Test
    void aRepeatReturnsTheSameLocalCheckoutUrlAndNoSecondPayment() {
        Result first = checkout("req-1");
        Result again = checkout("req-1");

        assertThat(again.status()).isEqualTo(200);
        assertThat((String) JsonPath.read(again.body(), "$.checkoutUrl"))
                .isEqualTo(JsonPath.read(first.body(), "$.checkoutUrl"));
        assertThat(jdbc.queryForObject("select count(*) from payments", Integer.class)).isEqualTo(1);
    }

    private Result checkout(String label) {
        String key = UUID.nameUUIDFromBytes(label.getBytes(StandardCharsets.UTF_8)).toString();
        String body = "{\"clientRequestId\":\"" + key + "\",\"items\":[{\"productId\":\"" + dish
                + "\",\"quantity\":1}]}";
        HttpRequest request = HttpRequest
                .newBuilder(URI.create("http://127.0.0.1:%d/api/public/v1/tables/%s/checkout".formatted(port, scene)))
                .timeout(Duration.ofSeconds(30)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            return new Result(response.statusCode(), response.body());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private record Result(int status, String body) {
    }
}
