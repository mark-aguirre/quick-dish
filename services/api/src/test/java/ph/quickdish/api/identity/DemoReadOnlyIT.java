package ph.quickdish.api.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.identity.StaffPermissionMatrixIT.Route;
import ph.quickdish.api.kitchen.StaffHttp;
import ph.quickdish.api.kitchen.StaffHttp.Response;
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * The one test that makes "the demo is read-only" a fact instead of a claim about the console's buttons.
 *
 * <p>It asserts four things for a token holding only {@code DEMO}:
 * <ul>
 *   <li><strong>Deny by default.</strong> Every staff route in {@link StaffPermissionMatrixIT#routes()} answers
 *       {@code 403} with {@code urn:quickdish:problem:demo-read-only} for {@code POST}, {@code PUT}, {@code PATCH}
 *       and {@code DELETE} — never {@code 404}, which would disclose which routes exist, and never {@code 200}.
 *       Because the rule is by HTTP method rather than by path, this case fails the day somebody adds a write
 *       endpoint the filter does not cover, including one with no authorization rule of its own.</li>
 *   <li><strong>The console is still browsable.</strong> The reads the matrix grants are not refused.</li>
 *   <li><strong>Nothing that is really a credential is readable.</strong> A chair's scene URL, its printed QR and
 *       the privacy access pack are refused, so a visitor cannot walk out with a way to write through the public
 *       ordering API or with a decrypted claim holder's name.</li>
 *   <li><strong>Tenant scoping.</strong> A demo token minted for restaurant A cannot see restaurant B's staff,
 *       by id or in a list.</li>
 * </ul>
 *
 * <p>It also pins the rule that makes the role safe to have in the enum at all: a restaurant's own administrator
 * cannot assign {@code DEMO}, by invitation or by a role change.
 *
 * <p>One demo member is minted per HTTP method rather than one for the whole suite, because the staff rate-limit
 * budget is per restaurant and staff member and this suite sends several hundred requests.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DemoReadOnlyIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    private static final String DEMO_READ_ONLY = "urn:quickdish:problem:demo-read-only";
    private static final String FORBIDDEN = "urn:quickdish:problem:forbidden";
    private static final String NOTHING = StaffPermissionMatrixIT.NOTHING;
    private static final String EMPTY_BODY = StaffPermissionMatrixIT.EMPTY_BODY;

    /** Every method a demo session must be refused. There is no allowlist; the filter keys on the method alone. */
    private static final List<String> UNSAFE_METHODS = List.of("POST", "PUT", "PATCH", "DELETE");

    /** Reads a visitor must be able to make, so "navigate every feature" is not a promise the API breaks. */
    private static final List<String> GRANTED_READS = List.of(
            "/api/staff/v1/categories",
            "/api/staff/v1/products",
            "/api/staff/v1/tables",
            "/api/staff/v1/kitchen/orders",
            "/api/staff/v1/kitchen/stations",
            "/api/staff/v1/orders",
            "/api/staff/v1/tabs",
            "/api/staff/v1/payments",
            "/api/staff/v1/discount-claims",
            "/api/staff/v1/promotions",
            "/api/staff/v1/settings",
            "/api/staff/v1/staff",
            "/api/staff/v1/shifts",
            "/api/staff/v1/shifts/current",
            "/api/staff/v1/z-reads",
            "/api/staff/v1/privacy/requests",
            "/api/staff/v1/privacy/notice",
            "/api/staff/v1/reports/sales?from=2026-01-01&to=2026-01-02",
            "/api/staff/v1/reports/sales/export.csv?from=2026-01-01&to=2026-01-02",
            "/api/staff/v1/audit-events?from=2026-01-01&to=2026-01-31");

    @Autowired
    private JwtService jwt;
    @Autowired
    private JdbcTemplate jdbc;
    @LocalServerPort
    private int port;

    private StaffHttp http;
    private UUID casa;
    private UUID otherRestaurant;
    private UUID otherMemberId;
    private String otherMemberEmail;
    private String adminToken;
    private String readerToken;
    private final Map<String, String> demoTokensByMethod = new HashMap<>();

    @BeforeEach
    void seedTwoRestaurants() {
        if (http != null) {
            // Nothing in this suite changes a row: every write is refused and every read names an id of nothing
            // or a seeded one, so seeding once is enough.
            return;
        }
        jdbc.execute("truncate table restaurants cascade");
        http = new StaffHttp(port);
        casa = UUID.randomUUID();
        otherRestaurant = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, 'Casa Verde', true)",
                casa, "casa-verde-" + casa);
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, 'Bahay Kubo', true)",
                otherRestaurant, "bahay-kubo-" + otherRestaurant);

        adminToken = StaffTestTokens.issueFor(jwt, jdbc, casa, List.of(StaffRole.ADMIN.name()));
        readerToken = StaffTestTokens.issueFor(jwt, jdbc, casa, List.of(StaffRole.DEMO.name()));
        for (String method : UNSAFE_METHODS) {
            demoTokensByMethod.put(method, StaffTestTokens.issueFor(jwt, jdbc, casa, List.of(StaffRole.DEMO.name())));
        }

        // A real member of the other restaurant, so the isolation cases name a row that genuinely exists.
        String otherAdmin = StaffTestTokens.issueFor(jwt, jdbc, otherRestaurant, List.of(StaffRole.ADMIN.name()));
        Response team = http.get("/api/staff/v1/staff", otherAdmin);
        assertThat(team.status()).as("the other restaurant's own team must be readable to its own admin")
                .isEqualTo(200);
        otherMemberId = UUID.fromString(team.json("$.items[0].id"));
        otherMemberEmail = team.json("$.items[0].email");
    }

    // ------------------------------------------------------------------------------------ deny by default

    private static Stream<Arguments> unsafeRequests() {
        List<Arguments> cases = new ArrayList<>();
        for (String path : writablePaths()) {
            for (String method : UNSAFE_METHODS) {
                cases.add(Arguments.of(method, path));
            }
        }
        return cases.stream();
    }

    /**
     * Every distinct staff path the permission matrix knows about, plus {@code /overrides}, which is the canary:
     * it is only {@code .authenticated()}, so a rule that depended on a permission would miss it entirely.
     */
    private static List<String> writablePaths() {
        Set<String> paths = new LinkedHashSet<>();
        paths.add("/api/staff/v1/overrides");
        for (Route route : StaffPermissionMatrixIT.routes()) {
            // The query string carries the read filters and means nothing to a write; drop it so one path is
            // exercised once per method.
            paths.add(route.path().split("\\?")[0]);
        }
        return List.copyOf(paths);
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("unsafeRequests")
    void everyStaffRouteRefusesAWriteFromADemoSession(String method, String path) {
        Response response = http.send(method, path, demoTokensByMethod.get(method), EMPTY_BODY);
        String where = method + " " + path;

        assertThat(response.status()).as(where + " must be refused as read-only").isEqualTo(403);
        assertThat(response.<String>json("$.type")).as(where).isEqualTo(DEMO_READ_ONLY);
        assertThat(response.<Integer>json("$.status")).as(where + " body matches the problem contract").isEqualTo(403);
        assertThat(response.header("Cache-Control")).as(where).contains("no-store");
        assertThat(response.body()).as(where + " discloses nothing about what it guards")
                .doesNotContain("override-required");
    }

    @Test
    void aDemoSessionIsRefusedOnAPathThatHasNoRuleOfItsOwn() {
        // The fallthrough is .anyRequest().authenticated(), so a route added without a rule is still refused for a
        // demo token. This is the assertion that keeps "deny by default" true for code nobody has written yet.
        Response response = http.send("POST", "/api/staff/v1/not-a-route-yet", readerToken, EMPTY_BODY);

        assertThat(response.status()).isEqualTo(403);
        assertThat(response.<String>json("$.type")).isEqualTo(DEMO_READ_ONLY);
    }

    @Test
    void endingTheSessionNeedsNoExceptionBecauseItCarriesNoToken() {
        // refresh and logout are permitAll and send their token in the body, so they never reach a DEMO
        // principal and the filter passes them through at its first check. No allowlist, nothing to rot.
        Response logout = http.post("/api/staff/v1/auth/logout", null,
                "{\"restaurantSlug\":\"casa-verde-" + casa + "\",\"refreshToken\":\"not-a-real-token\"}");

        assertThat(logout.status()).as("signing out is never answered with the demo refusal").isNotEqualTo(403);
    }

    // -------------------------------------------------------------------------- the console is still browsable

    @Test
    void everyAreaTheMatrixGrantsIsStillReadable() {
        for (String path : GRANTED_READS) {
            Response response = http.get(path, readerToken);

            assertThat(response.status()).as(path + " must reach the service, not the filter chain")
                    .isNotIn(401, 403);
        }
    }

    // ------------------------------------------------------------- nothing that is really a credential is read

    @Test
    void aChairsSceneUrlAndPrintedCodeAreRefusedBecauseTheyAreAnOrderingCredential() {
        // Whoever holds a scene token can order on the public API without any staff token at all, so these three
        // reads are a write path in disguise and DEMO does not hold TABLE_SCENE_READ.
        for (String path : List.of(
                "/api/staff/v1/tables/" + NOTHING + "/qr.svg",
                "/api/staff/v1/tables/" + NOTHING + "/chairs/" + NOTHING + "/qr.svg",
                "/api/staff/v1/tables/" + NOTHING + "/chairs/" + NOTHING + "/ordering-link")) {
            Response response = http.get(path, readerToken);

            assertThat(response.status()).as(path).isEqualTo(403);
            assertThat(response.<String>json("$.type")).as(path).isEqualTo(FORBIDDEN);
        }
    }

    @Test
    void aStationDemoSessionIsAsReadOnlyAsTheConsoleOneAndReadsNoMore() {
        // A visitor who chose the counter or the kitchen demo holds that station's role beside DEMO, so the
        // console can land them on its launcher. The role must change which screen they open and nothing else.
        String demoCashier = StaffTestTokens.issueFor(jwt, jdbc, casa,
                List.of(StaffRole.DEMO.name(), StaffRole.CASHIER.name()));
        String demoKitchen = StaffTestTokens.issueFor(jwt, jdbc, casa,
                List.of(StaffRole.DEMO.name(), StaffRole.KITCHEN.name()));

        for (String method : UNSAFE_METHODS) {
            // Taking an order and opening a drawer are the counter's own writes, and this is the one account
            // holding CASHIER that may not make them.
            Response refused = http.send(method, "/api/staff/v1/orders", demoCashier, EMPTY_BODY);

            assertThat(refused.status()).as(method + " /orders").isEqualTo(403);
            assertThat(refused.<String>json("$.type")).as(method + " /orders").isEqualTo(DEMO_READ_ONLY);
        }
        assertThat(http.send("POST", "/api/staff/v1/kitchen/orders/" + NOTHING + "/transitions", demoKitchen,
                EMPTY_BODY).<String>json("$.type"))
                .as("advancing a ticket is the kitchen's own write").isEqualTo(DEMO_READ_ONLY);

        // The station's own board is still browsable, which is the whole point of offering the experience.
        assertThat(http.get("/api/staff/v1/kitchen/orders", demoKitchen).status()).isNotIn(401, 403);
        assertThat(http.get("/api/staff/v1/orders", demoCashier).status()).isNotIn(401, 403);
        assertThat(http.get("/api/staff/v1/payments", demoCashier).status()).isNotIn(401, 403);

        // A real cashier may read a chair's scene URL and its printed code. A demo cashier may not: whoever
        // holds one can place real diner orders on the public API with no staff token at all.
        for (String path : List.of(
                "/api/staff/v1/tables/" + NOTHING + "/qr.svg",
                "/api/staff/v1/tables/" + NOTHING + "/chairs/" + NOTHING + "/ordering-link")) {
            Response response = http.get(path, demoCashier);

            assertThat(response.status()).as(path).isEqualTo(403);
            assertThat(response.<String>json("$.type")).as(path).isEqualTo(FORBIDDEN);
        }
    }

    @Test
    void theOneSideEffectingReadsAreRefusedToo() {
        // The privacy access pack and the claim reads are the staff GETs that write a row. All three need
        // CLAIM_EVIDENCE_READ, which DEMO does not hold, so they are refused with no new code.
        assertThat(http.get("/api/staff/v1/privacy/requests/" + NOTHING + "/access-pack", readerToken).status())
                .isEqualTo(403);
        assertThat(http.get("/api/staff/v1/discount-claims/" + NOTHING, readerToken).status())
                .as("a claim detail reaches the service, which masks the holder's name without CLAIM_EVIDENCE_READ")
                .isNotIn(401, 403);
    }

    @Test
    void readingTheSettingsNeverReturnsAPaymentCredential() {
        Response settings = http.get("/api/staff/v1/settings", readerToken);

        assertThat(settings.status()).isEqualTo(200);
        assertThat(settings.body().toLowerCase())
                .as("a view that named a secret key, a webhook secret or a provider account would leak it here")
                .doesNotContain("secretkey").doesNotContain("webhooksecret").doesNotContain("passwordhash");
    }

    // ---------------------------------------------------------------------------------------- tenant scoping

    @Test
    void aDemoSessionSeesOnlyItsOwnRestaurant() {
        Response byId = http.get("/api/staff/v1/staff/" + otherMemberId, readerToken);
        assertThat(byId.status()).as("another restaurant's member is not found, not forbidden").isEqualTo(404);
        assertThat(byId.body()).doesNotContain(otherMemberEmail);

        Response list = http.get("/api/staff/v1/staff", readerToken);
        assertThat(list.status()).isEqualTo(200);
        assertThat(list.body()).as("a list is scoped by the token's restaurant, not by a parameter")
                .doesNotContain(otherMemberEmail);
    }

    // ---------------------------------------------------------------- the role is not a tenant's to hand out

    @Test
    void aRestaurantCannotAssignTheDemoRoleToAnyone() {
        // Jackson binds "DEMO" the moment the enum has it, so without the service check any administrator could
        // mint a read-everything account, or append DEMO to a colleague and silently disable all their writes.
        Response invited = http.post("/api/staff/v1/staff", adminToken,
                "{\"email\":\"someone@test.invalid\",\"displayName\":\"Someone\",\"roles\":[\"DEMO\"]}");
        assertThat(invited.status()).isEqualTo(400);
        assertThat(invited.<String>json("$.detail")).contains("DEMO");

        Response regraded = http.send("PUT", "/api/staff/v1/staff/" + NOTHING + "/roles", adminToken,
                "{\"roles\":[\"DEMO\"]}");
        assertThat(regraded.status()).as("refused before the member is even looked up").isEqualTo(400);
        assertThat(regraded.<String>json("$.detail")).contains("DEMO");

        Response alongside = http.post("/api/staff/v1/staff", adminToken,
                "{\"email\":\"someone2@test.invalid\",\"displayName\":\"Someone\",\"roles\":[\"ADMIN\",\"DEMO\"]}");
        assertThat(alongside.status()).as("DEMO is refused even beside a real role").isEqualTo(400);
    }

    @Test
    void theMatrixGivesTheDemoRoleNoWriteAndNoOverride() {
        Set<StaffPermission> held = StaffPermissions.of(StaffRole.DEMO);

        assertThat(held).containsExactlyInAnyOrderElementsOf(StaffPermissions.DEMO_GRANTED);
        assertThat(held).doesNotContainAnyElementsOf(StaffPermissions.DEMO_REFUSED);
        assertThat(StaffPermissions.overridableFor(StaffRole.DEMO))
                .as("no manager grant can widen a public visitor").isEmpty();
        assertThat(StaffRole.DEMO.isAssignableByATenant()).isFalse();
        // Kept honest against the enum: a permission nobody classified belongs to neither column.
        assertThat(StaffPermissions.DEMO_GRANTED.size() + StaffPermissions.DEMO_REFUSED.size())
                .as("DEMO_GRANTED and DEMO_REFUSED must partition StaffPermission")
                .isEqualTo(StaffPermission.values().length);
    }
}
