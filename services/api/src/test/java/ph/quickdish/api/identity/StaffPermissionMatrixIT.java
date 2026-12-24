package ph.quickdish.api.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.EnumMap;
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
import org.junit.jupiter.params.provider.MethodSource;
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
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.kitchen.StaffHttp;
import ph.quickdish.api.kitchen.StaffHttp.Response;
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * One case per staff route and role, which is the only test that can prove the matcher order in
 * {@code SecurityConfiguration} is still right. Order there is load-bearing — the first matching rule wins — so a
 * specific rule that drifts below the prefix rule it narrows silently widens access, and nothing but a request
 * per route and role can see it.
 *
 * <p>The assertion is deliberately about refusal and not about success: a role the chain admits may still be
 * answered {@code 400}, {@code 404} or {@code 409} by the controller, because these requests name ids that do not
 * exist. What matters is that a role the matrix refuses is answered {@code 403 forbidden} by the chain, never
 * {@code 404} (which would disclose that the route exists and the id does not), and that a role the matrix admits
 * is never refused by the chain — including a cashier reaching an overridable act, who must reach the service so
 * it can answer {@code override-required} and the console can open the manager prompt.
 *
 * <p>It covers the four working roles. {@code DEMO} is deliberately excluded: {@code DemoReadOnlyFilter} refuses
 * every unsafe method for it before authorization is consulted, so its refusals carry
 * {@code urn:quickdish:problem:demo-read-only} rather than {@code forbidden} and say nothing about matcher order.
 * {@link DemoReadOnlyIT} asserts that behaviour against this same route table.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
// Every request comes from the loopback address, so the whole class looks like one client to RateLimitFilter, and
// the sweep below sends one request per route with no token at all. RateLimitIT asserts the request budget; this
// class asserts who each route admits, which a 429 in the middle of the table would hide.
@TestPropertySource(properties = "quickdish.rate-limit.enabled=false")
class StaffPermissionMatrixIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    /** A path variable that is a well-formed id of nothing, so every route reaches its own authorization rule. */
    static final String NOTHING = "00000000-0000-4000-8000-000000000000";
    static final String EMPTY_BODY = "{}";

    /** The roles a restaurant actually staffs. {@code DEMO} has its own suite; see the class javadoc. */
    private static final List<StaffRole> WORKING_ROLES = Stream.of(StaffRole.values())
            .filter(StaffRole::isAssignableByATenant)
            .toList();

    @Autowired
    private JwtService jwt;
    @Autowired
    private JdbcTemplate jdbc;
    @LocalServerPort
    private int port;

    private StaffHttp http;
    private UUID casa;
    private final Map<StaffRole, String> tokens = new EnumMap<>(StaffRole.class);

    @BeforeEach
    void seedOneRestaurantWithOneMemberPerRole() {
        if (http != null) {
            // Two hundred and forty cases against one restaurant: none of these requests changes a row, because
            // every one of them is refused or names an id of nothing, so seeding once is enough.
            return;
        }
        jdbc.execute("truncate table restaurants cascade");
        http = new StaffHttp(port);
        casa = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, 'Casa Verde', true)",
                casa, "casa-verde-" + casa);
        tokens.clear();
        for (StaffRole role : WORKING_ROLES) {
            tokens.put(role, StaffTestTokens.issueFor(jwt, jdbc, casa, List.of(role.name())));
        }
    }

    /**
     * One staff route, with the permissions its rule in {@code SecurityConfiguration} admits. {@code held} is the
     * set a caller may satisfy outright; {@code viaOverride} is the set whose override form the same rule admits,
     * so the service can answer {@code override-required} instead of the chain refusing first.
     */
    record Route(String method, String path, Set<StaffPermission> held,
            Set<StaffPermission> viaOverride, String body) {

        static Route get(String path, StaffPermission... held) {
            return new Route("GET", path, Set.of(held), Set.of(), null);
        }

        static Route post(String path, StaffPermission... held) {
            return new Route("POST", path, Set.of(held), Set.of(), EMPTY_BODY);
        }

        static Route write(String method, String path, StaffPermission... held) {
            return new Route(method, path, Set.of(held), Set.of(), EMPTY_BODY);
        }

        /** A route whose rule also admits the override form of the acts it names. */
        Route alsoByOverride(StaffPermission... overridable) {
            return new Route(method, path, held, Set.of(overridable), body);
        }

        @Override
        public String toString() {
            return method + " " + path;
        }
    }

    static List<Route> routes() {
        return List.of(
                // --------------------------------------------------------------- phase 1: the trail and grants
                Route.get("/api/staff/v1/audit-events?from=2026-01-01&to=2026-01-31", StaffPermission.AUDIT_READ),

                // ------------------------------------------------- phase 2: counter orders and cash at the till
                Route.post("/api/staff/v1/orders", StaffPermission.ORDER_CREATE),
                Route.post("/api/staff/v1/orders/" + NOTHING + "/cash-payment",
                        StaffPermission.PAYMENT_CASH_COLLECT),
                Route.post("/api/staff/v1/tabs/" + NOTHING + "/shares/" + NOTHING + "/cash-payment",
                        StaffPermission.PAYMENT_CASH_COLLECT),

                // ------------------------------------------------------- phase 3: the drawer and the day's close
                Route.post("/api/staff/v1/shifts", StaffPermission.SHIFT_OPEN),
                Route.get("/api/staff/v1/shifts", StaffPermission.SHIFT_READ_X),
                Route.get("/api/staff/v1/shifts/current", StaffPermission.SHIFT_READ_X),
                Route.get("/api/staff/v1/shifts/" + NOTHING, StaffPermission.SHIFT_READ_X),
                Route.post("/api/staff/v1/shifts/" + NOTHING + "/close", StaffPermission.SHIFT_CLOSE),
                Route.post("/api/staff/v1/shifts/" + NOTHING + "/x-reads", StaffPermission.SHIFT_READ_X),
                Route.post("/api/staff/v1/shifts/" + NOTHING + "/variance-approval",
                        StaffPermission.CASH_VARIANCE_APPROVE),
                Route.post("/api/staff/v1/shifts/" + NOTHING + "/cash-movements",
                        StaffPermission.CASH_DRAWER_ADJUST).alsoByOverride(StaffPermission.CASH_DRAWER_ADJUST),
                Route.post("/api/staff/v1/z-reads", StaffPermission.SHIFT_READ_Z),
                Route.get("/api/staff/v1/z-reads", StaffPermission.SHIFT_READ_Z),
                Route.get("/api/staff/v1/z-reads/" + NOTHING, StaffPermission.SHIFT_READ_Z),

                // ------------------------------------------------------------- phase 4: the privacy program
                Route.get("/api/staff/v1/privacy/requests", StaffPermission.DSR_HANDLE),
                Route.post("/api/staff/v1/privacy/requests", StaffPermission.DSR_HANDLE),
                Route.get("/api/staff/v1/privacy/notice", StaffPermission.DSR_HANDLE),
                Route.post("/api/staff/v1/privacy/notice/publish", StaffPermission.PRIVACY_WRITE),

                // --------------------------------------------------- the routes the four phases re-permissioned
                Route.get("/api/staff/v1/categories", StaffPermission.CATALOG_READ),
                Route.post("/api/staff/v1/categories", StaffPermission.CATALOG_WRITE),
                Route.write("PATCH", "/api/staff/v1/products/" + NOTHING + "/availability",
                        StaffPermission.CATALOG_AVAILABILITY_WRITE),
                Route.post("/api/staff/v1/products/" + NOTHING + "/restock",
                        StaffPermission.CATALOG_AVAILABILITY_WRITE),
                Route.get("/api/staff/v1/tables", StaffPermission.TABLE_READ),
                Route.get("/api/staff/v1/tables/" + NOTHING + "/chairs", StaffPermission.TABLE_READ),
                // A scene URL and a printed QR are an ordering credential, not a table read, so they sit above
                // the table-read rule and name their own permission.
                Route.get("/api/staff/v1/tables/" + NOTHING + "/qr.svg", StaffPermission.TABLE_SCENE_READ),
                Route.get("/api/staff/v1/tables/" + NOTHING + "/chairs/" + NOTHING + "/qr.svg",
                        StaffPermission.TABLE_SCENE_READ),
                Route.get("/api/staff/v1/tables/" + NOTHING + "/chairs/" + NOTHING + "/ordering-link",
                        StaffPermission.TABLE_SCENE_READ),
                Route.post("/api/staff/v1/tables", StaffPermission.TABLE_WRITE),
                Route.post("/api/staff/v1/tables/" + NOTHING + "/regenerate-token",
                        StaffPermission.TABLE_TOKEN_REGENERATE),
                Route.get("/api/staff/v1/kitchen/orders", StaffPermission.KITCHEN_BOARD),
                Route.post("/api/staff/v1/kitchen/stations", StaffPermission.KITCHEN_STATION_WRITE),
                Route.get("/api/staff/v1/orders", StaffPermission.ORDER_READ),
                Route.get("/api/staff/v1/orders/" + NOTHING + "/receipt", StaffPermission.RECEIPT_READ),
                Route.post("/api/staff/v1/orders/" + NOTHING + "/receipt/prints",
                        StaffPermission.RECEIPT_REPRINT),
                Route.post("/api/staff/v1/orders/" + NOTHING + "/cancel", StaffPermission.ORDER_CANCEL_UNPAID,
                                StaffPermission.ORDER_CANCEL_PAID, StaffPermission.PAYMENT_CASH_VOID)
                        .alsoByOverride(StaffPermission.ORDER_CANCEL_PAID, StaffPermission.PAYMENT_CASH_VOID),
                Route.post("/api/staff/v1/orders/" + NOTHING + "/refunds", StaffPermission.ORDER_REFUND,
                                StaffPermission.PAYMENT_CASH_VOID)
                        .alsoByOverride(StaffPermission.ORDER_REFUND, StaffPermission.PAYMENT_CASH_VOID),
                Route.get("/api/staff/v1/tabs", StaffPermission.TAB_READ),
                // Serving a table from the counter. The round's rule names ORDER_CREATE, because a round is an
                // order placed at a table; both the open and the split rules sit above the tab-read fallback,
                // which is the order these three cases exist to hold in place.
                Route.post("/api/staff/v1/tabs", StaffPermission.TAB_OPEN),
                Route.post("/api/staff/v1/tabs/" + NOTHING + "/rounds", StaffPermission.ORDER_CREATE),
                Route.post("/api/staff/v1/tabs/" + NOTHING + "/splits", StaffPermission.TAB_SPLIT_CREATE),
                Route.post("/api/staff/v1/tabs/" + NOTHING + "/close", StaffPermission.TAB_CLOSE),
                Route.post("/api/staff/v1/tabs/" + NOTHING + "/move", StaffPermission.TAB_MOVE),
                Route.post("/api/staff/v1/tabs/" + NOTHING + "/shares/" + NOTHING + "/void",
                                StaffPermission.TAB_SHARE_VOID)
                        .alsoByOverride(StaffPermission.TAB_SHARE_VOID),
                Route.post("/api/staff/v1/tabs/" + NOTHING + "/shares/" + NOTHING + "/refunds",
                                StaffPermission.TAB_SHARE_REFUND, StaffPermission.PAYMENT_CASH_VOID)
                        .alsoByOverride(StaffPermission.TAB_SHARE_REFUND, StaffPermission.PAYMENT_CASH_VOID),
                Route.get("/api/staff/v1/tabs/" + NOTHING + "/shares/" + NOTHING + "/receipt",
                        StaffPermission.RECEIPT_READ),
                Route.get("/api/staff/v1/discount-claims", StaffPermission.DISCOUNT_CLAIM_READ),
                Route.post("/api/staff/v1/discount-claims/" + NOTHING + "/verify",
                        StaffPermission.DISCOUNT_CLAIM_DECIDE),
                Route.post("/api/staff/v1/discount-claims/" + NOTHING + "/reject",
                        StaffPermission.DISCOUNT_CLAIM_DECIDE),
                Route.get("/api/staff/v1/payments", StaffPermission.PAYMENT_READ),
                Route.get("/api/staff/v1/settings", StaffPermission.SETTINGS_READ),
                Route.write("PUT", "/api/staff/v1/settings", StaffPermission.SETTINGS_WRITE),
                Route.post("/api/staff/v1/settings/ordering/pause", StaffPermission.ORDERING_PAUSE),
                Route.post("/api/staff/v1/settings/ordering/resume", StaffPermission.ORDERING_PAUSE),
                Route.get("/api/staff/v1/reports/sales?from=2026-01-01&to=2026-01-02",
                        StaffPermission.REPORT_READ),
                Route.get("/api/staff/v1/reports/sales/export.csv?from=2026-01-01&to=2026-01-02",
                        StaffPermission.REPORT_EXPORT),
                Route.get("/api/staff/v1/promotions", StaffPermission.PROMOTION_READ),
                Route.post("/api/staff/v1/promotions", StaffPermission.PROMOTION_WRITE),
                Route.get("/api/staff/v1/staff", StaffPermission.STAFF_READ),
                Route.post("/api/staff/v1/staff", StaffPermission.STAFF_WRITE),

                // ------------------------------------- phase 5: several drawers, paired printers, offline cash
                // Reopening a locked terminal. It is under /auth for the tightest rate-limit budget and is the
                // one route there that needs a session: the lock kept one, and the code only proves the member it
                // already names is still standing at the till.
                Route.post("/api/staff/v1/auth/unlock", StaffPermission.TERMINAL_UNLOCK),
                // Which drawers exist is read by everyone who opens a shift; naming or retiring one moves where
                // money is attributed, so the counter does not hold it and no override reaches it.
                Route.get("/api/staff/v1/registers", StaffPermission.REGISTER_READ),
                Route.post("/api/staff/v1/registers", StaffPermission.REGISTER_WRITE),
                Route.get("/api/staff/v1/registers/" + NOTHING + "/printers", StaffPermission.PRINTER_READ),
                Route.post("/api/staff/v1/registers/" + NOTHING + "/printers", StaffPermission.PRINTER_WRITE),
                // Queueing a document is deliberately absent. Its matcher admits either printing permission, but
                // which one a request actually needs is decided in PrintJobService from the kind it names — a
                // receipt copy is the act an auditor asks about, a kitchen ticket is kitchen work — so a bodyless
                // probe cannot state the rule. It belongs with the five other permissions this file excludes for
                // being judged where the thing they guard is produced.
                Route.post("/api/staff/v1/print-jobs/" + NOTHING + "/retry", StaffPermission.PRINT_JOB_RETRY),
                // Reporting what the device did produces no document and takes no money, so it is held wherever
                // reading the pairings is.
                Route.post("/api/staff/v1/print-jobs/" + NOTHING + "/result", StaffPermission.PRINTER_READ),
                // Taking cash through an outage is counter work; deciding what happens to an act the server
                // refused is a correction, which belongs to the owner and the shift lead.
                Route.get("/api/staff/v1/offline/catalog-snapshot", StaffPermission.OFFLINE_OPERATE),
                Route.post("/api/staff/v1/offline/commands", StaffPermission.OFFLINE_OPERATE),
                Route.get("/api/staff/v1/offline/conflicts", StaffPermission.OFFLINE_RESOLVE),
                // A share's receipt is printed and recorded exactly as an order's is, under the same permission.
                Route.post("/api/staff/v1/tabs/" + NOTHING + "/shares/" + NOTHING + "/receipt/prints",
                        StaffPermission.RECEIPT_REPRINT));
    }

    private static Stream<org.junit.jupiter.params.provider.Arguments> routesByRole() {
        List<org.junit.jupiter.params.provider.Arguments> cases = new ArrayList<>();
        for (Route route : routes()) {
            for (StaffRole role : WORKING_ROLES) {
                cases.add(org.junit.jupiter.params.provider.Arguments.of(route, role));
            }
        }
        return cases.stream();
    }

    @ParameterizedTest(name = "{1} on {0}")
    @MethodSource("routesByRole")
    void eachRouteAdmitsExactlyTheRolesTheMatrixSays(Route route, StaffRole role) {
        Response response = http.send(route.method(), route.path(), tokens.get(role), route.body());
        String where = role + " " + route;

        if (admits(route, role)) {
            assertThat(response.status()).as(where + " must reach the service, not the filter chain")
                    .isNotEqualTo(401);
            if (response.status() == 403) {
                // The one 403 an admitted role may see: the service telling the console to fetch a grant.
                assertThat(response.<String>json("$.type")).as(where)
                        .isEqualTo("urn:quickdish:problem:override-required");
            }
        } else {
            assertThat(response.status()).as(where + " must be refused by the chain").isEqualTo(403);
            assertThat(response.<String>json("$.type")).as(where)
                    .isEqualTo("urn:quickdish:problem:forbidden");
            assertThat(response.body()).as(where + " discloses nothing about what it guards")
                    .doesNotContain("override-required");
        }
    }

    @Test
    void everyStaffRouteStillNeedsATokenAtAll() {
        for (Route route : routes()) {
            Response response = http.send(route.method(), route.path(), null, route.body());
            assertThat(response.status()).as(route.toString()).isEqualTo(401);
            assertThat(response.<String>json("$.type")).as(route.toString())
                    .isEqualTo("urn:quickdish:problem:unauthorized");
        }
    }

    @Test
    void askingAManagerToAuthoriseAnActIsOpenToEverySignedInMember() {
        // Deliberately not permission-gated: the service judges the manager's credentials and permissions, and a
        // member the chain refused here could never be approved for anything.
        for (StaffRole role : WORKING_ROLES) {
            Response response = http.post("/api/staff/v1/overrides", tokens.get(role), EMPTY_BODY);

            assertThat(response.status()).as(role.name()).isNotIn(401, 403);
        }
        assertThat(http.post("/api/staff/v1/overrides", null, EMPTY_BODY).status()).isEqualTo(401);
    }

    @Test
    void theRouteTableCoversEveryPermissionThatHasAnEndpoint() {
        Set<StaffPermission> covered = new LinkedHashSet<>();
        routes().forEach(route -> {
            covered.addAll(route.held());
            covered.addAll(route.viaOverride());
        });

        // MANAGER_OVERRIDE_GRANT is held by the route above, which is authenticated rather than permissioned, and
        // CLAIM_EVIDENCE_READ is checked inside two services rather than by a matcher.
        // Five permissions have no matcher of their own and are checked inside a service instead, where the thing
        // they guard is actually produced: the grant route is open to every member, the claim holder's name is
        // unsealed in two services, the tax identity and the payment credentials are sections of one settings
        // body, and the count is submitted with the close.
        List<StaffPermission> byMatcher = Stream.of(StaffPermission.values())
                .filter(permission -> !List.of(StaffPermission.MANAGER_OVERRIDE_GRANT,
                        StaffPermission.CLAIM_EVIDENCE_READ, StaffPermission.SETTINGS_TAX_WRITE,
                        StaffPermission.PAYMENT_CREDENTIALS_WRITE, StaffPermission.CASH_COUNT_SUBMIT)
                        .contains(permission))
                .toList();

        assertThat(covered).as("a permission with an endpoint and no case here is an untested rule")
                .containsAll(byMatcher);
    }

    /** True when the route's rule admits one of this role's authorities, held or override. */
    private static boolean admits(Route route, StaffRole role) {
        Set<StaffPermission> held = StaffPermissions.of(role);
        if (route.held().stream().anyMatch(held::contains)) {
            return true;
        }
        Set<StaffPermission> granted = StaffPermissions.overridableFor(role);
        return route.viaOverride().stream().anyMatch(granted::contains);
    }
}
