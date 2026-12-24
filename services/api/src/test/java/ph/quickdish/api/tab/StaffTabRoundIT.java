package ph.quickdish.api.tab;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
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
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.common.web.PublicRateLimitFilter;
import ph.quickdish.api.diningtable.SceneTokenService;
import ph.quickdish.api.kitchen.StaffHttp;
import ph.quickdish.api.kitchen.StaffHttp.Response;
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * Serving a table from the counter, against a real Postgres: a cashier opens or joins the table's tab, keys a
 * round on it, prepares the bill and takes cash for one share.
 *
 * <p>The point of the feature is that none of the money is new. So what this suite asserts is mostly that the
 * staff path lands in exactly the same rows the diner's path does — the same tab, the same {@code NEW} round on
 * the kitchen board, the same frozen shares, the same claim and the same receipt — plus the three facts that are
 * this path's own: the {@code DINE_IN_STAFF} channel, the cashier named as the author, and an append-only trail
 * row and audit event for each act.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles({"test", "local-e2e"})
@Testcontainers
class StaffTabRoundIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    private static final long FLOAT_CENTAVOS = 200_000;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private SceneTokenService scenes;
    @Autowired
    private JwtService jwtService;
    @Autowired
    private PublicRateLimitFilter rateLimit;
    @LocalServerPort
    private int port;

    private StaffHttp http;
    private TabItFixtures.Scene scene;
    private UUID freeTable;
    private UUID mains;
    private UUID drinks;
    private UUID adobo;
    private UUID sisig;
    private UUID beer;
    private String cashier;
    private UUID cashierId;
    private String admin;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        rateLimit.reset();
        http = new StaffHttp(port);
        scene = TabItFixtures.restaurant(jdbc, scenes, "TABLE_TAB");
        freeTable = TabItFixtures.table(jdbc, scene.restaurantId(), "Table 9", scenes);
        mains = TabItFixtures.category(jdbc, scene.restaurantId(), "Mains");
        drinks = TabItFixtures.category(jdbc, scene.restaurantId(), "Drinks");
        adobo = TabItFixtures.dish(jdbc, scene.restaurantId(), mains, "Adobo", 20_000);
        sisig = TabItFixtures.dish(jdbc, scene.restaurantId(), mains, "Sisig", 30_000);
        beer = TabItFixtures.dish(jdbc, scene.restaurantId(), drinks, "Beer", 10_000);
        cashier = StaffTestTokens.issueFor(jwtService, jdbc, scene.restaurantId(), List.of("CASHIER"));
        cashierId = staffIdOf("CASHIER");
        admin = StaffTestTokens.issueFor(jwtService, jdbc, scene.restaurantId(), List.of("ADMIN"));
    }

    // ------------------------------------------------------------------------------ opening or joining a tab

    @Test
    void aCashierOpensAFreeTablesTabAndJoiningItAgainOpensNoSecondBill() {
        UUID key = UUID.randomUUID();

        Response opened = open(cashier, key, freeTable);

        assertThat(opened.status()).as(opened.body()).isEqualTo(201);
        assertThat(opened.header("Cache-Control")).contains("no-store");
        assertThat((String) opened.json("$.status")).isEqualTo("OPEN");
        assertThat((String) opened.json("$.tableLabel")).isEqualTo("Table 9");
        assertThat(((Number) opened.json("$.roundCount")).intValue()).isZero();
        assertThat(((Number) opened.json("$.amountDueCentavos")).longValue()).isZero();
        assertThat(opened.body()).as("a staff route never carries the diners' own capability")
                .doesNotContain("tabToken");

        Map<String, Object> act = jdbc.queryForMap("select * from tab_staff_actions");
        assertThat(act.get("action")).isEqualTo("OPEN_TAB");
        assertThat(act.get("actor_id")).isEqualTo(cashierId);
        assertThat(act.get("share_id")).as("opening a tab is about the whole bill").isNull();
        Map<String, Object> audit = jdbc.queryForMap(
                "select * from audit_events where event = 'TAB_OPENED_BY_STAFF'");
        assertThat(audit.get("actor_user_id")).isEqualTo(cashierId);
        assertThat(audit.get("category")).isEqualTo("MONEY");
        assertThat(String.valueOf(audit.get("details"))).contains("Table 9");

        // Joining is the same act, so a second request with its own key answers 200 and opens nothing.
        Response joined = open(cashier, UUID.randomUUID(), freeTable);
        assertThat(joined.status()).isEqualTo(200);
        assertThat((String) joined.json("$.id")).isEqualTo(opened.json("$.id"));
        assertThat(jdbc.queryForObject("select count(*) from tabs", Integer.class)).isEqualTo(1);

        // And a replay of the first key writes no second trail row.
        Response replayed = open(cashier, key, freeTable);
        assertThat(replayed.status()).isEqualTo(200);
        assertThat((String) replayed.json("$.id")).isEqualTo(opened.json("$.id"));
        assertThat(jdbc.queryForObject("select count(*) from tab_staff_actions", Integer.class)).isEqualTo(2);

        // The same key naming another table is a reused key, not a retry.
        Response reused = open(cashier, key, scene.tableId());
        assertThat(reused.status()).isEqualTo(409);
        assertThat(reused.body()).contains("urn:quickdish:problem:request-key-reused");
    }

    @Test
    void aTableOfAnotherRestaurantAndARestaurantThatRunsNoTabsAnswerTheSameNotFound() {
        TabItFixtures.Scene other = TabItFixtures.restaurant(jdbc, scenes, "TABLE_TAB");

        assertThat(open(cashier, UUID.randomUUID(), other.tableId()).status())
                .as("the restaurant comes from the token, never from the body")
                .isEqualTo(404);
        assertThat(open(cashier, UUID.randomUUID(), UUID.randomUUID()).status()).isEqualTo(404);

        jdbc.update("update restaurants set ordering_mode = 'PAY_PER_ORDER' where id = ?", scene.restaurantId());
        assertThat(open(cashier, UUID.randomUUID(), freeTable).status())
                .as("a restaurant that runs pay-per-order discloses nothing about its settings")
                .isEqualTo(404);
        assertThat(jdbc.queryForObject("select count(*) from tabs", Integer.class)).isZero();
    }

    // ------------------------------------------------------------------------------------ keying the round

    @Test
    void aCashierKeyedRoundIsTheDinersRoundWithAnAuthorAndNoPaymentOfItsOwn() {
        UUID tabId = openedTab(freeTable);

        Response placed = round(cashier, UUID.randomUUID(), tabId, adobo, 2);

        assertThat(placed.status()).as(placed.body()).isEqualTo(201);
        assertThat(placed.header("Cache-Control")).contains("no-store");
        assertThat(((Number) placed.json("$.roundCount")).intValue()).isEqualTo(1);
        assertThat(((Number) placed.json("$.amountDueCentavos")).longValue()).isEqualTo(40_000);
        assertThat((String) placed.json("$.rounds[0].status"))
                .as("a round is cooked before it is paid for, which is the whole feature")
                .isEqualTo("NEW");
        assertThat((Object) placed.json("$.rounds[0].chairLabel"))
                .as("the counter is not a seat")
                .isNull();
        // The console builds a by-item split from these two ids, so a stripped one makes the plan unbuildable.
        assertThat((String) placed.json("$.rounds[0].publicId")).isNotBlank();
        assertThat((List<?>) placed.json("$.rounds[0].lines[*].name")).isEqualTo(List.of("Adobo"));
        assertThat((String) placed.json("$.rounds[0].lines[0].orderItemId")).isNotBlank();

        Map<String, Object> order = jdbc.queryForMap("select * from orders");
        assertThat(order.get("channel")).isEqualTo("DINE_IN_STAFF");
        assertThat(order.get("created_by_staff_id")).isEqualTo(cashierId);
        assertThat(order.get("tab_id")).isEqualTo(tabId);
        assertThat(order.get("tab_round_sequence")).isEqualTo(1);
        assertThat(order.get("chair_id")).isNull();
        assertThat(order.get("status")).isEqualTo("NEW");
        assertThat(order.get("table_id")).isEqualTo(freeTable);
        assertThat(order.get("restaurant_id")).isEqualTo(scene.restaurantId());
        assertThat(jdbc.queryForObject("select count(*) from payments", Integer.class))
                .as("the money hangs off the bill's shares, never off a round")
                .isZero();

        Map<String, Object> audit = jdbc.queryForMap(
                "select * from audit_events where event = 'TAB_ROUND_ADDED_BY_STAFF'");
        assertThat(audit.get("actor_user_id")).isEqualTo(cashierId);
        assertThat(String.valueOf(audit.get("details"))).contains("\"roundSequence\": 1");
        assertThat(jdbc.queryForObject(
                "select count(*) from tab_staff_actions where action = 'ADD_ROUND'", Integer.class)).isEqualTo(1);
    }

    /**
     * The invariant the audit asked for in one case: a round a cashier keyed reaches the signed-in restaurant's
     * tab for the table they named, is on the kitchen board exactly once, produces exactly one ticket per station
     * its food belongs to, and a retry of the same request key adds no second ticket and no second round.
     */
    @Test
    void aCashierAuthoredRoundReachesTheRightTabAndEachStationExactlyOnce() {
        UUID bar = station("Bar", "SEPARATE_BOARD");
        jdbc.update("update categories set station_id = ? where id = ?", bar, drinks);
        UUID tabId = openedTab(freeTable);
        String body = roundBody(UUID.randomUUID(), Map.of(adobo, 1, beer, 2));

        Response placed = http.post(roundsPath(tabId), cashier, body);

        assertThat(placed.status()).as(placed.body()).isEqualTo(201);
        UUID orderId = jdbc.queryForObject("select id from orders", UUID.class);
        assertThat(jdbc.queryForObject("select tab_id from orders where id = ?", UUID.class, orderId))
                .as("the round is on the tab the cashier addressed")
                .isEqualTo(tabId);
        assertThat(jdbc.queryForObject("select table_id from tabs where id = ?", UUID.class, tabId))
                .isEqualTo(freeTable);
        assertThat(jdbc.queryForObject("select restaurant_id from tabs where id = ?", UUID.class, tabId))
                .isEqualTo(scene.restaurantId());

        assertThat(tickets(orderId))
                .as("one ticket per station the food belongs to, and no more")
                .containsExactlyInAnyOrder("Bar", null);
        Response board = http.get("/api/staff/v1/kitchen/orders", admin);
        assertThat(board.status()).isEqualTo(200);
        assertThat((List<?>) board.json("$.orders[*].orderNumber"))
                .as("the round is on the board exactly once")
                .hasSize(1);

        Response retried = http.post(roundsPath(tabId), cashier, body);

        assertThat(retried.status()).as("a repeat creates nothing, so it is not a 201").isEqualTo(200);
        assertThat(jdbc.queryForObject("select count(*) from orders", Integer.class)).isEqualTo(1);
        assertThat(tickets(orderId)).containsExactlyInAnyOrder("Bar", null);
        assertThat((List<?>) http.get("/api/staff/v1/kitchen/orders", admin).json("$.orders[*].orderNumber"))
                .hasSize(1);
        assertThat(jdbc.queryForObject(
                "select count(*) from tab_staff_actions where action = 'ADD_ROUND'", Integer.class))
                .as("and writes no second act on the tab's trail")
                .isEqualTo(1);
    }

    @Test
    void theSameKeyWithDifferentFoodIsRefusedAndPlacesNothing() {
        UUID tabId = openedTab(freeTable);
        UUID key = UUID.randomUUID();
        assertThat(round(cashier, key, tabId, adobo, 1).status()).isEqualTo(201);

        Response refused = round(cashier, key, tabId, sisig, 1);

        assertThat(refused.status()).isEqualTo(409);
        assertThat(jdbc.queryForObject("select count(*) from orders", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select amount_due_centavos from tabs", Long.class)).isEqualTo(20_000L);
    }

    @Test
    void aRoundIsRefusedOnceTheTableHasAskedForTheBillAndAfterTheTabIsClosed() {
        UUID tabId = openedTab(freeTable);
        round(cashier, UUID.randomUUID(), tabId, adobo, 1);
        assertThat(split(cashier, tabId, "\"mode\":\"FULL\"").status()).isEqualTo(201);

        Response settling = round(cashier, UUID.randomUUID(), tabId, sisig, 1);

        assertThat(settling.status()).isEqualTo(409);
        assertThat(settling.body()).contains("urn:quickdish:problem:tab-settling");

        assertThat(http.post("/api/staff/v1/tabs/" + tabId + "/close", admin,
                "{\"clientRequestId\":\"%s\",\"reason\":\"WALKOUT\"}".formatted(UUID.randomUUID())).status())
                .isEqualTo(200);

        Response closed = round(cashier, UUID.randomUUID(), tabId, sisig, 1);

        assertThat(closed.status())
                .as("a round sent to a finished bill is refused rather than quietly starting a second one")
                .isEqualTo(409);
        assertThat(closed.body()).contains("urn:quickdish:problem:tab-closed");
        assertThat(jdbc.queryForObject("select count(*) from orders", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from tabs", Integer.class)).isEqualTo(1);
    }

    @Test
    void aClaimOnARoundIsRefusedBecauseAClaimBelongsToTheShareItsHolderPays() {
        UUID tabId = openedTab(freeTable);

        Response refused = http.post(roundsPath(tabId), cashier,
                ("{\"clientRequestId\":\"%s\",\"items\":[{\"productId\":\"%s\",\"quantity\":1}],"
                        + "\"statutoryClaim\":{\"type\":\"SENIOR_CITIZEN\",\"customerName\":\"Lola Nena\","
                        + "\"idType\":\"SENIOR_CITIZEN_ID\",\"idReference\":\"SC-000111\"}}")
                        .formatted(UUID.randomUUID(), adobo));

        assertThat(refused.status()).isEqualTo(400);
        assertThat(jdbc.queryForObject("select count(*) from orders", Integer.class)).isZero();
    }

    @Test
    void aSoldOutDishRefusesTheRoundAndConsumesNothing() {
        UUID tabId = openedTab(freeTable);
        jdbc.update("update products set stock_quantity = 1 where id = ?", adobo);

        Response refused = round(cashier, UUID.randomUUID(), tabId, adobo, 2);

        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.body()).contains("product-sold-out");
        assertThat(jdbc.queryForObject("select stock_quantity from products where id = ?", Integer.class, adobo))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from orders", Integer.class)).isZero();
    }

    // ----------------------------------------------------------------------------- preparing the bill

    @Test
    void aCashierPreparesEveryWayOfSplittingTheBillTheApiDefines() {
        for (String body : List.of("\"mode\":\"FULL\"", "\"mode\":\"EVEN\",\"shareCount\":3")) {
            UUID tabId = openedTab(freeTable);
            round(cashier, UUID.randomUUID(), tabId, adobo, 3);

            Response prepared = split(cashier, tabId, body);

            assertThat(prepared.status()).as(prepared.body()).isEqualTo(201);
            assertThat((String) prepared.json("$.status")).isEqualTo("SETTLING");
            List<Number> amounts = prepared.json("$.shares[*].amountDueCentavos");
            assertThat(amounts.stream().mapToLong(Number::longValue).sum())
                    .as("the shares sum to the frozen total, to the centavo")
                    .isEqualTo(((Number) prepared.json("$.amountDueCentavos")).longValue());
            assertThat(jdbc.queryForObject("select count(*) from tab_staff_actions "
                    + "where action = 'CREATE_SPLIT' and tab_id = ?", Integer.class, tabId)).isEqualTo(1);
            Map<String, Object> audit = jdbc.queryForMap("select * from audit_events "
                    + "where event = 'TAB_SPLIT_PREPARED_BY_STAFF' and subject_id = ?", tabId);
            assertThat(audit.get("actor_user_id")).isEqualTo(cashierId);
            close(tabId);
        }
    }

    @Test
    void aByItemPlanIsAssignedFromTheRoundsOwnLines() {
        UUID tabId = openedTab(freeTable);
        Response placed = http.post(roundsPath(tabId), cashier,
                roundBody(UUID.randomUUID(), Map.of(adobo, 2, beer, 1)));
        assertThat(placed.status()).isEqualTo(201);
        String roundPublicId = placed.json("$.rounds[0].publicId");
        Map<String, UUID> lines = lineIdsByName(tabId);

        Response prepared = split(cashier, tabId, ("\"mode\":\"ITEMS\",\"assignments\":["
                + "{\"roundPublicId\":\"%s\",\"orderItemId\":\"%s\",\"quantity\":2,\"shareIndex\":0},"
                + "{\"roundPublicId\":\"%s\",\"orderItemId\":\"%s\",\"quantity\":1,\"shareIndex\":1}]")
                .formatted(roundPublicId, lines.get("Adobo"), roundPublicId, lines.get("Beer")));

        assertThat(prepared.status()).as(prepared.body()).isEqualTo(201);
        List<Number> amounts = prepared.json("$.shares[*].amountDueCentavos");
        assertThat(amounts).hasSize(2);
        assertThat(amounts.getFirst().longValue()).as("two Adobo at PHP 200").isEqualTo(40_000);
        assertThat(amounts.get(1).longValue()).as("one Beer at PHP 100").isEqualTo(10_000);
    }

    @Test
    void aSeatSplitIsRefusedOnATabHoldingARoundThatBelongsToNoSeat() {
        UUID tabId = openedTab(freeTable);
        round(cashier, UUID.randomUUID(), tabId, adobo, 2);

        Response refused = split(cashier, tabId, "\"mode\":\"SEATS\"");

        assertThat(refused.status())
                .as("those units belong to no chair, so a seat share would have no label anybody could claim")
                .isEqualTo(422);
        assertThat(refused.body()).contains("split it by item or evenly");
        assertThat(jdbc.queryForObject("select count(*) from tab_splits", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select status from tabs where id = ?", String.class, tabId))
                .as("a refused plan leaves the tab taking food")
                .isEqualTo("OPEN");

        assertThat(split(cashier, tabId, "\"mode\":\"EVEN\",\"shareCount\":2").status())
                .as("and the refusal names two modes that do work")
                .isEqualTo(201);
    }

    @Test
    void aDinersOwnSeatSplitIsUntouchedByTheStaffPath() {
        String token = openDinerTab();
        dinerRound(token, scene.firstScene(), adobo, 1);
        dinerRound(token, scene.secondScene(), sisig, 1);
        UUID tabId = jdbc.queryForObject("select id from tabs", UUID.class);

        Response prepared = split(cashier, tabId, "\"mode\":\"SEATS\"");

        assertThat(prepared.status()).as(prepared.body()).isEqualTo(201);
        assertThat((List<?>) prepared.json("$.shares[*].label")).isEqualTo(List.of("Chair 01", "Chair 02"));
    }

    @Test
    void aCashierRoundJoinsADinerOpenedTabRatherThanStartingASecondBill() {
        String token = openDinerTab();
        dinerRound(token, scene.firstScene(), adobo, 1);
        UUID tabId = jdbc.queryForObject("select id from tabs", UUID.class);

        Response joined = open(cashier, UUID.randomUUID(), scene.tableId());
        assertThat(joined.status()).as("the table already has a bill, so this joined it").isEqualTo(200);
        assertThat(UUID.fromString(joined.json("$.id"))).isEqualTo(tabId);

        Response placed = round(cashier, UUID.randomUUID(), tabId, sisig, 1);

        assertThat(placed.status()).isEqualTo(201);
        assertThat(jdbc.queryForObject("select count(*) from tabs", Integer.class)).isEqualTo(1);
        assertThat(((Number) placed.json("$.amountDueCentavos")).longValue()).isEqualTo(50_000);
        assertThat(jdbc.queryForList("select channel from orders order by tab_round_sequence", String.class))
                .as("the diner's round keeps its own channel and the cashier's names the counter")
                .containsExactly("DINE_IN_QR", "DINE_IN_STAFF");
        assertThat(jdbc.queryForList("select tab_round_sequence from orders order by tab_round_sequence",
                Integer.class)).containsExactly(1, 2);
    }

    // ------------------------------------------------------------- the claim, the cash and the receipt

    @Test
    void aClaimedShareIsAttestedAtTheCounterVerifiedAtOnceAndThenPayableInCash() {
        UUID tabId = openedTab(freeTable);
        round(cashier, UUID.randomUUID(), tabId, adobo, 4);
        openShift();

        Response prepared = split(cashier, tabId, "\"mode\":\"EVEN\",\"shareCount\":4,\"statutoryClaim\":"
                + "{\"shareIndex\":0,\"type\":\"SENIOR_CITIZEN\",\"customerName\":\"Lola Nena\","
                + "\"idType\":\"SENIOR_CITIZEN_ID\",\"idReference\":\"SC-000111\","
                + "\"consent\":{\"noticeVersion\":\"QUICKDISH_PRIVACY_NOTICE_1.0\",\"acknowledged\":true}}");

        assertThat(prepared.status()).as(prepared.body()).isEqualTo(201);
        assertThat((String) prepared.json("$.shares[0].statutoryClaim.status"))
                .as("the cashier is holding the identification, which is what verification means")
                .isEqualTo("VERIFIED");
        assertThat(((Number) prepared.json("$.shares[0].statutoryDiscountCentavos")).longValue()).isPositive();
        assertThat(prepared.body()).as("no staff payload carries the claim holder's name")
                .doesNotContain("Lola Nena");

        Map<String, Object> consent = jdbc.queryForMap("select * from claim_consents");
        assertThat(consent.get("channel"))
                .as("the channel is derived from the caller and can never be claimed by the body")
                .isEqualTo("COUNTER_STAFF");
        assertThat(consent.get("recorded_by")).isEqualTo(cashierId);
        assertThat(consent.get("acknowledged")).isEqualTo(true);
        assertThat(jdbc.queryForObject("select count(*) from audit_events "
                + "where event = 'DISCOUNT_CLAIM_VERIFIED'", Integer.class)).isEqualTo(1);

        UUID shareId = UUID.fromString(prepared.json("$.shares[0].id"));
        long due = ((Number) prepared.json("$.shares[0].amountDueCentavos")).longValue();

        Response tender = http.post("/api/staff/v1/tabs/" + tabId + "/shares/" + shareId + "/cash-payment",
                cashier, "{\"clientRequestId\":\"%s\",\"tenderedCentavos\":%d,\"expectedAmountDueCentavos\":%d}"
                        .formatted(UUID.randomUUID(), due + 10_000, due));

        assertThat(tender.status()).as(tender.body()).isEqualTo(201);
        assertThat(((Number) tender.json("$.changeCentavos")).longValue()).isEqualTo(10_000);
        assertThat((String) tender.json("$.subjectStatus")).isEqualTo("PAID");
        assertThat((Boolean) tender.json("$.receiptAvailable")).isTrue();

        Response receipt = http.get("/api/staff/v1/tabs/" + tabId + "/shares/" + shareId + "/receipt", cashier);

        assertThat(receipt.status()).as(receipt.body()).isEqualTo(200);
        assertThat((String) receipt.json("$.receipt.receiptNumber")).isNotBlank();
        assertThat(receipt.body())
                .as("the one sentence this document must never lose")
                .contains("not a BIR-accredited receipt or invoice");

        // The other three shares are still payable online, which is the point of leaving them alone.
        assertThat(jdbc.queryForObject("select count(*) from tab_shares where status = 'PLANNED'",
                Integer.class)).isEqualTo(3);
    }

    @Test
    void aShareNobodyPaidIsLeftPayableAndTheTabStaysSettling() {
        UUID tabId = openedTab(freeTable);
        round(cashier, UUID.randomUUID(), tabId, adobo, 2);
        split(cashier, tabId, "\"mode\":\"EVEN\",\"shareCount\":2");

        Response read = http.get("/api/staff/v1/tabs/" + tabId, cashier);

        assertThat((String) read.json("$.status")).isEqualTo("SETTLING");
        assertThat((List<?>) read.json("$.shares[*].status")).isEqualTo(List.of("PLANNED", "PLANNED"));
        assertThat(((Number) read.json("$.paidCentavos")).longValue()).isZero();
    }

    // -------------------------------------------------------------------------------- who may do any of it

    @Test
    void theKitchenAndAnotherRestaurantReachNoneOfTheThreeActs() {
        UUID tabId = openedTab(freeTable);
        round(cashier, UUID.randomUUID(), tabId, adobo, 1);
        String kitchen = StaffTestTokens.issueFor(jwtService, jdbc, scene.restaurantId(), List.of("KITCHEN"));
        TabItFixtures.Scene other = TabItFixtures.restaurant(jdbc, scenes, "TABLE_TAB");
        String otherCashier = StaffTestTokens.issueFor(jwtService, jdbc, other.restaurantId(),
                List.of("CASHIER"));

        assertThat(open(kitchen, UUID.randomUUID(), freeTable).status()).isEqualTo(403);
        assertThat(round(kitchen, UUID.randomUUID(), tabId, adobo, 1).status()).isEqualTo(403);
        assertThat(split(kitchen, tabId, "\"mode\":\"FULL\"").status()).isEqualTo(403);

        assertThat(round(otherCashier, UUID.randomUUID(), tabId, adobo, 1).status())
                .as("another restaurant's tab id gets the same 404 an unknown one gets")
                .isEqualTo(404);
        assertThat(split(otherCashier, tabId, "\"mode\":\"FULL\"").status()).isEqualTo(404);

        assertThat(open(null, UUID.randomUUID(), freeTable).status()).isEqualTo(401);
        assertThat(round(null, UUID.randomUUID(), tabId, adobo, 1).status()).isEqualTo(401);
        assertThat(split(null, tabId, "\"mode\":\"FULL\"").status()).isEqualTo(401);

        assertThat(jdbc.queryForObject("select count(*) from orders", Integer.class))
                .as("and nothing any of those requests sent changed the bill")
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from tab_splits", Integer.class)).isZero();
    }

    // ------------------------------------------------------------------------------------------ helpers

    private Response open(String token, UUID key, UUID tableId) {
        return http.post("/api/staff/v1/tabs", token,
                "{\"clientRequestId\":\"%s\",\"tableId\":\"%s\"}".formatted(key, tableId));
    }

    private UUID openedTab(UUID tableId) {
        Response opened = open(cashier, UUID.randomUUID(), tableId);
        assertThat(opened.status()).as(opened.body()).isEqualTo(201);
        return UUID.fromString(opened.json("$.id"));
    }

    private Response round(String token, UUID key, UUID tabId, UUID productId, int quantity) {
        return http.post(roundsPath(tabId), token, TabItFixtures.roundBody(key, productId, quantity));
    }

    private Response split(String token, UUID tabId, String body) {
        return http.post("/api/staff/v1/tabs/" + tabId + "/splits", token,
                "{\"clientRequestId\":\"%s\",%s}".formatted(UUID.randomUUID(), body));
    }

    private static String roundsPath(UUID tabId) {
        return "/api/staff/v1/tabs/" + tabId + "/rounds";
    }

    /** A round of several dishes, which is what a by-item plan and a two-station ticket both need. */
    private static String roundBody(UUID key, Map<UUID, Integer> quantities) {
        String items = quantities.entrySet().stream()
                .map(entry -> "{\"productId\":\"%s\",\"quantity\":%d}".formatted(entry.getKey(),
                        entry.getValue()))
                .reduce((left, right) -> left + "," + right)
                .orElseThrow();
        return "{\"clientRequestId\":\"%s\",\"items\":[%s]}".formatted(key, items);
    }

    private UUID station(String name, String destination) {
        Response created = http.post("/api/staff/v1/kitchen/stations", admin,
                "{\"name\":\"%s\",\"displayPosition\":0,\"destination\":\"%s\"}".formatted(name, destination));
        assertThat(created.status()).as(created.body()).isEqualTo(201);
        return UUID.fromString(created.json("$.id"));
    }

    /** The station name of every live ticket of one order, which is one per destination its lines belong to. */
    private List<String> tickets(UUID orderId) {
        return jdbc.queryForList("select station_name from order_destination_tickets "
                + "where order_id = ? and status <> 'CANCELLED'", String.class, orderId);
    }

    private Map<String, UUID> lineIdsByName(UUID tabId) {
        Map<String, UUID> byName = new LinkedHashMap<>();
        jdbc.queryForList("select oi.product_name, oi.id from order_items oi "
                        + "join orders o on o.id = oi.order_id where o.tab_id = ?", tabId)
                .forEach(row -> byName.put((String) row.get("product_name"), (UUID) row.get("id")));
        return byName;
    }

    private void openShift() {
        Response opened = http.post("/api/staff/v1/shifts", cashier,
                "{\"clientRequestId\":\"%s\",\"openingFloatCentavos\":%d}"
                        .formatted(UUID.randomUUID(), FLOAT_CENTAVOS));
        assertThat(opened.status()).as(opened.body()).isEqualTo(201);
    }

    private void close(UUID tabId) {
        assertThat(http.post("/api/staff/v1/tabs/" + tabId + "/close", admin,
                "{\"clientRequestId\":\"%s\",\"reason\":\"STAFF_CLOSED\"}".formatted(UUID.randomUUID()))
                .status()).isEqualTo(200);
    }

    /** Opens the first chair's tab the way a diner does, so the two paths can be shown to share one bill. */
    private String openDinerTab() {
        Response opened = http.send("POST", "/api/public/v1/tables/" + scene.firstScene() + "/tab", null, null,
                Map.of());
        assertThat(opened.status()).as(opened.body()).isEqualTo(200);
        return opened.json("$.tabToken");
    }

    private void dinerRound(String tabToken, String sceneToken, UUID productId, int quantity) {
        Response placed = http.send("POST", "/api/public/v1/tables/" + sceneToken + "/rounds", null,
                TabItFixtures.roundBody(UUID.randomUUID(), productId, quantity),
                Map.of("X-Tab-Token", tabToken));
        assertThat(placed.status()).as(placed.body()).isEqualTo(201);
    }

    /** The one member of this restaurant holding that role, which every trail row and audit row must name. */
    private UUID staffIdOf(String role) {
        return jdbc.queryForObject("select id from staff_users where restaurant_id = ? and roles = ?::text[]",
                UUID.class, scene.restaurantId(), "{" + role + "}");
    }
}
