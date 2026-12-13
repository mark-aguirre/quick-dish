package ph.quickdish.api.diningtable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.diningtable.HttpTestClient.Response;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class StaffTableIT {

    private static final String TABLES = "/api/staff/v1/tables";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private JwtService jwtService;
    @Autowired
    private SceneTokenService scenes;
    @LocalServerPort
    private int port;

    private HttpTestClient api;
    private UUID casaId;
    private UUID azulId;
    private String casaAdmin;
    private String casaKitchen;
    private String azulAdmin;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        api = new HttpTestClient(port);
        casaId = restaurant("casa-verde");
        azulId = restaurant("casa-azul");
        casaAdmin = token(casaId, "ADMIN");
        casaKitchen = token(casaId, "KITCHEN");
        azulAdmin = token(azulId, "ADMIN");
    }

    // ------------------------------------------------------------------------------- authorization

    @Test
    void everyStaffTableRouteRequiresAnAdminToken() {
        UUID any = UUID.randomUUID();
        List<String[]> routes = List.of(
                new String[] {"GET", TABLES}, new String[] {"POST", TABLES},
                new String[] {"PATCH", TABLES + "/" + any},
                new String[] {"GET", TABLES + "/" + any + "/chairs"},
                new String[] {"POST", TABLES + "/" + any + "/chairs"},
                new String[] {"PATCH", TABLES + "/" + any + "/chairs/" + any},
                new String[] {"POST", TABLES + "/" + any + "/chairs/" + any + "/regenerate-token"},
                new String[] {"GET", TABLES + "/" + any + "/chairs/" + any + "/qr.svg"},
                new String[] {"GET", TABLES + "/" + any + "/chairs/" + any + "/ordering-link"},
                new String[] {"POST", TABLES + "/" + any + "/regenerate-token"},
                new String[] {"GET", TABLES + "/" + any + "/qr.svg"});
        for (String[] route : routes) {
            Response anonymous = api.staff(route[0], route[1], null, null);
            assertThat(anonymous.status()).as("anonymous " + route[0] + " " + route[1]).isEqualTo(401);
            assertThat(anonymous.header("Content-Type")).startsWith("application/problem+json");
            Response kitchen = api.staff(route[0], route[1], casaKitchen, null);
            assertThat(kitchen.status()).as("kitchen " + route[0] + " " + route[1]).isEqualTo(403);
        }
    }

    @Test
    void aForgedOrMalformedTokenIsRejected() {
        assertThat(api.staff("GET", TABLES, "not-a-jwt", null).status()).isEqualTo(401);
    }

    // ----------------------------------------------------------------------------------------- create

    @Test
    void createsATableForTheTokenRestaurantAndNeverRevealsTheToken() {
        Response created = api.staff("POST", TABLES, casaAdmin, Map.of("label", "  Table 12 "));

        assertThat(created.status()).as(created.body()).isEqualTo(201);
        String id = created.json("$.id");
        assertThat(created.header("Location")).isEqualTo(TABLES + "/" + id);
        assertThat(created.<String>json("$.label")).isEqualTo("Table 12");
        assertThat(created.<Boolean>json("$.active")).isTrue();
        assertThat(created.<String>json("$.tokenIssuedAt")).isNotBlank();
        assertThat(created.<Object>json("$.tokenExpiresAt")).isNull();
        assertThat(created.body()).doesNotContain("scene").doesNotContain("ciphertext").doesNotContain("hash")
                .doesNotContain(casaId.toString());
        assertThat(jdbc.queryForObject("select restaurant_id from dining_tables where id = ?::uuid", UUID.class, id))
                .isEqualTo(casaId);
        assertThat(created.header("Cache-Control")).contains("no-store");
    }

    @Test
    void anOptionalTokenExpiryMustBeInTheFutureAndIsReturned() {
        Instant expiry = Instant.now().plus(7, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);

        Response created = api.staff("POST", TABLES, casaAdmin, Map.of("label", "Pop-up", "tokenExpiresAt",
                expiry.toString()));

        assertThat(created.status()).as(created.body()).isEqualTo(201);
        assertThat(Instant.parse(created.json("$.tokenExpiresAt"))).isEqualTo(expiry);
        assertThat(api.staff("POST", TABLES, casaAdmin, Map.of("label", "Past", "tokenExpiresAt",
                Instant.now().minusSeconds(60).toString())).status()).isEqualTo(400);
        assertThat(api.staff("POST", TABLES, casaAdmin, Map.of("label", "Far", "tokenExpiresAt",
                Instant.now().plus(800, ChronoUnit.DAYS).toString())).status()).isEqualTo(400);
        assertThat(api.staff("POST", TABLES, casaAdmin, "{\"label\":\"Bad\",\"tokenExpiresAt\":\"tomorrow\"}")
                .status()).isEqualTo(400);
    }

    @Test
    void rejectsInvalidLabelsWithProblemResponsesThatNeverEchoTheValue() {
        for (String body : new String[] {"{}", "{\"label\":\"\"}", "{\"label\":\"   \"}", "{\"label\":null}",
                "{\"label\":\"" + "x".repeat(41) + "\"}", "{\"label\":\"Tab\\u0000le\"}",
                "{\"label\":\"Line\\nbreak\"}"}) {
            Response response = api.staff("POST", TABLES, casaAdmin, body);
            assertThat(response.status()).as(body).isEqualTo(400);
            assertThat(response.header("Content-Type")).startsWith("application/problem+json");
        }
        assertThat(count("dining_tables", casaId)).isZero();
    }

    @Test
    void theRestaurantIsNeverTakenFromTheRequest() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("label", "Sneaky");
        body.put("restaurantId", azulId.toString());

        assertThat(api.staff("POST", TABLES, casaAdmin, body).status()).isEqualTo(400);
        assertThat(api.staff("POST", TABLES + "?restaurantId=" + azulId, casaAdmin, Map.of("label", "Sneaky"))
                .status()).isEqualTo(201);
        assertThat(count("dining_tables", azulId)).isZero();
        assertThat(count("dining_tables", casaId)).isEqualTo(1);
    }

    @Test
    void labelsAreUniqueWithinARestaurantIgnoringCaseButNotAcrossRestaurants() {
        assertThat(api.staff("POST", TABLES, casaAdmin, Map.of("label", "Table 1")).status()).isEqualTo(201);

        Response duplicate = api.staff("POST", TABLES, casaAdmin, Map.of("label", "TABLE 1"));
        assertThat(duplicate.status()).isEqualTo(409);
        assertThat(duplicate.header("Content-Type")).startsWith("application/problem+json");

        assertThat(api.staff("POST", TABLES, azulAdmin, Map.of("label", "Table 1")).status()).isEqualTo(201);
    }

    @Test
    void chairSchemaEnforcesParentScopedIdentityAndProtectsTokenMaterial() {
        Response created = api.staff("POST", TABLES, casaAdmin,
                Map.of("label", "Table 1", "chairLabels", List.of("Chair 01")));
        String tableId = created.json("$.id");
        String chairId = created.json("$.chairs[0].id");
        String existingScene = chairTokenOf(chairId, casaId);

        assertThat(jdbc.queryForObject("select label from dining_chairs where id = ?::uuid", String.class, chairId))
                .isEqualTo("Chair 01");
        var stored = jdbc.queryForObject(
                "select scene_token_key_version, scene_token_nonce, scene_token_ciphertext "
                        + "from dining_chairs where id = ?::uuid",
                (rs, row) -> new ph.quickdish.api.common.crypto.EncryptedValue(rs.getInt(1), rs.getBytes(2),
                        rs.getBytes(3)), chairId);
        assertThat(scenes.open(stored, new TenantId(casaId), UUID.fromString(chairId))).isEqualTo(existingScene);

        assertThatThrownBy(() -> insertChair(casaId, UUID.fromString(tableId), "chair 01"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> insertChair(casaId, UUID.randomUUID(), "Chair 02"))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void createsAndManagesIndependentChairOrderingIdentities() {
        Response created = api.staff("POST", TABLES, casaAdmin,
                Map.of("label", "Table 01", "chairLabels", List.of("Chair 01", "Window Seat")));

        assertThat(created.status()).as(created.body()).isEqualTo(201);
        assertThat(created.<Integer>json("$.chairCount")).isEqualTo(2);
        assertThat(created.<Integer>json("$.enabledChairCount")).isEqualTo(2);
        assertThat(created.<List<String>>json("$.chairs[*].label")).containsExactly("Chair 01", "Window Seat");
        String tableId = created.json("$.id");
        String firstChair = created.json("$.chairs[0].id");
        String secondChair = created.json("$.chairs[1].id");
        String firstScene = chairTokenOf(firstChair, casaId);
        String secondScene = chairTokenOf(secondChair, casaId);
        assertThat(firstScene).isNotEqualTo(secondScene);

        Response qr = api.staff("GET", TABLES + "/" + tableId + "/chairs/" + firstChair + "/qr.svg",
                casaAdmin, null);
        assertThat(qr.status()).isEqualTo(200);
        assertThat(qr.body()).contains("Table 01").contains("Chair 01");
        Response link = api.staff("GET", TABLES + "/" + tableId + "/chairs/" + firstChair + "/ordering-link",
                casaAdmin, null);
        assertThat(link.status()).isEqualTo(200);
        assertThat(link.<String>json("$.url")).endsWith("/t/" + firstScene)
                .doesNotContain(tableId).doesNotContain(firstChair).doesNotContain("Chair");
        assertThat(link.header("Cache-Control")).contains("no-store");

        Response disabled = api.staff("PATCH", TABLES + "/" + tableId + "/chairs/" + firstChair,
                casaAdmin, Map.of("orderingEnabled", false));
        assertThat(disabled.<Boolean>json("$.orderingEnabled")).isFalse();
        assertThat(scenes.resolve(firstScene)).isEmpty();
        assertThat(scenes.resolve(secondScene)).isPresent();

        Response regenerated = api.staff("POST",
                TABLES + "/" + tableId + "/chairs/" + secondChair + "/regenerate-token", casaAdmin, Map.of());
        assertThat(regenerated.status()).isEqualTo(200);
        assertThat(chairTokenOf(secondChair, casaId)).isNotEqualTo(secondScene);
        assertThat(scenes.resolve(secondScene)).isEmpty();
        assertThat(chairTokenOf(firstChair, casaId)).isEqualTo(firstScene);

        Response reordered = api.staff("POST", TABLES + "/" + tableId + "/chairs/reorder", casaAdmin,
                Map.of("chairIds", List.of(secondChair, firstChair)));
        assertThat(reordered.status()).isEqualTo(200);
        assertThat(reordered.<List<String>>json("$[*].id")).containsExactly(secondChair, firstChair);
    }

    @Test
    void validatesChairCountsAndLabelsAndBlocksArchivingAChairWithAnActiveOrder() {
        assertThat(api.staff("POST", TABLES, casaAdmin,
                Map.of("label", "None", "chairLabels", List.of())).status()).isEqualTo(400);
        assertThat(api.staff("POST", TABLES, casaAdmin,
                Map.of("label", "Duplicate", "chairLabels", List.of("Chair 01", " chair 01 "))).status())
                .isEqualTo(400);
        assertThat(api.staff("POST", TABLES, casaAdmin,
                Map.of("label", "Too many", "chairLabels", java.util.stream.IntStream.rangeClosed(1, 21)
                        .mapToObj(number -> "Chair %02d".formatted(number)).toList())).status()).isEqualTo(400);

        Response created = api.staff("POST", TABLES, casaAdmin,
                Map.of("label", "Table 02", "chairLabels", List.of("Chair 01", "Chair 02")));
        String tableId = created.json("$.id");
        String chairId = created.json("$.chairs[0].id");
        insertActiveOrder(UUID.fromString(tableId), UUID.fromString(chairId), "Table 02", "Chair 01");

        Response blocked = api.staff("POST", TABLES + "/" + tableId + "/chairs/archive", casaAdmin,
                Map.of("chairIds", List.of(chairId)));
        assertThat(blocked.status()).isEqualTo(409);
        assertThat(jdbc.queryForObject("select archived_at is null from dining_chairs where id = ?::uuid",
                Boolean.class, chairId)).isTrue();
    }

    // ------------------------------------------------------------------------------------------ list

    @Test
    void listsOnlyTheCallersTablesInLabelOrderWithPaging() {
        for (String label : List.of("Table 3", "Table 1", "Table 2")) {
            api.staff("POST", TABLES, casaAdmin, Map.of("label", label));
        }
        api.staff("POST", TABLES, azulAdmin, Map.of("label", "Azul only"));

        Response all = api.staff("GET", TABLES + "?restaurantId=" + azulId, casaAdmin, null);
        Response firstPage = api.staff("GET", TABLES + "?page=0&size=2", casaAdmin, null);
        Response secondPage = api.staff("GET", TABLES + "?page=1&size=2", casaAdmin, null);

        assertThat(all.status()).isEqualTo(200);
        assertThat(all.<List<String>>json("$.items[*].label")).containsExactly("Table 1", "Table 2", "Table 3");
        assertThat(all.body()).doesNotContain("Azul only");
        assertThat(firstPage.<List<String>>json("$.items[*].label")).containsExactly("Table 1", "Table 2");
        assertThat(firstPage.<Integer>json("$.totalElements")).isEqualTo(3);
        assertThat(firstPage.<Integer>json("$.totalPages")).isEqualTo(2);
        assertThat(secondPage.<List<String>>json("$.items[*].label")).containsExactly("Table 3");
    }

    @Test
    void rejectsOutOfRangePaging() {
        assertThat(api.staff("GET", TABLES + "?size=0", casaAdmin, null).status()).isEqualTo(400);
        assertThat(api.staff("GET", TABLES + "?size=101", casaAdmin, null).status()).isEqualTo(400);
        assertThat(api.staff("GET", TABLES + "?page=-1", casaAdmin, null).status()).isEqualTo(400);
    }

    // ----------------------------------------------------------------------------------------- patch

    @Test
    void renamesAndDeactivatesATableAndADeactivatedTablesTokenStopsResolving() {
        String id = createTable(casaAdmin, "Table 1");
        String token = tokenOf(id, casaId);
        assertThat(scenes.resolve(token)).isPresent();

        Response renamed = api.staff("PATCH", TABLES + "/" + id, casaAdmin, Map.of("label", "Terrace 1"));
        assertThat(renamed.status()).as(renamed.body()).isEqualTo(200);
        assertThat(renamed.<String>json("$.label")).isEqualTo("Terrace 1");
        assertThat(scenes.resolve(token).orElseThrow().tableLabel()).isEqualTo("Terrace 1");

        Response off = api.staff("PATCH", TABLES + "/" + id, casaAdmin, Map.of("active", false));
        assertThat(off.<Boolean>json("$.active")).isFalse();
        assertThat(off.<String>json("$.label")).isEqualTo("Terrace 1");
        assertThat(scenes.resolve(token)).isEmpty();

        Response on = api.staff("PATCH", TABLES + "/" + id, casaAdmin, Map.of("active", true));
        assertThat(on.<Boolean>json("$.active")).isTrue();
        assertThat(scenes.resolve(token)).isPresent();
    }

    @Test
    void anEmptyOrUnknownPatchIsRejected() {
        String id = createTable(casaAdmin, "Table 1");

        assertThat(api.staff("PATCH", TABLES + "/" + id, casaAdmin, "{}").status()).isEqualTo(400);
        assertThat(api.staff("PATCH", TABLES + "/" + id, casaAdmin, "{\"label\":\"\"}").status()).isEqualTo(400);
        assertThat(api.staff("PATCH", TABLES + "/" + id, casaAdmin, "{\"label\":null,\"active\":null}").status())
                .isEqualTo(400);
        assertThat(api.staff("PATCH", TABLES + "/" + id, casaAdmin, "{\"sceneToken\":\"x\"}").status())
                .isEqualTo(400);
        assertThat(api.staff("PATCH", TABLES + "/" + id, casaAdmin, "{\"restaurantId\":\"" + azulId + "\"}").status())
                .isEqualTo(400);
    }

    @Test
    void renamingToAnExistingLabelIsAConflict() {
        createTable(casaAdmin, "Table 1");
        String second = createTable(casaAdmin, "Table 2");

        assertThat(api.staff("PATCH", TABLES + "/" + second, casaAdmin, Map.of("label", "table 1")).status())
                .isEqualTo(409);
        assertThat(api.staff("PATCH", TABLES + "/" + second, casaAdmin, Map.of("label", "TABLE 2")).status())
                .isEqualTo(200);
    }

    // ------------------------------------------------------------------------------ tenant isolation

    @Test
    void anotherRestaurantsTableLooksExactlyLikeAMissingOne() {
        String casaTable = createTable(casaAdmin, "Table 1");
        String missing = UUID.randomUUID().toString();
        String oldToken = tokenOf(casaTable, casaId);

        for (String[] route : new String[][] {
                {"PATCH", TABLES + "/%s"}, {"POST", TABLES + "/%s/regenerate-token"}, {"GET", TABLES + "/%s/qr.svg"}}) {
            Object body = route[0].equals("PATCH") ? Map.of("label", "Hijack") : null;
            Response foreign = api.staff(route[0], route[1].formatted(casaTable), azulAdmin, body);
            Response absent = api.staff(route[0], route[1].formatted(missing), azulAdmin, body);
            assertThat(foreign.status()).as(route[1]).isEqualTo(404);
            assertThat(foreign.<String>json("$.detail")).isEqualTo(absent.<String>json("$.detail"));
            assertThat(foreign.<String>json("$.title")).isEqualTo(absent.<String>json("$.title"));
        }
        assertThat(tokenOf(casaTable, casaId)).isEqualTo(oldToken);
        assertThat(jdbc.queryForObject("select label from dining_tables where id = ?::uuid", String.class, casaTable))
                .isEqualTo("Table 1");
    }

    @Test
    void anotherRestaurantsChairLooksExactlyLikeAMissingOne() {
        Response created = api.staff("POST", TABLES, casaAdmin,
                Map.of("label", "Table 1", "chairLabels", List.of("Chair 01")));
        String tableId = created.json("$.id");
        String chairId = created.json("$.chairs[0].id");
        String missingTable = UUID.randomUUID().toString();
        String missingChair = UUID.randomUUID().toString();

        for (String[] route : new String[][] {
                {"PATCH", TABLES + "/%s/chairs/%s"},
                {"POST", TABLES + "/%s/chairs/%s/regenerate-token"},
                {"GET", TABLES + "/%s/chairs/%s/qr.svg"},
                {"GET", TABLES + "/%s/chairs/%s/ordering-link"}}) {
            Object body = route[0].equals("PATCH") ? Map.of("label", "Hijack") : null;
            Response foreign = api.staff(route[0], route[1].formatted(tableId, chairId), azulAdmin, body);
            Response absent = api.staff(route[0], route[1].formatted(missingTable, missingChair), azulAdmin, body);
            assertThat(foreign.status()).as(route[1]).isEqualTo(404);
            assertThat(foreign.<String>json("$.detail")).isEqualTo(absent.<String>json("$.detail"));
        }
        assertThat(jdbc.queryForObject("select label from dining_chairs where id = ?::uuid", String.class, chairId))
                .isEqualTo("Chair 01");
    }

    @Test
    void aMalformedTableIdIsABadRequestNotAServerError() {
        assertThat(api.staff("PATCH", TABLES + "/not-a-uuid", casaAdmin, Map.of("label", "x")).status())
                .isEqualTo(400);
        assertThat(api.staff("GET", TABLES + "/not-a-uuid/qr.svg", casaAdmin, null).status()).isEqualTo(400);
    }

    // --------------------------------------------------------------------------------------- helpers

    private String createTable(String token, String label) {
        Response response = api.staff("POST", TABLES, token, Map.of("label", label));
        assertThat(response.status()).as(response.body()).isEqualTo(201);
        return response.json("$.id");
    }

    private String tokenOf(String tableId, UUID restaurantId) {
        String chairId = jdbc.queryForObject("""
                select id::text from dining_chairs
                where table_id = ?::uuid and archived_at is null
                order by display_order, id limit 1
                """, String.class, tableId);
        return chairTokenOf(chairId, restaurantId);
    }

    private String chairTokenOf(String chairId, UUID restaurantId) {
        var stored = jdbc.queryForObject(
                "select scene_token_key_version, scene_token_nonce, scene_token_ciphertext "
                        + "from dining_chairs where id = ?::uuid",
                (rs, row) -> new ph.quickdish.api.common.crypto.EncryptedValue(rs.getInt(1), rs.getBytes(2),
                        rs.getBytes(3)), chairId);
        return scenes.open(stored, new TenantId(restaurantId), UUID.fromString(chairId));
    }

    private void insertActiveOrder(UUID tableId, UUID chairId, String tableLabel, String chairLabel) {
        jdbc.update("""
                insert into orders (
                    id, restaurant_id, public_id, table_id, table_label, chair_id, chair_label,
                    restaurant_name, order_number, order_date, status, total_centavos, client_request_id,
                    request_fingerprint, access_token_hash, access_token_key_version, access_token_nonce,
                    access_token_ciphertext, created_at, updated_at)
                values (?, ?, ?, ?, ?, ?, ?, 'Casa Verde', '20261127-9999', current_date,
                    'AWAITING_PAYMENT', 100, ?, decode(repeat('01', 32), 'hex'),
                    decode(repeat('02', 32), 'hex'), 1, decode(repeat('03', 12), 'hex'),
                    decode(repeat('04', 59), 'hex'), now(), now())
                """, UUID.randomUUID(), casaId, UUID.randomUUID(), tableId, tableLabel, chairId, chairLabel,
                UUID.randomUUID());
    }

    private void insertChair(UUID restaurantId, UUID tableId, String label) {
        UUID chairId = UUID.randomUUID();
        SceneToken token = scenes.issue();
        var sealed = scenes.seal(token, new TenantId(restaurantId), chairId);
        jdbc.update("""
                insert into dining_chairs (
                    id, restaurant_id, table_id, label, display_order, ordering_enabled,
                    scene_token_hash, scene_token_key_version, scene_token_nonce,
                    scene_token_ciphertext, scene_token_issued_at, created_at, updated_at)
                values (?, ?, ?, ?, 1, true, ?, ?, ?, ?, now(), now(), now())
                """, chairId, restaurantId, tableId, label, token.hash(), sealed.keyVersion(), sealed.nonce(),
                sealed.ciphertext());
    }

    private long count(String table, UUID restaurantId) {
        return jdbc.queryForObject("select count(*) from " + table + " where restaurant_id = ?", Long.class,
                restaurantId);
    }

    private UUID restaurant(String slug) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, ?, true)", id, slug, slug);
        return id;
    }

    private String token(UUID restaurantId, String... roles) {
        return StaffTestTokens.issueFor(jwtService, jdbc, restaurantId, List.of(roles));
    }
}
