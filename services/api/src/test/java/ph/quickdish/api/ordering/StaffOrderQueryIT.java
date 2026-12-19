package ph.quickdish.api.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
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
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.kitchen.KitchenFixtures;
import ph.quickdish.api.kitchen.KitchenFixtures.Seeded;
import ph.quickdish.api.kitchen.StaffHttp;
import ph.quickdish.api.kitchen.StaffHttp.Response;
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * The staff order list and detail over real HTTP: tenant scope, paging, allowlisted filters, stable order, and what
 * the responses leave out.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class StaffOrderQueryIT {

    private static final String ORDERS = "/api/staff/v1/orders";
    // 2026-03-23 10:00 in Asia/Manila.
    private static final Instant DAY = Instant.parse("2026-03-23T02:00:00Z");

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
    private UUID azulTable;
    private String casaKitchen;
    private String casaAdmin;
    private String azulAdmin;
    private int sequence;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        http = new StaffHttp(port);
        casaId = KitchenFixtures.restaurant(jdbc, "casa-verde");
        azulId = KitchenFixtures.restaurant(jdbc, "casa-azul");
        casaTable = KitchenFixtures.table(jdbc, casaId, "Table 7");
        azulTable = KitchenFixtures.table(jdbc, azulId, "Table 9");
        casaKitchen = token(casaId, "KITCHEN");
        casaAdmin = token(casaId, "ADMIN");
        azulAdmin = token(azulId, "ADMIN");
        sequence = 0;
    }

    @Test
    void bothStaffRolesListOnlyTheirRestaurantsOrdersNewestFirstWithEveryStatus() {
        Seeded oldest = casa("COMPLETED", DAY);
        Seeded middle = casa("AWAITING_PAYMENT", DAY.plusSeconds(60));
        Seeded newest = casa("NEW", DAY.plusSeconds(120));
        KitchenFixtures.order(jdbc, azulId, azulTable, "Table 9", 1, "NEW", 5_000, DAY.plusSeconds(500));

        for (String token : List.of(casaKitchen, casaAdmin)) {
            Response response = http.get(ORDERS, token);

            assertThat(response.status()).isEqualTo(200);
            assertThat(response.header("Cache-Control")).contains("no-store");
            assertThat(response.<List<String>>json("$.items[*].orderNumber")).containsExactly(
                    newest.orderNumber(), middle.orderNumber(), oldest.orderNumber());
            assertThat(((Number) response.json("$.totalElements")).longValue()).isEqualTo(3L);
            assertThat(((Number) response.json("$.totalPages")).intValue()).isEqualTo(1);
            assertThat(((Number) response.json("$.page")).intValue()).isZero();
            assertThat(((Number) response.json("$.size")).intValue()).isEqualTo(50);
            assertThat((String) response.json("$.items[0].tableNumber")).isEqualTo("Table 7");
            assertThat((String) response.json("$.items[0].chairNumber")).isEqualTo("Chair 01");
            assertThat((String) response.json("$.items[0].currency")).isEqualTo("PHP");
            assertThat((String) response.json("$.items[0].status")).isEqualTo("NEW");
        }
    }

    @Test
    void pagingWalksEveryRowOnceInAStableOrderAndOtherRestaurantsAreNeverCounted() {
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            expected.addFirst(casa("NEW", DAY.plusSeconds(i)).orderNumber());
        }
        // Two orders created in the same instant fall back to the id (compared as the database does, byte by byte),`n        // so the order is still total.
        Seeded tieA = casa("NEW", DAY.plusSeconds(100));
        Seeded tieB = casa("NEW", DAY.plusSeconds(100));
        expected.addFirst(tieA.orderId().toString().compareTo(tieB.orderId().toString()) > 0 ? tieA.orderNumber() : tieB.orderNumber());
        expected.add(1, tieA.orderId().toString().compareTo(tieB.orderId().toString()) > 0 ? tieB.orderNumber() : tieA.orderNumber());
        for (int i = 0; i < 20; i++) {
            KitchenFixtures.order(jdbc, azulId, azulTable, "Table 9", 100 + i, "NEW", 5_000, DAY.plusSeconds(i));
        }

        List<String> seen = new ArrayList<>();
        for (int page = 0; page < 3; page++) {
            Response response = http.get(ORDERS + "?size=4&page=" + page, casaAdmin);
            assertThat(response.status()).isEqualTo(200);
            assertThat(((Number) response.json("$.totalElements")).longValue()).isEqualTo(9L);
            assertThat(((Number) response.json("$.totalPages")).intValue()).isEqualTo(3);
            seen.addAll(response.json("$.items[*].orderNumber"));
        }
        assertThat(seen).containsExactlyElementsOf(expected).doesNotHaveDuplicates();
        assertThat(http.get(ORDERS + "?size=4&page=9", casaAdmin).<List<?>>json("$.items")).isEmpty();
    }

    @Test
    void statusAndDateFiltersNarrowTheListWithinTheRestaurant() {
        Seeded monday = casa("NEW", Instant.parse("2026-03-23T02:00:00Z"));
        Seeded tuesdayNew = casa("NEW", Instant.parse("2026-03-24T02:00:00Z"));
        Seeded tuesdayReady = casa("READY", Instant.parse("2026-03-24T04:00:00Z"));
        Seeded wednesday = casa("COMPLETED", Instant.parse("2026-03-25T02:00:00Z"));
        // 23:30 UTC on the 25th is already the 26th in Manila: the restaurant's date, not UTC's, decides.
        Seeded lateNight = casa("NEW", Instant.parse("2026-03-25T23:30:00Z"));
        KitchenFixtures.order(jdbc, azulId, azulTable, "Table 9", 1, "NEW", 5_000, Instant.parse("2026-03-24T02:00:00Z"));

        assertThat(numbers(ORDERS + "?status=NEW")).containsExactly(lateNight.orderNumber(),
                tuesdayNew.orderNumber(), monday.orderNumber());
        assertThat(numbers(ORDERS + "?status=READY")).containsExactly(tuesdayReady.orderNumber());
        assertThat(numbers(ORDERS + "?from=2026-03-24&to=2026-03-25")).containsExactly(wednesday.orderNumber(),
                tuesdayReady.orderNumber(), tuesdayNew.orderNumber());
        assertThat(numbers(ORDERS + "?from=2026-03-26")).containsExactly(lateNight.orderNumber());
        assertThat(numbers(ORDERS + "?to=2026-03-23")).containsExactly(monday.orderNumber());
        assertThat(numbers(ORDERS + "?status=NEW&from=2026-03-24&to=2026-03-24")).containsExactly(
                tuesdayNew.orderNumber());
        assertThat(numbers(ORDERS + "?status=PAYMENT_FAILED")).isEmpty();
        Response counted = http.get(ORDERS + "?status=NEW", casaAdmin);
        assertThat(((Number) counted.json("$.totalElements")).longValue()).isEqualTo(3L);
    }

    @Test
    void searchMatchesOrderNumberTableStatusAndSoldItemSnapshotsWithinTheRestaurant() {
        Seeded awaiting = casa("AWAITING_PAYMENT", DAY);
        Seeded completed = casa("COMPLETED", DAY.plusSeconds(60));
        KitchenFixtures.order(jdbc, azulId, azulTable, "Table 9", 1, "COMPLETED", 5_000, DAY.plusSeconds(120));

        assertThat(numbers(ORDERS + "?query=" + awaiting.orderNumber().substring(8)))
                .containsExactly(awaiting.orderNumber());
        assertThat(numbers(ORDERS + "?query=table%207"))
                .containsExactly(completed.orderNumber(), awaiting.orderNumber());
        assertThat(numbers(ORDERS + "?query=completed")).containsExactly(completed.orderNumber());
        assertThat(numbers(ORDERS + "?query=SINIGANG"))
                .containsExactly(completed.orderNumber(), awaiting.orderNumber());
        assertThat(numbers(ORDERS + "?query=%25")).isEmpty();
        assertThat(numbers(ORDERS + "?query=%20%20")).containsExactly(completed.orderNumber(), awaiting.orderNumber());
    }

    @Test
    void unsupportedParametersAreRejectedOrHarmless() {
        casa("NEW", DAY);
        KitchenFixtures.order(jdbc, azulId, azulTable, "Table 9", 1, "NEW", 5_000, DAY);
        for (String query : List.of(
                "?status=SHIPPED", "?status=new", "?status=NEW'%20OR%20'1'='1", "?from=2026-13-01",
                "?from=yesterday", "?to=23-03-2026", "?from=2026-03-25&to=2026-03-24", "?page=-1", "?page=x",
                "?size=0", "?size=101", "?size=-5", "?size=1000000")) {
            Response response = http.get(ORDERS + query, casaAdmin);
            assertThat(response.status()).as(query).isEqualTo(400);
            assertThat(response.header("Content-Type")).as(query).contains("problem+json");
        }
        assertThat(http.get(ORDERS + "?size=100", casaAdmin).status()).isEqualTo(200);
        // Parameters that are not documented do nothing; in particular no parameter selects a restaurant.
        Response ignored = http.get(ORDERS + "?restaurantId=" + azulId + "&sort=orderNumber&tenant=azul", casaAdmin);
        assertThat(ignored.status()).isEqualTo(200);
        assertThat(((Number) ignored.json("$.totalElements")).longValue()).isEqualTo(1L);
    }

    @Test
    void theDetailShowsLinesModifiersAndTimelineAndNothingInternal() {
        Seeded order = casa("READY", DAY);

        Response response = http.get(ORDERS + "/" + order.orderId(), casaKitchen);

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.header("Cache-Control")).contains("no-store");
        assertThat((String) response.json("$.id")).isEqualTo(order.orderId().toString());
        assertThat((String) response.json("$.orderNumber")).isEqualTo(order.orderNumber());
        assertThat((String) response.json("$.chairNumber")).isEqualTo("Chair 01");
        assertThat((String) response.json("$.status")).isEqualTo("READY");
        assertThat(((Number) response.json("$.version")).longValue()).isEqualTo(order.version());
        assertThat(((Number) response.json("$.totalCentavos")).longValue()).isEqualTo(31_000L);
        assertThat((String) response.json("$.items[0].name")).isEqualTo("Sinigang");
        assertThat((String) response.json("$.items[0].note")).isEqualTo("no onions");
        assertThat((String) response.json("$.items[0].modifiers[0].name")).isEqualTo("Extra hot");
        assertThat(((Number) response.json("$.items[0].modifiers[0].priceDeltaCentavos")).longValue()).isEqualTo(500L);
        assertThat(response.<List<String>>json("$.timeline[*].status")).containsExactly(
                "AWAITING_PAYMENT", "NEW", "ACCEPTED", "PREPARING", "READY");
        assertThat(response.body())
                .doesNotContain(order.token()).doesNotContain(order.publicId().toString())
                .doesNotContain(casaId.toString()).doesNotContainIgnoringCase("hash")
                .doesNotContainIgnoringCase("token").doesNotContainIgnoringCase("ciphertext")
                .doesNotContainIgnoringCase("fingerprint").doesNotContain("restaurantId");
    }

    @Test
    void anotherRestaurantsOrderAndAnUnknownOrderBothAnswerTheSame404() {
        Seeded casa = casa("NEW", DAY);

        Response foreign = http.get(ORDERS + "/" + casa.orderId(), azulAdmin);
        Response missing = http.get(ORDERS + "/" + UUID.randomUUID(), azulAdmin);

        assertThat(foreign.status()).isEqualTo(404);
        assertThat(missing.status()).isEqualTo(404);
        assertThat((String) foreign.json("$.detail")).isEqualTo(missing.json("$.detail"));
        assertThat((String) foreign.json("$.title")).isEqualTo(missing.json("$.title"));
        assertThat(http.get(ORDERS + "/not-a-uuid", casaAdmin).status()).isEqualTo(400);
    }

    @Test
    void everyRouteNeedsAStaffToken() {
        Seeded order = casa("NEW", DAY);
        assertThat(http.get(ORDERS, null).status()).isEqualTo(401);
        assertThat(http.get(ORDERS + "/" + order.orderId(), null).status()).isEqualTo(401);
        assertThat(http.get(ORDERS, "not.a.token").status()).isEqualTo(401);
        // POST on the collection is the counter's own order-entry route, so it needs a token like the rest: with
        // one, an empty body is refused by validation rather than by the matcher.
        assertThat(http.send("POST", ORDERS, null, "{}").status()).isEqualTo(401);
        assertThat(http.send("POST", ORDERS, casaAdmin, "{}").status()).isEqualTo(400);
        assertThat(http.send("DELETE", ORDERS + "/" + order.orderId(), casaAdmin, null).status()).isIn(404, 405);
        Set<String> statuses = new HashSet<>();
        statuses.add(jdbc.queryForObject("select status from orders where id = ?", String.class, order.orderId()));
        assertThat(statuses).containsExactly("NEW");
    }

    private List<String> numbers(String path) {
        Response response = http.get(path, casaAdmin);
        assertThat(response.status()).as(path).isEqualTo(200);
        return response.json("$.items[*].orderNumber");
    }

    private Seeded casa(String status, Instant createdAt) {
        return KitchenFixtures.order(jdbc, casaId, casaTable, "Table 7", ++sequence, status, 31_000, createdAt);
    }

    private String token(UUID restaurantId, String... roles) {
        return StaffTestTokens.issueFor(jwtService, jdbc, restaurantId, List.of(roles));
    }
}
