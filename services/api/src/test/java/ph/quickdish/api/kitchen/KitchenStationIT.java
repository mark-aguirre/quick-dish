package ph.quickdish.api.kitchen;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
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
import ph.quickdish.api.kitchen.KitchenFixtures.Seeded;
import ph.quickdish.api.kitchen.StaffHttp.Response;
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * Stations, the ticket read and the station a board line carries, over real HTTP and a real database: who may
 * change a station and who may only read one, the rules that refuse a name, what removing a station does to the
 * categories that named it, and the fact that a restaurant which never adds one sees no change at all.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class KitchenStationIT {

    private static final String STATIONS = "/api/staff/v1/kitchen/stations";
    private static final Instant BASE = Instant.parse("2026-03-23T02:00:00Z");

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private JwtService jwtService;
    @LocalServerPort
    private int port;

    private StaffHttp http;
    private UUID casaId;
    private UUID azulId;
    private UUID casaTable;
    private String casaAdmin;
    private String casaKitchen;
    private String azulAdmin;
    private int sequence;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        http = new StaffHttp(port);
        casaId = KitchenFixtures.restaurant(jdbc, "casa-verde");
        azulId = KitchenFixtures.restaurant(jdbc, "casa-azul");
        casaTable = KitchenFixtures.table(jdbc, casaId, "Table 7");
        casaAdmin = token(casaId, "ADMIN");
        casaKitchen = token(casaId, "KITCHEN");
        azulAdmin = token(azulId, "ADMIN");
        sequence = 0;
    }

    // ------------------------------------------------------------------------------- the station collection

    @Test
    void anAdministratorAddsRenamesRepositionsAndRemovesAStationAndTheKitchenReadsTheList() {
        Response created = http.post(STATIONS, casaAdmin, body("Bar", 10));
        assertThat(created.status()).isEqualTo(201);
        String id = created.json("$.id");
        assertThat((String) created.json("$.name")).isEqualTo("Bar");
        assertThat(((Number) created.json("$.displayPosition")).intValue()).isEqualTo(10);
        assertThat(created.header("Location")).endsWith(STATIONS + "/" + id);
        assertThat(created.header("Cache-Control")).contains("no-store");

        http.post(STATIONS, casaAdmin, body("Grill", 0));
        assertThat(http.get(STATIONS, casaKitchen).<List<String>>json("$.stations[*].name"))
                .as("the kitchen reads the list, in display order").containsExactly("Grill", "Bar");

        Response renamed = http.send("PUT", STATIONS + "/" + id, casaAdmin, body("  Bar and drinks  ", 1));
        assertThat(renamed.status()).isEqualTo(200);
        assertThat((String) renamed.json("$.name")).as("the name is trimmed").isEqualTo("Bar and drinks");
        assertThat(http.get(STATIONS, casaKitchen).<List<String>>json("$.stations[*].name"))
                .as("the new position reorders the list").containsExactly("Grill", "Bar and drinks");

        assertThat(http.send("DELETE", STATIONS + "/" + id, casaAdmin, null).status()).isEqualTo(204);
        assertThat(http.get(STATIONS, casaKitchen).<List<String>>json("$.stations[*].name"))
                .containsExactly("Grill");
    }

    @Test
    void aRestaurantThatHasNeverAddedAStationReadsAnEmptyList() {
        Response response = http.get(STATIONS, casaKitchen);

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.<List<String>>json("$.stations")).isEmpty();
    }

    @Test
    void theKitchenMayReadTheListAndChangeNothing() {
        String id = http.post(STATIONS, casaAdmin, body("Bar", 0)).json("$.id");

        assertThat(http.get(STATIONS, casaKitchen).status()).isEqualTo(200);
        assertThat(http.post(STATIONS, casaKitchen, body("Grill", 0)).status()).isEqualTo(403);
        assertThat(http.send("PUT", STATIONS + "/" + id, casaKitchen, body("Grill", 0)).status()).isEqualTo(403);
        assertThat(http.send("DELETE", STATIONS + "/" + id, casaKitchen, null).status()).isEqualTo(403);
        assertThat(http.get(STATIONS, casaKitchen).<List<String>>json("$.stations[*].name"))
                .as("nothing a refused write asked for happened").containsExactly("Bar");
    }

    @Test
    void anotherRestaurantsStationIsTheSameNotFoundAsAnUnknownOne() {
        String id = http.post(STATIONS, casaAdmin, body("Bar", 0)).json("$.id");

        Response foreign = http.send("PUT", STATIONS + "/" + id, azulAdmin, body("Bar", 0));
        Response unknown = http.send("PUT", STATIONS + "/" + UUID.randomUUID(), azulAdmin, body("Bar", 0));

        assertThat(foreign.status()).isEqualTo(404);
        assertThat(unknown.status()).isEqualTo(404);
        // Everything a caller is told is identical; only the echoed path and request id differ.
        assertThat((String) foreign.json("$.type")).isEqualTo("urn:quickdish:problem:station-not-found")
                .isEqualTo(unknown.json("$.type"));
        assertThat((String) foreign.json("$.detail")).isEqualTo(unknown.json("$.detail"));
        assertThat(http.send("DELETE", STATIONS + "/" + id, azulAdmin, null).status()).isEqualTo(404);
        assertThat(http.get(STATIONS, casaKitchen).<List<String>>json("$.stations[*].name"))
                .as("the owner's station is untouched").containsExactly("Bar");
    }

    @Test
    void aDuplicateNameIsRefusedWhateverItsCaseOrSpacingAndAFieldOutsideItsLimitsIsABadRequest() {
        http.post(STATIONS, casaAdmin, body("Bar", 0));

        Response duplicate = http.post(STATIONS, casaAdmin, body("  bar ", 1));
        assertThat(duplicate.status()).isEqualTo(409);
        assertThat((String) duplicate.json("$.type")).isEqualTo("urn:quickdish:problem:station-name-taken");

        assertThat(http.post(STATIONS, casaAdmin, body("   ", 0)).status()).isEqualTo(400);
        assertThat(http.post(STATIONS, casaAdmin, body("Grill", 10_001)).status()).isEqualTo(400);
        assertThat(http.post(STATIONS, casaAdmin, "{\"name\":\"Grill\"}").status()).isEqualTo(400);
        assertThat(http.get(STATIONS, casaKitchen).<List<String>>json("$.stations[*].name")).containsExactly("Bar");
    }

    @Test
    void aThirteenthStationIsRefusedAndRemovingOneMakesRoomAgain() {
        for (int i = 0; i < 12; i++) {
            assertThat(http.post(STATIONS, casaAdmin, body("Station " + i, i)).status()).isEqualTo(201);
        }

        Response refused = http.post(STATIONS, casaAdmin, body("Station 12", 12));
        assertThat(refused.status()).isEqualTo(409);
        assertThat((String) refused.json("$.type")).isEqualTo("urn:quickdish:problem:station-limit-reached");

        String first = http.get(STATIONS, casaAdmin).<List<String>>json("$.stations[*].id").get(0);
        assertThat(http.send("DELETE", STATIONS + "/" + first, casaAdmin, null).status()).isEqualTo(204);
        assertThat(http.post(STATIONS, casaAdmin, body("Station 12", 12)).status()).isEqualTo(201);
    }

    @Test
    void removingAStationReturnsItsCategoriesToTheDefaultTicketInTheSameChange() {
        Seeded order = casaOrder("NEW");
        String id = http.post(STATIONS, casaAdmin, body("Bar", 0)).json("$.id");
        assignEveryCategory(id);

        assertThat(http.send("DELETE", STATIONS + "/" + id, casaAdmin, null).status()).isEqualTo(204);

        assertThat(jdbc.queryForObject("select count(*) from categories where restaurant_id = ? "
                + "and station_id is not null", Integer.class, casaId))
                .as("no category is left naming a station that is gone").isZero();
        Response board = http.get("/api/staff/v1/kitchen/orders", casaKitchen);
        assertThat(board.<List<String>>json("$.orders[*].id")).containsExactly(order.orderId().toString());
        assertThat((Object) board.json("$.orders[0].items[0].stationId"))
                .as("its lines print on the default ticket again").isNull();
        assertThat((Object) board.json("$.orders[0].items[0].stationName")).isNull();
    }

    // ------------------------------------------------------------------- the station a board or ticket line has

    @Test
    void everyLineOfARestaurantWithNoStationsCarriesTheDefaultStation() {
        casaOrder("NEW");

        Response board = http.get("/api/staff/v1/kitchen/orders", casaKitchen);

        assertThat((Object) board.json("$.orders[0].items[0].stationId")).isNull();
        assertThat((Object) board.json("$.orders[0].items[0].stationName")).isNull();
        assertThat((Object) board.json("$.orders[0].items[1].stationId")).isNull();
    }

    @Test
    void aLineOfAnAssignedCategoryCarriesItsStationAndFollowsALaterReassignment() {
        Seeded order = casaOrder("NEW");
        String bar = http.post(STATIONS, casaAdmin, body("Bar", 0)).json("$.id");
        String grill = http.post(STATIONS, casaAdmin, body("Grill", 1)).json("$.id");
        assignEveryCategory(bar);

        Response board = http.get("/api/staff/v1/kitchen/orders", casaKitchen);
        assertThat((String) board.json("$.orders[0].items[0].stationId")).isEqualTo(bar);
        assertThat((String) board.json("$.orders[0].items[0].stationName")).isEqualTo("Bar");

        assignEveryCategory(grill);
        Response moved = http.get("/api/staff/v1/kitchen/orders", casaKitchen);
        assertThat((String) moved.json("$.orders[0].items[0].stationName"))
                .as("the station follows today's configuration, not what the order was priced under")
                .isEqualTo("Grill");
        assertThat((String) http.get(ticket(order), casaKitchen).json("$.items[0].stationName")).isEqualTo("Grill");
    }

    // -------------------------------------------------------------------------------------- the ticket read

    @Test
    void theKitchenReadsOnePaidOrderForATicketIncludingAfterItIsCompleted() {
        Seeded order = casaOrder("NEW");

        Response response = http.get(ticket(order), casaKitchen);

        assertThat(response.status()).isEqualTo(200);
        assertThat((String) response.json("$.id")).isEqualTo(order.orderId().toString());
        assertThat((String) response.json("$.tableNumber")).isEqualTo("Table 7");
        assertThat((String) response.json("$.chairNumber")).isEqualTo("Chair 01");
        assertThat((String) response.json("$.items[0].name")).isEqualTo("Sinigang");
        assertThat((String) response.json("$.items[0].note")).isEqualTo("no onions");
        assertThat((String) response.json("$.items[0].modifiers[0].name")).isEqualTo("Extra hot");
        assertThat(response.header("Cache-Control")).contains("no-store");
        assertThat(response.body()).doesNotContain(order.token()).doesNotContain(casaId.toString())
                .doesNotContainIgnoringCase("token").doesNotContainIgnoringCase("hash")
                .doesNotContainIgnoringCase("checkout");

        Seeded completed = casaOrder("COMPLETED");
        Response reprint = http.get(ticket(completed), casaKitchen);
        assertThat(reprint.status()).as("a ticket is reprinted after the order has left the board").isEqualTo(200);
        assertThat((String) reprint.json("$.status")).isEqualTo("COMPLETED");
    }

    @Test
    void anOrderTheRestaurantCannotPrintIsTheSameNotFoundWhicheverReasonApplies() {
        Seeded unpaid = casaOrder("AWAITING_PAYMENT");
        Seeded azulOrder = KitchenFixtures.order(jdbc, azulId, KitchenFixtures.table(jdbc, azulId, "Table 9"),
                "Table 9", 1, "NEW", 31_000, BASE);

        Response unknown = http.get(ticket(UUID.randomUUID()), casaKitchen);
        Response awaiting = http.get(ticket(unpaid), casaKitchen);
        Response foreign = http.get(ticket(azulOrder), casaKitchen);

        assertThat(List.of(unknown.status(), awaiting.status(), foreign.status())).containsOnly(404);
        // Everything a caller is told is identical; only the echoed path and request id differ.
        assertThat(List.of(awaiting.<String>json("$.type"), foreign.<String>json("$.type")))
                .containsOnly(unknown.<String>json("$.type"));
        assertThat(List.of(awaiting.<String>json("$.detail"), foreign.<String>json("$.detail")))
                .containsOnly(unknown.<String>json("$.detail"));
    }

    // ------------------------------------------------------------------------------------------- helpers

    private Seeded casaOrder(String status) {
        return KitchenFixtures.order(jdbc, casaId, casaTable, "Table 7", ++sequence, status, 31_000,
                BASE.plusSeconds(100L * sequence));
    }

    private void assignEveryCategory(String stationId) {
        jdbc.update("update categories set station_id = ? where restaurant_id = ?", UUID.fromString(stationId),
                casaId);
    }

    private static String ticket(Seeded order) {
        return ticket(order.orderId());
    }

    private static String ticket(UUID orderId) {
        return "/api/staff/v1/kitchen/orders/" + orderId;
    }

    private static String body(String name, int displayPosition) {
        return "{\"name\":\"%s\",\"displayPosition\":%d}".formatted(name, displayPosition);
    }

    private String token(UUID restaurantId, String... roles) {
        return StaffTestTokens.issueFor(jwtService, jdbc, restaurantId, List.of(roles));
    }
}
