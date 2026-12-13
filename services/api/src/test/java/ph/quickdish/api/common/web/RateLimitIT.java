package ph.quickdish.api.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * The limiter as a deployed filter: real HTTP, the real security chain, the real client-address resolution.
 *
 * <p>The budgets are lowered to single digits so crossing a threshold costs a handful of requests, and the
 * loopback address is declared a trusted proxy so each test can present its own client through
 * {@code X-Forwarded-For}. There is deliberately no way to reset the limiter's state (it is not a bean), so every
 * test spends its own key.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
@TestPropertySource(properties = {
        "quickdish.rate-limit.public-read.limit=3",
        "quickdish.rate-limit.auth.limit=2",
        "quickdish.rate-limit.staff.limit=3",
        "quickdish.rate-limit.other.limit=3",
        "quickdish.security.trusted-proxy-cidrs=127.0.0.1/32"})
class RateLimitIT {

    private static final int PUBLIC_READ = 3;
    private static final int AUTH = 2;
    private static final int STAFF = 3;
    private static final SecureRandom RANDOM = new SecureRandom();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private JwtService jwtService;
    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();
    private UUID casaId;
    private UUID azulId;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        casaId = restaurant("casa-verde", "Casa Verde");
        azulId = restaurant("casa-azul", "Casa Azul");
    }

    // ------------------------------------------------------------------------------- crossing a threshold

    @Test
    void requestsUnderTheLimitAreServedAndTheNextOneIsRefusedWithRetryInformation() {
        String client = clientAddress();

        List<Response> allowed = new ArrayList<>();
        for (int i = 0; i < PUBLIC_READ; i++) {
            allowed.add(get(menuPath(randomScene()), client));
        }
        Response refused = get(menuPath(randomScene()), client);

        assertThat(allowed).allSatisfy(response -> assertThat(response.status())
                .as("served by the application, not the limiter").isEqualTo(404));
        assertThat(refused.status()).isEqualTo(429);
        assertThat(refused.header("Content-Type")).startsWith("application/problem+json");
        assertThat(refused.header("Cache-Control")).isEqualTo("no-store");
        assertThat(Long.parseLong(refused.header("Retry-After"))).isGreaterThanOrEqualTo(1);
        assertThat(refused.header("RateLimit-Limit")).isEqualTo(String.valueOf(PUBLIC_READ));
        assertThat(refused.header("RateLimit-Remaining")).isEqualTo("0");
        assertThat(refused.header("RateLimit-Reset")).isEqualTo(refused.header("Retry-After"));
        assertThat(refused.<String>json("$.type")).isEqualTo("urn:quickdish:problem:too-many-requests");
        assertThat(refused.<Number>json("$.status").intValue()).isEqualTo(429);
        assertThat(refused.<String>json("$.detail")).isEqualTo("Too many requests. Try again later.");
        assertThat(refused.<String>json("$.requestId")).isNotBlank();
        assertThat(refused.body()).doesNotContain(client);
    }

    @Test
    void anotherClientBehindTheSameProxyKeepsItsOwnBudget() {
        String exhausted = clientAddress();
        for (int i = 0; i <= PUBLIC_READ; i++) {
            get(menuPath(randomScene()), exhausted);
        }
        assertThat(get(menuPath(randomScene()), exhausted).status()).isEqualTo(429);

        assertThat(get(menuPath(randomScene()), clientAddress()).status())
                .as("the next diner is unaffected").isEqualTo(404);
    }

    @Test
    void twoRestaurantsStaffDoNotShareTheStaffBudget() {
        String casaToken = token(casaId);
        String azulToken = token(azulId);
        String client = clientAddress();

        for (int i = 0; i < STAFF; i++) {
            Response allowed = staffGet("/api/staff/v1/orders", casaToken, client);
            assertThat(allowed.status()).as("the token must be verified for the staff key to apply")
                    .isNotIn(401, 403, 429);
        }
        assertThat(staffGet("/api/staff/v1/orders", casaToken, client).status()).isEqualTo(429);

        assertThat(staffGet("/api/staff/v1/orders", azulToken, client).status())
                .as("another restaurant's budget, from the very same address").isNotIn(401, 403, 429);
    }

    @Test
    void theAuthenticationRoutesHaveTheirOwnTighterBudget() {
        String client = clientAddress();

        for (int i = 0; i < AUTH; i++) {
            assertThat(post("/api/staff/v1/auth/login", "{}", client).status())
                    .as("refused by validation, not by the limiter").isEqualTo(400);
        }

        Response refused = post("/api/staff/v1/auth/login", "{}", client);
        assertThat(refused.status()).isEqualTo(429);
        assertThat(refused.header("RateLimit-Limit")).as("the auth budget, not the staff one")
                .isEqualTo(String.valueOf(AUTH));
        assertThat(refused.<String>json("$.type")).isEqualTo("urn:quickdish:problem:too-many-requests");
    }

    // --------------------------------------------------------- operational and provider routes are untouched

    @Test
    void probesMetricsAndWebhookDeliveriesAreNeverRateLimited() {
        String client = clientAddress();
        List<Response> operational = new ArrayList<>();

        // Well past every lowered budget in this class, including the 'other' one these paths would fall into.
        for (int i = 0; i < 12; i++) {
            operational.add(get("/actuator/health", client));
            operational.add(get("/actuator/prometheus", client));
            operational.add(post("/api/webhooks/paymongo/test", "{\"data\":{}}", client));
        }

        assertThat(operational).allSatisfy(response ->
                assertThat(response.status()).as("no operational or provider request may be shed").isNotEqualTo(429));
        assertThat(get("/actuator/health", client).status()).isEqualTo(200);
        assertThat(get("/actuator/prometheus", client).status()).isEqualTo(200);
    }

    @Test
    void theRejectionCounterIsPublishedToPrometheus() {
        String client = clientAddress();
        for (int i = 0; i <= PUBLIC_READ; i++) {
            get(menuPath(randomScene()), client);
        }
        assertThat(get(menuPath(randomScene()), client).status()).isEqualTo(429);

        String metrics = get("/actuator/prometheus", client).body();

        assertThat(metrics).contains("quickdish_ratelimit_rejected_total");
        assertThat(metrics).contains("category=\"public-read\"");
        assertThat(metrics).doesNotContain(client);
    }

    // --------------------------------------------------------------------------------------------- helpers

    private record Response(int status, String body, java.net.http.HttpHeaders headers) {
        String header(String name) {
            return headers.firstValue(name).orElse("");
        }

        <T> T json(String path) {
            return JsonPath.read(body, path);
        }
    }

    private Response get(String path, String client) {
        return send("GET", path, null, null, client);
    }

    private Response post(String path, String body, String client) {
        return send("POST", path, body, null, client);
    }

    private Response staffGet(String path, String token, String client) {
        return send("GET", path, null, token, client);
    }

    private Response send(String method, String path, String body, String token, String client) {
        HttpRequest.Builder builder = HttpRequest
                .newBuilder(URI.create("http://127.0.0.1:%d%s".formatted(port, path)))
                .header("X-Forwarded-For", client);
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        builder.method(method, body == null
                ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        try {
            HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            return new Response(response.statusCode(), response.body(), response.headers());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** A client address no other test in this class uses, because the limiter cannot be reset. */
    private static String clientAddress() {
        return "198.51.%d.%d".formatted(RANDOM.nextInt(1, 255), RANDOM.nextInt(1, 255));
    }

    private static String menuPath(String scene) {
        return "/api/public/v1/tables/" + scene + "/menu";
    }

    private static String randomScene() {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private UUID restaurant(String slug, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, ?, true)", id, slug, name);
        return id;
    }

    private String token(UUID restaurantId) {
        return StaffTestTokens.issueFor(jwtService, jdbc, restaurantId, List.of("ADMIN"));
    }
}
