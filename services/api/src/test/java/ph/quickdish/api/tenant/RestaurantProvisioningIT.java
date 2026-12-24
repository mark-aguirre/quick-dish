package ph.quickdish.api.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.crypto.AssociatedData;
import ph.quickdish.api.common.crypto.CredentialCipher;
import ph.quickdish.api.common.crypto.CredentialCipherException;
import ph.quickdish.api.common.crypto.EncryptedValue;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "quickdish.operator.key=" + RestaurantProvisioningIT.OPERATOR_KEY)
@ActiveProfiles("test")
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class RestaurantProvisioningIT {

    static final String OPERATOR_KEY = "it-operator-key-0123456789abcdef-0123456789";
    private static final String PASSWORD = "correct horse battery staple";
    private static final String SECRET_KEY = "sk_test_AbCdEf0123456789SecretKey";
    private static final String WEBHOOK_SECRET = "whsk_AbCdEf0123456789WebhookSecret";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    private RestaurantProvisioningService provisioning;
    @Autowired
    private RestaurantPaymentCredentialRepository credentials;
    @Autowired
    private CredentialCipher cipher;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private javax.sql.DataSource dataSource;
    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void clean() {
        jdbc.execute("truncate table restaurant_provisioning_requests, restaurant_payment_credentials, "
                + "staff_refresh_tokens, staff_users, restaurants cascade");
    }

    // ---------------------------------------------------------------- provisioning (service)

    private static ProvisionRestaurantCommand command(String key, String slug) {
        return new ProvisionRestaurantCommand(key, slug, "Casa Verde", "owner@casa.test", "Casa Owner", PASSWORD);
    }

    private int count(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Integer.class);
    }

    @Test
    void provisionCreatesOneRestaurantAndFirstAdminWithAnArgon2idHash() {
        ProvisionedRestaurant result = provisioning.provision(command("key-0001-aaaa", "casa-verde"));

        assertThat(result.replayed()).isFalse();
        assertThat(result.slug()).isEqualTo("casa-verde");
        assertThat(count("restaurants")).isEqualTo(1);
        assertThat(count("staff_users")).isEqualTo(1);
        Map<String, Object> admin = jdbc.queryForMap(
                "select id, email, display_name, password_hash, array_to_string(roles, ',') as roles, status, "
                        + "restaurant_id from staff_users");
        assertThat(admin.get("email")).isEqualTo("owner@casa.test");
        assertThat(admin.get("roles")).isEqualTo("ADMIN");
        assertThat(admin.get("status")).isEqualTo("ACTIVE");
        assertThat(admin.get("restaurant_id")).isEqualTo(result.id());
        String hash = (String) admin.get("password_hash");
        assertThat(hash).startsWith("{argon2id}$argon2id$").doesNotContain(PASSWORD);
        assertThat(passwordEncoder.matches(PASSWORD, hash)).isTrue();
        assertThat(passwordEncoder.matches("another password!", hash)).isFalse();
        assertThat(result.admin().id()).isEqualTo(admin.get("id"));
        assertThat(result.toString()).doesNotContain(PASSWORD).doesNotContain("argon2");
    }

    @Test
    void commandNeverPrintsThePassword() {
        assertThat(command("key-0001-aaaa", "casa-verde").toString()).doesNotContain(PASSWORD);
    }

    @Test
    void slugAndEmailAreNormalizedBeforePersistence() {
        ProvisionedRestaurant result = provisioning.provision(new ProvisionRestaurantCommand(
                "key-0002-aaaa", "  Casa-UNO ", "  Casa Uno  ", "  Owner@Casa.TEST ", "  Owner  ", PASSWORD));

        assertThat(result.slug()).isEqualTo("casa-uno");
        assertThat(result.name()).isEqualTo("Casa Uno");
        assertThat(result.admin().email()).isEqualTo("owner@casa.test");
        assertThat(jdbc.queryForObject("select slug from restaurants", String.class)).isEqualTo("casa-uno");
        assertThat(jdbc.queryForObject("select email from staff_users", String.class)).isEqualTo("owner@casa.test");
    }

    @Test
    void sameKeyAndSameRequestReturnsTheSameTenantWithoutASecondAdmin() {
        ProvisionedRestaurant first = provisioning.provision(command("key-0003-aaaa", "casa-verde"));
        ProvisionedRestaurant second = provisioning.provision(new ProvisionRestaurantCommand(
                "key-0003-aaaa", " CASA-verde ", "Casa Verde", " OWNER@casa.test", "Casa Owner", PASSWORD));

        assertThat(second.replayed()).isTrue();
        assertThat(second.id()).isEqualTo(first.id());
        assertThat(second.admin().id()).isEqualTo(first.admin().id());
        assertThat(count("restaurants")).isEqualTo(1);
        assertThat(count("staff_users")).isEqualTo(1);
        assertThat(count("restaurant_provisioning_requests")).isEqualTo(1);
    }

    @Test
    void reusingAKeyForADifferentRequestIsAConflict() {
        provisioning.provision(command("key-0004-aaaa", "casa-verde"));

        assertThatThrownBy(() -> provisioning.provision(command("key-0004-aaaa", "casa-rosa")))
                .isInstanceOf(ProvisioningConflictException.class);
        assertThatThrownBy(() -> provisioning.provision(new ProvisionRestaurantCommand(
                "key-0004-aaaa", "casa-verde", "Casa Verde", "other@casa.test", "Casa Owner", PASSWORD)))
                .isInstanceOf(ProvisioningConflictException.class);
        assertThatThrownBy(() -> provisioning.provision(new ProvisionRestaurantCommand(
                "key-0004-aaaa", "casa-verde", "Casa Verde", "owner@casa.test", "Casa Owner",
                "a different long password")))
                .isInstanceOf(ProvisioningConflictException.class);
        assertThat(count("restaurants")).isEqualTo(1);
        assertThat(count("staff_users")).isEqualTo(1);
    }

    @Test
    void aTakenSlugUnderANewKeyIsAConflictThatLeavesNoPartialState() {
        provisioning.provision(command("key-0005-aaaa", "casa-verde"));

        assertThatThrownBy(() -> provisioning.provision(command("key-0005-bbbb", "CASA-VERDE")))
                .isInstanceOf(ProvisioningConflictException.class);

        assertThat(count("restaurants")).isEqualTo(1);
        assertThat(count("staff_users")).isEqualTo(1);
        assertThat(count("restaurant_provisioning_requests")).isEqualTo(1);
    }

    @Test
    void anInvalidRequestStoresNothingAndDoesNotBurnTheKey() {
        assertThatThrownBy(() -> provisioning.provision(command("key-0006-aaaa", "not a slug!")))
                .isInstanceOf(InvalidProvisioningRequestException.class);
        assertThatThrownBy(() -> provisioning.provision(new ProvisionRestaurantCommand(
                "key-0006-aaaa", "casa-verde", "Casa Verde", "owner@casa.test", "Casa Owner", "short")))
                .isInstanceOf(InvalidProvisioningRequestException.class)
                .hasMessageNotContaining("short");
        assertThat(count("restaurants")).isZero();
        assertThat(count("restaurant_provisioning_requests")).isZero();

        assertThat(provisioning.provision(command("key-0006-aaaa", "casa-verde")).replayed()).isFalse();
    }

    @Test
    void concurrentRequestsWithTheSameKeyCreateExactlyOneTenantAndAdmin() throws Exception {
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ProvisionedRestaurant>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            Callable<ProvisionedRestaurant> task = () -> {
                start.await();
                return provisioning.provision(command("key-0007-aaaa", "casa-verde"));
            };
            futures.add(pool.submit(task));
        }
        start.countDown();
        Set<UUID> ids = new java.util.HashSet<>();
        long created = 0;
        for (Future<ProvisionedRestaurant> future : futures) {
            ProvisionedRestaurant result = future.get();
            ids.add(result.id());
            if (!result.replayed()) {
                created++;
            }
        }
        pool.shutdown();

        assertThat(ids).hasSize(1);
        assertThat(created).isEqualTo(1);
        assertThat(count("restaurants")).isEqualTo(1);
        assertThat(count("staff_users")).isEqualTo(1);
    }

    // ---------------------------------------------------------------- provisioning (HTTP)

    private static String json(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                default -> out.append(c < 0x20 || c == 0x7f || c > 0x7e ? "\\u%04x".formatted((int) c) : c);
            }
        }
        return out.append('"').toString();
    }

    private static String provisionBody(String slug, String email, String password) {
        return ("{\"slug\":%s,\"name\":\"Casa Verde\",\"admin\":{\"email\":%s,\"displayName\":\"Casa Owner\","
                + "\"password\":%s}}").formatted(json(slug), json(email), json(password));
    }

    private HttpResponse<String> send(String method, String path, String operatorKey, String idempotencyKey,
            String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:%d%s".formatted(port, path)))
                .header("Content-Type", "application/json");
        if (operatorKey != null) {
            builder.header("X-Operator-Key", operatorKey);
        }
        if (idempotencyKey != null) {
            builder.header("Idempotency-Key", idempotencyKey);
        }
        builder.method(method, body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body));
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String idempotencyKey, String body) throws Exception {
        return send("POST", "/api/internal/v1/restaurants", OPERATOR_KEY, idempotencyKey, body);
    }

    @Test
    void postCreatesThenReplaysWithoutLeakingCredentials() throws Exception {
        String body = provisionBody("casa-verde", "owner@casa.test", PASSWORD);

        HttpResponse<String> created = post("http-key-0001", body);
        HttpResponse<String> replay = post("http-key-0001", body);

        assertThat(created.statusCode()).isEqualTo(201);
        String id = JsonPath.read(created.body(), "$.id");
        assertThat(created.headers().firstValue("Location")).contains("/api/internal/v1/restaurants/" + id);
        assertThat((String) JsonPath.read(created.body(), "$.slug")).isEqualTo("casa-verde");
        assertThat((String) JsonPath.read(created.body(), "$.admin.email")).isEqualTo("owner@casa.test");
        assertThat((List<String>) JsonPath.read(created.body(), "$.admin.roles")).containsExactly("ADMIN");
        assertThat(created.headers().firstValue("Cache-Control")).hasValueSatisfying(v -> assertThat(v).contains("no-store"));
        assertThat(created.headers().firstValue("Idempotent-Replayed")).isEmpty();

        assertThat(replay.statusCode()).isEqualTo(200);
        assertThat(replay.headers().firstValue("Idempotent-Replayed")).contains("true");
        assertThat((String) JsonPath.read(replay.body(), "$.id")).isEqualTo(id);
        assertThat((String) JsonPath.read(replay.body(), "$.admin.id"))
                .isEqualTo(JsonPath.read(created.body(), "$.admin.id"));

        for (String responseBody : List.of(created.body(), replay.body())) {
            assertThat(responseBody).doesNotContainIgnoringCase("password").doesNotContain("argon2")
                    .doesNotContain(PASSWORD);
        }
        assertThat(count("restaurants")).isEqualTo(1);
        assertThat(count("staff_users")).isEqualTo(1);
    }

    @Test
    void postReuseOfAKeyForADifferentRequestReturns409Problem() throws Exception {
        post("http-key-0002", provisionBody("casa-verde", "owner@casa.test", PASSWORD));

        HttpResponse<String> conflict = post("http-key-0002", provisionBody("casa-rosa", "owner@casa.test", PASSWORD));

        assertThat(conflict.statusCode()).isEqualTo(409);
        assertThat(conflict.headers().firstValue("Content-Type")).hasValueSatisfying(
                value -> assertThat(value).startsWith("application/problem+json"));
        assertThat((String) JsonPath.read(conflict.body(), "$.type")).isEqualTo("urn:quickdish:problem:conflict");
        assertThat(conflict.body()).doesNotContain(PASSWORD);
        assertThat(count("restaurants")).isEqualTo(1);
    }

    @Test
    void postWithATakenSlugReturns409() throws Exception {
        post("http-key-0003", provisionBody("casa-verde", "owner@casa.test", PASSWORD));

        HttpResponse<String> conflict = post("http-key-0004", provisionBody("CASA-VERDE", "x@casa.test", PASSWORD));

        assertThat(conflict.statusCode()).isEqualTo(409);
        assertThat(count("staff_users")).isEqualTo(1);
    }

    @Test
    void postRejectsInvalidInputWith400AndPersistsNothing() throws Exception {
        List<String> bodies = List.of(
                provisionBody("not a slug!", "owner@casa.test", PASSWORD),
                provisionBody("caf\u00e9s", "owner@casa.test", PASSWORD),
                provisionBody("casa-verde", "owner\t@casa.test", PASSWORD),
                provisionBody("casa-verde", "owner\u00a0@casa.test", PASSWORD),
                provisionBody("casa-verde", "not-an-email", PASSWORD),
                provisionBody("casa-verde", "owner@casa.test", "short"),
                provisionBody("casa-verde", "owner@casa.test", "a".repeat(129)),
                "{\"slug\":\"casa-verde\",\"name\":\"  \",\"admin\":{\"email\":\"owner@casa.test\","
                        + "\"displayName\":\"Owner\",\"password\":\"" + PASSWORD + "\"}}",
                "{\"slug\":\"casa-verde\",\"name\":\"Casa\"}",
                "{not json");
        for (String body : bodies) {
            HttpResponse<String> response = post("http-key-0005", body);
            assertThat(response.statusCode()).as(body).isEqualTo(400);
            assertThat(response.headers().firstValue("Content-Type")).as(body).hasValueSatisfying(
                    value -> assertThat(value).startsWith("application/problem+json"));
            assertThat(response.body()).as(body).doesNotContain(PASSWORD);
        }
        assertThat(count("restaurants")).isZero();
        assertThat(count("restaurant_provisioning_requests")).isZero();
    }

    @Test
    void postRequiresAWellFormedIdempotencyKey() throws Exception {
        String body = provisionBody("casa-verde", "owner@casa.test", PASSWORD);

        assertThat(post(null, body).statusCode()).isEqualTo(400);
        assertThat(post("short", body).statusCode()).isEqualTo(400);
        assertThat(post("has spaces in it", body).statusCode()).isEqualTo(400);
        assertThat(post("x".repeat(129), body).statusCode()).isEqualTo(400);
        assertThat(count("restaurants")).isZero();
    }

    @Test
    void internalEndpointsRequireTheOperatorKey() throws Exception {
        String body = provisionBody("casa-verde", "owner@casa.test", PASSWORD);
        String credentialsPath = "/api/internal/v1/restaurants/%s/paymongo-credentials".formatted(UUID.randomUUID());

        assertThat(send("POST", "/api/internal/v1/restaurants", null, "http-key-0006", body).statusCode())
                .isEqualTo(401);
        assertThat(send("POST", "/api/internal/v1/restaurants", "wrong", "http-key-0006", body).statusCode())
                .isEqualTo(401);
        assertThat(send("PUT", credentialsPath, null, null, "{}").statusCode()).isEqualTo(401);
        assertThat(send("PUT", credentialsPath, "wrong", null, "{}").statusCode()).isEqualTo(401);
        // Path-parameter and duplicate-slash spellings must not slip past the filter.
        assertThat(send("POST", "/api;x=1/internal/v1/restaurants", null, "http-key-0006", body).statusCode())
                .isIn(401, 404);
        assertThat(send("POST", "/api/internal;x=1/v1/restaurants", null, "http-key-0006", body).statusCode())
                .isIn(401, 404);
        assertThat(count("restaurants")).isZero();
    }

    // ---------------------------------------------------------------- credentials

    private UUID provisionRestaurant(String key, String slug) {
        return provisioning.provision(command(key, slug)).id();
    }

    private static String credentialsBody(String environment, String secretKey, String webhookSecret, String methods) {
        return ("{\"environment\":\"%s\",\"secretKey\":\"%s\",\"webhookEndpointId\":\"hook_AbC123\","
                + "\"webhookSecret\":\"%s\",\"enabledMethods\":%s}")
                .formatted(environment, secretKey, webhookSecret, methods);
    }

    private HttpResponse<String> putCredentials(UUID restaurantId, String body) throws Exception {
        return send("PUT", "/api/internal/v1/restaurants/%s/paymongo-credentials".formatted(restaurantId),
                OPERATOR_KEY, null, body);
    }

    @Test
    void putStoresCredentialsEncryptedAndNeverReturnsThem(CapturedOutput output) throws Exception {
        UUID id = provisionRestaurant("key-0100-aaaa", "casa-verde");

        HttpResponse<String> response = putCredentials(id,
                credentialsBody("TEST", SECRET_KEY, WEBHOOK_SECRET, "[\"gcash\",\"card\",\"gcash\"]"));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat((String) JsonPath.read(response.body(), "$.restaurantId")).isEqualTo(id.toString());
        assertThat((String) JsonPath.read(response.body(), "$.environment")).isEqualTo("TEST");
        assertThat((List<String>) JsonPath.read(response.body(), "$.enabledMethods")).containsExactly("card", "gcash");
        assertThat((String) JsonPath.read(response.body(), "$.webhookEndpointId")).isEqualTo("hook_AbC123");
        assertThat((Boolean) JsonPath.read(response.body(), "$.secretKeyConfigured")).isTrue();
        assertThat((Boolean) JsonPath.read(response.body(), "$.webhookSecretConfigured")).isTrue();
        assertThat(response.body()).doesNotContain(SECRET_KEY).doesNotContain(WEBHOOK_SECRET)
                .doesNotContain("sk_test").doesNotContain("whsk_");

        Map<String, Object> row = jdbc.queryForMap("select * from restaurant_payment_credentials");
        byte[] secretCiphertext = (byte[]) row.get("secret_key_ciphertext");
        byte[] secretNonce = (byte[]) row.get("secret_key_nonce");
        byte[] webhookCiphertext = (byte[]) row.get("webhook_secret_ciphertext");
        assertThat(secretNonce).hasSize(12);
        assertThat(new String(secretCiphertext, java.nio.charset.StandardCharsets.ISO_8859_1))
                .doesNotContain("sk_test");
        assertThat(new String(webhookCiphertext, java.nio.charset.StandardCharsets.ISO_8859_1))
                .doesNotContain("whsk_");
        assertThat(((Number) row.get("secret_key_master_key_version")).intValue()).isEqualTo(1);
        assertThat(row.get("environment")).isEqualTo("TEST");
        assertThat(row.get("webhook_endpoint_id")).isEqualTo("hook_AbC123");

        RestaurantPaymentCredential stored = credentials
                .findByRestaurantIdAndEnvironment(id, PaymentEnvironment.TEST).orElseThrow();
        assertThat(stored.revealSecretKey(cipher)).isEqualTo(SECRET_KEY);
        assertThat(stored.revealWebhookSecret(cipher)).isEqualTo(WEBHOOK_SECRET);
        assertThat(stored.getEnabledMethods()).containsExactly("card", "gcash");

        assertThat(output.getAll()).doesNotContain(SECRET_KEY).doesNotContain(WEBHOOK_SECRET)
                .doesNotContain(PASSWORD).doesNotContain(OPERATOR_KEY);
    }

    @Test
    void credentialCiphertextIsBoundToItsRestaurantEnvironmentAndField() throws Exception {
        UUID restaurant = provisionRestaurant("key-0101-aaaa", "casa-verde");
        UUID other = provisionRestaurant("key-0101-bbbb", "casa-rosa");
        putCredentials(restaurant, credentialsBody("TEST", SECRET_KEY, WEBHOOK_SECRET, "[\"card\"]"));
        Map<String, Object> row = jdbc.queryForMap("select * from restaurant_payment_credentials");
        EncryptedValue secret = new EncryptedValue(((Number) row.get("secret_key_master_key_version")).intValue(),
                (byte[]) row.get("secret_key_nonce"), (byte[]) row.get("secret_key_ciphertext"));

        assertThat(cipher.decrypt(secret, AssociatedData.of("paymongo-secret-key", restaurant, "TEST")))
                .isEqualTo(SECRET_KEY);
        assertThatThrownBy(() -> cipher.decrypt(secret, AssociatedData.of("paymongo-secret-key", other, "TEST")))
                .isInstanceOf(CredentialCipherException.class);
        assertThatThrownBy(() -> cipher.decrypt(secret, AssociatedData.of("paymongo-secret-key", restaurant, "LIVE")))
                .isInstanceOf(CredentialCipherException.class);
        assertThatThrownBy(() -> cipher.decrypt(secret,
                AssociatedData.of("paymongo-webhook-secret", restaurant, "TEST")))
                .isInstanceOf(CredentialCipherException.class);
    }

    @Test
    void testAndLiveCredentialsAreStoredIndependently() throws Exception {
        UUID id = provisionRestaurant("key-0102-aaaa", "casa-verde");
        putCredentials(id, credentialsBody("TEST", SECRET_KEY, WEBHOOK_SECRET, "[\"card\"]"));
        putCredentials(id, credentialsBody("LIVE", "sk_live_LiveSecretKey0123456789", "whsk_LiveWebhookSecret01",
                "[\"gcash\",\"qrph\"]"));

        assertThat(count("restaurant_payment_credentials")).isEqualTo(2);
        RestaurantPaymentCredential test = credentials.findByRestaurantIdAndEnvironment(id, PaymentEnvironment.TEST)
                .orElseThrow();
        RestaurantPaymentCredential live = credentials.findByRestaurantIdAndEnvironment(id, PaymentEnvironment.LIVE)
                .orElseThrow();
        assertThat(test.revealSecretKey(cipher)).isEqualTo(SECRET_KEY);
        assertThat(live.revealSecretKey(cipher)).isEqualTo("sk_live_LiveSecretKey0123456789");
        assertThat(test.getEnabledMethods()).containsExactly("card");
        assertThat(live.getEnabledMethods()).containsExactly("gcash", "qrph");

        putCredentials(id, credentialsBody("TEST", "sk_test_RotatedSecretKey0123456", "whsk_RotatedWebhook012345",
                "[\"paymaya\"]"));

        assertThat(count("restaurant_payment_credentials")).isEqualTo(2);
        RestaurantPaymentCredential rotated = credentials
                .findByRestaurantIdAndEnvironment(id, PaymentEnvironment.TEST).orElseThrow();
        assertThat(rotated.revealSecretKey(cipher)).isEqualTo("sk_test_RotatedSecretKey0123456");
        assertThat(rotated.getEnabledMethods()).containsExactly("paymaya");
        assertThat(credentials.findByRestaurantIdAndEnvironment(id, PaymentEnvironment.LIVE).orElseThrow()
                .revealSecretKey(cipher)).isEqualTo("sk_live_LiveSecretKey0123456789");
    }

    @Test
    void putRejectsInvalidCredentialsWith400() throws Exception {
        UUID id = provisionRestaurant("key-0103-aaaa", "casa-verde");
        List<String> bodies = List.of(
                credentialsBody("STAGING", SECRET_KEY, WEBHOOK_SECRET, "[\"card\"]"),
                credentialsBody("test", SECRET_KEY, WEBHOOK_SECRET, "[\"card\"]"),
                credentialsBody("LIVE", SECRET_KEY, WEBHOOK_SECRET, "[\"card\"]"),
                credentialsBody("TEST", "sk_live_WrongEnvironmentKey0123", WEBHOOK_SECRET, "[\"card\"]"),
                credentialsBody("TEST", "pk_test_PublicKey0123456789", WEBHOOK_SECRET, "[\"card\"]"),
                credentialsBody("TEST", SECRET_KEY, "", "[\"card\"]"),
                credentialsBody("TEST", SECRET_KEY, WEBHOOK_SECRET, "[]"),
                credentialsBody("TEST", SECRET_KEY, WEBHOOK_SECRET, "[\"bitcoin\"]"),
                credentialsBody("TEST", SECRET_KEY, WEBHOOK_SECRET, "[\"CARD\"]"),
                credentialsBody("TEST", SECRET_KEY, WEBHOOK_SECRET, "null"),
                credentialsBody("TEST", SECRET_KEY + "\n", WEBHOOK_SECRET, "[\"card\"]"),
                "{\"environment\":\"TEST\",\"secretKey\":\"" + SECRET_KEY + "\"}");
        for (String body : bodies) {
            HttpResponse<String> response = putCredentials(id, body);
            assertThat(response.statusCode()).as(body).isEqualTo(400);
            assertThat(response.body()).as(body).doesNotContain(SECRET_KEY).doesNotContain(WEBHOOK_SECRET);
        }
        assertThat(count("restaurant_payment_credentials")).isZero();
    }

    @Test
    void putForAnUnknownRestaurantIs404AndABadIdIs400() throws Exception {
        String body = credentialsBody("TEST", SECRET_KEY, WEBHOOK_SECRET, "[\"card\"]");

        assertThat(putCredentials(UUID.randomUUID(), body).statusCode()).isEqualTo(404);
        assertThat(send("PUT", "/api/internal/v1/restaurants/not-a-uuid/paymongo-credentials", OPERATOR_KEY, null,
                body).statusCode()).isEqualTo(400);
        assertThat(count("restaurant_payment_credentials")).isZero();
    }

    @Test
    void databaseRejectsUnknownMethodsEnvironmentsAndBadNonces() {
        UUID id = provisionRestaurant("key-0104-aaaa", "casa-verde");
        String insert = "insert into restaurant_payment_credentials (id, restaurant_id, environment, "
                + "secret_key_ciphertext, secret_key_nonce, secret_key_master_key_version, webhook_endpoint_id, "
                + "webhook_secret_ciphertext, webhook_secret_nonce, webhook_secret_master_key_version, "
                + "enabled_methods) values (?, ?, ?, ?, ?, 1, 'hook_x', ?, ?, 1, %s)";
        byte[] ciphertext = new byte[32];
        byte[] nonce = new byte[12];

        assertThatThrownBy(() -> jdbc.update(insert.formatted("array['bitcoin']"), UUID.randomUUID(), id, "TEST",
                ciphertext, nonce, ciphertext, nonce)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert.formatted("array[]::text[]"), UUID.randomUUID(), id, "TEST",
                ciphertext, nonce, ciphertext, nonce)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert.formatted("array['card']"), UUID.randomUUID(), id, "STAGING",
                ciphertext, nonce, ciphertext, nonce)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert.formatted("array['card']"), UUID.randomUUID(), id, "TEST",
                ciphertext, new byte[8], ciphertext, nonce)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.update(insert.formatted("array['card','qrph']"), UUID.randomUUID(), id, "TEST",
                ciphertext, nonce, ciphertext, nonce)).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update(insert.formatted("array['card']"), UUID.randomUUID(), id, "TEST",
                ciphertext, nonce, ciphertext, nonce)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void firstWriteThatLosesTheInsertRaceReturns409NotAServerError() throws Exception {
        UUID id = provisionRestaurant("key-0106-aaaa", "casa-verde");
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (java.sql.Connection rival = dataSource.getConnection()) {
            // A competing first write holds the (restaurant, environment) key uncommitted.
            rival.setAutoCommit(false);
            try (java.sql.PreparedStatement insert = rival.prepareStatement(
                    "insert into restaurant_payment_credentials (id, restaurant_id, environment, "
                            + "secret_key_ciphertext, secret_key_nonce, secret_key_master_key_version, "
                            + "webhook_endpoint_id, webhook_secret_ciphertext, webhook_secret_nonce, "
                            + "webhook_secret_master_key_version, enabled_methods) "
                            + "values (?, ?, 'TEST', ?, ?, 1, 'hook_rival', ?, ?, 1, array['card'])")) {
                insert.setObject(1, UUID.randomUUID());
                insert.setObject(2, id);
                insert.setBytes(3, new byte[32]);
                insert.setBytes(4, new byte[12]);
                insert.setBytes(5, new byte[32]);
                insert.setBytes(6, new byte[12]);
                insert.executeUpdate();
            }
            Future<HttpResponse<String>> losing = pool.submit(() -> putCredentials(id,
                    credentialsBody("TEST", SECRET_KEY, WEBHOOK_SECRET, "[\"card\"]")));
            awaitInsertWaitingOnALock();

            rival.commit();

            HttpResponse<String> response = losing.get(30, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(response.statusCode()).isEqualTo(409);
            assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                    value -> assertThat(value).startsWith("application/problem+json"));
            assertThat((String) JsonPath.read(response.body(), "$.type")).isEqualTo("urn:quickdish:problem:conflict");
            assertThat(response.body()).doesNotContain(SECRET_KEY).doesNotContain(WEBHOOK_SECRET);
        } finally {
            pool.shutdownNow();
        }
        assertThat(count("restaurant_payment_credentials")).isEqualTo(1);
        assertThat(jdbc.queryForObject("select webhook_endpoint_id from restaurant_payment_credentials",
                String.class)).isEqualTo("hook_rival");
    }

    @Test
    void concurrentFirstWritesYieldOnlySuccessOrDocumentedConflict() throws Exception {
        int threads = 8;
        for (int round = 0; round < 3; round++) {
            UUID id = provisionRestaurant("key-0107-r" + round, "casa-race-" + round);
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<HttpResponse<String>>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return putCredentials(id, credentialsBody("TEST", SECRET_KEY, WEBHOOK_SECRET, "[\"card\"]"));
                }));
            }
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<HttpResponse<String>> future : futures) {
                HttpResponse<String> response = future.get(60, java.util.concurrent.TimeUnit.SECONDS);
                statuses.add(response.statusCode());
                assertThat(response.body()).doesNotContain(SECRET_KEY).doesNotContain(WEBHOOK_SECRET);
            }
            pool.shutdown();

            assertThat(statuses).as("round %d statuses", round).contains(200).isSubsetOf(200, 409);
            assertThat(jdbc.queryForObject(
                    "select count(*) from restaurant_payment_credentials where restaurant_id = ?",
                    Integer.class, id)).isEqualTo(1);
        }
    }

    private void awaitInsertWaitingOnALock() throws InterruptedException {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < deadline) {
            Integer waiting = jdbc.queryForObject(
                    "select count(*) from pg_stat_activity where wait_event_type = 'Lock' "
                            + "and query ilike 'insert into restaurant_payment_credentials%'", Integer.class);
            if (waiting != null && waiting > 0) {
                return;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("The competing credential insert never started waiting on the lock");
    }

    // ---------------------------------------------------------------- demo visitors

    private static String demoVisitorBody(String email, String password, String experience) {
        String fields = "\"email\":%s,\"displayName\":\"Demo visitor\",\"password\":%s"
                .formatted(json(email), json(password));
        return experience == null
                ? "{%s}".formatted(fields)
                : "{%s,\"experience\":\"%s\"}".formatted(fields, experience);
    }

    private HttpResponse<String> putDemoVisitor(UUID restaurantId, String body) throws Exception {
        return send("PUT", "/api/internal/v1/restaurants/%s/demo-visitor".formatted(restaurantId), OPERATOR_KEY,
                null, body);
    }

    private String rolesOf(String email) {
        return jdbc.queryForObject("select array_to_string(roles, ',') from staff_users where email = ?",
                String.class, email);
    }

    @Test
    void eachDemoExperienceProvisionsItsOwnFixedRoleSet() throws Exception {
        UUID id = provisionRestaurant("key-0200-aaaa", "demo");

        for (String[] expected : new String[][] {
                {"FULL", "demo-visitor@quickdish.test", "DEMO"},
                {"CASHIER", "demo-cashier@quickdish.test", "DEMO,CASHIER"},
                {"KITCHEN", "demo-kitchen@quickdish.test", "DEMO,KITCHEN"}}) {
            String experience = expected[0];
            String email = expected[1];

            HttpResponse<String> response = putDemoVisitor(id, demoVisitorBody(email, PASSWORD, experience));

            assertThat(response.statusCode()).as(experience).isEqualTo(200);
            assertThat((String) JsonPath.read(response.body(), "$.email")).isEqualTo(email);
            assertThat((List<String>) JsonPath.read(response.body(), "$.roles")).as(experience)
                    .containsExactlyInAnyOrder(expected[2].split(","));
            assertThat(rolesOf(email)).as("as stored, " + experience).isEqualTo(expected[2]);
            assertThat(response.body()).as(experience).doesNotContain(PASSWORD).doesNotContain("argon2");
        }
        assertThat(count("staff_users")).as("the owner plus one account per experience").isEqualTo(4);
    }

    @Test
    void anAbsentExperienceStillMeansTheReadOnlyConsoleVisitor() throws Exception {
        // Every caller written before the chooser existed sends no experience, and must keep provisioning
        // exactly the account it always did.
        UUID id = provisionRestaurant("key-0201-aaaa", "demo");

        HttpResponse<String> response = putDemoVisitor(id,
                demoVisitorBody("demo-visitor@quickdish.test", PASSWORD, null));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat((List<String>) JsonPath.read(response.body(), "$.roles")).containsExactly("DEMO");
    }

    @Test
    void aRepeatRunResetsThePasswordAndLeavesTheRolesAndTheAccountAsTheyWere() throws Exception {
        UUID id = provisionRestaurant("key-0202-aaaa", "demo");
        String email = "demo-cashier@quickdish.test";
        putDemoVisitor(id, demoVisitorBody(email, PASSWORD, "CASHIER"));
        jdbc.update("update staff_users set status = 'DEACTIVATED' where email = ?", email);

        HttpResponse<String> again = putDemoVisitor(id, demoVisitorBody(email, "a rotated demo password", "CASHIER"));

        assertThat(again.statusCode()).as("re-running the seed converges instead of failing").isEqualTo(200);
        assertThat(rolesOf(email)).isEqualTo("DEMO,CASHIER");
        assertThat(jdbc.queryForObject("select status from staff_users where email = ?", String.class, email))
                .isEqualTo("ACTIVE");
        String hash = jdbc.queryForObject("select password_hash from staff_users where email = ?", String.class,
                email);
        assertThat(passwordEncoder.matches("a rotated demo password", hash)).isTrue();
        assertThat(passwordEncoder.matches(PASSWORD, hash)).isFalse();
        assertThat(count("staff_users")).as("still the owner and the one visitor").isEqualTo(2);
    }

    @Test
    void switchingAVisitorFromOneExperienceToAnotherIsTheSameCall() throws Exception {
        UUID id = provisionRestaurant("key-0203-aaaa", "demo");
        String email = "demo-visitor@quickdish.test";
        putDemoVisitor(id, demoVisitorBody(email, PASSWORD, "FULL"));

        assertThat(putDemoVisitor(id, demoVisitorBody(email, PASSWORD, "KITCHEN")).statusCode()).isEqualTo(200);

        assertThat(rolesOf(email)).isEqualTo("DEMO,KITCHEN");
    }

    @Test
    void aRealMembersAddressIsAConflictRatherThanADemotionToReadOnly() throws Exception {
        UUID id = provisionRestaurant("key-0204-aaaa", "demo");

        HttpResponse<String> conflict = putDemoVisitor(id, demoVisitorBody("owner@casa.test", PASSWORD, "CASHIER"));

        assertThat(conflict.statusCode()).isEqualTo(409);
        assertThat((String) JsonPath.read(conflict.body(), "$.type"))
                .isEqualTo("urn:quickdish:problem:demo-visitor-conflict");
        assertThat(conflict.body()).doesNotContain(PASSWORD);
        assertThat(rolesOf("owner@casa.test")).as("the restaurant's own administrator is untouched")
                .isEqualTo("ADMIN");
    }

    @Test
    void anUnknownExperienceIsRefusedBeforeAnyAccountIsTouched() throws Exception {
        UUID id = provisionRestaurant("key-0205-aaaa", "demo");

        HttpResponse<String> refused = putDemoVisitor(id,
                demoVisitorBody("demo-admin@quickdish.test", PASSWORD, "ADMIN"));

        assertThat(refused.statusCode()).as("the experience names a fixed role set, so an unknown one is input "
                + "the server does not have").isEqualTo(400);
        assertThat(count("staff_users")).isEqualTo(1);
    }

    @Test
    void databaseRejectsStaffEmailsWithControlOrSpaceCharacters() {
        UUID id = provisionRestaurant("key-0105-aaaa", "casa-verde");

        assertThatThrownBy(() -> jdbc.update(
                "insert into staff_users (id, restaurant_id, email, display_name, password_hash, roles, status) "
                        + "values (?, ?, ?, 'x', 'h', array['ADMIN'], 'ACTIVE')",
                UUID.randomUUID(), id, "ad min@casa.test")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(
                "insert into staff_users (id, restaurant_id, email, display_name, password_hash, roles, status) "
                        + "values (?, ?, ?, 'x', 'h', array['ADMIN'], 'ACTIVE')",
                UUID.randomUUID(), id, "admin\u00a0@casa.test")).isInstanceOf(DataIntegrityViolationException.class);
    }
}
