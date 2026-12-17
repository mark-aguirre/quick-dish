package ph.quickdish.api.tab;

import static org.assertj.core.api.Assertions.assertThat;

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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.PublicRateLimitFilter;
import ph.quickdish.api.diningtable.SceneTokenService;
import ph.quickdish.api.kitchen.StaffHttp;
import ph.quickdish.api.kitchen.StaffHttp.Response;
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * Settling a bill against a real Postgres: the plan freezes what is owed, the shares sum to it exactly, a verified
 * payment closes the tab only once the shares add up, and the database refuses to let anyone pay more. It also
 * covers the exit a partly-paid walkout needs, which is the common case rather than an edge one.
 *
 * <p>The verified-webhook half is driven through {@link TabPaymentRelease}, which is the component the settlement
 * calls and the one that owns the closing decision: the webhook plumbing in front of it is the same code an order
 * payment already goes through and is covered by the order webhook tests.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles({"test", "local-e2e"})
@Testcontainers
class TabSettlementIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private SceneTokenService scenes;
    @Autowired
    private JwtService jwtService;
    @Autowired
    private PublicRateLimitFilter rateLimit;
    @Autowired
    private TabPaymentRelease release;
    @Autowired
    private TransactionTemplate transactions;
    @LocalServerPort
    private int port;

    private StaffHttp http;
    private TabItFixtures.Scene scene;
    private TenantId tenant;
    private UUID adobo;
    private String admin;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        rateLimit.reset();
        http = new StaffHttp(port);
        scene = TabItFixtures.restaurant(jdbc, scenes, "TABLE_TAB");
        tenant = new TenantId(scene.restaurantId());
        UUID mains = TabItFixtures.category(jdbc, scene.restaurantId(), "Mains");
        adobo = TabItFixtures.dish(jdbc, scene.restaurantId(), mains, "Adobo", 25_000);
        admin = StaffTestTokens.issueFor(jwtService, jdbc, scene.restaurantId(), List.of("ADMIN"));
    }

    @Test
    void aWholeBillSharePaysAndClosesTheTab() {
        Bill bill = bill(4);
        Response split = split(bill, "{\"clientRequestId\":\"%s\",\"mode\":\"FULL\"}"
                .formatted(UUID.randomUUID()));

        assertThat(split.status()).isEqualTo(201);
        assertThat(((Number) split.json("$.shareCount")).intValue()).isEqualTo(1);
        assertThat(((Number) split.json("$.amountDueCentavos")).longValue()).isEqualTo(100_000);
        assertThat((String) split.json("$.shares[0].label")).isEqualTo("Whole bill");
        assertThat((Boolean) split.json("$.shares[0].receiptAvailable")).isFalse();
        assertThat(jdbc.queryForObject("select status from tabs", String.class)).isEqualTo("SETTLING");

        UUID shareId = UUID.fromString(split.json("$.shares[0].id"));
        assertThat(pay(shareId, "1-S1", 100_000)).isEqualTo(TabPaymentRelease.Result.RELEASED);

        Map<String, Object> tab = jdbc.queryForMap("select * from tabs");
        assertThat(tab.get("status")).isEqualTo("CLOSED");
        assertThat(tab.get("closed_reason")).isEqualTo("PAID");
        assertThat(tab.get("paid_centavos")).isEqualTo(100_000L);
        assertThat(tab.get("unpaid_centavos")).isEqualTo(0L);
        assertThat(tab.get("closed_by_staff_id")).as("the shares closed it, not a person").isNull();
    }

    @Test
    void anEvenSplitOfFourClosesOnTheFourthPaymentAndNotBefore() {
        Bill bill = bill(4);
        Response split = split(bill, "{\"clientRequestId\":\"%s\",\"mode\":\"EVEN\",\"shareCount\":4}"
                .formatted(UUID.randomUUID()));

        assertThat(split.status()).isEqualTo(201);
        List<Number> amounts = split.json("$.shares[*].amountDueCentavos");
        assertThat(amounts).hasSize(4);
        assertThat(amounts.stream().mapToLong(Number::longValue).sum())
                .as("the shares sum to the plan's total, to the centavo")
                .isEqualTo(100_000);
        assertThat((String) split.json("$.shares[1].label")).isEqualTo("Share 2 of 4");

        List<String> shareIds = split.json("$.shares[*].id");
        for (int index = 0; index < 3; index++) {
            assertThat(pay(UUID.fromString(shareIds.get(index)), "1-S" + (index + 1),
                    amounts.get(index).longValue())).isEqualTo(TabPaymentRelease.Result.RELEASED);
            assertThat(jdbc.queryForObject("select status from tabs", String.class))
                    .as("three of four have paid, so the bill is still settling")
                    .isEqualTo("SETTLING");
        }

        assertThat(pay(UUID.fromString(shareIds.get(3)), "1-S4", amounts.get(3).longValue()))
                .isEqualTo(TabPaymentRelease.Result.RELEASED);

        assertThat(jdbc.queryForObject("select status from tabs", String.class)).isEqualTo("CLOSED");
        assertThat(jdbc.queryForObject("select paid_centavos from tabs", Long.class)).isEqualTo(100_000L);
    }

    @Test
    void aRepeatedPaidEventIsHarmlessAndAWrongReferenceChangesNothing() {
        Bill bill = bill(2);
        Response split = split(bill, "{\"clientRequestId\":\"%s\",\"mode\":\"FULL\"}"
                .formatted(UUID.randomUUID()));
        UUID shareId = UUID.fromString(split.json("$.shares[0].id"));

        assertThat(pay(shareId, "9-S9", 50_000))
                .as("a misrouted provider event has something to be compared against")
                .isEqualTo(TabPaymentRelease.Result.REFERENCE_MISMATCH);
        assertThat(pay(shareId, "1-S1", 49_999)).isEqualTo(TabPaymentRelease.Result.AMOUNT_MISMATCH);
        assertThat(jdbc.queryForObject("select status from tabs", String.class)).isEqualTo("SETTLING");

        assertThat(pay(shareId, "1-S1", 50_000)).isEqualTo(TabPaymentRelease.Result.RELEASED);
        assertThat(pay(shareId, "1-S1", 50_000))
                .as("a repeated event is a harmless repeat, never a second payment")
                .isEqualTo(TabPaymentRelease.Result.ALREADY_PAID);
        assertThat(jdbc.queryForObject("select paid_centavos from tabs", Long.class)).isEqualTo(50_000L);
    }

    @Test
    void moneyForAVoidedShareIsRefusedRatherThanSettled() {
        Bill bill = bill(2);
        Response split = split(bill, "{\"clientRequestId\":\"%s\",\"mode\":\"EVEN\",\"shareCount\":2}"
                .formatted(UUID.randomUUID()));
        List<String> shareIds = split.json("$.shares[*].id");
        UUID first = UUID.fromString(shareIds.getFirst());
        transactions.executeWithoutResult(status -> release.voidUnpaidShare(tenant, first));

        assertThat(pay(first, "1-S1", 25_000))
                .as("money against a part of a bill nobody owes goes back through the refund path")
                .isEqualTo(TabPaymentRelease.Result.SHARE_NOT_PAYABLE);
        assertThat(jdbc.queryForObject("select paid_centavos from tabs", Long.class)).isZero();
    }

    @Test
    void aCancelledPlanFreesTheTabForMoreRoundsAndIsRefusedOnceSomeoneHasPaid() {
        Bill bill = bill(2);
        Response split = split(bill, "{\"clientRequestId\":\"%s\",\"mode\":\"EVEN\",\"shareCount\":2}"
                .formatted(UUID.randomUUID()));
        UUID splitId = UUID.fromString(split.json("$.id"));

        Response cancelled = http.send("POST", tabPath(bill) + "/splits/" + splitId + "/cancel", null, null,
                Map.of("X-Tab-Token", bill.token()));

        assertThat(cancelled.status()).isEqualTo(204);
        assertThat(jdbc.queryForObject("select status from tabs", String.class)).isEqualTo("OPEN");
        assertThat(jdbc.queryForObject("select count(*) from tab_shares where status = 'VOID'", Integer.class))
                .isEqualTo(2);

        Response second = split(bill, "{\"clientRequestId\":\"%s\",\"mode\":\"EVEN\",\"shareCount\":2}"
                .formatted(UUID.randomUUID()));
        assertThat(second.status()).as("a table that cancelled may ask for the bill again").isEqualTo(201);
        UUID paidShare = UUID.fromString(((List<String>) second.json("$.shares[*].id")).getFirst());
        // The second plan's references carry its ordinal, because the cancelled plan's shares keep theirs.
        assertThat(jdbc.queryForObject(
                "select payment_reference from tab_shares where id = ?", String.class, paidShare))
                .isEqualTo("1-2S1");
        pay(paidShare, "1-2S1", 25_000);

        Response refused = http.send("POST", tabPath(bill) + "/splits/" + second.json("$.id") + "/cancel", null,
                null, Map.of("X-Tab-Token", bill.token()));

        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.body()).contains("urn:quickdish:problem:tab-split-paid");
    }

    @Test
    void aPartlyPaidWalkoutIsClosedFromSettlingAndRecordsWhatWasNeverPaid() {
        Bill bill = bill(4);
        Response split = split(bill, "{\"clientRequestId\":\"%s\",\"mode\":\"EVEN\",\"shareCount\":4}"
                .formatted(UUID.randomUUID()));
        List<String> shareIds = split.json("$.shares[*].id");
        pay(UUID.fromString(shareIds.getFirst()), "1-S1", 25_000);
        UUID tabId = jdbc.queryForObject("select id from tabs", UUID.class);
        UUID key = UUID.randomUUID();

        Response closed = http.post("/api/staff/v1/tabs/" + tabId + "/close", admin,
                "{\"clientRequestId\":\"%s\",\"reason\":\"WALKOUT\",\"note\":\"Left without paying\"}"
                        .formatted(key));

        assertThat(closed.status()).isEqualTo(200);
        assertThat((String) closed.json("$.status")).isEqualTo("CLOSED");
        assertThat((String) closed.json("$.closedReason")).isEqualTo("WALKOUT");
        assertThat(((Number) closed.json("$.paidCentavos")).longValue())
                .as("the money one diner did pay stays counted")
                .isEqualTo(25_000);
        assertThat(((Number) closed.json("$.unpaidCentavos")).longValue()).isEqualTo(75_000);
        assertThat(jdbc.queryForObject("select count(*) from tab_shares where status = 'VOID'", Integer.class))
                .isEqualTo(3);
        assertThat(jdbc.queryForObject("select count(*) from tab_shares where status = 'PAID'", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from tab_staff_actions", Integer.class)).isEqualTo(1);

        Response replayed = http.post("/api/staff/v1/tabs/" + tabId + "/close", admin,
                "{\"clientRequestId\":\"%s\",\"reason\":\"WALKOUT\",\"note\":\"Left without paying\"}"
                        .formatted(key));
        assertThat(replayed.status()).as("a repeated close answers the current state").isEqualTo(200);
        assertThat(jdbc.queryForObject("select count(*) from tab_staff_actions", Integer.class))
                .as("and writes no second act")
                .isEqualTo(1);

        Response different = http.post("/api/staff/v1/tabs/" + tabId + "/close", admin,
                "{\"clientRequestId\":\"%s\",\"reason\":\"STAFF_CLOSED\"}".formatted(key));
        assertThat(different.status()).isEqualTo(409);
    }

    @Test
    void anotherRestaurantsTabAndShareAreNotReachableAtAll() {
        Bill bill = bill(2);
        Response split = split(bill, "{\"clientRequestId\":\"%s\",\"mode\":\"FULL\"}"
                .formatted(UUID.randomUUID()));
        UUID tabId = jdbc.queryForObject("select id from tabs", UUID.class);
        UUID shareId = UUID.fromString(split.json("$.shares[0].id"));
        TabItFixtures.Scene other = TabItFixtures.restaurant(jdbc, scenes, "TABLE_TAB");
        String otherAdmin = StaffTestTokens.issueFor(jwtService, jdbc, other.restaurantId(), List.of("ADMIN"));

        assertThat(http.get("/api/staff/v1/tabs/" + tabId, otherAdmin).status()).isEqualTo(404);
        assertThat(http.get("/api/staff/v1/tabs/" + tabId + "/shares/" + shareId + "/receipt", otherAdmin)
                .status()).isEqualTo(404);
        assertThat(http.send("GET", "/api/public/v1/tabs/" + bill.publicId(), null, null,
                Map.of("X-Tab-Token", "x".repeat(32))).status()).isEqualTo(404);
        assertThat(http.send("GET", "/api/public/v1/tabs/" + UUID.randomUUID(), null, null,
                Map.of("X-Tab-Token", bill.token())).status()).isEqualTo(404);
    }

    @Test
    void kitchenStaffReachNoTabRouteAtAll() {
        Bill bill = bill(1);
        Response split = split(bill, "{\"clientRequestId\":\"%s\",\"mode\":\"FULL\"}"
                .formatted(UUID.randomUUID()));
        UUID shareId = UUID.fromString(split.json("$.shares[0].id"));
        UUID tabId = jdbc.queryForObject("select id from tabs", UUID.class);
        String kitchen = StaffTestTokens.issueFor(jwtService, jdbc, scene.restaurantId(), List.of("KITCHEN"));
        String sharePath = "/api/staff/v1/tabs/" + tabId + "/shares/" + shareId;

        assertThat(http.get("/api/staff/v1/tabs", kitchen).status()).isEqualTo(403);
        assertThat(http.get("/api/staff/v1/tabs/" + tabId, kitchen).status()).isEqualTo(403);
        // The share receipt names the claimant and the restaurant's tax identity, and it is served from the
        // receipt service directly, so nothing behind the controller would have stopped a kitchen token.
        assertThat(http.get(sharePath + "/receipt", kitchen).status()).isEqualTo(403);
        assertThat(http.post("/api/staff/v1/tabs/" + tabId + "/close", kitchen,
                "{\"clientRequestId\":\"%s\",\"reason\":\"WALKOUT\"}".formatted(UUID.randomUUID())).status())
                .isEqualTo(403);
        assertThat(http.post("/api/staff/v1/tabs/" + tabId + "/move", kitchen,
                "{\"clientRequestId\":\"%s\",\"tableId\":\"%s\"}"
                        .formatted(UUID.randomUUID(), UUID.randomUUID())).status()).isEqualTo(403);
        assertThat(http.post(sharePath + "/void", kitchen,
                "{\"clientRequestId\":\"%s\",\"reasonCode\":\"OTHER\",\"note\":\"Left\"}"
                        .formatted(UUID.randomUUID())).status()).isEqualTo(403);
        assertThat(http.post(sharePath + "/refunds", kitchen,
                "{\"clientRequestId\":\"%s\",\"expectedVersion\":1,\"reasonCode\":\"OTHER\",\"note\":\"Left\","
                        + "\"mode\":\"FULL\"}".formatted(UUID.randomUUID())).status()).isEqualTo(403);
        assertThat(http.get("/api/staff/v1/tabs", null).status()).isEqualTo(401);
        assertThat(http.get(sharePath + "/receipt", null).status()).isEqualTo(401);
        assertThat(jdbc.queryForObject("select status from tabs", String.class))
                .as("and nothing a kitchen token sent changed the bill")
                .isEqualTo("SETTLING");
    }

    // ------------------------------------------------------------------------------------------ helpers

    /** One tab with a single round of {@code quantity} dishes at PHP 250 each, and the token that reads it. */
    private Bill bill(int quantity) {
        Response opened = http.send("POST", "/api/public/v1/tables/" + scene.firstScene() + "/tab", null, null,
                Map.of());
        assertThat(opened.status()).as(opened.body()).isEqualTo(200);
        String token = opened.json("$.tabToken");
        Response placed = http.send("POST", "/api/public/v1/tables/" + scene.firstScene() + "/rounds", null,
                TabItFixtures.roundBody(UUID.randomUUID(), adobo, quantity), Map.of("X-Tab-Token", token));
        assertThat(placed.status()).isEqualTo(201);
        return new Bill(UUID.fromString(opened.json("$.tab.publicId")), token);
    }

    private Response split(Bill bill, String body) {
        return http.send("POST", tabPath(bill) + "/splits", null, body, Map.of("X-Tab-Token", bill.token()));
    }

    /** A verified provider event for one share, as the settlement delivers it. */
    private TabPaymentRelease.Result pay(UUID shareId, String reference, long amountCentavos) {
        return transactions.execute(status -> release.release(tenant, shareId, reference, amountCentavos));
    }

    private static String tabPath(Bill bill) {
        return "/api/public/v1/tabs/" + bill.publicId();
    }

    private record Bill(UUID publicId, String token) {
    }
}
