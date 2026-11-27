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
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.common.tenant.TenantId;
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
    void chairSchemaPreservesExistingTokenMaterialAndEnforcesParentScopedIdentity() {
        String tableId = createTable(casaAdmin, "Table 1");
        String existingScene = tokenOf(tableId, casaId);

        int copied = jdbc.update("""
                insert into dining_chairs (
                    id, restaurant_id, table_id, label, display_order, ordering_enabled,
                    internal_note, archived_at, scene_token_hash, scene_token_key_version,
                    scene_token_nonce, scene_token_ciphertext, scene_token_issued_at,
                    scene_token_expires_at, created_at, updated_at)
                select id, restaurant_id, id, 'Chair 01', 0, true,
                    null, null, scene_token_hash, scene_token_key_version,
                    scene_token_nonce, scene_token_ciphertext, scene_token_issued_at,
                    scene_token_expires_at, created_at, updated_at
                from dining_tables where id = ?::uuid
                """, tableId);

        assertThat(copied).isEqualTo(1);
        assertThat(jdbc.queryForObject("select label from dining_chairs where id = ?::uuid", String.class, tableId))
                .isEqualTo("Chair 01");
        var stored = jdbc.queryForObject(
                "select scene_token_key_version, scene_token_nonce, scene_token_ciphertext "
                        + "from dining_chairs where id = ?::uuid",
                (rs, row) -> new ph.quickdish.api.common.crypto.EncryptedValue(rs.getInt(1), rs.getBytes(2),
                        rs.getBytes(3)), tableId);
        assertThat(scenes.open(stored, new TenantId(casaId), UUID.fromString(tableId))).isEqualTo(existingScene);

        assertThatThrownBy(() -> insertChair(casaId, UUID.fromString(tableId), "chair 01"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> insertChair(casaId, UUID.randomUUID(), "Chair 02"))
                .isInstanceOf(DataAccessException.class);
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
        var stored = jdbc.queryForObject(
                "select scene_token_key_version, scene_token_nonce, scene_token_ciphertext "
                        + "from dining_tables where id = ?::uuid",
                (rs, row) -> new ph.quickdish.api.common.crypto.EncryptedValue(rs.getInt(1), rs.getBytes(2),
                        rs.getBytes(3)), tableId);
        return scenes.open(stored, new TenantId(restaurantId), UUID.fromString(tableId));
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
        return jwtService.issue(UUID.randomUUID(), new TenantId(restaurantId), List.of(roles)).value();
    }
}
