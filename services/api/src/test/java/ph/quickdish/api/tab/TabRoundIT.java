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
        assertThat((String) placed.json("$.tabToken")).hasSize(32);
        assertThat(((Number) placed.json("$.netCentavos")).longValue()).isEqualTo(40_000);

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
        Response first = round(scene.firstScene(), null, UUID.randomUUID(), adobo, 1);
        String token = first.json("$.tabToken");
        UUID tabPublicId = UUID.fromString(first.json("$.tabPublicId"));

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
        Response first = round(scene.firstScene(), null, key, adobo, 1);
        String token = first.json("$.tabToken");

        Response again = round(scene.firstScene(), token, key, adobo, 1);

        assertThat(again.status()).isEqualTo(200);
        assertThat((String) again.json("$.publicId")).isEqualTo(first.json("$.publicId"));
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
        Response first = round(scene.firstScene(), null, UUID.randomUUID(), adobo, 1);
        String token = first.json("$.tabToken");
        UUID tabPublicId = UUID.fromString(first.json("$.tabPublicId"));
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
        Response first = round(scene.firstScene(), null, UUID.randomUUID(), adobo, 1);
        String token = first.json("$.tabToken");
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

    private static String roundPath(String scene) {
        return "/api/public/v1/tables/" + scene + "/rounds";
    }
}
