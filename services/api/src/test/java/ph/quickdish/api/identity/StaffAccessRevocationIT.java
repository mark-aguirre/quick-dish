package ph.quickdish.api.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.kitchen.KitchenFixtures;
import ph.quickdish.api.kitchen.StaffHttp;
import ph.quickdish.api.kitchen.StaffHttp.Frame;
import ph.quickdish.api.kitchen.StaffHttp.SseStream;
import ph.quickdish.api.ordering.OrderPaymentRelease;

/**
 * "Deactivated users lose access immediately, including existing sessions." An access token lives fifteen
 * minutes, so this is the test that says what "immediately" means: the next request, the next refresh, and the
 * live stream the person is already watching.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "quickdish.kitchen.events.heartbeat-interval=PT0.2S"})
@ActiveProfiles("test")
@Testcontainers
@TestPropertySource(properties = "quickdish.rate-limit.enabled=false")
class StaffAccessRevocationIT {

    private static final String PASSWORD = "correct horse battery staple";
    private static final String BOARD = "/api/staff/v1/kitchen/orders";
    private static final String EVENTS = "/api/staff/v1/kitchen/events";
    private static final String STAFF = "/api/staff/v1/staff";
    private static final String SESSION_ENDED = "urn:quickdish:problem:session-ended";
    private static final Duration WAIT = Duration.ofSeconds(5);
    private static final Duration QUIET = Duration.ofMillis(800);
    private static final Instant BASE = Instant.parse("2027-03-14T02:00:00Z");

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
    private JwtService jwt;
    @Autowired
    private OrderPaymentRelease release;
    @Autowired
    private PlatformTransactionManager transactions;
    @LocalServerPort
    private int port;

    private final List<SseStream> open = new ArrayList<>();
    private StaffHttp http;
    private UUID casaId;
    private UUID casaTable;
    private StaffUser cook;
    private StaffUser admin;
    private StaffUser otherCook;
    private String adminToken;
    private int sequence;

    @BeforeEach
    void seedOneRestaurantWithACookAndAnAdministrator() {
        jdbc.execute("truncate table restaurants cascade");
        http = new StaffHttp(port);
        casaId = KitchenFixtures.restaurant(jdbc, "casa-verde");
        casaTable = KitchenFixtures.table(jdbc, casaId, "Table 7");
        cook = member("cook@casa.test", "Ben Cruz", "KITCHEN");
        otherCook = member("other@casa.test", "Dee Santos", "KITCHEN");
        admin = member("owner@casa.test", "Ana Reyes", "ADMIN");
        adminToken = jwt.issue(admin.getId(), new TenantId(casaId), List.of("ADMIN")).value();
        sequence = 0;
    }

    @AfterEach
    void closeStreams() {
        open.forEach(SseStream::close);
        open.clear();
    }

    @Test
    void aDeactivatedCooksTokenRefreshAndLiveStreamAllStopWhileAColleagueKeepsWorking() {
        StaffHttp.Response signedIn = login(cook.getEmail(), PASSWORD);
        String cookAccess = signedIn.json("$.accessToken");
        String cookRefresh = signedIn.json("$.refreshToken");
        String colleagueAccess = login(otherCook.getEmail(), PASSWORD).json("$.accessToken");
        assertThat(http.get(BOARD, cookAccess).status()).isEqualTo(200);
        SseStream cookStream = track(http.stream(EVENTS, cookAccess));
        SseStream colleagueStream = track(http.stream(EVENTS, colleagueAccess));
        assertThat(cookStream.nextEvent(WAIT).event()).isEqualTo("snapshot-required");
        assertThat(colleagueStream.nextEvent(WAIT).event()).isEqualTo("snapshot-required");

        assertThat(http.post(STAFF + "/" + cook.getId() + "/deactivate", adminToken, null).status())
                .isEqualTo(200);

        StaffHttp.Response refused = http.get(BOARD, cookAccess);
        assertThat(refused.status()).as("their own next request, not in fifteen minutes").isEqualTo(401);
        assertThat(refused.header("WWW-Authenticate")).startsWith("Bearer");
        assertThat(refused.header("Cache-Control")).contains("no-store");
        assertThat((String) refused.json("$.type")).isEqualTo(SESSION_ENDED);
        assertThat((String) refused.json("$.detail")).isEqualTo("Your access has changed. Sign in again.");
        assertThat(refresh(cookRefresh).status()).as("and they cannot mint another one").isEqualTo(401);
        assertThat(login(cook.getEmail(), PASSWORD).status()).as("nor sign in again").isEqualTo(401);

        awaitTrue(cookStream::ended);
        releaseAnOrder();
        assertThat(colleagueStream.nextEvent(WAIT)).as("a colleague's board keeps moving").isNotNull();
        assertThat(cookStream.nextEvent(QUIET)).as("no event reaches a closed connection").isNull();
        assertThat(http.get(BOARD, colleagueAccess).status()).isEqualTo(200);
    }

    @Test
    void anAdministratorWhoRemovesAColleagueIsUnaffected() {
        SseStream adminStream = track(http.stream(EVENTS, adminToken));
        assertThat(adminStream.nextEvent(WAIT).event()).isEqualTo("snapshot-required");

        http.post(STAFF + "/" + cook.getId() + "/deactivate", adminToken, null);

        assertThat(http.get(STAFF, adminToken).status()).isEqualTo(200);
        assertThat(http.get(BOARD, adminToken).status()).isEqualTo(200);
        releaseAnOrder();
        Frame event = adminStream.nextEvent(WAIT);
        assertThat(event).isNotNull();
        assertThat(adminStream.ended()).isFalse();
    }

    @Test
    void aRoleChangeRefusesTheTokenItWasSignedWithAndTheNextSessionCarriesTheNewRoles() {
        StaffHttp.Response signedIn = login(cook.getEmail(), PASSWORD);
        String cookAccess = signedIn.json("$.accessToken");
        String cookRefresh = signedIn.json("$.refreshToken");
        SseStream cookStream = track(http.stream(EVENTS, cookAccess));
        assertThat(cookStream.nextEvent(WAIT).event()).isEqualTo("snapshot-required");
        assertThat(http.get(STAFF, cookAccess).status()).as("a cook has no team screen yet").isEqualTo(403);

        assertThat(http.send("PUT", STAFF + "/" + cook.getId() + "/roles", adminToken,
                "{\"roles\":[\"ADMIN\"]}").status()).isEqualTo(200);

        StaffHttp.Response refused = http.get(BOARD, cookAccess);
        assertThat(refused.status()).as("a token signed with roles they no longer hold authorizes nothing")
                .isEqualTo(401);
        assertThat((String) refused.json("$.type")).isEqualTo(SESSION_ENDED);
        assertThat(refresh(cookRefresh).status()).as("the sessions of a changed account are revoked too")
                .isEqualTo(401);
        awaitTrue(cookStream::ended);

        StaffHttp.Response again = login(cook.getEmail(), PASSWORD);
        assertThat(again.status()).isEqualTo(200);
        assertThat((List<String>) again.json("$.profile.roles")).containsExactly("ADMIN");
        assertThat(jwt.decoder().decode(again.json("$.accessToken")).getClaimAsStringList("roles"))
                .as("the claim matches the database")
                .isEqualTo(List.of(jdbc.queryForObject("select array_to_string(roles, ',') from staff_users "
                        + "where id = ?", String.class, cook.getId())));
        String newAccess = again.json("$.accessToken");
        assertThat(http.get(STAFF, newAccess).status()).as("their new area opens").isEqualTo(200);
        assertThat(http.get(BOARD, newAccess).status())
                .as("an administrator still works the board; ADMIN is a superset here").isEqualTo(200);
        assertThat(http.get("/api/staff/v1/kitchen/orders", cookAccess).status())
                .as("the token from before the change stays refused").isEqualTo(401);
    }

    @Test
    void aReactivatedCookWorksAgainWithTheirOwnPassword() {
        http.post(STAFF + "/" + cook.getId() + "/deactivate", adminToken, null);
        assertThat(login(cook.getEmail(), PASSWORD).status()).isEqualTo(401);

        assertThat(http.post(STAFF + "/" + cook.getId() + "/reactivate", adminToken, null).status())
                .isEqualTo(200);

        StaffHttp.Response signedIn = login(cook.getEmail(), PASSWORD);
        assertThat(signedIn.status()).isEqualTo(200);
        assertThat(http.get(BOARD, signedIn.json("$.accessToken")).status()).isEqualTo(200);
    }

    @Test
    void aTokenForAnAccountThatIsGoneAltogetherIsRefusedToo() {
        String orphan = jwt.issue(UUID.randomUUID(), new TenantId(casaId), List.of("KITCHEN")).value();

        StaffHttp.Response refused = http.get(BOARD, orphan);

        assertThat(refused.status()).isEqualTo(401);
        assertThat((String) refused.json("$.type")).isEqualTo(SESSION_ENDED);
    }

    // ------------------------------------------------------------------------------------------- helpers

    private StaffUser member(String email, String displayName, String... roles) {
        return users.save(StaffUser.create(new TenantId(casaId), email, displayName,
                passwordEncoder.encode(PASSWORD), roles));
    }

    private StaffHttp.Response login(String email, String password) {
        return http.post("/api/staff/v1/auth/login", null,
                "{\"restaurantSlug\":\"casa-verde\",\"email\":\"%s\",\"password\":\"%s\"}"
                        .formatted(email, password));
    }

    private StaffHttp.Response refresh(String refreshToken) {
        return http.post("/api/staff/v1/auth/refresh", null,
                "{\"restaurantSlug\":\"casa-verde\",\"refreshToken\":\"%s\"}".formatted(refreshToken));
    }

    /** One committed order release, which is what the kitchen stream carries. */
    private void releaseAnOrder() {
        KitchenFixtures.Seeded order = KitchenFixtures.order(jdbc, casaId, casaTable, "Table 7", ++sequence,
                "AWAITING_PAYMENT", 31_000, BASE.plusSeconds(sequence));
        new TransactionTemplate(transactions).executeWithoutResult(status ->
                release.release(new TenantId(order.restaurantId()), order.orderId(), order.orderNumber(), 31_000));
    }

    private SseStream track(SseStream stream) {
        open.add(stream);
        return stream;
    }

    private static void awaitTrue(BooleanSupplier condition) {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        throw new AssertionError("The expected state was not reached within ten seconds");
    }
}
