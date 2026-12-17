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
 * Rounds on a running tab, against a real Postgres: the first round opens the bill and reaches the kitchen board
 * at once, a second joins it, the running total follows the rounds, and the bill refuses more food while it is
 * being settled.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles({"test", "local-e2e"})
@Testcontainers
class TabRoundIT {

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
    @LocalServerPort
    private int port;

    private StaffHttp http;
    private TabItFixtures.Scene scene;
    private UUID adobo;
    private UUID sisig;
    private String admin;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        rateLimit.reset();
        http = new StaffHttp(port);
        scene = TabItFixtures.restaurant(jdbc, scenes, "TABLE_TAB");
        UUID mains = TabItFixtures.category(jdbc, scene.restaurantId(), "Mains");
        adobo = TabItFixtures.dish(jdbc, scene.restaurantId(), mains, "Adobo", 20_000);
        sisig = TabItFixtures.dish(jdbc, scene.restaurantId(), mains, "Sisig", 30_000);
        admin = StaffTestTokens.issueFor(jwtService, jdbc, scene.restaurantId(), List.of("ADMIN"));
    }

    @Test
    void theFirstRoundOpensTheTabAndReachesTheKitchenBoardAtOnce() {
        Response placed = round(scene.firstScene(), null, UUID.randomUUID(), adobo, 2);

        assertThat(placed.status()).isEqualTo(201);
        assertThat(placed.header("Cache-Control")).contains("no-store");
        assertThat(((Number) placed.json("$.roundSequence")).intValue()).isEqualTo(1);
        assertThat((String) placed.json("$.status"))
                .as("a round is cooked before it is paid for, which is the whole feature")
                .isEqualTo("NEW");
        assertThat(((Number) placed.json("$.netCentavos")).longValue()).isEqualTo(40_000);
        // The contract's TabRound, which is what the diner's app validates the answer against: a round with no
        // lines fails that check, and the diner is told the tab is unavailable while the food is already cooking.
        assertThat((List<?>) placed.json("$.lines[*].name")).isEqualTo(List.of("Adobo"));
        assertThat(((Number) placed.json("$.lines[0].quantity")).intValue()).isEqualTo(2);
        assertThat((String) placed.json("$.lines[0].orderItemId")).isNotBlank();
        assertThat((String) placed.json("$.chairLabel")).isEqualTo("Chair 01");
        assertThat(placed.body())
                .as("a round never carries the capability that reads its tab")
                .doesNotContain("tabToken");

        Map<String, Object> order = jdbc.queryForMap("select * from orders");
        assertThat(order.get("status")).isEqualTo("NEW");
        assertThat(order.get("tab_id")).isNotNull();
        assertThat(order.get("tab_round_sequence")).isEqualTo(1);
        assertThat(order.get("service_charge_rate_bp"))
                .as("the charge is computed once on the whole tab, so a round carries no rate of its own")
                .isEqualTo(0);
        assertThat(jdbc.queryForObject("select count(*) from payments", Integer.class))
                .as("a round carries no payment: the money hangs off the bill's shares")
                .isZero();

        Response board = http.get("/api/staff/v1/kitchen/orders", admin);
        assertThat(board.status()).isEqualTo(200);
        assertThat((List<?>) board.json("$.orders[*].orderNumber")).hasSize(1);
    }

    @Test
    void aSecondRoundJoinsTheSameTabAndTheRunningTotalFollows() {
        Response opened = openTab(scene.firstScene());
        String token = opened.json("$.tabToken");
        UUID tabPublicId = UUID.fromString(opened.json("$.tab.publicId"));
        round(scene.firstScene(), token, UUID.randomUUID(), adobo, 1);

        Response second = round(scene.secondScene(), token, UUID.randomUUID(), sisig, 1);

        assertThat(second.status()).isEqualTo(201);
        assertThat(((Number) second.json("$.roundSequence")).intValue()).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from tabs", Integer.class))
                .as("a table has at most one tab that is not closed")
                .isEqualTo(1);

        Response tab = http.send("GET", "/api/public/v1/tabs/" + tabPublicId, null, null,
                Map.of("X-Tab-Token", token));
        assertThat(tab.status()).isEqualTo(200);
        assertThat((List<?>) tab.json("$.rounds[*].roundSequence")).hasSize(2);
        assertThat(((Number) tab.json("$.grossCentavos")).longValue()).isEqualTo(50_000);
        assertThat(((Number) tab.json("$.amountDueCentavos")).longValue()).isEqualTo(50_000);
        assertThat(((Number) tab.json("$.paidCentavos")).longValue()).isZero();
        assertThat((String) tab.json("$.status")).isEqualTo("OPEN");
        assertThat(tab.body()).as("a tab never carries the capability that reads it").doesNotContain("tabToken");
        assertThat((String) tab.json("$.rounds[1].chairLabel")).isEqualTo("Chair 02");
    }

    @Test
    void theTabNumberComesFromItsOwnCounterAndOrderNumbersAreUnaffected() {
        round(scene.firstScene(), null, UUID.randomUUID(), adobo, 1);

        assertThat(jdbc.queryForObject("select tab_number from tabs", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select last_number from restaurant_daily_tab_counters", Long.class))
                .isEqualTo(1L);
        assertThat(jdbc.queryForObject("select last_number from restaurant_daily_order_counters", Long.class))
                .as("a tab never consumes an order number, so the printed tickets do not skip")
                .isEqualTo(1L);
    }

    @Test
    void aRepeatOfTheSameRoundCreatesNothing() {
        UUID key = UUID.randomUUID();
        String token = openTab(scene.firstScene()).json("$.tabToken");
        Response first = round(scene.firstScene(), token, key, adobo, 1);

        Response again = round(scene.firstScene(), token, key, adobo, 1);

        assertThat(again.status()).isEqualTo(200);
        assertThat((String) again.json("$.publicId")).isEqualTo(first.json("$.publicId"));
        assertThat(jdbc.queryForObject("select count(*) from orders", Integer.class)).isEqualTo(1);
    }

    /**
     * The retry that the diner's app makes when it never saw the first answer. The round is already placed, so the
     * repeat must hand back that same round rather than cook the food twice, and the tab must still owe for one
     * round only. This is the case the production duplicate came down to.
     */
    @Test
    void aRetryOfALostRoundAnswersTheRoundItAlreadyPlacedAndTheTabOwesForOne() {
        UUID key = UUID.randomUUID();
        Response opened = openTab(scene.firstScene());
        String token = opened.json("$.tabToken");
        UUID tabPublicId = UUID.fromString(opened.json("$.tab.publicId"));
        Response placed = round(scene.firstScene(), token, key, adobo, 2);
        assertThat(placed.status()).isEqualTo(201);

        Response retried = round(scene.firstScene(), token, key, adobo, 2);

        assertThat(retried.status()).as("a repeat creates nothing, so it is not a 201").isEqualTo(200);
        assertThat((String) retried.json("$.publicId")).isEqualTo(placed.json("$.publicId"));
        assertThat(((Number) retried.json("$.roundSequence")).intValue()).isEqualTo(1);
        assertThat((List<?>) retried.json("$.lines[*].name")).isEqualTo(List.of("Adobo"));
        assertThat(jdbc.queryForObject("select count(*) from orders", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from tabs", Integer.class)).isEqualTo(1);

        Response tab = http.send("GET", "/api/public/v1/tabs/" + tabPublicId, null, null,
                Map.of("X-Tab-Token", token));
        assertThat((List<?>) tab.json("$.rounds[*].roundSequence")).hasSize(1);
        assertThat(((Number) tab.json("$.amountDueCentavos")).longValue()).isEqualTo(40_000);
    }

    /**
     * The same key with different food is a reused key, not a retry: answering the earlier round would show the
     * diner food they did not order, and placing this one would spend a key that already names an order.
     */
    @Test
    void theSameKeyWithDifferentFoodIsRefusedAndPlacesNothing() {
        UUID key = UUID.randomUUID();
        String token = openTab(scene.firstScene()).json("$.tabToken");
        assertThat(round(scene.firstScene(), token, key, adobo, 1).status()).isEqualTo(201);

        Response refused = round(scene.firstScene(), token, key, sisig, 1);

        assertThat(refused.status()).isEqualTo(409);
        assertThat(jdbc.queryForObject("select count(*) from orders", Integer.class)).isEqualTo(1);
    }

    @Test
    void aStatutoryClaimOnARoundIsRefusedBecauseAClaimBelongsToAShare() {
        String body = "{\"clientRequestId\":\"%s\",\"items\":[{\"productId\":\"%s\",\"quantity\":1}],"
                + "\"statutoryClaim\":{\"type\":\"SENIOR_CITIZEN\",\"customerName\":\"Lola Nena\","
                + "\"idType\":\"SENIOR_CITIZEN_ID\",\"idReference\":\"SC-000111\"}}";
        Response placed = http.send("POST", roundPath(scene.firstScene()), null,
                body.formatted(UUID.randomUUID(), adobo), Map.of());

        assertThat(placed.status()).isEqualTo(400);
        assertThat(jdbc.queryForObject("select count(*) from orders", Integer.class)).isZero();
    }

    @Test
    void aRoundIsRefusedWhileTheBillIsBeingSettledAndTheTabIsLeftAsItWas() {
        Response opened = openTab(scene.firstScene());
        String token = opened.json("$.tabToken");
        UUID tabPublicId = UUID.fromString(opened.json("$.tab.publicId"));
        round(scene.firstScene(), token, UUID.randomUUID(), adobo, 1);
        Response split = http.send("POST", "/api/public/v1/tabs/" + tabPublicId + "/splits", null,
                "{\"clientRequestId\":\"%s\",\"mode\":\"FULL\"}".formatted(UUID.randomUUID()),
                Map.of("X-Tab-Token", token));
        assertThat(split.status()).isEqualTo(201);

        Response refused = round(scene.firstScene(), token, UUID.randomUUID(), sisig, 1);

        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.body()).contains("urn:quickdish:problem:tab-settling");
        assertThat(jdbc.queryForObject("select count(*) from orders", Integer.class))
                .as("a refused round leaves no half-placed food behind")
                .isEqualTo(1);
    }

    /**
     * A round a member of staff cancels stops being owed for. The tab stays open and takes more rounds, and its
     * stored running total — the figure the diners read and the split is built from — comes down by exactly that
     * round. Leaving it behind kept charging for food nobody will be served and, because the view derives the
     * service charge from the difference between the total and the live lines, invented a service charge too.
     */
    @Test
    void aCancelledRoundStopsCountingTowardsTheTabsRunningTotal() {
        Response opened = openTab(scene.firstScene());
        String token = opened.json("$.tabToken");
        UUID tabPublicId = UUID.fromString(opened.json("$.tab.publicId"));
        round(scene.firstScene(), token, UUID.randomUUID(), adobo, 1);
        round(scene.secondScene(), token, UUID.randomUUID(), sisig, 1);
        assertThat(jdbc.queryForObject("select amount_due_centavos from tabs", Long.class)).isEqualTo(50_000L);
        UUID firstRound = jdbc.queryForObject("select id from orders where tab_round_sequence = 1", UUID.class);
        long version = jdbc.queryForObject("select version from orders where id = ?", Long.class, firstRound);

        Response cancelled = http.post("/api/staff/v1/orders/" + firstRound + "/cancel", admin,
                "{\"clientRequestId\":\"%s\",\"expectedVersion\":%d,\"reasonCode\":\"CUSTOMER_CANCELLED\"}"
                        .formatted(UUID.randomUUID(), version));

        assertThat(cancelled.status()).as(cancelled.body()).isEqualTo(200);
        assertThat(jdbc.queryForObject("select status from orders where id = ?", String.class, firstRound))
                .isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("select amount_due_centavos from tabs", Long.class))
                .as("the bill is smaller by exactly the cancelled round")
                .isEqualTo(30_000L);

        Response tab = http.send("GET", "/api/public/v1/tabs/" + tabPublicId, null, null,
                Map.of("X-Tab-Token", token));
        assertThat((String) tab.json("$.status")).as("the table is still eating").isEqualTo("OPEN");
        assertThat(((Number) tab.json("$.grossCentavos")).longValue()).isEqualTo(30_000);
        assertThat(((Number) tab.json("$.amountDueCentavos")).longValue()).isEqualTo(30_000);
        assertThat(((Number) tab.json("$.serviceChargeCentavos")).longValue())
                .as("a stale running total shows up as a service charge the table never agreed to")
                .isZero();
        assertThat(((Number) tab.json("$.rounds[0].netCentavos")).longValue())
                .as("a cancelled round stays on the bill and contributes nothing")
                .isZero();
    }

    @Test
    void aSoldOutDishRefusesTheRoundAndConsumesNothing() {
        jdbc.update("update products set stock_quantity = 1 where id = ?", adobo);

        Response refused = round(scene.firstScene(), null, UUID.randomUUID(), adobo, 2);

        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.body()).contains("product-sold-out");
        assertThat(jdbc.queryForObject("select count(*) from tabs", Integer.class))
                .as("the tab and the round commit together or not at all")
                .isZero();
        assertThat(jdbc.queryForObject("select stock_quantity from products where id = ?", Integer.class, adobo))
                .isEqualTo(1);
    }

    @Test
    void aRestaurantThatRunsPayPerOrderHasNoTabRoutesAtAll() {
        jdbc.update("update restaurants set ordering_mode = 'PAY_PER_ORDER' where id = ?", scene.restaurantId());

        Response refused = round(scene.firstScene(), null, UUID.randomUUID(), adobo, 1);
        Response opened = http.send("POST", "/api/public/v1/tables/" + scene.firstScene() + "/tab", null, null,
                Map.of());

        assertThat(refused.status()).as("the route does not exist for this restaurant").isEqualTo(404);
        assertThat(opened.status()).isEqualTo(404);
    }

    @Test
    void aChairCheckoutIsRefusedWhileTheRestaurantRunsTableTabs() {
        Response refused = http.send("POST", "/api/public/v1/tables/" + scene.firstScene() + "/checkout", null,
                TabItFixtures.roundBody(UUID.randomUUID(), adobo, 1), Map.of());

        assertThat(refused.status())
                .as("a chair checkout and a tab are two kinds of money on one table, so this route is not there")
                .isEqualTo(404);
        assertThat(jdbc.queryForObject("select count(*) from orders", Integer.class))
                .as("nothing was priced, reserved or stored")
                .isZero();
        assertThat(jdbc.queryForObject("select count(*) from payments", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from tabs", Integer.class)).isZero();
    }

    @Test
    void aRoundCarryingAnotherTablesTabTokenIsRefused() {
        String token = openTab(scene.firstScene()).json("$.tabToken");
        round(scene.firstScene(), token, UUID.randomUUID(), adobo, 1);
        UUID otherTable = TabItFixtures.table(jdbc, scene.restaurantId(), "Table 9", scenes);
        ph.quickdish.api.diningtable.SceneToken otherToken = scenes.issue();
        TabItFixtures.chair(jdbc, scene.restaurantId(), otherTable, "Chair 01", 0, otherToken);

        Response refused = round(otherToken.value(), token, UUID.randomUUID(), adobo, 1);

        assertThat(refused.status())
                .as("a diner must not add food to a bill they are not sitting at")
                .isEqualTo(404);
    }

    private Response round(String scene, String tabToken, UUID key, UUID productId, int quantity) {
        Map<String, String> headers = tabToken == null ? Map.of() : Map.of("X-Tab-Token", tabToken);
        return http.send("POST", roundPath(scene), null, TabItFixtures.roundBody(key, productId, quantity),
                headers);
    }

    /** Opens or joins this chair's tab, which is the one route that returns the token the rounds then carry. */
    private Response openTab(String scene) {
        Response opened = http.send("POST", "/api/public/v1/tables/" + scene + "/tab", null, null, Map.of());
        assertThat(opened.status()).as(opened.body()).isEqualTo(200);
        return opened;
    }

    private static String roundPath(String scene) {
        return "/api/public/v1/tables/" + scene + "/rounds";
    }
}
