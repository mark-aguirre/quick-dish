package ph.quickdish.api.promotion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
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
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
@Import(StaffPromotionIT.FixedClockConfig.class)
class StaffPromotionIT {

    private static final String PROMOTIONS = "/api/staff/v1/promotions";
    private static final Instant NOW = Instant.parse("2026-12-15T06:00:00Z");

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfig {
        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private JwtService jwtService;
    @LocalServerPort
    private int port;

    private Api api;
    private UUID casaId;
    private UUID azulId;
    private UUID casaCategory;
    private UUID casaProduct;
    private UUID casaTable;
    private UUID azulCategory;
    private UUID azulProduct;
    private String casaAdmin;
    private String casaKitchen;
    private String azulAdmin;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        api = new Api(port);
        casaId = restaurant("casa-verde", "Casa Verde");
        azulId = restaurant("casa-azul", "Casa Azul");
        casaCategory = category(casaId, "Mains");
        casaProduct = product(casaId, casaCategory, "Sisig");
        casaTable = diningTable(casaId, "Table 1");
        azulCategory = category(azulId, "Drinks");
        azulProduct = product(azulId, azulCategory, "Tea");
        casaAdmin = token(casaId, "ADMIN");
        casaKitchen = token(casaId, "KITCHEN");
        azulAdmin = token(azulId, "ADMIN");
    }

    @Test
    void everyPromotionRouteRequiresAdmin() {
        UUID id = UUID.randomUUID();
        List<String[]> routes = List.of(
                new String[] {"GET", PROMOTIONS},
                new String[] {"POST", PROMOTIONS},
                new String[] {"GET", PROMOTIONS + "/" + id},
                new String[] {"PUT", PROMOTIONS + "/" + id},
                new String[] {"POST", PROMOTIONS + "/" + id + "/publish"},
                new String[] {"POST", PROMOTIONS + "/" + id + "/pause"},
                new String[] {"POST", PROMOTIONS + "/" + id + "/resume"},
                new String[] {"POST", PROMOTIONS + "/" + id + "/archive"});

        for (String[] route : routes) {
            assertThat(api.send(route[0], route[1], null, Map.of()).status()).as("anonymous " + route[1])
                    .isEqualTo(401);
            assertThat(api.send(route[0], route[1], casaKitchen, Map.of()).status()).as("kitchen " + route[1])
                    .isEqualTo(403);
            assertThat(api.send(route[0], route[1], casaAdmin, Map.of()).status()).as("admin " + route[1])
                    .isNotIn(401, 403);
        }
    }

    @Test
    void createsReadsAndListsOnlyTheCurrentRestaurantsDrafts() {
        Response created = api.send("POST", PROMOTIONS, casaAdmin,
                percentage("Lunch Deal", "AUTOMATIC", null, casaProduct, casaCategory, casaTable));

        assertThat(created.status()).as(created.body()).isEqualTo(201);
        String id = created.json("$.id");
        assertThat(created.header("Location")).isEqualTo(PROMOTIONS + "/" + id);
        assertThat(created.<String>json("$.name")).isEqualTo("Lunch Deal");
        assertThat(created.<String>json("$.lifecycle")).isEqualTo("DRAFT");
        assertThat(created.<String>json("$.status")).isEqualTo("DRAFT");
        assertThat(created.<Number>json("$.version").longValue()).isZero();
        assertThat(created.<Integer>json("$.currentRevision")).isOne();
        assertThat(created.<Object>json("$.publishedRevision")).isNull();
        assertThat(created.<Object>json("$.code")).isNull();
        assertThat(created.<Integer>json("$.reward.percentageBasisPoints")).isEqualTo(2_000);
        assertThat(created.<List<String>>json("$.targets[*].targetId"))
                .containsExactlyInAnyOrder(casaProduct.toString(), casaCategory.toString(), casaTable.toString());

        assertThat(api.get(PROMOTIONS + "/" + id, casaAdmin).body()).isEqualTo(created.body());
        assertThat(api.get(PROMOTIONS, casaAdmin).<List<String>>json("$.items[*].id")).containsExactly(id);
        assertThat(api.get(PROMOTIONS, azulAdmin).<List<Object>>json("$.items")).isEmpty();
        assertThat(jdbc.queryForObject("select restaurant_id from promotions where id = ?::uuid", UUID.class, id))
                .isEqualTo(casaId);
    }

    @Test
    void rejectsStaleUpdatesAndUnknownRequestProperties() {
        Response created = create(casaAdmin, percentage("Lunch", "AUTOMATIC", null, null, null, null));
        String id = created.json("$.id");

        Map<String, Object> stale = updateRequest(percentage("Changed", "AUTOMATIC", null, null, null, null), 1);
        assertThat(api.send("PUT", PROMOTIONS + "/" + id, casaAdmin, stale).status()).isEqualTo(409);

        Map<String, Object> valid = updateRequest(percentage("Changed", "AUTOMATIC", null, null, null, null), 0);
        Response updated = api.send("PUT", PROMOTIONS + "/" + id, casaAdmin, valid);
        assertThat(updated.status()).as(updated.body()).isEqualTo(200);
        assertThat(updated.<String>json("$.name")).isEqualTo("Changed");
        assertThat(updated.<Number>json("$.version").longValue()).isEqualTo(1L);

        Map<String, Object> unknown = percentage("Unknown", "AUTOMATIC", null, null, null, null);
        unknown.put("restaurantId", azulId.toString());
        assertThat(api.send("POST", PROMOTIONS, casaAdmin, unknown).status()).isEqualTo(400);
    }

    @Test
    void validatesDraftsAndReturnsOneGenericFailureForForeignTargets() {
        Map<String, Object> invalidWindow = percentage("Invalid", "AUTOMATIC", null, null, null, null);
        invalidWindow.put("endsAt", invalidWindow.get("startsAt"));
        assertThat(api.send("POST", PROMOTIONS, casaAdmin, invalidWindow).status()).isEqualTo(400);

        Map<String, Object> overnight = percentage("Invalid", "AUTOMATIC", null, null, null, null);
        overnight.put("schedules", List.of(schedule("TUESDAY", "22:00:00", "02:00:00")));
        assertThat(api.send("POST", PROMOTIONS, casaAdmin, overnight).status()).isEqualTo(400);

        Map<String, Object> missingCode = percentage("Invalid", "PROMO_CODE", null, null, null, null);
        assertThat(api.send("POST", PROMOTIONS, casaAdmin, missingCode).status()).isEqualTo(400);

        Map<String, Object> invalidReward = percentage("Invalid", "AUTOMATIC", null, null, null, null);
        invalidReward.put("reward", reward(10_001, null, null));
        assertThat(api.send("POST", PROMOTIONS, casaAdmin, invalidReward).status()).isEqualTo(400);

        Response foreign = api.send("POST", PROMOTIONS, casaAdmin,
                percentage("Foreign", "AUTOMATIC", null, azulProduct, null, null));
        Response missing = api.send("POST", PROMOTIONS, casaAdmin,
                percentage("Missing", "AUTOMATIC", null, UUID.randomUUID(), null, null));
        assertThat(foreign.status()).isEqualTo(404);
        assertThat(missing.status()).isEqualTo(404);
        assertThat(foreign.<String>json("$.detail")).isEqualTo(missing.<String>json("$.detail"));
        assertThat(foreign.body()).doesNotContain(azulId.toString()).doesNotContain(azulProduct.toString());
        assertThat(count("promotions", casaId)).isZero();
    }

    @Test
    void publishMakesTheRevisionImmutableAndEditingClonesANewDraft() {
        Response created = create(casaAdmin, percentage("Happy Hour", "AUTOMATIC", null, null, null, null));
        String id = created.json("$.id");

        Response published = action(id, "publish", casaAdmin, 0);
        assertThat(published.status()).as(published.body()).isEqualTo(200);
        assertThat(published.<String>json("$.lifecycle")).isEqualTo("PUBLISHED");
        assertThat(published.<String>json("$.status")).isEqualTo("ACTIVE");
        assertThat(published.<Integer>json("$.publishedRevision")).isOne();
        assertThat(published.<Number>json("$.version").longValue()).isEqualTo(1L);
        assertThat(jdbc.queryForObject("select published_at is not null from promotion_revisions "
                + "where promotion_id = ?::uuid and revision_number = 1", Boolean.class, id)).isTrue();
        assertThatThrownBy(() -> jdbc.update("update promotion_revisions set name = 'Mutated' "
                + "where promotion_id = ?::uuid and revision_number = 1", id))
                .isInstanceOf(DataAccessException.class);

        Map<String, Object> edit = updateRequest(percentage("Happy Hour Plus", "AUTOMATIC", null,
                null, null, null), 1);
        Response edited = api.send("PUT", PROMOTIONS + "/" + id, casaAdmin, edit);
        assertThat(edited.status()).as(edited.body()).isEqualTo(200);
        assertThat(edited.<String>json("$.lifecycle")).isEqualTo("PUBLISHED");
        assertThat(edited.<String>json("$.status")).isEqualTo("ACTIVE");
        assertThat(edited.<Integer>json("$.currentRevision")).isEqualTo(2);
        assertThat(edited.<Integer>json("$.publishedRevision")).isOne();
        assertThat(edited.<Number>json("$.version").longValue()).isEqualTo(2L);
        assertThat(jdbc.queryForObject("select name from promotion_revisions where promotion_id = ?::uuid "
                + "and revision_number = 1", String.class, id)).isEqualTo("Happy Hour");
        assertThat(jdbc.queryForObject("select name from promotion_revisions where promotion_id = ?::uuid "
                + "and revision_number = 2", String.class, id)).isEqualTo("Happy Hour Plus");

        Response changes = action(id, "publish", casaAdmin, 2);
        assertThat(changes.<Integer>json("$.publishedRevision")).isEqualTo(2);
        assertThat(changes.<Number>json("$.version").longValue()).isEqualTo(3L);
    }

    @Test
    void activeCodesAreUniquePerRestaurantAndNormalizedAtPublish() {
        Response first = create(casaAdmin, fixed("First", " quick100 "));
        Response second = create(casaAdmin, fixed("Second", "QUICK100"));
        Response foreign = create(azulAdmin, fixed("Foreign", "quick100"));

        assertThat(action(first.json("$.id"), "publish", casaAdmin, 0).status()).isEqualTo(200);
        Response duplicate = action(second.json("$.id"), "publish", casaAdmin, 0);
        assertThat(duplicate.status()).isEqualTo(409);
        assertThat(action(foreign.json("$.id"), "publish", azulAdmin, 0).status()).isEqualTo(200);
        assertThat(jdbc.queryForList("select normalized_code from promotion_codes where active order by restaurant_id",
                String.class)).containsOnly("QUICK100");
    }

    @Test
    void pauseResumeAndArchiveControlLifecycleAndCodeActivation() {
        Response created = create(casaAdmin, fixed("Voucher", "SAVE100"));
        String id = created.json("$.id");
        assertThat(action(id, "publish", casaAdmin, 0).status()).isEqualTo(200);
        assertThat(activeCode(id)).isTrue();

        Response paused = action(id, "pause", casaAdmin, 1);
        assertThat(paused.<String>json("$.lifecycle")).isEqualTo("PAUSED");
        assertThat(paused.<String>json("$.status")).isEqualTo("PAUSED");
        assertThat(activeCode(id)).isFalse();

        Response resumed = action(id, "resume", casaAdmin, 2);
        assertThat(resumed.<String>json("$.lifecycle")).isEqualTo("PUBLISHED");
        assertThat(resumed.<String>json("$.status")).isEqualTo("ACTIVE");
        assertThat(activeCode(id)).isTrue();

        Response archived = action(id, "archive", casaAdmin, 3);
        assertThat(archived.<String>json("$.lifecycle")).isEqualTo("ARCHIVED");
        assertThat(archived.<String>json("$.status")).isEqualTo("ENDED");
        assertThat(activeCode(id)).isFalse();
        assertThat(action(id, "resume", casaAdmin, 4).status()).isEqualTo(409);
    }

    @Test
    void projectsBoundaryStatusesAndAppliesFiltersAndDefaultOrder() {
        String active = publishAtVersion(create(casaAdmin, percentageWithWindow("B Active", "PERCENTAGE",
                NOW, NOW.plusSeconds(3600))), casaAdmin);
        String activeFirstByName = publishAtVersion(create(casaAdmin, percentageWithWindow("A Active", "PERCENTAGE",
                NOW, NOW.plusSeconds(3600))), casaAdmin);
        String scheduled = publishAtVersion(create(casaAdmin, percentageWithWindow("Scheduled", "FIXED_AMOUNT",
                NOW.plusSeconds(1), NOW.plusSeconds(7200))), casaAdmin);
        String ended = publishAtVersion(create(casaAdmin, percentageWithWindow("Ended", "PERCENTAGE",
                NOW.minusSeconds(3600), NOW)), casaAdmin);
        create(casaAdmin, percentage("Draft", "AUTOMATIC", null, null, null, null));

        Response list = api.get(PROMOTIONS, casaAdmin);
        assertThat(list.<List<String>>json("$.items[*].id"))
                .startsWith(activeFirstByName, active, scheduled)
                .contains(ended);
        assertThat(api.get(PROMOTIONS + "?status=ACTIVE", casaAdmin).<List<String>>json("$.items[*].status"))
                .containsOnly("ACTIVE");
        assertThat(api.get(PROMOTIONS + "?status=SCHEDULED&type=FIXED_AMOUNT", casaAdmin)
                .<List<String>>json("$.items[*].id")).containsExactly(scheduled);
        assertThat(api.get(PROMOTIONS + "?activation=PROMO_CODE", casaAdmin).<List<Object>>json("$.items"))
                .isEmpty();
        assertThat(api.get(PROMOTIONS + "?page=0&size=2", casaAdmin).<List<Object>>json("$.items")).hasSize(2);
        assertThat(api.get(PROMOTIONS + "?size=101", casaAdmin).status()).isEqualTo(400);
    }

    @Test
    void overallAndRecurringEndsAreExclusiveAndStartsAreInclusive() {
        Map<String, Object> active = percentageWithWindow("Recurring start", "PERCENTAGE",
                NOW.minusSeconds(3600), NOW.plusSeconds(3600));
        active.put("schedules", List.of(schedule("TUESDAY", "14:00:00", "15:00:00")));
        String activeId = publishAtVersion(create(casaAdmin, active), casaAdmin);
        assertThat(api.get(PROMOTIONS + "/" + activeId, casaAdmin).<String>json("$.status")).isEqualTo("ACTIVE");

        Map<String, Object> endedWindow = percentageWithWindow("Recurring end", "PERCENTAGE",
                NOW.minusSeconds(3600), NOW.plusSeconds(3600));
        endedWindow.put("schedules", List.of(schedule("TUESDAY", "13:00:00", "14:00:00")));
        String endedId = publishAtVersion(create(casaAdmin, endedWindow), casaAdmin);
        assertThat(api.get(PROMOTIONS + "/" + endedId, casaAdmin).<String>json("$.status"))
                .isEqualTo("SCHEDULED");
    }

    @Test
    void foreignPromotionsLookExactlyLikeMissingPromotions() {
        String foreignId = create(casaAdmin, percentage("Casa", "AUTOMATIC", null, null, null, null)).json("$.id");
        String missingId = UUID.randomUUID().toString();

        for (String[] route : List.of(
                new String[] {"GET", PROMOTIONS + "/%s"},
                new String[] {"PUT", PROMOTIONS + "/%s"},
                new String[] {"POST", PROMOTIONS + "/%s/publish"},
                new String[] {"POST", PROMOTIONS + "/%s/archive"})) {
            Object body = route[0].equals("PUT")
                    ? updateRequest(percentage("X", "AUTOMATIC", null, null, null, null), 0)
                    : Map.of("expectedVersion", 0);
            Response foreign = api.send(route[0], route[1].formatted(foreignId), azulAdmin, body);
            Response missing = api.send(route[0], route[1].formatted(missingId), azulAdmin, body);
            assertThat(foreign.status()).as(route[1]).isEqualTo(404);
            assertThat(foreign.<String>json("$.detail")).isEqualTo(missing.<String>json("$.detail"));
        }
    }

    private Response create(String token, Map<String, Object> request) {
        Response response = api.send("POST", PROMOTIONS, token, request);
        assertThat(response.status()).as(response.body()).isEqualTo(201);
        return response;
    }

    private Response action(String id, String action, String token, long version) {
        return api.send("POST", PROMOTIONS + "/" + id + "/" + action, token,
                Map.of("expectedVersion", version));
    }

    private String publishAtVersion(Response created, String token) {
        String id = created.json("$.id");
        assertThat(action(id, "publish", token, 0).status()).isEqualTo(200);
        return id;
    }

    private boolean activeCode(String promotionId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "select active from promotion_codes where promotion_id = ?::uuid", Boolean.class, promotionId));
    }

    private Map<String, Object> percentage(String name, String activation, String code,
            UUID productId, UUID categoryId, UUID tableId) {
        Map<String, Object> body = percentageWithWindow(name, "PERCENTAGE", NOW.minusSeconds(3600),
                NOW.plusSeconds(3600));
        body.put("activation", activation);
        body.put("code", code);
        List<Map<String, Object>> targets = new ArrayList<>();
        if (productId != null) {
            targets.add(target("INCLUDE", "PRODUCT", productId));
        }
        if (categoryId != null) {
            targets.add(target("EXCLUDE", "CATEGORY", categoryId));
        }
        if (tableId != null) {
            targets.add(target("INCLUDE", "TABLE", tableId));
        }
        body.put("targets", targets);
        return body;
    }

    private Map<String, Object> fixed(String name, String code) {
        Map<String, Object> body = percentageWithWindow(name, "FIXED_AMOUNT", NOW.minusSeconds(3600),
                NOW.plusSeconds(3600));
        body.put("activation", "PROMO_CODE");
        body.put("code", code);
        body.put("reward", reward(null, 10_000L, null));
        return body;
    }

    private Map<String, Object> percentageWithWindow(String name, String type, Instant startsAt, Instant endsAt) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("type", type);
        body.put("activation", "AUTOMATIC");
        body.put("code", null);
        body.put("stacking", "EXCLUSIVE");
        body.put("priority", 100);
        body.put("startsAt", startsAt.toString());
        body.put("endsAt", endsAt.toString());
        body.put("minimumSpendCentavos", 50_000L);
        body.put("reward", type.equals("PERCENTAGE") ? reward(2_000, null, 30_000L)
                : reward(null, 10_000L, null));
        body.put("includeAddOns", false);
        body.put("targets", List.of());
        body.put("schedules", List.of());
        body.put("usageLimits", Map.of("maximumRedemptions", 100, "maximumBudgetCentavos", 1_000_000));
        body.put("compliance", compliance());
        return body;
    }

    private static Map<String, Object> updateRequest(Map<String, Object> request, long expectedVersion) {
        Map<String, Object> updated = new LinkedHashMap<>(request);
        updated.put("expectedVersion", expectedVersion);
        return updated;
    }

    private static Map<String, Object> reward(Integer basisPoints, Long fixedCentavos, Long maximumCentavos) {
        Map<String, Object> reward = new LinkedHashMap<>();
        reward.put("percentageBasisPoints", basisPoints);
        reward.put("fixedDiscountCentavos", fixedCentavos);
        reward.put("maximumDiscountCentavos", maximumCentavos);
        return reward;
    }

    private static Map<String, Object> target(String purpose, String type, UUID targetId) {
        return Map.of("purpose", purpose, "type", type, "targetId", targetId.toString());
    }

    private static Map<String, Object> schedule(String day, String startsAt, String endsAt) {
        return Map.of("dayOfWeek", day, "startsAt", startsAt, "endsAt", endsAt);
    }

    private static Map<String, Object> compliance() {
        Map<String, Object> compliance = new LinkedHashMap<>();
        compliance.put("permitRequirement", "NOT_SURE");
        compliance.put("agency", null);
        compliance.put("permitNumber", null);
        compliance.put("validFrom", null);
        compliance.put("validUntil", null);
        return compliance;
    }

    private long count(String table, UUID tenant) {
        return jdbc.queryForObject("select count(*) from " + table + " where restaurant_id = ?", Long.class, tenant);
    }

    private UUID restaurant(String slug, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, ?, true)", id, slug, name);
        return id;
    }

    private UUID category(UUID tenant, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into categories (id, restaurant_id, name, display_position, available) "
                + "values (?, ?, ?, 0, true)", id, tenant, name);
        return id;
    }

    private UUID product(UUID tenant, UUID category, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into products (id, restaurant_id, category_id, name, price_centavos, "
                + "display_position, available) values (?, ?, ?, ?, 10000, 0, true)", id, tenant, category, name);
        return id;
    }

    private UUID diningTable(UUID tenant, String label) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into dining_tables
                  (id, restaurant_id, label, scene_token_hash, scene_token_key_version,
                   scene_token_nonce, scene_token_ciphertext)
                values (?, ?, ?, sha256(gen_random_uuid()::text::bytea), 1,
                        decode('000000000000000000000000', 'hex'), '\\x01'::bytea)
                """, id, tenant, label);
        return id;
    }

    private String token(UUID restaurantId, String... roles) {
        return StaffTestTokens.issueFor(jwtService, jdbc, restaurantId, List.of(roles));
    }

    private record Response(int status, String body, java.net.http.HttpHeaders headers) {
        String header(String name) {
            return headers.firstValue(name).orElse("");
        }

        <T> T json(String path) {
            return JsonPath.read(body, path);
        }
    }

    private static final class Api {
        private static final JsonMapper JSON = JsonMapper.builder().build();
        private final HttpClient client = HttpClient.newHttpClient();
        private final int port;

        private Api(int port) {
            this.port = port;
        }

        private Response get(String path, String token) {
            return send("GET", path, token, null);
        }

        private Response send(String method, String path, String token, Object body) {
            try {
                String json = body == null ? null : body instanceof String text ? text : JSON.writeValueAsString(body);
                HttpRequest.Builder request = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:%d%s".formatted(port, path)));
                if (token != null) {
                    request.header("Authorization", "Bearer " + token);
                }
                if (json != null) {
                    request.header("Content-Type", "application/json");
                }
                request.method(method, json == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(json));
                HttpResponse<String> response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
                return new Response(response.statusCode(), response.body(), response.headers());
            } catch (Exception exception) {
                throw new IllegalStateException(exception);
            }
        }
    }
}
