package ph.quickdish.api.identity;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "quickdish.operator.key=" + StaffAuthIT.OPERATOR_KEY)
@ActiveProfiles("test")
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
@Import(StaffAuthIT.ProbeController.class)
// Every request in this class comes from the loopback address, so the whole class looks like one client to
// RateLimitFilter and makes far more sign-in attempts per minute than the auth budget allows. The failure
// budgets this class does assert are LoginThrottle and SignupThrottle; RateLimitIT asserts the request budget.
@TestPropertySource(properties = "quickdish.rate-limit.enabled=false")
class StaffAuthIT {
    static final String OPERATOR_KEY = "it-operator-key-0123456789abcdef-0123456789";
    private static final String PASSWORD = "correct horse battery staple";
    private static final String WRONG_PASSWORD = "wrong horse battery staple";
    private static final String SIGNUP = "/api/staff/v1/auth/signup";
    private static final String LOGIN = "/api/staff/v1/auth/login";
    private static final String REFRESH = "/api/staff/v1/auth/refresh";
    private static final String LOGOUT = "/api/staff/v1/auth/logout";
    private static final String PROBE = "/api/staff/v1/_probe";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private StaffUserRepository users;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private JwtService jwtService;
    @Value("${quickdish.security.jwt.secret}")
    private String jwtSecret;
    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();
    private UUID casaId;
    private UUID azulId;
    private String suffix;
    private StaffUser casaAdmin;
    private StaffUser casaKitchen;
    private StaffUser azulAdmin;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurant_provisioning_requests, restaurant_payment_credentials, "
                + "staff_refresh_tokens, staff_users, restaurants cascade");
        // Emails are unique per test because the in-memory login throttle lives as long as the context.
        suffix = UUID.randomUUID().toString().substring(0, 8);
        casaId = restaurant("casa-verde", true);
        azulId = restaurant("casa-azul", true);
        casaAdmin = user(casaId, "admin-" + suffix + "@casa.test", true, "ADMIN");
        casaKitchen = user(casaId, "kitchen-" + suffix + "@casa.test", true, "KITCHEN");
        azulAdmin = user(azulId, "admin-" + suffix + "@azul.test", true, "ADMIN");
    }

    // ------------------------------------------------------------------------------------ login

    @Test
    void loginIssuesATenantAndRoleBoundSessionAndStoresOnlyTheRefreshTokenHash() {
        Response response = login("casa-verde", casaAdmin.getEmail(), PASSWORD);

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.header("Cache-Control")).contains("no-store");
        String accessToken = response.json("$.accessToken");
        String refreshToken = response.json("$.refreshToken");
        assertThat((Integer) response.json("$.expiresInSeconds")).isEqualTo(900);
        assertThat((String) response.json("$.profile.id")).isEqualTo(casaAdmin.getId().toString());
        assertThat((String) response.json("$.profile.restaurantId")).isEqualTo(casaId.toString());
        assertThat((String) response.json("$.profile.email")).isEqualTo(casaAdmin.getEmail());
        assertThat((List<String>) response.json("$.profile.roles")).containsExactly("ADMIN");
        assertThat(response.body()).doesNotContain("passwordHash").doesNotContain("argon2");

        var jwt = jwtService.decoder().decode(accessToken);
        assertThat(jwt.getSubject()).isEqualTo(casaAdmin.getId().toString());
        assertThat(jwt.getClaimAsString("restaurant_id")).isEqualTo(casaId.toString());
        assertThat(jwt.getClaimAsStringList("roles")).containsExactly("ADMIN");
        assertThat(Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt())).isEqualTo(Duration.ofMinutes(15));

        Map<String, Object> row = jdbc.queryForMap(
                "select token_hash, created_at, expires_at, used_at, revoked_at, restaurant_id, user_id "
                        + "from staff_refresh_tokens");
        assertThat((byte[]) row.get("token_hash")).isEqualTo(sha256(refreshToken));
        assertThat(Duration.between(instant(row.get("created_at")), instant(row.get("expires_at"))))
                .isEqualTo(Duration.ofDays(30));
        assertThat(row.get("used_at")).isNull();
        assertThat(row.get("revoked_at")).isNull();
        assertThat(row.get("restaurant_id")).isEqualTo(casaId);
        assertThat(row.get("user_id")).isEqualTo(casaAdmin.getId());
        assertThat(jdbc.queryForObject("select count(*) from staff_refresh_tokens where encode(token_hash, 'escape') "
                + "like '%' || ? || '%'", Integer.class, refreshToken)).isZero();
    }

    @Test
    void passwordsAreVerifiedAgainstTheArgon2idHashAndEmailAndSlugAreNormalized() {
        assertThat(casaAdmin.getPasswordHash()).startsWith("{argon2id}$argon2id$");

        assertThat(login("  Casa-Verde ", "  " + casaAdmin.getEmail().toUpperCase() + " ", PASSWORD).status())
                .isEqualTo(200);
        assertThat(login("casa-verde", casaAdmin.getEmail(), WRONG_PASSWORD).status()).isEqualTo(401);
    }

    @Test
    void everyLoginFailureLooksTheSame() {
        jdbc.update("update staff_users set status = 'DEACTIVATED' where id = ?", casaKitchen.getId());
        String inactive = "inactive-" + suffix + "@x.test";
        UUID inactiveRestaurant = restaurant("closed-cafe", false);
        user(inactiveRestaurant, inactive, true, "ADMIN");

        List<Response> failures = List.of(
                login("casa-verde", casaAdmin.getEmail(), WRONG_PASSWORD),
                login("casa-verde", "nobody-" + suffix + "@casa.test", PASSWORD),
                login("no-such-restaurant", casaAdmin.getEmail(), PASSWORD),
                login("casa-azul", casaAdmin.getEmail(), PASSWORD),
                login("casa-verde", casaKitchen.getEmail(), PASSWORD),
                login("closed-cafe", inactive, PASSWORD),
                login("casa-verde", "\u212Aitchen-" + suffix + "@casa.test", PASSWORD));

        for (Response failure : failures) {
            assertThat(failure.status()).isEqualTo(401);
            assertThat(failure.header("Content-Type")).startsWith("application/problem+json");
            assertThat((String) failure.json("$.detail")).isEqualTo("Invalid restaurant, email, or password.");
            assertThat((String) failure.json("$.type")).isEqualTo("urn:quickdish:problem:unauthorized");
            assertThat((String) failure.json("$.requestId")).isNotBlank();
        }
        assertThat(jdbc.queryForObject("select count(*) from staff_refresh_tokens", Integer.class)).isZero();
    }

    @Test
    void provisionedAdminCanLogInThroughTheRealProvisioningFlow() {
        Response created = send("POST", "/api/internal/v1/restaurants",
                """
                {"slug":"nueva-mesa","name":"Nueva Mesa","admin":{"email":"owner@nueva.test",
                 "displayName":"Owner","password":"%s"}}""".formatted(PASSWORD),
                Map.of("X-Operator-Key", OPERATOR_KEY, "Idempotency-Key", "provision-key-0001"));
        assertThat(created.status()).isEqualTo(201);

        Response session = login("nueva-mesa", "owner@nueva.test", PASSWORD);

        assertThat(session.status()).isEqualTo(200);
        assertThat((List<String>) session.json("$.profile.roles")).containsExactly("ADMIN");
    }

    @Test
    void signupCreatesOneRestaurantAndAdminReturnsASessionAndSafelyHandlesRetriesAndConflicts() {
        String body = """
                {"restaurantName":"Mesa Nueva","restaurantSlug":"mesa-nueva","displayName":"Ana Reyes",
                 "email":"ana@mesa.test","password":"%s"}""".formatted(PASSWORD);
        Map<String, String> firstKey = Map.of("Idempotency-Key", "signup-key-0001");

        Response created = send("POST", SIGNUP, body, firstKey);
        Response replayed = send("POST", SIGNUP, body, firstKey);
        Response conflict = send("POST", SIGNUP, body.replace("ana@mesa.test", "other@mesa.test"),
                Map.of("Idempotency-Key", "signup-key-0002"));
        Response unknownField = send("POST", SIGNUP, body.replace("}", ",\"role\":\"ADMIN\"}"),
                Map.of("Idempotency-Key", "signup-key-0003"));
        Response missingField = send("POST", SIGNUP, "{\"restaurantName\":\"No Code\"}",
                Map.of("Idempotency-Key", "signup-key-0004"));

        assertThat(created.status()).isEqualTo(200);
        assertThat(created.header("Cache-Control")).contains("no-store");
        assertThat((String) created.json("$.profile.email")).isEqualTo("ana@mesa.test");
        assertThat((String) created.json("$.profile.displayName")).isEqualTo("Ana Reyes");
        assertThat((List<String>) created.json("$.profile.roles")).containsExactly("ADMIN");
        assertThat(created.body()).doesNotContain(PASSWORD).doesNotContainIgnoringCase("password");

        assertThat(replayed.status()).isEqualTo(200);
        assertThat(replayed.json("$.profile.restaurantId").toString())
                .isEqualTo(created.json("$.profile.restaurantId").toString());
        assertThat(jdbc.queryForObject("select count(*) from restaurants where slug = 'mesa-nueva'", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from staff_users where email = 'ana@mesa.test'", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from staff_refresh_tokens where restaurant_id = ?",
                Integer.class, UUID.fromString(created.json("$.profile.restaurantId")))).isEqualTo(2);

        assertThat(conflict.status()).isEqualTo(409);
        assertThat(conflict.body()).doesNotContain(PASSWORD).doesNotContain("other@mesa.test");
        assertThat(unknownField.status()).isEqualTo(400);
        assertThat(missingField.status()).isEqualTo(400);
        assertThat(jdbc.queryForObject("select count(*) from restaurants where slug = 'mesa-nueva'", Integer.class))
                .isEqualTo(1);
    }

    @Test
    void replayingSignupForAnInactiveRestaurantDoesNotIssueAnotherSession() {
        String body = """
                {"restaurantName":"Closed Cafe","restaurantSlug":"closed-signup","displayName":"Ana Reyes",
                 "email":"ana@closed.test","password":"%s"}""".formatted(PASSWORD);
        Map<String, String> key = Map.of("Idempotency-Key", "signup-key-inactive");

        Response created = send("POST", SIGNUP, body, key);
        UUID restaurantId = UUID.fromString(created.json("$.profile.restaurantId"));
        jdbc.update("update restaurants set active = false where id = ?", restaurantId);

        Response replayed = send("POST", SIGNUP, body, key);

        assertThat(created.status()).isEqualTo(200);
        assertThat(replayed.status()).isEqualTo(409);
        assertThat(jdbc.queryForObject("select count(*) from staff_refresh_tokens where restaurant_id = ?",
                Integer.class, restaurantId)).isEqualTo(1);
    }

    // ----------------------------------------------------------------------------------- refresh

    @Test
    void refreshRotatesTheTokenKeepsTheFamilyAndRejectsTheUsedToken() {
        Response first = login("casa-verde", casaKitchen.getEmail(), PASSWORD);
        String firstRefresh = first.json("$.refreshToken");

        Response second = refresh("casa-verde", firstRefresh);

        assertThat(second.status()).isEqualTo(200);
        assertThat(second.header("Cache-Control")).contains("no-store");
        String secondRefresh = second.json("$.refreshToken");
        assertThat(secondRefresh).isNotEqualTo(firstRefresh);
        assertThat((String) second.json("$.accessToken")).isNotEqualTo(first.json("$.accessToken"));
        assertThat((List<String>) second.json("$.profile.roles")).containsExactly("KITCHEN");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "select family_id, used_at, revoked_at, token_hash from staff_refresh_tokens order by created_at");
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).get("family_id")).isEqualTo(rows.get(1).get("family_id"));
        assertThat(rows.get(0).get("used_at")).isNotNull();
        assertThat(rows.get(1).get("used_at")).isNull();
        assertThat((byte[]) rows.get(0).get("token_hash")).isEqualTo(sha256(firstRefresh));
        assertThat((byte[]) rows.get(1).get("token_hash")).isEqualTo(sha256(secondRefresh));
        assertThat(refresh("casa-verde", secondRefresh).status()).isEqualTo(200);
    }

    @Test
    void replayingAUsedRefreshTokenRevokesTheWholeFamilyButNotOtherSessions() {
        String firstRefresh = login("casa-verde", casaAdmin.getEmail(), PASSWORD).json("$.refreshToken");
        String otherSession = login("casa-verde", casaAdmin.getEmail(), PASSWORD).json("$.refreshToken");
        String secondRefresh = refresh("casa-verde", firstRefresh).json("$.refreshToken");

        Response replay = refresh("casa-verde", firstRefresh);

        assertThat(replay.status()).isEqualTo(401);
        assertThat(replay.header("Content-Type")).startsWith("application/problem+json");
        assertThat(refresh("casa-verde", secondRefresh).status()).isEqualTo(401);
        assertThat(jdbc.queryForObject(
                "select count(*) from staff_refresh_tokens where revoked_at is null "
                        + "and family_id = (select family_id from staff_refresh_tokens where token_hash = ?)",
                Integer.class, (Object) sha256(firstRefresh))).isZero();
        assertThat(refresh("casa-verde", otherSession).status()).isEqualTo(200);
    }

    @Test
    void refreshIsScopedToTheRestaurantNamedInTheRequest() {
        String casaRefresh = login("casa-verde", casaAdmin.getEmail(), PASSWORD).json("$.refreshToken");

        assertThat(refresh("casa-azul", casaRefresh).status()).isEqualTo(401);
        assertThat(refresh("no-such-restaurant", casaRefresh).status()).isEqualTo(401);

        // The wrong-tenant attempts neither consumed nor revoked the token.
        assertThat(refresh("casa-verde", casaRefresh).status()).isEqualTo(200);
    }

    @Test
    void refreshRejectsMalformedUnknownExpiredAndInactiveRestaurantTokens() {
        String refreshToken = login("casa-verde", casaAdmin.getEmail(), PASSWORD).json("$.refreshToken");

        assertThat(refresh("casa-verde", "short").status()).isEqualTo(401);
        assertThat(refresh("casa-verde", "A".repeat(43)).status()).isEqualTo(401);

        jdbc.update("update staff_refresh_tokens set created_at = now() - interval '31 days', "
                + "expires_at = now() - interval '1 day'");
        assertThat(refresh("casa-verde", refreshToken).status()).isEqualTo(401);

        jdbc.update("update staff_refresh_tokens set created_at = now(), expires_at = now() + interval '30 days'");
        jdbc.update("update restaurants set active = false where id = ?", casaId);
        assertThat(refresh("casa-verde", refreshToken).status()).isEqualTo(401);
    }

    @Test
    void refreshForADisabledUserFailsAndRevokesTheFamily() {
        String refreshToken = login("casa-verde", casaKitchen.getEmail(), PASSWORD).json("$.refreshToken");
        jdbc.update("update staff_users set status = 'DEACTIVATED' where id = ?", casaKitchen.getId());

        assertThat(refresh("casa-verde", refreshToken).status()).isEqualTo(401);

        assertThat(jdbc.queryForObject("select count(*) from staff_refresh_tokens where revoked_at is null",
                Integer.class)).isZero();
        jdbc.update("update staff_users set status = 'ACTIVE' where id = ?", casaKitchen.getId());
        assertThat(refresh("casa-verde", refreshToken).status()).isEqualTo(401);
    }

    @Test
    void refreshReadsCurrentRolesFromTheDatabase() {
        String refreshToken = login("casa-verde", casaKitchen.getEmail(), PASSWORD).json("$.refreshToken");
        jdbc.update("update staff_users set roles = array['ADMIN','KITCHEN'] where id = ?", casaKitchen.getId());

        Response refreshed = refresh("casa-verde", refreshToken);

        assertThat((List<String>) refreshed.json("$.profile.roles")).containsExactlyInAnyOrder("ADMIN", "KITCHEN");
        assertThat(jwtService.decoder().decode(refreshed.json("$.accessToken")).getClaimAsStringList("roles"))
                .containsExactlyInAnyOrder("ADMIN", "KITCHEN");
    }

    @Test
    void concurrentRefreshOfTheSameTokenSucceedsOnceAndThenKillsTheFamily() throws Exception {
        String refreshToken = login("casa-verde", casaAdmin.getEmail(), PASSWORD).json("$.refreshToken");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Response>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                Callable<Response> call = () -> {
                    ready.countDown();
                    go.await();
                    return refresh("casa-verde", refreshToken);
                };
                futures.add(pool.submit(call));
            }
            ready.await();
            go.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Response> future : futures) {
                statuses.add(future.get().status());
            }
            assertThat(statuses).containsExactlyInAnyOrder(200, 401);
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("select count(*) from staff_refresh_tokens where used_at is null "
                + "and revoked_at is null", Integer.class)).isZero();
    }

    // ------------------------------------------------------------------------------------ logout

    @Test
    void logoutRevokesTheSessionFamilyAndIsIdempotent() {
        String firstRefresh = login("casa-verde", casaAdmin.getEmail(), PASSWORD).json("$.refreshToken");
        String current = refresh("casa-verde", firstRefresh).json("$.refreshToken");

        assertThat(logout("casa-verde", current).status()).isEqualTo(204);
        assertThat(logout("casa-verde", current).status()).isEqualTo(204);
        assertThat(logout("casa-verde", "A".repeat(43)).status()).isEqualTo(204);
        assertThat(logout("no-such-restaurant", current).status()).isEqualTo(204);

        assertThat(refresh("casa-verde", current).status()).isEqualTo(401);
        assertThat(jdbc.queryForObject("select count(*) from staff_refresh_tokens where revoked_at is null",
                Integer.class)).isZero();
    }

    @Test
    void logoutWithAnotherRestaurantsSlugRevokesNothing() {
        String refreshToken = login("casa-verde", casaAdmin.getEmail(), PASSWORD).json("$.refreshToken");

        assertThat(logout("casa-azul", refreshToken).status()).isEqualTo(204);

        assertThat(refresh("casa-verde", refreshToken).status()).isEqualTo(200);
    }

    // ----------------------------------------------------------------------------- login throttle

    @Test
    void fiveFailedLoginsFromTheSameClientRestaurantAndEmailAreThenThrottled() {
        for (int i = 0; i < 5; i++) {
            assertThat(login("casa-verde", casaAdmin.getEmail(), WRONG_PASSWORD).status()).isEqualTo(401);
        }

        Response blocked = login("casa-verde", casaAdmin.getEmail(), WRONG_PASSWORD);

        assertThat(blocked.status()).isEqualTo(429);
        assertThat(blocked.header("Content-Type")).startsWith("application/problem+json");
        assertThat(Integer.parseInt(blocked.header("Retry-After"))).isBetween(1, 900);
        assertThat((String) blocked.json("$.type")).isEqualTo("urn:quickdish:problem:too-many-requests");
        // Even the right password is refused while blocked.
        assertThat(login("casa-verde", casaAdmin.getEmail(), PASSWORD).status()).isEqualTo(429);
        // Other accounts and other restaurants are unaffected.
        assertThat(login("casa-verde", casaKitchen.getEmail(), PASSWORD).status()).isEqualTo(200);
        assertThat(login("casa-azul", azulAdmin.getEmail(), PASSWORD).status()).isEqualTo(200);
    }

    @Test
    void forwardedForHeadersFromAnUntrustedPeerCannotEvadeTheThrottle() {
        for (int i = 0; i < 5; i++) {
            send("POST", LOGIN, loginBody("casa-verde", casaAdmin.getEmail(), WRONG_PASSWORD),
                    Map.of("X-Forwarded-For", "198.51.100." + (10 + i)));
        }

        Response blocked = send("POST", LOGIN, loginBody("casa-verde", casaAdmin.getEmail(), PASSWORD),
                Map.of("X-Forwarded-For", "198.51.100.99"));

        assertThat(blocked.status()).isEqualTo(429);
    }

    @Test
    void aSuccessfulLoginResetsTheFailureCount() {
        for (int round = 0; round < 3; round++) {
            for (int i = 0; i < 4; i++) {
                assertThat(login("casa-verde", casaAdmin.getEmail(), WRONG_PASSWORD).status()).isEqualTo(401);
            }
            assertThat(login("casa-verde", casaAdmin.getEmail(), PASSWORD).status()).isEqualTo(200);
        }
    }

    @Test
    void failuresAreCountedForUnknownAccountsToo() {
        String ghost = "ghost-" + suffix + "@casa.test";
        for (int i = 0; i < 5; i++) {
            assertThat(login("casa-verde", ghost, PASSWORD).status()).isEqualTo(401);
        }

        assertThat(login("casa-verde", ghost, PASSWORD).status()).isEqualTo(429);
    }

    // ------------------------------------------------------------- bearer authentication and roles

    @Test
    void roleEnforcementUsesTheSignedRolesAndReturns403NotAServerError() {
        String admin = login("casa-verde", casaAdmin.getEmail(), PASSWORD).json("$.accessToken");
        String kitchen = login("casa-verde", casaKitchen.getEmail(), PASSWORD).json("$.accessToken");

        assertThat(get(PROBE + "/admin", admin).status()).isEqualTo(200);
        assertThat(get(PROBE + "/kitchen", admin).status()).isEqualTo(200);
        assertThat(get(PROBE + "/kitchen", kitchen).status()).isEqualTo(200);

        Response forbidden = get(PROBE + "/admin", kitchen);
        assertThat(forbidden.status()).isEqualTo(403);
        assertThat(forbidden.header("Content-Type")).startsWith("application/problem+json");
        assertThat((String) forbidden.json("$.type")).isEqualTo("urn:quickdish:problem:forbidden");
        assertThat((String) forbidden.json("$.requestId")).isNotBlank();
        assertThat(forbidden.header("X-Request-ID")).isNotBlank();
    }

    @Test
    void missingInvalidExpiredAndForeignTokensAreRejectedWith401() {
        String valid = login("casa-verde", casaAdmin.getEmail(), PASSWORD).json("$.accessToken");
        String expired = new JwtService(jwtSecret, "quickdish-api", "quickdish-staff",
                Clock.fixed(Instant.now().minus(Duration.ofHours(1)), java.time.ZoneOffset.UTC))
                .issue(casaAdmin.getId(), new TenantId(casaId), List.of("ADMIN")).value();
        String wrongAudience = new JwtService(jwtSecret, "quickdish-api", "someone-else", Clock.systemUTC())
                .issue(casaAdmin.getId(), new TenantId(casaId), List.of("ADMIN")).value();
        String otherKey = new JwtService(java.util.Base64.getEncoder().encodeToString(
                sha256("another-key")),
                "quickdish-api", "quickdish-staff", Clock.systemUTC())
                .issue(casaAdmin.getId(), new TenantId(casaId), List.of("ADMIN")).value();
        String[] parts = valid.split("\\.");
        String tamperedSignature = parts[0] + "." + parts[1] + "." + parts[2].substring(0, parts[2].length() - 2) + "AA";
        String unsigned = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8)) + "." + parts[1] + ".";

        assertThat(send("GET", PROBE + "/whoami", null, Map.of()).status()).isEqualTo(401);
        for (String token : new String[] {expired, wrongAudience, otherKey, tamperedSignature, unsigned, "garbage"}) {
            Response response = get(PROBE + "/whoami", token);
            assertThat(response.status()).as(token).isEqualTo(401);
            assertThat(response.header("WWW-Authenticate")).startsWith("Bearer");
            assertThat(response.header("Content-Type")).startsWith("application/problem+json");
            assertThat((String) response.json("$.type")).isEqualTo("urn:quickdish:problem:unauthorized");
            assertThat(response.body()).doesNotContain(token);
        }
        assertThat(send("GET", PROBE + "/whoami", null, Map.of("Authorization", "Basic YTpi")).status())
                .isEqualTo(401);
        assertThat(get(PROBE + "/whoami", valid).status()).isEqualTo(200);
    }

    @Test
    void tenantContextAndCurrentStaffComeOnlyFromTheValidatedToken() {
        String token = login("casa-verde", casaKitchen.getEmail(), PASSWORD).json("$.accessToken");

        Response whoami = send("GET", PROBE + "/whoami?restaurantId=" + azulId, null, Map.of(
                "Authorization", "Bearer " + token, "X-Restaurant-Id", azulId.toString()));

        assertThat(whoami.status()).isEqualTo(200);
        assertThat((String) whoami.json("$.userId")).isEqualTo(casaKitchen.getId().toString());
        assertThat((String) whoami.json("$.restaurantId")).isEqualTo(casaId.toString());
        assertThat((String) whoami.json("$.tenant")).isEqualTo(casaId.toString());
        assertThat((List<String>) whoami.json("$.roles")).containsExactly("KITCHEN");
        // A tenant-scoped repository read through the bound context cannot see the other restaurant's user.
        assertThat((Boolean) get(PROBE + "/staff/" + casaAdmin.getId(), token).json("$.found")).isTrue();
        assertThat((Boolean) get(PROBE + "/staff/" + azulAdmin.getId(), token).json("$.found")).isFalse();
    }

    @Test
    void theTenantBindingDoesNotLeakToTheNextRequestOnTheSameThread() {
        String token = login("casa-verde", casaAdmin.getEmail(), PASSWORD).json("$.accessToken");
        for (int i = 0; i < 20; i++) {
            assertThat(get(PROBE + "/whoami", token).status()).isEqualTo(200);
            assertThat(send("GET", PROBE + "/whoami", null, Map.of()).status()).isEqualTo(401);
        }
    }

    // ------------------------------------------------------------------- request body strictness

    @Test
    void unknownJsonPropertiesAreRejectedOnEveryAuthEndpointWithoutEchoingValues() {
        String leaky = "leaky-secret-value-" + suffix;
        Response login = send("POST", LOGIN, "{\"restaurantSlug\":\"casa-verde\",\"email\":\"%s\","
                + "\"password\":\"%s\",\"restaurantId\":\"%s\",\"extra\":\"%s\"}"
                .formatted(casaAdmin.getEmail(), PASSWORD, azulId, leaky), Map.of());
        Response refresh = send("POST", REFRESH, "{\"restaurantSlug\":\"casa-verde\",\"refreshToken\":\""
                + "A".repeat(43) + "\",\"extra\":\"" + leaky + "\"}", Map.of());
        Response logout = send("POST", LOGOUT, "{\"restaurantSlug\":\"casa-verde\",\"refreshToken\":\""
                + "A".repeat(43) + "\",\"extra\":\"" + leaky + "\"}", Map.of());

        for (Response response : List.of(login, refresh, logout)) {
            assertThat(response.status()).isEqualTo(400);
            assertThat(response.header("Content-Type")).startsWith("application/problem+json");
            assertThat(response.body()).doesNotContain(leaky).doesNotContain(PASSWORD);
        }
        assertThat(jdbc.queryForObject("select count(*) from staff_refresh_tokens", Integer.class)).isZero();
    }

    @Test
    void internalProvisioningRejectsUnknownPropertiesToo() {
        Response response = send("POST", "/api/internal/v1/restaurants",
                """
                {"slug":"extra-field","name":"Extra","unexpected":true,"admin":{"email":"o@extra.test",
                 "displayName":"Owner","password":"%s"}}""".formatted(PASSWORD),
                Map.of("X-Operator-Key", OPERATOR_KEY, "Idempotency-Key", "provision-key-0002"));

        assertThat(response.status()).isEqualTo(400);
        assertThat(jdbc.queryForObject("select count(*) from restaurants where slug = 'extra-field'",
                Integer.class)).isZero();
    }

    @Test
    void internalEndpointsStillRequireTheOperatorKeyAndNeverTheStaffJwt() {
        String staffToken = login("casa-verde", casaAdmin.getEmail(), PASSWORD).json("$.accessToken");

        Response noKey = send("POST", "/api/internal/v1/restaurants", "{}",
                Map.of("Authorization", "Bearer " + staffToken, "Idempotency-Key", "provision-key-0003"));

        assertThat(noKey.status()).isEqualTo(401);
        assertThat(noKey.header("WWW-Authenticate")).isEqualTo("OperatorKey");
    }

    @Test
    void malformedMissingAndOversizedFieldsAreClientErrors() {
        assertThat(send("POST", LOGIN, "{not json", Map.of()).status()).isEqualTo(400);
        assertThat(send("POST", LOGIN, "{}", Map.of()).status()).isEqualTo(400);
        assertThat(send("POST", LOGIN, loginBody("casa-verde", casaAdmin.getEmail(), "p".repeat(513)), Map.of())
                .status()).isEqualTo(400);
        assertThat(send("POST", REFRESH, "{\"restaurantSlug\":\"casa-verde\"}", Map.of()).status()).isEqualTo(400);
        assertThat(send("POST", LOGIN, loginBody("casa-verde", casaAdmin.getEmail(), PASSWORD),
                Map.of("Content-Type", "text/plain")).status()).isEqualTo(415);
        Response validation = send("POST", LOGIN, "{\"restaurantSlug\":\"\",\"email\":\"\",\"password\":\"\"}", Map.of());
        assertThat(validation.status()).isEqualTo(400);
        assertThat((List<?>) validation.json("$.errors")).hasSize(3);
    }

    @Test
    void tokensAndPasswordsNeverReachTheLogs(CapturedOutput output) {
        Response session = login("casa-verde", casaAdmin.getEmail(), PASSWORD);
        String accessToken = session.json("$.accessToken");
        String refreshToken = session.json("$.refreshToken");
        String rotated = refresh("casa-verde", refreshToken).json("$.refreshToken");
        refresh("casa-verde", refreshToken);
        login("casa-verde", casaAdmin.getEmail(), WRONG_PASSWORD);
        get(PROBE + "/admin", accessToken);
        get(PROBE + "/whoami", "forged." + accessToken);
        logout("casa-verde", rotated);

        assertThat(output.getAll())
                .doesNotContain(accessToken).doesNotContain(refreshToken).doesNotContain(rotated)
                .doesNotContain(PASSWORD).doesNotContain(WRONG_PASSWORD).doesNotContain(jwtSecret);
    }

    // ------------------------------------------------------------------------------------ helpers

    private UUID restaurant(String slug, boolean active) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, ?, ?)", id, slug, slug, active);
        return id;
    }

    private StaffUser user(UUID restaurantId, String email, boolean enabled, String... roles) {
        StaffUser user = StaffUser.create(new TenantId(restaurantId), email, "Staff " + email,
                passwordEncoder.encode(PASSWORD), roles);
        StaffUser saved = users.save(user);
        if (!enabled) {
            jdbc.update("update staff_users set status = 'DEACTIVATED' where id = ?", saved.getId());
        }
        return saved;
    }

    private Response login(String slug, String email, String password) {
        return send("POST", LOGIN, loginBody(slug, email, password), Map.of());
    }

    private static String loginBody(String slug, String email, String password) {
        return "{\"restaurantSlug\":\"%s\",\"email\":\"%s\",\"password\":\"%s\"}".formatted(slug, email, password);
    }

    private Response refresh(String slug, String refreshToken) {
        return send("POST", REFRESH, "{\"restaurantSlug\":\"%s\",\"refreshToken\":\"%s\"}"
                .formatted(slug, refreshToken), Map.of());
    }

    private Response logout(String slug, String refreshToken) {
        return send("POST", LOGOUT, "{\"restaurantSlug\":\"%s\",\"refreshToken\":\"%s\"}"
                .formatted(slug, refreshToken), Map.of());
    }

    private Response get(String path, String accessToken) {
        return send("GET", path, null, Map.of("Authorization", "Bearer " + accessToken));
    }

    private Response send(String method, String path, String body, Map<String, String> headers) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:%d%s".formatted(port, path)));
            if (body != null) {
                builder.header("Content-Type", "application/json");
            }
            headers.forEach(builder::setHeader);
            builder.method(method, body == null
                    ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
            HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            return new Response(response.statusCode(), response.body(), response.headers());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Instant instant(Object timestamp) {
        return ((java.sql.Timestamp) timestamp).toInstant();
    }

    private record Response(int status, String body, HttpHeaders headers) {
        String header(String name) {
            return headers.firstValue(name).orElse("");
        }

        <T> T json(String path) {
            return JsonPath.read(body, path);
        }
    }

    /** Test-only endpoints standing in for the feature controllers that later tasks add. */
    @TestComponent
    @RestController
    @RequestMapping(PROBE)
    static class ProbeController {
        private final StaffUserRepository staff;

        ProbeController(StaffUserRepository staff) {
            this.staff = staff;
        }

        @GetMapping("/whoami")
        Map<String, Object> whoami() {
            CurrentStaff current = CurrentStaff.current();
            return Map.of(
                    "userId", current.userId().toString(),
                    "restaurantId", current.restaurantId().value().toString(),
                    "roles", current.roles().stream().map(Enum::name).sorted().toList(),
                    "tenant", TenantContext.requireTenantId().value().toString());
        }

        @GetMapping("/admin")
        @PreAuthorize("hasRole('ADMIN')")
        Map<String, Object> admin() {
            return Map.of("ok", true);
        }

        @GetMapping("/kitchen")
        @PreAuthorize("hasAnyRole('KITCHEN', 'ADMIN')")
        Map<String, Object> kitchen() {
            return Map.of("ok", true);
        }

        @GetMapping("/staff/{id}")
        Map<String, Object> staff(@PathVariable UUID id) {
            return Map.of("found", staff.findByIdInCurrentTenant(id).isPresent());
        }
    }
}
