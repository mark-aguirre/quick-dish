package ph.quickdish.api.diningtable;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.crypto.EncryptedValue;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.storage.ObjectStorage;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.storage.ObjectStorageException;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.web.PublicRateLimitFilter;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.diningtable.HttpTestClient.Response;
import ph.quickdish.api.testing.StaffTestTokens;
import ph.quickdish.api.kitchen.KitchenFixtures;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
@Import(PublicMenuIT.StorageConfig.class)
class PublicMenuIT {

    private static final String TABLES = "/api/staff/v1/tables";
    private static final String SETTINGS = "/api/staff/v1/settings";
    private static final String CATEGORIES = "/api/staff/v1/categories";
    private static final String PRODUCTS = "/api/staff/v1/products";
    private static final String CACHE_IMMUTABLE = "public,max-age=31536000,immutable";
    private static final byte[] PNG_BYTES = {(byte) 0x89, 'P', 'N', 'G', 1, 2, 3, 4, 5, 6};

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    /** Object store double that serves what the test put there and can be told to fail. */
    static final class MemoryStorage implements ObjectStorage {
        final Map<String, byte[]> objects = new ConcurrentHashMap<>();
        volatile boolean failing;

        @Override
        public void put(String key, byte[] content, String contentType) {
            objects.put(key, content.clone());
        }

        @Override
        public void delete(String key) {
            objects.remove(key);
        }

        @Override
        public Optional<InputStream> open(String key) {
            if (failing) {
                throw new ObjectStorageException("down", new RuntimeException("endpoint http://secret-host:9000"));
            }
            return Optional.ofNullable(objects.get(key)).map(ByteArrayInputStream::new);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class StorageConfig {
        @Bean
        @Primary
        MemoryStorage memoryStorage() {
            return new MemoryStorage();
        }
    }

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private JwtService jwtService;
    @Autowired
    private SceneTokenService scenes;
    @Autowired
    private MemoryStorage storage;
    @Autowired
    private PublicRateLimitFilter rateLimit;
    @LocalServerPort
    private int port;

    private HttpTestClient api;
    private UUID casaId;
    private UUID azulId;
    private String casaAdmin;
    private String azulAdmin;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        storage.objects.clear();
        storage.failing = false;
        rateLimit.reset(); // every test runs from the same loopback address, so budgets must not carry over
        api = new HttpTestClient(port);
        casaId = restaurant("casa-verde", "Casa Verde");
        azulId = restaurant("casa-azul", "Casa Azul");
        casaAdmin = token(casaId, "ADMIN");
        azulAdmin = token(azulId, "ADMIN");
    }

    // ----------------------------------------------------------------------------------- the menu

    @Test
    void aValidSceneReturnsTheIdentityTheVersionAnEtagAndOnlyAvailableCatalogItems() {
        Seeded casa = seedCasaMenu();

        Response menu = api.get(menuPath(casa.scene));

        assertThat(menu.status()).as(menu.body()).isEqualTo(200);
        assertThat(menu.header("Content-Type")).startsWith("application/json");
        assertThat(menu.<String>json("$.restaurant.name")).isEqualTo("Casa Verde");
        assertThat(menu.<String>json("$.restaurant.slug")).isEqualTo("casa-verde");
        assertThat(menu.<String>json("$.table.label")).isEqualTo("Table 7");
        assertThat(menu.<String>json("$.chair.label")).isEqualTo("Chair 01");
        long version = menuVersion(casaId);
        assertThat(version).isPositive();
        assertThat(menu.<Number>json("$.menuVersion").longValue()).isEqualTo(version);
        assertThat(menu.header("ETag")).matches("\"" + version + "-[0-9a-f]{8}\"");
        assertThat(menu.header("Cache-Control")).isEqualTo("no-cache");
        assertThat(menu.header("X-Content-Type-Options")).isEqualTo("nosniff");

        assertThat(menu.<List<String>>json("$.categories[*].name")).containsExactly("Mains");
        assertThat(menu.<List<String>>json("$.categories[0].products[*].name")).containsExactly("Sisig", "Adobo");
        assertThat(menu.<Number>json("$.categories[0].products[0].priceCentavos").longValue()).isEqualTo(18_000L);
        assertThat(menu.<String>json("$.categories[0].products[0].currency")).isEqualTo("PHP");
        assertThat(menu.<List<String>>json("$.categories[0].products[0].modifierGroups[0].options[*].name"))
                .containsExactly("Plain", "Garlic");
        assertThat(menu.body()).doesNotContain("Sold out").doesNotContain("Secret category")
                .doesNotContain("Unavailable rice");
    }

    @Test
    void imageUrlsAreTiedToTheSameSceneAndNothingInternalIsExposed() {
        Seeded casa = seedCasaMenu();

        Response menu = api.get(menuPath(casa.scene));

        assertThat(menu.<String>json("$.categories[0].products[0].imageUrl"))
                .isEqualTo("/api/public/v1/tables/" + casa.scene + "/product-images/" + casa.imageId);
        assertThat(menu.<Object>json("$.categories[0].products[1].imageUrl")).isNull();
        assertThat(menu.body()).doesNotContain(casaId.toString()).doesNotContain(casa.tableId.toString())
                .doesNotContain("restaurants/").doesNotContain("objectKey").doesNotContain("object_key")
                .doesNotContain("minio").doesNotContain("secret").doesNotContain(".png");
    }

    @Test
    void theMenuOfOneSceneNeverContainsAnotherRestaurantsItems() {
        Seeded casa = seedCasaMenu();
        String azulCategory = createCategory(azulAdmin, "Azul mains", true);
        createProduct(azulAdmin, product(azulCategory, "Azul dish", 100, true, null));
        String azulTable = createTable(azulAdmin, "Table 1");
        String azulScene = sceneOf(azulTable, azulId);

        Response azul = api.get(menuPath(azulScene));
        Response casaMenu = api.get(menuPath(casa.scene));

        assertThat(azul.<List<String>>json("$.categories[*].name")).containsExactly("Azul mains");
        assertThat(azul.<String>json("$.restaurant.name")).isEqualTo("Casa Azul");
        assertThat(azul.body()).doesNotContain("Sisig").doesNotContain("Casa Verde");
        assertThat(casaMenu.body()).doesNotContain("Azul dish").doesNotContain("Casa Azul");
    }

    @Test
    void aRestaurantWithNoMenuYetReturnsAnEmptyMenuAtVersionZero() {
        String scene = sceneOf(createTable(casaAdmin, "Table 1"), casaId);

        Response menu = api.get(menuPath(scene));

        assertThat(menu.status()).isEqualTo(200);
        assertThat(menu.<Number>json("$.menuVersion").longValue()).isZero();
        assertThat(menu.<List<Object>>json("$.categories")).isEmpty();
        assertThat(menu.header("ETag")).startsWith("\"0-");
    }

    // ------------------------------------------------------------------------------ version and ETag

    @Test
    void popularityChangesTheEtagAndPublicMetadataWithoutChangingTheCheckoutMenuVersion() {
        Seeded casa = seedCasaMenu();
        Response before = api.get(menuPath(casa.scene));
        long version = before.<Number>json("$.menuVersion").longValue();
        jdbc.update("update products set chef_recommended_on = ? where id = ?::uuid",
                LocalDate.now(ZoneId.of("Asia/Manila")), casa.sisigId);
        seedOrderedQuantity(casaId, casa.tableId, casa.sisigId, 4, Instant.parse("2026-11-29T08:00:00Z"));

        Response after = api.get(menuPath(casa.scene), Map.of("If-None-Match", before.header("ETag")));

        assertThat(after.status()).isEqualTo(200);
        assertThat(after.<Number>json("$.menuVersion").longValue()).isEqualTo(version);
        assertThat(after.header("ETag")).isNotEqualTo(before.header("ETag"));
        assertThat(after.<Number>json("$.categories[0].products[0].mostOrderedRank").intValue()).isEqualTo(1);
        assertThat(after.<Boolean>json("$.categories[0].products[0].chefRecommended")).isTrue();
        assertThat(after.body()).doesNotContain("orderedQuantity").doesNotContain("revenue");
    }

    @Test
    void readingNeverChangesTheVersionAndACatalogMutationAlwaysDoes() {
        Seeded casa = seedCasaMenu();
        Response first = api.get(menuPath(casa.scene));
        for (int i = 0; i < 5; i++) {
            api.get(menuPath(casa.scene));
        }
        Response again = api.get(menuPath(casa.scene));

        assertThat(again.header("ETag")).isEqualTo(first.header("ETag"));
        assertThat(menuVersion(casaId)).isEqualTo(first.<Number>json("$.menuVersion").longValue());

        Response toggled = api.staff("PATCH", PRODUCTS + "/" + casa.sisigId + "/availability", casaAdmin,
                Map.of("available", false));
        assertThat(toggled.status()).as(toggled.body()).isEqualTo(200);

        Response after = api.get(menuPath(casa.scene));
        assertThat(after.<Number>json("$.menuVersion").longValue())
                .isEqualTo(first.<Number>json("$.menuVersion").longValue() + 1);
        assertThat(after.header("ETag")).isNotEqualTo(first.header("ETag"));
        assertThat(after.<List<String>>json("$.categories[0].products[*].name")).containsExactly("Adobo");
    }

    @Test
    void aMatchingIfNoneMatchGetsA304UntilTheCatalogChanges() {
        Seeded casa = seedCasaMenu();
        String etag = api.get(menuPath(casa.scene)).header("ETag");

        Response notModified = api.get(menuPath(casa.scene), Map.of("If-None-Match", etag));
        Response weak = api.get(menuPath(casa.scene), Map.of("If-None-Match", "W/" + etag));
        Response stale = api.get(menuPath(casa.scene), Map.of("If-None-Match", "\"0-00000000\""));

        assertThat(notModified.status()).isEqualTo(304);
        assertThat(notModified.body()).isEmpty();
        assertThat(notModified.header("ETag")).isEqualTo(etag);
        assertThat(weak.status()).isEqualTo(304);
        assertThat(stale.status()).isEqualTo(200);

        api.staff("PATCH", PRODUCTS + "/" + casa.sisigId + "/availability", casaAdmin, Map.of("available", false));
        assertThat(api.get(menuPath(casa.scene), Map.of("If-None-Match", etag)).status()).isEqualTo(200);
    }

    @Test
    void renamingTheTableOrRestaurantChangesTheEtagSoACachedMenuNeverShowsAStaleLabel() {
        Seeded casa = seedCasaMenu();
        Response before = api.get(menuPath(casa.scene));

        api.staff("PATCH", TABLES + "/" + casa.tableId, casaAdmin, Map.of("label", "Terrace 2"));
        Response renamed = api.get(menuPath(casa.scene), Map.of("If-None-Match", before.header("ETag")));

        assertThat(renamed.status()).isEqualTo(200);
        assertThat(renamed.<String>json("$.table.label")).isEqualTo("Terrace 2");
        assertThat(renamed.<Number>json("$.menuVersion").longValue())
                .isEqualTo(before.<Number>json("$.menuVersion").longValue());
        assertThat(renamed.header("ETag")).isNotEqualTo(before.header("ETag"));
    }

    // ------------------------------------------------------------------- the restaurant's own settings on the menu

    @Test
    void theRestaurantBlockCarriesItsLogoOnThisSceneAndTodaysPublishedHours() {
        Seeded casa = seedCasaMenu();
        UUID logo = seedImage(casaId);
        saveSettings(casaAdmin, "Casa Verde", logo, window(today(), "00:00", "24:00"));

        Response menu = api.get(menuPath(casa.scene));

        assertThat(menu.status()).as(menu.body()).isEqualTo(200);
        assertThat(menu.<String>json("$.restaurant.logoUrl"))
                .isEqualTo("/api/public/v1/tables/" + casa.scene + "/product-images/" + logo);
        assertThat(menu.<String>json("$.hours.timeZone")).isEqualTo("Asia/Manila");
        assertThat(menu.<Boolean>json("$.hours.openNow")).isTrue();
        assertThat(menu.<List<String>>json("$.hours.today[*].opensAt")).containsExactly("00:00");
        assertThat(menu.<List<String>>json("$.hours.today[*].closesAt")).containsExactly("24:00");
        assertThat(menu.<Boolean>json("$.ordering.acceptingOrders")).isTrue();
        assertThat((Object) menu.json("$.ordering.message")).isNull();

        Response image = api.get(imagePath(casa.scene, logo.toString()));
        assertThat(image.status()).as("the logo is served by the route the diner already uses").isEqualTo(200);
        assertThat(image.bytes()).isEqualTo(PNG_BYTES);
        assertThat(menu.body()).doesNotContain("restaurants/").doesNotContain(casaId.toString());
    }

    @Test
    void aRestaurantWithoutALogoOrHoursPublishesNeitherAndIsStillOrderable() {
        Seeded casa = seedCasaMenu();

        Response menu = api.get(menuPath(casa.scene));

        assertThat((Object) menu.json("$.restaurant.logoUrl")).isNull();
        assertThat(menu.<Boolean>json("$.hours.openNow")).isFalse();
        assertThat(menu.<List<Object>>json("$.hours.today")).isEmpty();
        assertThat(menu.<Boolean>json("$.ordering.acceptingOrders"))
                .as("hours are informational; they never stop ordering").isTrue();
    }

    @Test
    void onlyTodaysWindowsAreEverPublishedToADiner() {
        Seeded casa = seedCasaMenu();
        int tomorrow = today() % 7 + 1;
        saveSettings(casaAdmin, "Casa Verde", null,
                window(today(), "11:00", "14:00") + "," + window(tomorrow, "08:00", "10:00"));

        Response menu = api.get(menuPath(casa.scene));

        assertThat(menu.<List<String>>json("$.hours.today[*].opensAt")).containsExactly("11:00");
        assertThat(menu.body()).doesNotContain("08:00").doesNotContain("dayOfWeek");
    }

    @Test
    void pausingOrderingIsPublishedOnTheMenuAndChangesTheEtagWithoutTouchingTheMenuVersion() {
        Seeded casa = seedCasaMenu();
        Response before = api.get(menuPath(casa.scene));

        assertThat(api.staff("POST", SETTINGS + "/ordering/pause", casaAdmin,
                Map.of("note", "We're catching up on orders.")).status()).isEqualTo(200);
        Response paused = api.get(menuPath(casa.scene), Map.of("If-None-Match", before.header("ETag")));

        assertThat(paused.status()).as("a cached menu must never hide a pause").isEqualTo(200);
        assertThat(paused.header("ETag")).isNotEqualTo(before.header("ETag"));
        assertThat(paused.<Number>json("$.menuVersion").longValue())
                .isEqualTo(before.<Number>json("$.menuVersion").longValue());
        assertThat(paused.<Boolean>json("$.ordering.acceptingOrders")).isFalse();
        assertThat(paused.<String>json("$.ordering.message")).isEqualTo("We're catching up on orders.");
        assertThat(paused.<List<String>>json("$.categories[0].products[*].name"))
                .as("the menu itself stays fully readable").containsExactly("Sisig", "Adobo");

        api.staff("POST", SETTINGS + "/ordering/pause", casaAdmin, Map.of("note", "Back at 9pm."));
        Response reworded = api.get(menuPath(casa.scene), Map.of("If-None-Match", paused.header("ETag")));
        assertThat(reworded.status()).as("a reworded message is a new menu too").isEqualTo(200);
        assertThat(reworded.<String>json("$.ordering.message")).isEqualTo("Back at 9pm.");

        api.staff("POST", SETTINGS + "/ordering/resume", casaAdmin, null);
        Response resumed = api.get(menuPath(casa.scene));
        assertThat(resumed.<Boolean>json("$.ordering.acceptingOrders")).isTrue();
        assertThat(resumed.header("ETag")).isEqualTo(before.header("ETag"));
    }

    @Test
    void theLogoAndTodaysHoursArePartOfTheMenusIdentity() {
        Seeded casa = seedCasaMenu();
        UUID logo = seedImage(casaId);
        String plain = api.get(menuPath(casa.scene)).header("ETag");

        saveSettings(casaAdmin, "Casa Verde", logo, "");
        String withLogo = api.get(menuPath(casa.scene)).header("ETag");
        saveSettings(casaAdmin, "Casa Verde", logo, window(today(), "11:00", "14:00"));
        String withHours = api.get(menuPath(casa.scene)).header("ETag");
        saveSettings(casaAdmin, "Casa Verde", logo, window(today(), "11:00", "15:00"));
        String laterClose = api.get(menuPath(casa.scene)).header("ETag");

        assertThat(List.of(plain, withLogo, withHours, laterClose)).doesNotHaveDuplicates();
        assertThat(api.get(menuPath(casa.scene), Map.of("If-None-Match", laterClose)).status())
                .as("nothing changed since that ETag").isEqualTo(304);
    }

    @Test
    void renamingTheRestaurantFromItsOwnSettingsReachesTheDiner() {
        Seeded casa = seedCasaMenu();
        Response before = api.get(menuPath(casa.scene));

        saveSettings(casaAdmin, "Casa Verde Kitchen", null, "");

        Response renamed = api.get(menuPath(casa.scene), Map.of("If-None-Match", before.header("ETag")));
        assertThat(renamed.status()).isEqualTo(200);
        assertThat(renamed.<String>json("$.restaurant.name")).isEqualTo("Casa Verde Kitchen");
        assertThat(renamed.<String>json("$.restaurant.slug")).as("the slug never moves").isEqualTo("casa-verde");
    }

    @Test
    void aNotModifiedAnswerStillRequiresAValidScene() {
        Response response = api.get(menuPath(randomScene()), Map.of("If-None-Match", "\"1-abcdef01\""));

        assertThat(response.status()).isEqualTo(404);
    }

    // ----------------------------------------------------------------- one indistinguishable failure

    @Test
    void aDisabledChairReturnsFriendlyPublicContextWithoutTechnicalDetails() {
        String tableId = createTable(casaAdmin, "Table 01");
        String scene = sceneOf(tableId, casaId);
        jdbc.update("update dining_chairs set ordering_enabled = false where table_id = ?::uuid", tableId);

        Response response = api.get(menuPath(scene));

        assertThat(response.status()).isEqualTo(423);
        assertThat(new String(Base64.getUrlDecoder().decode(response.header("X-QuickDish-Table-Label")),
                java.nio.charset.StandardCharsets.UTF_8)).isEqualTo("Table 01");
        assertThat(new String(Base64.getUrlDecoder().decode(response.header("X-QuickDish-Chair-Label")),
                java.nio.charset.StandardCharsets.UTF_8)).isEqualTo("Chair 01");
        assertThat(response.<String>json("$.tableLabel")).isEqualTo("Table 01");
        assertThat(response.<String>json("$.chairLabel")).isEqualTo("Chair 01");
        assertThat(response.<String>json("$.message"))
                .isEqualTo("Ordering is unavailable for Table 01 · Chair 01. Please ask a staff member for assistance.");
        assertThat(response.body()).doesNotContain("token", "database", "disabled", casaId.toString());
    }

    @Test
    void invalidMalformedExpiredInactiveRotatedAndForeignScenesAllGetTheSameNotFound() {
        Seeded casa = seedCasaMenu();
        String expired = sceneOf(createTable(casaAdmin, "Expired"), casaId);
        jdbc.update("update dining_chairs set scene_token_issued_at = now() - interval '2 days', "
                + "scene_token_expires_at = now() - interval '1 minute' "
                + "where table_id = (select id from dining_tables where label = 'Expired')");
        String inactive = sceneOf(createTable(casaAdmin, "Inactive"), casaId);
        api.staff("PATCH", TABLES + "/" + tableIdByLabel("Inactive"), casaAdmin, Map.of("active", false));
        String rotatedTable = createTable(casaAdmin, "Rotated");
        String rotated = sceneOf(rotatedTable, casaId);
        api.staff("POST", TABLES + "/" + rotatedTable + "/regenerate-token", casaAdmin, null);
        UUID closedId = restaurant("casa-closed", "Casa Closed");
        String closed = sceneOf(createTable(token(closedId, "ADMIN"), "Table 1"), closedId);
        jdbc.update("update restaurants set active = false where id = ?", closedId);
        String neverIssued = randomScene();
        String foreign = flipLastCharacter(casa.scene);

        List<String> scenes = List.of(expired, inactive, rotated, closed, neverIssued, foreign,
                "short", "x".repeat(40), "A".repeat(31) + "%21", "a.b.c", "A".repeat(2000));
        List<Response> failures = new ArrayList<>();
        for (String scene : scenes) {
            failures.add(api.get(menuPath(scene)));
        }
        failures.add(api.get(imagePath(casa.scene, UUID.randomUUID().toString())));
        failures.add(api.get(imagePath(randomScene(), casa.imageId.toString())));
        failures.add(api.get(imagePath(rotated, casa.imageId.toString())));

        Response reference = failures.get(0);
        for (Response failure : failures) {
            assertThat(failure.status()).as(failure.body()).isEqualTo(404);
            assertThat(failure.header("Content-Type")).startsWith("application/problem+json");
            assertThat(failure.<String>json("$.type")).isEqualTo(reference.<String>json("$.type"));
            assertThat(failure.<String>json("$.title")).isEqualTo(reference.<String>json("$.title"));
            assertThat(failure.<String>json("$.detail")).isEqualTo(reference.<String>json("$.detail"));
            assertThat(failure.<Number>json("$.status").intValue()).isEqualTo(404);
            assertThat(failure.header("Cache-Control")).isEqualTo(reference.header("Cache-Control"));
            assertThat(failure.header("Set-Cookie")).isEmpty();
            assertThat(failure.body()).doesNotContain("expired").doesNotContain("inactive")
                    .doesNotContain("rotated").doesNotContain("Casa Verde");
        }
    }

    @Test
    void theScenesOfRotatedAndExpiredTablesAreRejectedButTheCurrentOneWorks() {
        String tableId = createTable(casaAdmin, "Table 1");
        String oldScene = sceneOf(tableId, casaId);
        assertThat(api.get(menuPath(oldScene)).status()).isEqualTo(200);

        api.staff("POST", TABLES + "/" + tableId + "/regenerate-token", casaAdmin, null);

        assertThat(api.get(menuPath(oldScene)).status()).isEqualTo(404);
        assertThat(api.get(menuPath(sceneOf(tableId, casaId))).status()).isEqualTo(200);
    }

    // --------------------------------------------------------------------------------- rate limiting

    @Test
    void repeatedFailuresForOneTokenFromOneClientAreAnswered429WithoutDisclosure() {
        Seeded casa = seedCasaMenu();
        String guessWithRealPrefix = flipLastCharacter(casa.scene);
        String guessRandom = randomScene();

        List<Response> prefixAttempts = repeat(menuPath(guessWithRealPrefix), 7);
        List<Response> randomAttempts = repeat(menuPath(guessRandom), 7);

        for (List<Response> attempts : List.of(prefixAttempts, randomAttempts)) {
            assertThat(attempts.subList(0, 5)).extracting(Response::status).containsOnly(404);
            assertThat(attempts.subList(5, 7)).extracting(Response::status).containsOnly(429);
        }
        Response blocked = prefixAttempts.get(5);
        Response blockedRandom = randomAttempts.get(5);
        assertThat(blocked.header("Content-Type")).startsWith("application/problem+json");
        assertThat(Long.parseLong(blocked.header("Retry-After"))).isBetween(1L, 600L);
        assertThat(blocked.<String>json("$.type")).isEqualTo(blockedRandom.<String>json("$.type"));
        assertThat(blocked.<String>json("$.title")).isEqualTo(blockedRandom.<String>json("$.title"));
        assertThat(blocked.<String>json("$.detail")).isEqualTo(blockedRandom.<String>json("$.detail"));
        assertThat(blocked.body()).doesNotContain("Casa Verde").doesNotContain("127.0.0.1");
    }

    @Test
    void distinctGuessedTokensFromOneClientAreThrottledAtThirtyFailuresAndValidScansNeverConsumeBudget() {
        Seeded casa = seedCasaMenu();
        for (int i = 0; i < 40; i++) {
            assertThat(api.get(menuPath(casa.scene)).status()).as("valid scan %d", i).isEqualTo(200);
        }
        List<Response> guesses = new ArrayList<>();
        for (int i = 0; i < 33; i++) {
            guesses.add(api.get(menuPath(i % 2 == 0 ? randomScene() : "malformed-" + i)));
        }
        assertThat(guesses.subList(0, 30)).as("the first 30 distinct guesses").extracting(Response::status)
                .containsOnly(404);
        assertThat(guesses.subList(30, 33)).extracting(Response::status).containsOnly(429);
        Response blocked = guesses.get(30);
        assertThat(blocked.header("Content-Type")).startsWith("application/problem+json");
        assertThat(Long.parseLong(blocked.header("Retry-After"))).isBetween(1L, 300L);
        assertThat(blocked.body()).doesNotContain("Casa Verde").doesNotContain("127.0.0.1");
        Response realScene = api.get(menuPath(casa.scene));
        assertThat(realScene.status()).as("the client is blocked, whatever it asks for").isEqualTo(429);
        assertThat(realScene.<String>json("$.detail")).isEqualTo(blocked.<String>json("$.detail"));
        assertThat(realScene.<String>json("$.type")).isEqualTo(blocked.<String>json("$.type"));
    }

    @Test
    void aSpoofedForwardingHeaderCannotEscapeTheLimit() {
        String guess = randomScene();
        repeat(menuPath(guess), 5);

        Response spoofed = api.get(menuPath(guess), Map.of("X-Forwarded-For", "198.51.100.9",
                "Forwarded", "for=198.51.100.10", "X-Real-IP", "198.51.100.11"));

        assertThat(spoofed.status()).isEqualTo(429);
    }

    @Test
    void failuresForOtherTokensAndSuccessfulScansAreNeverPenalised() {
        Seeded casa = seedCasaMenu();
        repeat(menuPath(randomScene()), 5);

        assertThat(api.get(menuPath(randomScene())).status()).isEqualTo(404);
        for (int i = 0; i < 12; i++) {
            assertThat(api.get(menuPath(casa.scene)).status()).isEqualTo(200);
        }
    }

    @Test
    void anImageMissFromAValidSceneIsNotCountedAgainstTheScene() {
        Seeded casa = seedCasaMenu();

        for (int i = 0; i < 8; i++) {
            assertThat(api.get(imagePath(casa.scene, UUID.randomUUID().toString())).status()).isEqualTo(404);
        }

        assertThat(api.get(menuPath(casa.scene)).status()).isEqualTo(200);
    }

    @Test
    void sceneTokensNeverReachTheLogs(CapturedOutput output) {
        String guess = randomScene();
        repeat(menuPath(guess), 7);

        assertThat(output.getAll()).doesNotContain(guess);
    }

    // --------------------------------------------------------------------------------------- images

    @Test
    void streamsTheImageThroughTheStoreWithTheStoredTypeCachingAndNosniff() {
        Seeded casa = seedCasaMenu();

        Response image = api.get(imagePath(casa.scene, casa.imageId.toString()));

        assertThat(image.status()).isEqualTo(200);
        assertThat(image.bytes()).isEqualTo(PNG_BYTES);
        assertThat(image.header("Content-Type")).isEqualTo("image/png");
        assertThat(image.header("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(image.header("Cache-Control")).isEqualTo(CACHE_IMMUTABLE);
        // The length is not taken from stored metadata; the server may still declare the real one.
        assertThat(image.header("Content-Length")).isIn("", String.valueOf(PNG_BYTES.length));
        assertThat(image.header("Set-Cookie")).isEmpty();
    }

    @Test
    void aStoredSizeThatDisagreesWithTheObjectNeverMalformsTheResponse() {
        Seeded casa = seedCasaMenu();
        for (long recordedSize : new long[] {3, 100_000}) {
            jdbc.update("update product_images set size_bytes = ? where id = ?", recordedSize, casa.imageId);
            Response image = api.get(imagePath(casa.scene, casa.imageId.toString()));
            assertThat(image.status()).as("recorded size %d", recordedSize).isEqualTo(200);
            assertThat(image.bytes()).as("the whole object, however big the metadata says it is")
                    .isEqualTo(PNG_BYTES);
            String declared = image.header("Content-Length");
            assertThat(declared).as("never the stored size").isNotEqualTo(String.valueOf(recordedSize));
            if (!declared.isEmpty()) {
                assertThat(declared).isEqualTo(String.valueOf(PNG_BYTES.length));
            }
        }
    }

    @Test
    void anotherRestaurantsImageIsNotFoundThroughThisScene() {
        Seeded casa = seedCasaMenu();
        UUID azulImage = seedImage(azulId);
        UUID missing = UUID.randomUUID();

        Response foreign = api.get(imagePath(casa.scene, azulImage.toString()));
        Response absent = api.get(imagePath(casa.scene, missing.toString()));

        assertThat(foreign.status()).isEqualTo(404);
        assertThat(foreign.<String>json("$.detail")).isEqualTo(absent.<String>json("$.detail"));
        assertThat(foreign.bytes()).isNotEqualTo(PNG_BYTES);
        assertThat(foreign.header("Content-Type")).startsWith("application/problem+json");
    }

    @Test
    void aMissingObjectOrANonUuidImageIdIsTheSameNotFound() {
        Seeded casa = seedCasaMenu();
        storage.objects.clear();

        Response objectGone = api.get(imagePath(casa.scene, casa.imageId.toString()));
        Response notAnId = api.get(imagePath(casa.scene, "not-a-uuid"));

        assertThat(objectGone.status()).isEqualTo(404);
        assertThat(notAnId.status()).isEqualTo(404);
        assertThat(objectGone.<String>json("$.detail")).isEqualTo(notAnId.<String>json("$.detail"));
    }

    @Test
    void aStorageOutageIsA503WithoutStorageDetails() {
        Seeded casa = seedCasaMenu();
        storage.failing = true;

        Response outage = api.get(imagePath(casa.scene, casa.imageId.toString()));

        assertThat(outage.status()).isEqualTo(503);
        assertThat(outage.header("Content-Type")).startsWith("application/problem+json");
        assertThat(outage.body()).doesNotContain("secret-host").doesNotContain("9000");
    }

    @Test
    void anImageOfARotatedSceneIsNoLongerServed() {
        Seeded casa = seedCasaMenu();
        api.staff("POST", TABLES + "/" + casa.tableId + "/regenerate-token", casaAdmin, null);

        assertThat(api.get(imagePath(casa.scene, casa.imageId.toString())).status()).isEqualTo(404);
        assertThat(api.get(imagePath(sceneOf(casa.tableId.toString(), casaId), casa.imageId.toString())).status())
                .isEqualTo(200);
    }

    // -------------------------------------------------------------------------------- route security

    @Test
    void onlyTheTwoPublicSceneRoutesAreOpenAndEverythingElseStillNeedsAToken() {
        Seeded casa = seedCasaMenu();
        String scene = casa.scene;
        List<String[]> closed = List.of(
                new String[] {"POST", menuPath(scene)},
                new String[] {"PUT", menuPath(scene)},
                new String[] {"DELETE", menuPath(scene)},
                new String[] {"POST", imagePath(scene, casa.imageId.toString())},
                new String[] {"GET", "/api/public/v1/tables/" + scene},
                new String[] {"GET", "/api/public/v1/tables/" + scene + "/menu/extra"},
                new String[] {"GET", "/api/public/v1/tables/" + scene + "/orders"},
                new String[] {"GET", "/api/public/v1/tables/" + scene + "/product-images"},
                new String[] {"GET", "/api/public/v1/tables/" + scene + "/product-images/a/b"},
                new String[] {"GET", "/api/public/v1/product-images/" + casa.imageId},
                new String[] {"GET", "/api/public/v1/tables"},
                new String[] {"GET", "/api/public/v1/anything"},
                new String[] {"GET", "/api/staff/v1/tables"},
                new String[] {"GET", "/api/internal/v1/unknown-but-guarded"});
        for (String[] route : closed) {
            Response response = api.send(route[0], route[1], null, null, Map.of());
            assertThat(response.status()).as(route[0] + " " + route[1]).isIn(401, 404, 403);
            assertThat(response.status()).as(route[0] + " " + route[1] + " must not be served").isNotEqualTo(200);
        }
        assertThat(api.get("/api/public/v1/tables/" + scene + "/orders").status()).isEqualTo(401);
        assertThat(api.get("/api/public/v1/product-images/" + casa.imageId).status()).isEqualTo(401);
        assertThat(api.send("POST", menuPath(scene), null, null, Map.of()).status()).isEqualTo(401);
    }

    // --------------------------------------------------------------------------------------- helpers

    private record Seeded(String scene, UUID tableId, UUID imageId, String sisigId) {
    }

    /**
     * A restaurant menu with: an available category with two available products (one with an image and a rice
     * group that has an unavailable option), a sold-out product, and an unavailable category.
     */
    private Seeded seedCasaMenu() {
        UUID imageId = seedImage(casaId);
        String mains = createCategory(casaAdmin, "Mains", true);
        String secret = createCategory(casaAdmin, "Secret category", false);
        Map<String, Object> rice = Map.of("name", "Rice", "minSelections", 1, "maxSelections", 1, "position", 0,
                "options", List.of(
                        Map.of("name", "Plain", "priceDeltaCentavos", 0, "position", 0, "available", true),
                        Map.of("name", "Garlic", "priceDeltaCentavos", 2500, "position", 1, "available", true),
                        Map.of("name", "Unavailable rice", "priceDeltaCentavos", 0, "position", 2,
                                "available", false)));
        Map<String, Object> sisig = product(mains, "Sisig", 18_000, true, imageId);
        sisig.put("position", 0);
        sisig.put("modifierGroups", List.of(rice));
        String sisigId = createProduct(casaAdmin, sisig);
        Map<String, Object> adobo = product(mains, "Adobo", 15_000, true, null);
        adobo.put("position", 1);
        createProduct(casaAdmin, adobo);
        createProduct(casaAdmin, product(mains, "Sold out", 10_000, false, null));
        createProduct(casaAdmin, product(secret, "In secret", 10_000, true, null));
        String tableId = createTable(casaAdmin, "Table 7");
        return new Seeded(sceneOf(tableId, casaId), UUID.fromString(tableId), imageId, sisigId);
    }

    private static Map<String, Object> product(String categoryId, String name, long price, boolean available,
            UUID imageId) {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("categoryId", categoryId);
        body.put("name", name);
        body.put("priceCentavos", price);
        body.put("position", 0);
        body.put("available", available);
        body.put("chefRecommended", false);
        body.put("taxTreatment", "VATABLE");
        body.put("statutoryDiscountEligible", true);
        body.put("modifierGroups", List.of());
        if (imageId != null) {
            body.put("imageId", imageId.toString());
        }
        return body;
    }

    private String createCategory(String token, String name, boolean available) {
        Response response = api.staff("POST", CATEGORIES, token,
                Map.of("name", name, "position", 0, "available", available));
        assertThat(response.status()).as(response.body()).isEqualTo(201);
        return response.json("$.id");
    }

    private String createProduct(String token, Map<String, Object> body) {
        Response response = api.staff("POST", PRODUCTS, token, body);
        assertThat(response.status()).as(response.body()).isEqualTo(201);
        return response.json("$.id");
    }

    private String createTable(String token, String label) {
        Response response = api.staff("POST", TABLES, token, Map.of("label", label));
        assertThat(response.status()).as(response.body()).isEqualTo(201);
        return response.json("$.id");
    }

    private UUID tenantOfTable(String tableId) {
        return jdbc.queryForObject("select restaurant_id from dining_tables where id = ?::uuid", UUID.class, tableId);
    }

    private String sceneOf(String tableId, UUID restaurantId) {
        UUID chairId = jdbc.queryForObject("""
                select id from dining_chairs
                where table_id = ?::uuid and archived_at is null
                order by display_order, id limit 1
                """, UUID.class, tableId);
        EncryptedValue stored = jdbc.queryForObject(
                "select scene_token_key_version, scene_token_nonce, scene_token_ciphertext "
                        + "from dining_chairs where id = ?",
                (rs, row) -> new EncryptedValue(rs.getInt(1), rs.getBytes(2), rs.getBytes(3)), chairId);
        assertThat(tenantOfTable(tableId)).isEqualTo(restaurantId);
        return scenes.open(stored, new TenantId(restaurantId), chairId);
    }

    private String tableIdByLabel(String label) {
        return jdbc.queryForObject("select id::text from dining_tables where label = ?", String.class, label);
    }

    private UUID seedImage(UUID restaurantId) {
        UUID id = UUID.randomUUID();
        String key = "restaurants/%s/products/%s.png".formatted(restaurantId, id);
        jdbc.update("insert into product_images (id, restaurant_id, object_key, content_type, size_bytes) "
                + "values (?, ?, ?, 'image/png', ?)", id, restaurantId, key, PNG_BYTES.length);
        storage.put(key, PNG_BYTES, "text/html");
        return id;
    }

    private List<Response> repeat(String path, int times) {
        return Stream.generate(() -> api.get(path)).limit(times).toList();
    }

    private static String menuPath(String scene) {
        return "/api/public/v1/tables/" + scene + "/menu";
    }

    private static String imagePath(String scene, String imageId) {
        return "/api/public/v1/tables/" + scene + "/product-images/" + imageId;
    }

    private static String randomScene() {
        byte[] bytes = new byte[24];
        new java.security.SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String flipLastCharacter(String scene) {
        char last = scene.charAt(scene.length() - 1);
        return scene.substring(0, scene.length() - 1) + (last == 'A' ? 'B' : 'A');
    }

    private long menuVersion(UUID restaurantId) {
        return jdbc.queryForObject(
                "select coalesce(max(version), 0) from restaurant_menu_versions where restaurant_id = ?", Long.class,
                restaurantId);
    }

    private void seedOrderedQuantity(UUID restaurantId, UUID tableId, String productId, int quantity,
            Instant createdAt) {
        KitchenFixtures.Seeded order = KitchenFixtures.order(jdbc, restaurantId, tableId, "Table 7", 99,
                "NEW", quantity * 100L, createdAt);
        jdbc.update("update products set available = false where id in "
                + "(select product_id from order_items where order_id = ?)", order.orderId());
        jdbc.update("insert into order_items (id, restaurant_id, order_id, position, product_id, product_name, "
                + "unit_price_centavos, quantity, note, line_total_centavos) values (?, ?, ?, 2, ?::uuid, "
                + "'Sisig', 100, ?, null, ?)", UUID.randomUUID(), restaurantId, order.orderId(), productId,
                quantity, quantity * 100L);
    }

    private UUID restaurant(String slug, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, ?, true)", id, slug, name);
        return id;
    }

    /** Today's ISO weekday in the one business zone, which is the day a diner's menu publishes. */
    private static int today() {
        return LocalDate.now(ZoneId.of("Asia/Manila")).getDayOfWeek().getValue();
    }

    private static String window(int dayOfWeek, String opensAt, String closesAt) {
        return "{\"dayOfWeek\":%d,\"opensAt\":\"%s\",\"closesAt\":\"%s\"}".formatted(dayOfWeek, opensAt, closesAt);
    }

    /** A whole-document save through the restaurant's own settings route, as an administrator would. */
    private void saveSettings(String token, String name, UUID logoImageId, String openingHours) {
        Response response = api.staff("PUT", SETTINGS, token,
                "{\"name\":\"%s\",\"logoImageId\":%s,\"openingHours\":[%s],\"paymentMethods\":null}".formatted(
                        name, logoImageId == null ? "null" : "\"" + logoImageId + "\"", openingHours));
        assertThat(response.status()).as(response.body()).isEqualTo(200);
    }

    private String token(UUID restaurantId, String... roles) {
        return StaffTestTokens.issueFor(jwtService, jdbc, restaurantId, List.of(roles));
    }
}
