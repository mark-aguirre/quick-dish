package ph.quickdish.api.audit;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.ZoneId;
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
import ph.quickdish.api.kitchen.StaffHttp;
import ph.quickdish.api.kitchen.StaffHttp.Response;
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * The audit screen reading real acts: a menu edit, a settings change and a counter sale, recorded by the features
 * that perform them and read back through the one query the screen uses.
 *
 * <p>Two things here cannot be asserted anywhere cheaper. A trail row's {@code occurredAt} is a
 * {@code timestamptz} the driver will not hand back as an {@code Instant}, so only a real read proves the query
 * returns anything at all. And "no email, no diner name, no token" is a property of the rendered payload, which
 * means it has to be read over HTTP from rows a feature actually wrote.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class AuditQueryIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    private static final ZoneId MANILA = ZoneId.of("Asia/Manila");

    @Autowired
    private JwtService jwt;
    @Autowired
    private JdbcTemplate jdbc;
    @LocalServerPort
    private int port;

    private StaffHttp http;
    private UUID casa;
    private UUID azul;
    private String admin;
    private String manager;
    private String cashier;
    private String kitchen;
    private String azulAdmin;

    @BeforeEach
    void seedTwoRestaurants() {
        jdbc.execute("truncate table restaurants cascade");
        http = new StaffHttp(port);
        casa = restaurant("casa-verde");
        azul = restaurant("casa-azul");
        admin = StaffTestTokens.issueFor(jwt, jdbc, casa, List.of("ADMIN"));
        manager = StaffTestTokens.issueFor(jwt, jdbc, casa, List.of("MANAGER"));
        cashier = StaffTestTokens.issueFor(jwt, jdbc, casa, List.of("CASHIER"));
        kitchen = StaffTestTokens.issueFor(jwt, jdbc, casa, List.of("KITCHEN"));
        azulAdmin = StaffTestTokens.issueFor(jwt, jdbc, azul, List.of("ADMIN"));
    }

    // ----------------------------------------------------------------------------- what the screen reads

    @Test
    void aMenuEditIsRecordedWithItsActorTheirRolesAndTheFieldsThatChanged() {
        String category = createCategory(admin, "Mains");

        Response page = trail(admin, "");

        assertThat(page.status()).as(page.body()).isEqualTo(200);
        Map<String, Object> row = firstRow(page);
        assertThat(row).containsEntry("event", "MENU_CATEGORY_CREATED")
                .containsEntry("category", "MENU")
                .containsEntry("source", "STAFF_CONSOLE")
                .containsEntry("subjectType", "CATEGORY")
                .containsEntry("subjectId", category);
        assertThat(page.<String>json("$.items[0].occurredAt")).as("a row the driver could not read would be "
                + "missing its only timestamp").isNotBlank();
        assertThat(page.<String>json("$.items[0].actor.displayName")).isEqualTo("Test Staff");
        assertThat(page.<List<String>>json("$.items[0].actor.roles")).containsExactly("ADMIN");
        assertThat(page.<Object>json("$.items[0].overrideApprovedBy")).as("nobody approved an ordinary edit")
                .isNull();
    }

    @Test
    void aPriceChangeIsItsOwnRowBesideTheEditAndCarriesBothAmountsAsCentavos() {
        String category = createCategory(admin, "Mains");
        String product = createProduct(admin, category, 15_000);

        Response updated = http.send("PUT", "/api/staff/v1/products/" + product, admin, """
                {"categoryId":"%s","name":"Pancit","priceCentavos":16500,"position":0,"available":true,
                 "chefRecommended":false,"taxTreatment":"VATABLE","statutoryDiscountEligible":false,
                 "modifierGroups":[]}""".formatted(category));
        assertThat(updated.status()).as(updated.body()).isEqualTo(200);

        List<String> events = trail(admin, "&category=MENU").json("$.items[*].event");

        assertThat(events).contains("MENU_PRICE_CHANGED", "MENU_ITEM_UPDATED");
        Map<String, Object> price = jdbc.queryForMap("select details from audit_events "
                + "where restaurant_id = ? and event = 'MENU_PRICE_CHANGED'", casa);
        assertThat(String.valueOf(price.get("details")))
                .contains("\"previousCentavos\": 15000").contains("\"newCentavos\": 16500");
    }

    @Test
    void thePageFiltersByCategoryByEventAndByActorAndPagesLikeEveryOtherStaffList() {
        createCategory(admin, "Mains");
        createCategory(manager, "Drinks");
        http.post("/api/staff/v1/settings/ordering/pause", manager,
                """
                {"note":"Back in 15 minutes."}""");

        assertThat(trail(admin, "&category=SETTINGS").<List<String>>json("$.items[*].event"))
                .containsExactly("ORDERING_PAUSED");
        assertThat(trail(admin, "&event=MENU_CATEGORY_CREATED").<List<Object>>json("$.items")).hasSize(2);
        assertThat(trail(admin, "&subjectType=RESTAURANT").<List<String>>json("$.items[*].category"))
                .containsOnly("SETTINGS");
        Response firstPage = trail(admin, "&size=1");
        assertThat(firstPage.<List<Object>>json("$.items")).hasSize(1);
        assertThat(firstPage.<Integer>json("$.totalElements")).isEqualTo(3);
        assertThat(firstPage.<Integer>json("$.totalPages")).isEqualTo(3);
        assertThat(trail(admin, "&size=1&page=2").<List<Object>>json("$.items")).hasSize(1);
        // Newest first, and stable: the three pages together are the three rows, with none repeated.
        List<String> paged = List.of(trail(admin, "&size=1&page=0").<List<String>>json("$.items[*].id").get(0),
                trail(admin, "&size=1&page=1").<List<String>>json("$.items[*].id").get(0),
                trail(admin, "&size=1&page=2").<List<String>>json("$.items[*].id").get(0));
        assertThat(paged).doesNotHaveDuplicates();
    }

    @Test
    void anActByOneMemberIsFoundByThatMemberAndNotByAnother() {
        createCategory(admin, "Mains");
        createCategory(manager, "Drinks");
        String managersId = trail(admin, "&event=MENU_CATEGORY_CREATED").json("$.items[0].actor.id");

        Response byActor = trail(admin, "&actorId=" + managersId);

        assertThat(byActor.<List<Object>>json("$.items")).hasSize(1);
        assertThat(byActor.<String>json("$.items[0].actor.id")).isEqualTo(managersId);
    }

    @Test
    void noRowCarriesAnEmailATokenOrADinersName() {
        createCategory(admin, "Mains");
        http.post("/api/staff/v1/settings/ordering/pause", admin,
                """
                {"note":"Back in 15 minutes."}""");

        String body = trail(admin, "").body();

        assertThat(body).doesNotContain("@test.invalid").doesNotContain("password")
                .doesNotContain("token").doesNotContain("restaurantId");
    }

    // ------------------------------------------------------------------------------ who may read it at all

    @Test
    void theCounterAndTheKitchenAreRefusedTheTrailAndLearnNothingFromTheRefusal() {
        createCategory(admin, "Mains");

        for (String token : List.of(cashier, kitchen)) {
            Response refused = trail(token, "");

            assertThat(refused.status()).isEqualTo(403);
            assertThat(refused.<String>json("$.type")).isEqualTo("urn:quickdish:problem:forbidden");
            assertThat(refused.body()).doesNotContain("MENU_CATEGORY_CREATED");
        }
        assertThat(trail(manager, "").status()).as("the shift lead reads the trail").isEqualTo(200);
    }

    @Test
    void oneRestaurantNeverSeesAnothersTrail() {
        createCategory(admin, "Mains");
        createCategory(azulAdmin, "Mains");

        Response azulPage = trail(azulAdmin, "");

        assertThat(azulPage.<List<Object>>json("$.items")).hasSize(1);
        assertThat(azulPage.<String>json("$.items[0].subjectId"))
                .isNotEqualTo(trail(admin, "").<String>json("$.items[0].subjectId"));
        assertThat(trail(admin, "").<Integer>json("$.totalElements")).isEqualTo(1);
    }

    // ------------------------------------------------------------------------------------ the window itself

    @Test
    void bothDatesAreRequiredAndTheWindowIsCapped() {
        assertThat(http.get("/api/staff/v1/audit-events", admin).status())
                .as("an unbounded read of the whole trail cannot be asked for by omission").isEqualTo(400);
        assertThat(http.get("/api/staff/v1/audit-events?from=" + today(), admin).status()).isEqualTo(400);

        Response tooWide = http.get("/api/staff/v1/audit-events?from=" + today().minusDays(92)
                + "&to=" + today(), admin);

        assertThat(tooWide.status()).isEqualTo(400);
        assertThat(tooWide.<String>json("$.type")).isEqualTo("urn:quickdish:problem:audit-range-invalid");
        assertThat(http.get("/api/staff/v1/audit-events?from=" + today().minusDays(91) + "&to=" + today(), admin)
                .status()).as("ninety-two days inclusive is the widest window").isEqualTo(200);
    }

    @Test
    void anActOutsideTheWindowIsNotInThePage() {
        UUID actor = jdbc.queryForObject("select id from staff_users where restaurant_id = ? limit 1", UUID.class,
                casa);
        jdbc.update("""
                insert into audit_events (id, restaurant_id, occurred_at, event, category, source, actor_user_id,
                        actor_roles, subject_type, subject_id, details)
                values (?, ?, now() - interval '40 days', 'ORDERING_PAUSED', 'SETTINGS', 'STAFF_CONSOLE', ?,
                        array['ADMIN']::text[], 'RESTAURANT', ?, '{}'::jsonb)
                """, UUID.randomUUID(), casa, actor, casa);

        assertThat(trail(admin, "").<List<Object>>json("$.items")).as("today's window is today's acts").isEmpty();
        assertThat(http.get("/api/staff/v1/audit-events?from=" + today().minusDays(60) + "&to=" + today(), admin)
                .<List<Object>>json("$.items")).hasSize(1);
    }

    @Test
    void aRecordedActCannotBeRewrittenOrRemovedAfterwards() {
        createCategory(admin, "Mains");

        assertThat(org.assertj.core.api.Assertions.catchThrowable(() -> jdbc.update(
                "update audit_events set event = 'MENU_ITEM_DELETED' where restaurant_id = ?", casa)))
                .as("a trail somebody can edit is not a trail")
                .hasMessageContaining("append-only");
        assertThat(org.assertj.core.api.Assertions.catchThrowable(() -> jdbc.update(
                "delete from audit_events where restaurant_id = ?", casa)))
                .hasMessageContaining("append-only");
        assertThat(trail(admin, "").<List<Object>>json("$.items")).hasSize(1);
    }

    // ------------------------------------------------------------------------------------------- helpers

    private static LocalDate today() {
        return LocalDate.now(MANILA);
    }

    private Response trail(String token, String filters) {
        return http.get("/api/staff/v1/audit-events?from=" + today() + "&to=" + today() + filters, token);
    }

    private static Map<String, Object> firstRow(Response page) {
        return page.json("$.items[0]");
    }

    private String createCategory(String token, String name) {
        Response created = http.post("/api/staff/v1/categories", token,
                """
                {"name":"%s","position":0,"available":true}""".formatted(name));
        assertThat(created.status()).as(created.body()).isEqualTo(201);
        return created.json("$.id");
    }

    private String createProduct(String token, String categoryId, long priceCentavos) {
        Response created = http.post("/api/staff/v1/products", token, """
                {"categoryId":"%s","name":"Pancit","priceCentavos":%d,"position":0,"available":true,
                 "chefRecommended":false,"taxTreatment":"VATABLE","statutoryDiscountEligible":false,
                 "modifierGroups":[]}"""
                .formatted(categoryId, priceCentavos));
        assertThat(created.status()).as(created.body()).isEqualTo(201);
        return created.json("$.id");
    }

    private UUID restaurant(String slug) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, 'Casa Verde', true)",
                id, slug + "-" + id);
        return id;
    }
}
