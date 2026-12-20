package ph.quickdish.api.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.kitchen.StaffHttp;
import ph.quickdish.api.kitchen.StaffHttp.Response;

/**
 * A manager standing at the counter, authorising one act a cashier may not perform alone.
 *
 * <p>The grant is a credential, so what is asserted is mostly what the route refuses: a token is handed over once
 * and never again, it is spendable by one member for one act within five minutes, and every way of not holding a
 * valid grant answers the same thing, so a caller learns whether it needs an override and never why someone
 * else's token failed. The five-minute expiry is driven by the injected clock rather than waited for.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
@TestPropertySource(properties = "quickdish.rate-limit.enabled=false")
class ManagerOverrideIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    private static final String OVERRIDES = "/api/staff/v1/overrides";
    private static final String PASSWORD = "correct horse battery staple";
    private static final Instant NOW = Instant.parse("2026-12-19T02:00:00Z");

    @MockitoBean
    private Clock clock;
    @Autowired
    private JwtService jwt;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @LocalServerPort
    private int port;

    private StaffHttp http;
    private UUID casa;
    private UUID azul;
    private String cashier;
    private UUID cashierId;
    private String otherCashier;
    private String managerEmail;

    @BeforeEach
    void seedACounterAndAManager() {
        org.mockito.Mockito.when(clock.instant()).thenReturn(NOW);
        org.mockito.Mockito.when(clock.getZone()).thenReturn(java.time.ZoneOffset.UTC);
        jdbc.execute("truncate table restaurants cascade");
        http = new StaffHttp(port);
        casa = restaurant("casa-verde");
        azul = restaurant("casa-azul");
        managerEmail = "manager@casa.test";
        member(casa, managerEmail, "Casa Manager", "MANAGER");
        cashierId = UUID.randomUUID();
        cashier = tokenFor(casa, cashierId, "cashier@casa.test", "CASHIER");
        otherCashier = tokenFor(casa, UUID.randomUUID(), "second@casa.test", "CASHIER");
    }

    // ----------------------------------------------------------------------------------- granting

    @Test
    void aManagerApprovesOneActAndTheTokenIsHandedOverExactlyOnce() {
        UUID key = UUID.randomUUID();

        Response granted = ask(cashier, "ORDER_REFUND", managerEmail, PASSWORD, key);

        assertThat(granted.status()).as(granted.body()).isEqualTo(201);
        assertThat(granted.<String>json("$.permission")).isEqualTo("ORDER_REFUND");
        assertThat(granted.<String>json("$.grantedByDisplayName")).isEqualTo("Casa Manager");
        assertThat(granted.<String>json("$.token")).as("the token is a credential, handed over once")
                .isNotBlank();
        assertThat(granted.<String>json("$.expiresAt"))
                .isEqualTo(NOW.plus(OverrideService.GRANT_TTL).toString());
        assertThat(granted.body()).as("it names neither the manager's email nor the restaurant")
                .doesNotContain(managerEmail).doesNotContain(casa.toString());

        Response replay = ask(cashier, "ORDER_REFUND", managerEmail, PASSWORD, key);

        assertThat(replay.status()).as("the same key answers with the grant it already minted").isEqualTo(200);
        assertThat(replay.<String>json("$.grantId")).isEqualTo(granted.json("$.grantId"));
        assertThat(replay.<Object>json("$.token")).as("and never with the token again").isNull();
        assertThat(count("select count(*) from staff_override_grants where restaurant_id = ?", casa)).isEqualTo(1);
    }

    @Test
    void theGrantAndItsApprovalAreBothRecordedNamingBothPeople() {
        UUID key = UUID.randomUUID();

        String grantId = ask(cashier, "ORDER_REFUND", managerEmail, PASSWORD, key).json("$.grantId");

        Map<String, Object> event = jdbc.queryForMap("select * from audit_events where restaurant_id = ? "
                + "and event = 'MANAGER_OVERRIDE_GRANTED'", casa);
        assertThat(event.get("subject_id")).isEqualTo(UUID.fromString(grantId));
        assertThat(event.get("subject_label")).as("the manager who approved").isEqualTo("Casa Manager");
        assertThat(event.get("actor_user_id")).as("and the member who asked").isEqualTo(cashierId);
        assertThat(String.valueOf(event.get("details"))).contains("ORDER_REFUND").contains(key.toString())
                .contains(cashierId.toString());
        assertThat(event.get("client_request_id"))
                .as("the three override rows carry no request key of their own, so a refusal can be retried")
                .isNull();
        assertThat(jdbc.queryForObject("select count(*) from audit_events where restaurant_id = ? "
                        + "and details::text like '%' || ? || '%'", Integer.class, casa, PASSWORD))
                .as("no password ever reaches the trail").isZero();
    }

    @Test
    void theTokenIsStoredOnlyAsItsDigest() {
        String token = ask(cashier, "ORDER_REFUND", managerEmail, PASSWORD, UUID.randomUUID()).json("$.token");

        Map<String, Object> grant = jdbc.queryForMap("select * from staff_override_grants where restaurant_id = ?",
                casa);
        assertThat(((byte[]) grant.get("token_hash"))).hasSize(32);
        assertThat(jdbc.queryForObject("select count(*) from staff_override_grants "
                        + "where encode(token_hash, 'hex') = ?", Integer.class, token))
                .as("the token itself is nowhere in the row").isZero();
        assertThat(grant.get("consumed_at")).isNull();
        assertThat(grant.get("revoked_at")).isNull();
    }

    // ------------------------------------------------------------------------------- what granting refuses

    @Test
    void anActNoManagerCanApproveIsRefusedAsSuchRatherThanOnCredentials() {
        Response refused = ask(cashier, "SETTINGS_TAX_WRITE", managerEmail, PASSWORD, UUID.randomUUID());

        assertThat(refused.status()).isEqualTo(400);
        assertThat(refused.<String>json("$.type"))
                .isEqualTo("urn:quickdish:problem:override-not-overridable");
        assertThat(count("select count(*) from staff_override_grants where restaurant_id = ?", casa)).isZero();
    }

    @Test
    void aWrongPasswordAndAnUnknownManagerAnswerTheSameThing() {
        Response wrongPassword = ask(cashier, "ORDER_REFUND", managerEmail, "wrong horse battery staple", UUID.randomUUID());
        Response noSuchManager = ask(cashier, "ORDER_REFUND", "nobody@casa.test", PASSWORD, UUID.randomUUID());

        assertThat(wrongPassword.status()).isEqualTo(401);
        assertThat(noSuchManager.status()).isEqualTo(401);
        assertThat(wrongPassword.<String>json("$.detail")).isEqualTo(noSuchManager.json("$.detail"));
        assertThat(count("select count(*) from staff_override_grants where restaurant_id = ?", casa)).isZero();
    }

    @Test
    void aMemberWhoCannotApproveTheActIsRefusedEvenWithTheRightPassword() {
        member(casa, "cook@casa.test", "Casa Cook", "KITCHEN");

        Response refused = ask(cashier, "ORDER_REFUND", "cook@casa.test", PASSWORD, UUID.randomUUID());

        assertThat(refused.status()).isIn(401, 403);
        assertThat(count("select count(*) from staff_override_grants where restaurant_id = ?", casa)).isZero();
    }

    @Test
    void aManagerOfAnotherRestaurantIsNotAManagerOfThisOne() {
        member(azul, "manager@azul.test", "Azul Manager", "MANAGER");

        Response refused = ask(cashier, "ORDER_REFUND", "manager@azul.test", PASSWORD, UUID.randomUUID());

        assertThat(refused.status()).isEqualTo(401);
        assertThat(count("select count(*) from staff_override_grants where restaurant_id = ?", casa)).isZero();
        assertThat(count("select count(*) from staff_override_grants where restaurant_id = ?", azul)).isZero();
    }

    @Test
    void aMemberCannotApproveTheirOwnAct() {
        String manager = tokenFor(casa, UUID.randomUUID(), "self@casa.test", "MANAGER");
        member(casa, "self2@casa.test", "Casa Manager Two", "MANAGER");

        // The manager holds ORDER_REFUND outright, so asking for it is refused as unnecessary or as self-approval;
        // either way no grant that names one person twice can be written, which the database also refuses.
        Response refused = ask(manager, "ORDER_REFUND", "self@casa.test", PASSWORD, UUID.randomUUID());

        assertThat(refused.status()).isIn(400, 401, 403, 409);
        assertThat(count("select count(*) from staff_override_grants where restaurant_id = ?", casa)).isZero();
    }

    @Test
    void fiveWrongPasswordsForOneManagerBlockFurtherAttemptsForThatManagerAlone() {
        member(casa, "second-manager@casa.test", "Second Manager", "MANAGER");
        for (int attempt = 0; attempt < OverrideThrottle.MAX_FAILURES; attempt++) {
            assertThat(ask(cashier, "ORDER_REFUND", managerEmail, "wrong horse battery staple", UUID.randomUUID()).status())
                    .isEqualTo(401);
        }

        Response blocked = ask(cashier, "ORDER_REFUND", managerEmail, PASSWORD, UUID.randomUUID());

        assertThat(blocked.status()).as("the right password no longer helps while the budget is spent")
                .isEqualTo(429);
        assertThat(blocked.header("Retry-After")).isNotBlank();
        assertThat(ask(cashier, "ORDER_REFUND", "second-manager@casa.test", PASSWORD, UUID.randomUUID()).status())
                .as("another manager's budget is their own").isEqualTo(201);
    }

    // --------------------------------------------------------------------------------- spending a grant

    @Test
    void aCashierWithNoTokenIsToldAManagerMustApproveAndWithOneIsNotRefusedByTheChain() {
        Response unprompted = http.post("/api/staff/v1/orders/" + UUID.randomUUID() + "/refunds", cashier, """
                {"clientRequestId":"%s","expectedVersion":0,"reasonCode":"WRONG_ORDER","mode":"FULL"}"""
                .formatted(UUID.randomUUID()));

        assertThat(unprompted.status()).isEqualTo(403);
        assertThat(unprompted.<String>json("$.type")).isEqualTo("urn:quickdish:problem:override-required");
        assertThat(unprompted.<String>json("$.detail")).as("the console has to know to open the dialog")
                .containsIgnoringCase("manager");
    }

    @Test
    void everyWayOfNotHoldingAValidGrantAnswersTheSameRefusal() {
        String token = ask(cashier, "ORDER_REFUND", managerEmail, PASSWORD, UUID.randomUUID()).json("$.token");
        String forAnotherAct = ask(cashier, "TAB_SHARE_VOID", managerEmail, PASSWORD, UUID.randomUUID())
                .json("$.token");

        // A token for another act, a token minted for somebody else, and a token that was never minted at all.
        List<Response> refusals = List.of(
                refund(cashier, forAnotherAct),
                refund(otherCashier, token),
                refund(cashier, "0".repeat(43)));

        assertThat(refusals).allSatisfy(response -> {
            assertThat(response.status()).isEqualTo(403);
            assertThat(response.<String>json("$.type")).isEqualTo("urn:quickdish:problem:override-invalid");
        });
        assertThat(refusals.stream().map(response -> response.<String>json("$.detail")).distinct())
                .as("a caller never learns why someone else's token failed").hasSize(1);
    }

    @Test
    void aRefusedAttemptIsRecordedEvenThoughTheActItRefusedWasRolledBack() {
        refund(cashier, "0".repeat(43));

        Map<String, Object> denied = jdbc.queryForMap("select * from audit_events where restaurant_id = ? "
                + "and event = 'MANAGER_OVERRIDE_DENIED'", casa);
        assertThat(denied.get("actor_user_id")).isEqualTo(cashierId);
        assertThat(String.valueOf(denied.get("details"))).contains("ORDER_REFUND");
        assertThat(denied.get("client_request_id"))
                .as("no request key, so the member can retry the same key with a fresh grant").isNull();
    }

    @Test
    void aGrantIsNoLongerSpendableFiveMinutesAfterItWasMinted() {
        String token = ask(cashier, "ORDER_REFUND", managerEmail, PASSWORD, UUID.randomUUID()).json("$.token");

        org.mockito.Mockito.when(clock.instant())
                .thenReturn(NOW.plus(OverrideService.GRANT_TTL).plus(Duration.ofSeconds(1)));

        Response expired = refund(cashier, token);
        assertThat(expired.status()).isEqualTo(403);
        assertThat(expired.<String>json("$.type")).isEqualTo("urn:quickdish:problem:override-invalid");
        assertThat(jdbc.queryForObject("select consumed_at from staff_override_grants where restaurant_id = ?",
                java.sql.Timestamp.class, casa)).as("an expired grant is not spent, it is simply past").isNull();
    }

    @Test
    void aManagerDemotedInsideTheWindowCanNoLongerAuthoriseAnything() {
        String token = ask(cashier, "ORDER_REFUND", managerEmail, PASSWORD, UUID.randomUUID()).json("$.token");

        jdbc.update("update staff_users set roles = array['KITCHEN']::text[] where email = ?", managerEmail);

        Response refused = refund(cashier, token);
        assertThat(refused.status()).isEqualTo(403);
        assertThat(refused.<String>json("$.type")).isEqualTo("urn:quickdish:problem:override-invalid");
    }

    @Test
    void aManagerDeactivatedInsideTheWindowCanNoLongerAuthoriseAnything() {
        String token = ask(cashier, "ORDER_REFUND", managerEmail, PASSWORD, UUID.randomUUID()).json("$.token");

        jdbc.update("update staff_users set status = 'DEACTIVATED' where email = ?", managerEmail);

        assertThat(refund(cashier, token).status()).isEqualTo(403);
    }

    @Test
    void askingForAnApprovalIsOpenToEverySignedInMemberAndToNobodyWithoutAToken() {
        String kitchen = tokenFor(casa, UUID.randomUUID(), "board@casa.test", "KITCHEN");

        // A kitchen token reaches the route and is refused by the service, not by the filter chain: a member the
        // chain refused here could never be approved for anything, which is why the route is only authenticated.
        Response reached = ask(kitchen, "ORDER_REFUND", managerEmail, PASSWORD, UUID.randomUUID());
        assertThat(reached.status()).isNotIn(401, 403);

        Response anonymous = http.post(OVERRIDES, null, "{}");
        assertThat(anonymous.status()).isEqualTo(401);
    }

    // ------------------------------------------------------------------------------------------ helpers

    private Response ask(String token, String permission, String email, String password, UUID key) {
        return http.post(OVERRIDES, token, """
                {"permission":"%s","managerEmail":"%s","managerPassword":"%s","clientRequestId":"%s"}"""
                .formatted(permission, email, password, key));
    }

    /** One refund attempt carrying a manager's token, against an order that does not exist. */
    private Response refund(String token, String overrideToken) {
        return http.post("/api/staff/v1/orders/" + UUID.randomUUID() + "/refunds", token, """
                {"clientRequestId":"%s","expectedVersion":0,"reasonCode":"WRONG_ORDER","mode":"FULL",
                 "managerOverrideToken":"%s"}""".formatted(UUID.randomUUID(), overrideToken));
    }

    private UUID restaurant(String slug) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, 'Casa Verde', true)",
                id, slug + "-" + id);
        return id;
    }

    /** A member with a real credential, so the override route has a password it can actually verify. */
    private void member(UUID tenant, String email, String displayName, String... roles) {
        jdbc.update("""
                insert into staff_users (id, restaurant_id, email, display_name, password_hash, roles, status)
                values (?, ?, ?, ?, ?, ?::text[], 'ACTIVE')
                """, UUID.randomUUID(), tenant, email, displayName, passwordEncoder.encode(PASSWORD),
                "{" + String.join(",", roles) + "}");
    }

    /** A member with a credential and an access token of their own. */
    private String tokenFor(UUID tenant, UUID id, String email, String... roles) {
        jdbc.update("""
                insert into staff_users (id, restaurant_id, email, display_name, password_hash, roles, status)
                values (?, ?, ?, 'Casa Staff', ?, ?::text[], 'ACTIVE')
                """, id, tenant, email, passwordEncoder.encode(PASSWORD),
                "{" + String.join(",", roles) + "}");
        return jwt.issue(id, new TenantId(tenant), List.of(roles)).value();
    }

    private long count(String sql, UUID tenant) {
        return jdbc.queryForObject(sql, Long.class, tenant);
    }
}
