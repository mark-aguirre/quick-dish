package ph.quickdish.api.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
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
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.catalog.ApiClient.Response;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.kitchen.KitchenFixtures;
import ph.quickdish.api.testing.StaffTestTokens;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
@Import(CatalogIT.StorageConfig.class)
class CatalogIT {
    private static final String CATEGORIES = "/api/staff/v1/categories";
    private static final String STATIONS = "/api/staff/v1/kitchen/stations";
    private static final String PRODUCTS = "/api/staff/v1/products";
    private static final long MAX_CENTAVOS = 100_000_000L;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @TestConfiguration(proxyBeanMethods = false)
    static class StorageConfig {
        @Bean
        @Primary
        InMemoryObjectStorage inMemoryObjectStorage() {
            return new InMemoryObjectStorage();
        }
    }

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private JwtService jwtService;
    @Autowired
    private CatalogService catalog;
    @Autowired
    private InMemoryObjectStorage storage;
    @Autowired
    private CategoryRepository categories;
    @Autowired
    private ProductRepository products;
    @Autowired
    private ModifierGroupRepository groups;
    @Autowired
    private ModifierOptionRepository options;
    @Autowired
    private ProductImageRepository images;
    @MockitoSpyBean
    private MenuVersions menuVersions;
    @LocalServerPort
    private int port;

    private final Map<UUID, String> seededKeys = new java.util.HashMap<>();
    private ApiClient api;
    private UUID casaId;
    private UUID azulId;
    private String casaAdmin;
    private String casaKitchen;
    private String azulAdmin;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        storage.reset();
        seededKeys.clear();
        api = new ApiClient(port);
        casaId = restaurant("casa-verde");
        azulId = restaurant("casa-azul");
        casaAdmin = token(casaId, "ADMIN");
        casaKitchen = token(casaId, "KITCHEN");
        azulAdmin = token(azulId, "ADMIN");
    }

    // ------------------------------------------------------------------------------- authorization

    @Test
    void everyStaffCatalogRouteRequiresAnAdminToken() {
        UUID any = UUID.randomUUID();
        List<String[]> routes = List.of(
                new String[] {"GET", CATEGORIES}, new String[] {"POST", CATEGORIES},
                new String[] {"GET", CATEGORIES + "/" + any}, new String[] {"PUT", CATEGORIES + "/" + any},
                new String[] {"DELETE", CATEGORIES + "/" + any},
                new String[] {"GET", PRODUCTS}, new String[] {"POST", PRODUCTS},
                new String[] {"GET", PRODUCTS + "/" + any}, new String[] {"PUT", PRODUCTS + "/" + any},
                new String[] {"DELETE", PRODUCTS + "/" + any},
                new String[] {"PATCH", PRODUCTS + "/" + any + "/availability"},
                new String[] {"POST", "/api/staff/v1/product-images"});

        for (String[] route : routes) {
            String label = route[0] + " " + route[1];
            assertThat(api.send(route[0], route[1], null, "{}").status()).as(label + " anonymous").isEqualTo(401);
            assertThat(api.send(route[0], route[1], casaKitchen, "{}").status()).as(label + " kitchen").isEqualTo(403);
            assertThat(api.send(route[0], route[1], "not-a-jwt", "{}").status()).as(label + " bad token").isEqualTo(401);
            assertThat(api.send(route[0], route[1], casaAdmin, "{}").status()).as(label + " admin")
                    .isNotIn(401, 403);
        }
    }

    @Test
    void aKitchenOnlyUserCannotChangeTheCatalog() {
        assertThat(api.send("POST", CATEGORIES, casaKitchen, category("Mains", 0, true)).status()).isEqualTo(403);
        assertThat(count("categories", casaId)).isZero();
        assertThat(menuVersion(casaId)).isZero();
    }

    @Test
    void theSecurityChainItselfRestrictsTheStaffCatalogPathsToAdmins() {
        // Nothing is mapped at these paths, so only the filter chain (not a controller annotation) can answer 401/403.
        for (String path : List.of("/api/staff/v1/categories/unmapped/deeper", "/api/staff/v1/products/unmapped/deeper",
                "/api/staff/v1/product-images/unmapped")) {
            assertThat(api.send("GET", path, null, null).status()).as(path + " anonymous").isEqualTo(401);
            assertThat(api.send("GET", path, casaKitchen, null).status()).as(path + " kitchen").isEqualTo(403);
            assertThat(api.send("GET", path, casaAdmin, null).status()).as(path + " admin").isEqualTo(404);
        }
    }

    @Test
    void theStaffUseCasesEnforceTheirOwnPermissionAndFailClosedWithoutATenant() {
        TenantId tenant = new TenantId(casaId);

        assertThatThrownBy(() -> TenantContext.runAs(tenant, () -> catalog.listCategories(0, 10)))
                .isInstanceOf(AuthenticationException.class);
        try {
            SecurityContextHolder.getContext().setAuthentication(
                    new TestingAuthenticationToken("kitchen", "n/a", "ROLE_KITCHEN"));
            assertThatThrownBy(() -> TenantContext.runAs(tenant, () -> catalog.listCategories(0, 10)))
                    .isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> TenantContext.runAs(tenant, () -> {
                catalog.deleteProduct(UUID.randomUUID());
                return null;
            }))
                    .isInstanceOf(AccessDeniedException.class);
            // A role name is not a permission: the service is guarded by the authority the matrix derives from
            // the role, so a token carrying only ROLE_ADMIN reaches nothing either.
            SecurityContextHolder.getContext().setAuthentication(
                    new TestingAuthenticationToken("admin", "n/a", "ROLE_ADMIN"));
            assertThatThrownBy(() -> TenantContext.runAs(tenant, () -> catalog.listCategories(0, 10)))
                    .isInstanceOf(AccessDeniedException.class);
            SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("admin", "n/a",
                    "ROLE_ADMIN", "PERM_CATALOG_READ", "PERM_CATALOG_WRITE"));
            assertThat(TenantContext.runAs(tenant, () -> catalog.listCategories(0, 10)).items()).isEmpty();
            assertThatThrownBy(() -> catalog.listCategories(0, 10))
                    .isInstanceOf(TenantContext.MissingTenantException.class);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void requestBodiesRejectUnknownProperties() {
        Map<String, Object> body = category("Mains", 0, true);
        body.put("restaurantId", azulId.toString());

        Response response = api.send("POST", CATEGORIES, casaAdmin, body);

        assertThat(response.status()).isEqualTo(400);
        assertThat(count("categories", casaId)).isZero();
        assertThat(count("categories", azulId)).isZero();
    }

    // -------------------------------------------------------------------------------- categories

    @Test
    void categoriesAreOrderedByPositionThenCreationAndDuplicatePositionsAreAllowed() {
        String drinks = createCategory(casaAdmin, "Drinks", 1);
        String mains = createCategory(casaAdmin, "Mains", 0);
        String desserts = createCategory(casaAdmin, "Desserts", 1);
        String starters = createCategory(casaAdmin, "Starters", 0);

        Response list = api.get(CATEGORIES, casaAdmin);

        assertThat(list.status()).isEqualTo(200);
        assertThat(list.<List<String>>json("$.items[*].id")).containsExactly(mains, starters, drinks, desserts);
        assertThat(list.<Integer>json("$.page")).isZero();
        assertThat(list.<Integer>json("$.size")).isEqualTo(50);
        assertThat(list.<Integer>json("$.totalElements")).isEqualTo(4);
    }

    @Test
    void listsArePagedWithBoundedSizes() {
        for (int i = 0; i < 5; i++) {
            createCategory(casaAdmin, "Category " + i, i);
        }

        Response second = api.get(CATEGORIES + "?page=1&size=2", casaAdmin);

        assertThat(second.status()).isEqualTo(200);
        assertThat(second.<List<String>>json("$.items[*].name")).containsExactly("Category 2", "Category 3");
        assertThat(second.<Integer>json("$.totalElements")).isEqualTo(5);
        assertThat(second.<Integer>json("$.totalPages")).isEqualTo(3);
        for (String bad : List.of("size=0", "size=101", "page=-1", "size=abc")) {
            assertThat(api.get(CATEGORIES + "?" + bad, casaAdmin).status()).as(bad).isEqualTo(400);
            assertThat(api.get(PRODUCTS + "?" + bad, casaAdmin).status()).as(bad).isEqualTo(400);
        }
    }

    @Test
    void categoryNamesAreTrimmedAndValidated() {
        Response created = api.send("POST", CATEGORIES, casaAdmin, category("  Mains  ", 0, true));
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.<String>json("$.name")).isEqualTo("Mains");
        assertThat(created.header("Location")).isEqualTo(CATEGORIES + "/" + created.json("$.id"));

        for (String name : List.of("", "   ", "x".repeat(81), "Tab\there", "Bell\u0007")) {
            assertThat(api.send("POST", CATEGORIES, casaAdmin, category(name, 0, true)).status())
                    .as("name %s", name.length()).isEqualTo(400);
        }
        Map<String, Object> negative = category("Mains", -1, true);
        assertThat(api.send("POST", CATEGORIES, casaAdmin, negative).status()).isEqualTo(400);
        Map<String, Object> missingAvailability = category("Mains", 0, true);
        missingAvailability.remove("available");
        assertThat(api.send("POST", CATEGORIES, casaAdmin, missingAvailability).status()).isEqualTo(400);
        assertThat(count("categories", casaId)).isEqualTo(1);
    }

    @Test
    void categoriesCanBeReadUpdatedAndSoftDeleted() {
        String id = createCategory(casaAdmin, "Mains", 0);

        Response updated = api.send("PUT", CATEGORIES + "/" + id, casaAdmin, category("Big plates", 4, false));
        assertThat(updated.status()).isEqualTo(200);
        assertThat(updated.<String>json("$.name")).isEqualTo("Big plates");
        assertThat(updated.<Integer>json("$.position")).isEqualTo(4);
        assertThat(updated.<Boolean>json("$.available")).isFalse();
        assertThat(api.get(CATEGORIES + "/" + id, casaAdmin).<String>json("$.name")).isEqualTo("Big plates");

        assertThat(api.send("DELETE", CATEGORIES + "/" + id, casaAdmin, null).status()).isEqualTo(204);
        assertThat(api.get(CATEGORIES + "/" + id, casaAdmin).status()).isEqualTo(404);
        assertThat(api.send("DELETE", CATEGORIES + "/" + id, casaAdmin, null).status()).isEqualTo(404);
        assertThat(api.send("PUT", CATEGORIES + "/" + id, casaAdmin, category("Again", 0, true)).status())
                .isEqualTo(404);
        assertThat(api.get(CATEGORIES, casaAdmin).<List<Object>>json("$.items")).isEmpty();
        // The row is kept: a soft delete, so products that still point at it stay valid.
        assertThat(jdbc.queryForObject("select deleted_at is not null from categories where id = ?::uuid",
                Boolean.class, id)).isTrue();
    }

    @Test
    void aCategoryWithLiveProductsCannotBeDeleted() {
        String category = createCategory(casaAdmin, "Mains", 0);
        String product = createProduct(casaAdmin, product(category, "Sisig", 18_000));
        long before = menuVersion(casaId);

        Response blocked = api.send("DELETE", CATEGORIES + "/" + category, casaAdmin, null);

        assertThat(blocked.status()).isEqualTo(409);
        assertThat(menuVersion(casaId)).isEqualTo(before);
        assertThat(api.send("DELETE", PRODUCTS + "/" + product, casaAdmin, null).status()).isEqualTo(204);
        assertThat(api.send("DELETE", CATEGORIES + "/" + category, casaAdmin, null).status()).isEqualTo(204);
    }

    @Test
    void aCategoryCarriesTheKitchenStationItIsRoutedToAndAWriteThatOmitsItClearsIt() {
        String station = createStation(casaAdmin, "Bar");
        Map<String, Object> assigned = category("Drinks", 0, true);
        assigned.put("stationId", station);

        Response created = api.send("POST", CATEGORIES, casaAdmin, assigned);

        assertThat(created.status()).isEqualTo(201);
        String id = created.json("$.id");
        assertThat(created.<String>json("$.stationId")).isEqualTo(station);
        assertThat(created.<String>json("$.stationName")).isEqualTo("Bar");
        assertThat(api.get(CATEGORIES + "/" + id, casaAdmin).<String>json("$.stationName")).isEqualTo("Bar");
        assertThat(api.get(CATEGORIES, casaAdmin).<List<String>>json("$.items[*].stationName"))
                .as("the list is self-describing, so a console need not resolve the name itself")
                .containsExactly("Bar");

        // A whole-document replace: a write that sends the station keeps it, and one that omits it clears it.
        Map<String, Object> renamed = category("Cold drinks", 0, true);
        renamed.put("stationId", station);
        assertThat(api.send("PUT", CATEGORIES + "/" + id, casaAdmin, renamed).<String>json("$.stationId"))
                .isEqualTo(station);
        Response cleared = api.send("PUT", CATEGORIES + "/" + id, casaAdmin, category("Cold drinks", 0, true));
        assertThat(cleared.status()).isEqualTo(200);
        assertThat((Object) cleared.json("$.stationId")).isNull();
        assertThat((Object) cleared.json("$.stationName")).isNull();
    }

    @Test
    void aCategoryCannotBeRoutedToAnotherRestaurantsOrARemovedStation() {
        String foreign = createStation(azulAdmin, "Azul bar");
        String removed = createStation(casaAdmin, "Old bar");
        assertThat(api.send("DELETE", STATIONS + "/" + removed, casaAdmin, null).status()).isEqualTo(204);

        for (String stationId : List.of(foreign, removed, UUID.randomUUID().toString())) {
            Map<String, Object> body = category("Drinks", 0, true);
            body.put("stationId", stationId);
            Response refused = api.send("POST", CATEGORIES, casaAdmin, body);
            assertThat(refused.status()).as(stationId).isEqualTo(400);
            assertThat(refused.<String>json("$.type")).isEqualTo("urn:quickdish:problem:bad-request");
        }
        assertThat(count("categories", casaId)).isZero();
    }

    // ---------------------------------------------------------------------------------- products

    @Test
    void anItemFollowsItsSectionUnlessItOverridesAndAnOverrideWithNoStationIsTheKitchenTicket() {
        String station = createStation(casaAdmin, "Bar");
        String category = createCategory(casaAdmin, "Drinks", 0);

        Response inherits = api.send("POST", PRODUCTS, casaAdmin, product(category, "San Miguel", 9_000));
        assertThat(inherits.status()).isEqualTo(201);
        assertThat((Boolean) inherits.json("$.stationOverride"))
                .as("every item behaved this way before routing existed").isFalse();
        assertThat((Object) inherits.json("$.stationId")).isNull();

        Map<String, Object> overriding = product(category, "Kinilaw", 22_000, 1);
        overriding.put("stationOverride", true);
        overriding.put("stationId", station);
        Response assembled = api.send("POST", PRODUCTS, casaAdmin, overriding);
        assertThat(assembled.status()).isEqualTo(201);
        assertThat((Boolean) assembled.json("$.stationOverride")).isTrue();
        assertThat(assembled.<String>json("$.stationId")).isEqualTo(station);

        // The milkshake case: overridden away from the bar, to the general kitchen ticket rather than a station.
        Map<String, Object> toTheKitchen = product(category, "Milkshake", 12_000, 2);
        toTheKitchen.put("stationOverride", true);
        Response milkshake = api.send("POST", PRODUCTS, casaAdmin, toTheKitchen);
        assertThat(milkshake.status()).isEqualTo(201);
        assertThat((Boolean) milkshake.json("$.stationOverride")).isTrue();
        assertThat((Object) milkshake.json("$.stationId"))
                .as("override on with no station is the kitchen, which one nullable column could not say")
                .isNull();

        // And a whole-document replace that omits both returns the item to its section.
        String id = assembled.json("$.id");
        Response cleared = api.send("PUT", PRODUCTS + "/" + id, casaAdmin, product(category, "Kinilaw", 22_000, 1));
        assertThat((Boolean) cleared.json("$.stationOverride")).isFalse();
        assertThat((Object) cleared.json("$.stationId")).isNull();
    }

    @Test
    void aStationOnAnItemThatDoesNotOverrideIsRefusedAndStoresNothing() {
        String station = createStation(casaAdmin, "Bar");
        String category = createCategory(casaAdmin, "Drinks", 0);
        Map<String, Object> body = product(category, "San Miguel", 9_000);
        body.put("stationId", station);

        Response refused = api.send("POST", PRODUCTS, casaAdmin, body);

        assertThat(refused.status()).isEqualTo(400);
        assertThat(refused.<String>json("$.detail"))
                .isEqualTo("stationId may only be set when stationOverride is true.");
        body.put("stationOverride", false);
        assertThat(api.send("POST", PRODUCTS, casaAdmin, body).status())
                .as("the override sent as false is the same request").isEqualTo(400);
        assertThat(count("products", casaId)).isZero();
    }

    @Test
    void anItemCannotOverrideToAnotherRestaurantsOrARemovedStation() {
        String foreign = createStation(azulAdmin, "Azul bar");
        String removed = createStation(casaAdmin, "Old bar");
        assertThat(api.send("DELETE", STATIONS + "/" + removed, casaAdmin, null).status()).isEqualTo(204);
        String category = createCategory(casaAdmin, "Drinks", 0);

        for (String stationId : List.of(foreign, removed, UUID.randomUUID().toString())) {
            Map<String, Object> body = product(category, "San Miguel", 9_000);
            body.put("stationOverride", true);
            body.put("stationId", stationId);
            Response refused = api.send("POST", PRODUCTS, casaAdmin, body);
            assertThat(refused.status()).as(stationId).isEqualTo(400);
            assertThat(refused.<String>json("$.detail"))
                    .as("another restaurant's station is refused exactly as an unknown one is")
                    .isEqualTo("stationId must name a station of this restaurant.");
        }
        assertThat(count("products", casaId)).isZero();
    }

    @Test
    void pricesAreIntegerCentavosInPhpOnly() {
        String category = createCategory(casaAdmin, "Mains", 0);

        for (long price : new long[] {0, 1, 18_000, MAX_CENTAVOS}) {
            Response ok = api.send("POST", PRODUCTS, casaAdmin, product(category, "Item " + price, price));
            assertThat(ok.status()).as("price %d", price).isEqualTo(201);
            assertThat(ok.<Number>json("$.priceCentavos").longValue()).isEqualTo(price);
            assertThat(ok.<String>json("$.currency")).isEqualTo("PHP");
        }
        for (long price : new long[] {-1, MAX_CENTAVOS + 1, Long.MAX_VALUE, Long.MIN_VALUE}) {
            assertThat(api.send("POST", PRODUCTS, casaAdmin, product(category, "Bad", price)).status())
                    .as("price %d", price).isEqualTo(400);
        }
        String base = productJson(category, "Bad", "%PRICE%");
        for (String price : List.of("10.5", "10.0", "1e2", "\"10\"", "null", "true", "[]", "{}", "\"\"")) {
            assertThat(api.send("POST", PRODUCTS, casaAdmin, base.replace("%PRICE%", price)).status())
                    .as("price %s", price).isEqualTo(400);
        }
        Map<String, Object> missing = product(category, "Bad", 1);
        missing.remove("priceCentavos");
        assertThat(api.send("POST", PRODUCTS, casaAdmin, missing).status()).isEqualTo(400);
        Map<String, Object> foreignCurrency = product(category, "Bad", 1);
        foreignCurrency.put("currency", "USD");
        assertThat(api.send("POST", PRODUCTS, casaAdmin, foreignCurrency).status()).isEqualTo(400);
        assertThat(count("products", casaId)).isEqualTo(4);
    }

    @Test
    void productsPreserveTaxAndStatutoryClassificationPerTenant() {
        String casaCategory = createCategory(casaAdmin, "Mains", 0);
        String azulCategory = createCategory(azulAdmin, "Mains", 0);
        Map<String, Object> classified = product(casaCategory, "Medicinal meal", 12_000);
        classified.put("taxTreatment", "VAT_EXEMPT");
        classified.put("statutoryDiscountEligible", false);

        Response created = api.send("POST", PRODUCTS, casaAdmin, classified);

        assertThat(created.status()).isEqualTo(201);
        String productId = created.json("$.id");
        assertThat(created.<String>json("$.taxTreatment")).isEqualTo("VAT_EXEMPT");
        assertThat(created.<Boolean>json("$.statutoryDiscountEligible")).isFalse();
        assertThat(jdbc.queryForObject("select tax_treatment from products where id = ?::uuid",
                String.class, productId)).isEqualTo("VAT_EXEMPT");
        assertThat(jdbc.queryForObject("select statutory_discount_eligible from products where id = ?::uuid",
                Boolean.class, productId)).isFalse();

        Map<String, Object> update = requestFrom(created);
        update.put("taxTreatment", "ZERO_RATED");
        update.put("statutoryDiscountEligible", true);
        Response updated = api.send("PUT", PRODUCTS + "/" + productId, casaAdmin, update);
        assertThat(updated.<String>json("$.taxTreatment")).isEqualTo("ZERO_RATED");
        assertThat(updated.<Boolean>json("$.statutoryDiscountEligible")).isTrue();

        String foreignId = createProduct(azulAdmin, product(azulCategory, "Foreign", 10_000));
        assertThat(api.send("PUT", PRODUCTS + "/" + foreignId, casaAdmin, update).status()).isEqualTo(404);
        assertThat(api.get(PRODUCTS + "/" + foreignId, azulAdmin).<String>json("$.taxTreatment"))
                .isEqualTo("VATABLE");
        assertThat(api.get(PRODUCTS + "/" + foreignId, azulAdmin)
                .<Boolean>json("$.statutoryDiscountEligible")).isTrue();
    }

    @Test
    void productsKeepTheirModifierGroupsWithExplicitSelectionRules() {
        String category = createCategory(casaAdmin, "Mains", 0);
        Map<String, Object> body = product(category, "Sisig", 18_000);
        body.put("description", "Sizzling pork");
        body.put("modifierGroups", List.of(
                group("Rice", 1, 1, 0, option("Plain rice", 0, 0, true), option("Garlic rice", 2_500, 1, true)),
                group("Extras", 0, 3, 1, option("Egg", 1_500, 0, true), option("Cheese", 2_000, 1, true),
                        option("Chili", 0, 2, false))));

        Response created = api.send("POST", PRODUCTS, casaAdmin, body);

        assertThat(created.status()).isEqualTo(201);
        String id = created.json("$.id");
        assertThat(created.header("Location")).isEqualTo(PRODUCTS + "/" + id);
        Response read = api.get(PRODUCTS + "/" + id, casaAdmin);
        assertThat(read.body()).isEqualTo(created.body());
        assertThat(read.<String>json("$.description")).isEqualTo("Sizzling pork");
        assertThat(read.<List<String>>json("$.modifierGroups[*].name")).containsExactly("Rice", "Extras");
        assertThat(read.<Boolean>json("$.modifierGroups[0].required")).isTrue();
        assertThat(read.<Integer>json("$.modifierGroups[0].minSelections")).isEqualTo(1);
        assertThat(read.<Integer>json("$.modifierGroups[0].maxSelections")).isEqualTo(1);
        assertThat(read.<Boolean>json("$.modifierGroups[1].required")).isFalse();
        assertThat(read.<Integer>json("$.modifierGroups[1].minSelections")).isZero();
        assertThat(read.<Integer>json("$.modifierGroups[1].maxSelections")).isEqualTo(3);
        assertThat(read.<List<Number>>json("$.modifierGroups[0].options[*].priceDeltaCentavos"))
                .extracting(Number::longValue).containsExactly(0L, 2_500L);
        assertThat(read.<List<Boolean>>json("$.modifierGroups[1].options[*].available"))
                .containsExactly(true, true, false);
    }

    @Test
    void groupsSupportRequiredAndOptionalSingleAndMultiSelect() {
        String category = createCategory(casaAdmin, "Mains", 0);
        Map<String, Object> body = product(category, "Combo", 25_000);
        body.put("modifierGroups", List.of(
                group("Required single", 1, 1, 0, option("A", 0, 0, true), option("B", 0, 1, true)),
                group("Required multi", 2, 3, 1, option("A", 0, 0, true), option("B", 0, 1, true),
                        option("C", 0, 2, true)),
                group("Optional single", 0, 1, 2, option("A", 0, 0, true)),
                group("Optional multi", 0, 2, 3, option("A", 0, 0, true), option("B", 0, 1, true))));

        Response created = api.send("POST", PRODUCTS, casaAdmin, body);

        assertThat(created.status()).isEqualTo(201);
        assertThat(created.<List<Boolean>>json("$.modifierGroups[*].required"))
                .containsExactly(true, true, false, false);
        assertThat(created.<List<Integer>>json("$.modifierGroups[*].minSelections")).containsExactly(1, 2, 0, 0);
        assertThat(created.<List<Integer>>json("$.modifierGroups[*].maxSelections")).containsExactly(1, 3, 1, 2);
    }

    @Test
    void invalidModifierRulesAreRejectedAndNothingIsStored() {
        String category = createCategory(casaAdmin, "Mains", 0);
        long versionBefore = menuVersion(casaId);
        UUID duplicate = UUID.randomUUID();
        List<Map<String, Object>> invalid = new ArrayList<>();
        invalid.add(group("min above max", 2, 1, 0, option("A", 0, 0, true), option("B", 0, 1, true)));
        invalid.add(group("max zero", 0, 0, 0, option("A", 0, 0, true)));
        invalid.add(group("negative min", -1, 1, 0, option("A", 0, 0, true)));
        invalid.add(group("min above option count", 2, 2, 0, option("A", 0, 0, true)));
        invalid.add(group("no options", 0, 1, 0));
        invalid.add(group("negative delta", 0, 1, 0, option("A", -1, 0, true)));
        invalid.add(group("delta too large", 0, 1, 0, option("A", MAX_CENTAVOS + 1, 0, true)));
        invalid.add(group("blank option name", 0, 1, 0, option(" ", 0, 0, true)));
        invalid.add(group(" ", 0, 1, 0, option("A", 0, 0, true)));
        invalid.add(group("x".repeat(81), 0, 1, 0, option("A", 0, 0, true)));
        invalid.add(group("too many options", 0, 1, 0,
                IntStream.range(0, 51).mapToObj(i -> option("O" + i, 0, i, true)).toArray(Map[]::new)));
        invalid.add(withId(group("dup option ids", 0, 1, 0,
                withId(option("A", 0, 0, true), duplicate), withId(option("B", 0, 1, true), duplicate)), null));

        for (Map<String, Object> group : invalid) {
            Map<String, Object> body = product(category, "Bad", 100);
            body.put("modifierGroups", List.of(group));
            assertThat(api.send("POST", PRODUCTS, casaAdmin, body).status()).as("%s", group.get("name"))
                    .isEqualTo(400);
        }
        Map<String, Object> tooManyGroups = product(category, "Bad", 100);
        tooManyGroups.put("modifierGroups", IntStream.range(0, 21)
                .mapToObj(i -> group("G" + i, 0, 1, i, option("A", 0, 0, true))).toList());
        assertThat(api.send("POST", PRODUCTS, casaAdmin, tooManyGroups).status()).isEqualTo(400);
        Map<String, Object> missingGroups = product(category, "Bad", 100);
        missingGroups.remove("modifierGroups");
        assertThat(api.send("POST", PRODUCTS, casaAdmin, missingGroups).status()).isEqualTo(400);
        Map<String, Object> unknownField = product(category, "Bad", 100);
        unknownField.put("modifierGroups", List.of(withExtra(group("G", 0, 1, 0, option("A", 0, 0, true)))));
        assertThat(api.send("POST", PRODUCTS, casaAdmin, unknownField).status()).isEqualTo(400);

        assertThat(count("products", casaId)).isZero();
        assertThat(count("modifier_groups", casaId)).isZero();
        assertThat(count("modifier_options", casaId)).isZero();
        assertThat(menuVersion(casaId)).isEqualTo(versionBefore);
    }

    @Test
    void chefRecommendationIsTenantScopedExpiresDailyAndBumpsTheMenuVersionOncePerChange() {
        String casaCategory = createCategory(casaAdmin, "Mains", 0);
        String azulCategory = createCategory(azulAdmin, "Mains", 0);
        Map<String, Object> recommended = product(casaCategory, "Sisig", 18_000);
        recommended.put("chefRecommended", true);
        long beforeCreate = menuVersion(casaId);

        Response created = api.send("POST", PRODUCTS, casaAdmin, recommended);
        String productId = created.json("$.id");

        assertThat(created.<Boolean>json("$.chefRecommended")).isTrue();
        assertThat(menuVersion(casaId)).isEqualTo(beforeCreate + 1);
        assertThat(jdbc.queryForObject("select chef_recommended_on from products where id = ?::uuid",
                LocalDate.class, productId)).isEqualTo(LocalDate.now(ZoneId.of("Asia/Manila")));
        Response foreign = api.send("POST", PRODUCTS, azulAdmin, product(azulCategory, "Sisig", 18_000));
        assertThat(foreign.<Boolean>json("$.chefRecommended")).isFalse();

        jdbc.update("update products set chef_recommended_on = ? where id = ?::uuid",
                LocalDate.now(ZoneId.of("Asia/Manila")).minusDays(1), productId);
        assertThat(api.get(PRODUCTS + "/" + productId, casaAdmin).<Boolean>json("$.chefRecommended")).isFalse();
        assertThat(api.get(PRODUCTS + "/" + foreign.json("$.id"), azulAdmin)
                .<Boolean>json("$.chefRecommended")).isFalse();

        jdbc.update("update products set chef_recommended_on = ? where id = ?::uuid",
                LocalDate.now(ZoneId.of("Asia/Manila")), productId);
        Map<String, Object> update = requestFrom(created);
        update.put("chefRecommended", false);
        long beforeUpdate = menuVersion(casaId);
        Response cleared = api.send("PUT", PRODUCTS + "/" + productId, casaAdmin, update);
        assertThat(cleared.<Boolean>json("$.chefRecommended")).isFalse();
        assertThat(menuVersion(casaId)).isEqualTo(beforeUpdate + 1);
        assertThat(jdbc.queryForObject("select chef_recommended_on is null from products where id = ?::uuid",
                Boolean.class, productId)).isTrue();
    }

    @Test
    void productListsAreOrderedFilterableByCategoryAndTenantScoped() {
        String mains = createCategory(casaAdmin, "Mains", 0);
        String drinks = createCategory(casaAdmin, "Drinks", 1);
        String b = createProduct(casaAdmin, product(mains, "B dish", 100, 1));
        String a = createProduct(casaAdmin, product(mains, "A dish", 100, 0));
        String tea = createProduct(casaAdmin, product(drinks, "Tea", 100, 0));
        String azulCategory = createCategory(azulAdmin, "Azul", 0);
        createProduct(azulAdmin, product(azulCategory, "Azul dish", 100, 0));

        assertThat(api.get(PRODUCTS, casaAdmin).<List<String>>json("$.items[*].id")).containsExactly(a, tea, b);
        assertThat(api.get(PRODUCTS + "?categoryId=" + mains, casaAdmin).<List<String>>json("$.items[*].id"))
                .containsExactly(a, b);
        assertThat(api.get(PRODUCTS + "?categoryId=" + azulCategory, casaAdmin).<List<Object>>json("$.items"))
                .isEmpty();
        assertThat(api.get(PRODUCTS + "?categoryId=not-a-uuid", casaAdmin).status()).isEqualTo(400);
    }

    @Test
    void productsMustBelongToALiveCategoryOfTheSameRestaurant() {
        String azulCategory = createCategory(azulAdmin, "Azul", 0);
        String deleted = createCategory(casaAdmin, "Gone", 0);
        api.send("DELETE", CATEGORIES + "/" + deleted, casaAdmin, null);

        assertThat(api.send("POST", PRODUCTS, casaAdmin, product(azulCategory, "X", 1)).status()).isEqualTo(400);
        assertThat(api.send("POST", PRODUCTS, casaAdmin, product(deleted, "X", 1)).status()).isEqualTo(400);
        assertThat(api.send("POST", PRODUCTS, casaAdmin, product(UUID.randomUUID().toString(), "X", 1)).status())
                .isEqualTo(400);
        assertThat(count("products", casaId)).isZero();
        assertThat(count("products", azulId)).isZero();
    }

    @Test
    void updateKeepsIdsOfKeptGroupsAndOptionsAndSoftDeletesTheRemovedOnes() {
        String category = createCategory(casaAdmin, "Mains", 0);
        Map<String, Object> body = product(category, "Sisig", 18_000);
        body.put("modifierGroups", List.of(
                group("Rice", 1, 1, 0, option("Plain", 0, 0, true), option("Garlic", 2_500, 1, true)),
                group("Extras", 0, 2, 1, option("Egg", 1_500, 0, true))));
        Response created = api.send("POST", PRODUCTS, casaAdmin, body);
        String id = created.json("$.id");
        String riceId = created.json("$.modifierGroups[0].id");
        String plainId = created.json("$.modifierGroups[0].options[0].id");
        String garlicId = created.json("$.modifierGroups[0].options[1].id");
        String extrasId = created.json("$.modifierGroups[1].id");
        String eggId = created.json("$.modifierGroups[1].options[0].id");

        Map<String, Object> update = requestFrom(created);
        update.put("name", "Pork sisig");
        update.put("priceCentavos", 19_000);
        update.put("modifierGroups", List.of(
                withId(group("Rice choice", 1, 1, 0,
                        withId(option("Plain rice", 0, 0, true), plainId),
                        option("Java rice", 3_000, 2, true)), riceId)));
        Response updated = api.send("PUT", PRODUCTS + "/" + id, casaAdmin, update);

        assertThat(updated.status()).isEqualTo(200);
        assertThat(updated.<String>json("$.name")).isEqualTo("Pork sisig");
        assertThat(updated.<Number>json("$.priceCentavos").longValue()).isEqualTo(19_000L);
        assertThat(updated.<List<String>>json("$.modifierGroups[*].id")).containsExactly(riceId);
        assertThat(updated.<List<String>>json("$.modifierGroups[0].options[*].name"))
                .containsExactly("Plain rice", "Java rice");
        assertThat(updated.<String>json("$.modifierGroups[0].options[0].id")).isEqualTo(plainId);
        assertThat(updated.<String>json("$.modifierGroups[0].options[1].id")).isNotIn(plainId, garlicId, eggId);
        assertThat(api.get(PRODUCTS + "/" + id, casaAdmin).body()).isEqualTo(updated.body());
        // Removed options and groups are kept as soft-deleted rows (they may be referenced by later orders).
        assertThat(deleted("modifier_options", garlicId)).isTrue();
        assertThat(deleted("modifier_groups", extrasId)).isTrue();
        assertThat(deleted("modifier_options", eggId)).isTrue();
        assertThat(deleted("modifier_options", plainId)).isFalse();
        assertThat(deleted("modifier_groups", riceId)).isFalse();
    }

    @Test
    void updateRejectsGroupAndOptionIdsThatBelongToAnotherProductOrTenant() {
        String category = createCategory(casaAdmin, "Mains", 0);
        Response first = api.send("POST", PRODUCTS, casaAdmin, withGroups(product(category, "First", 100),
                group("G", 0, 1, 0, option("O", 0, 0, true))));
        Response second = api.send("POST", PRODUCTS, casaAdmin, withGroups(product(category, "Second", 100),
                group("G", 0, 1, 0, option("O", 0, 0, true))));
        String azulCategory = createCategory(azulAdmin, "Azul", 0);
        Response foreign = api.send("POST", PRODUCTS, azulAdmin, withGroups(product(azulCategory, "Foreign", 100),
                group("G", 0, 1, 0, option("O", 0, 0, true))));
        long before = menuVersion(casaId);

        for (Response other : List.of(second, foreign)) {
            String groupId = other.json("$.modifierGroups[0].id");
            String optionId = other.json("$.modifierGroups[0].options[0].id");
            Map<String, Object> stolenGroup = requestFrom(first);
            stolenGroup.put("modifierGroups", List.of(withId(group("G", 0, 1, 0, option("O", 0, 0, true)), groupId)));
            assertThat(api.send("PUT", PRODUCTS + "/" + first.json("$.id"), casaAdmin, stolenGroup).status())
                    .isEqualTo(400);
            String ownGroup = first.json("$.modifierGroups[0].id");
            Map<String, Object> stolenOption = requestFrom(first);
            stolenOption.put("modifierGroups", List.of(withId(group("G", 0, 1, 0,
                    withId(option("O", 0, 0, true), optionId)), ownGroup)));
            assertThat(api.send("PUT", PRODUCTS + "/" + first.json("$.id"), casaAdmin, stolenOption).status())
                    .isEqualTo(400);
        }
        assertThat(menuVersion(casaId)).isEqualTo(before);
        assertThat(api.get(PRODUCTS + "/" + first.json("$.id"), casaAdmin).body()).isEqualTo(first.body());
        assertThat(api.get(PRODUCTS + "/" + foreign.json("$.id"), azulAdmin).body()).isEqualTo(foreign.body());
    }

    @Test
    void deletingAProductSoftDeletesItAndItsModifiers() {
        String category = createCategory(casaAdmin, "Mains", 0);
        Response created = api.send("POST", PRODUCTS, casaAdmin, withGroups(product(category, "Sisig", 100),
                group("G", 0, 1, 0, option("O", 0, 0, true))));
        String id = created.json("$.id");
        String groupId = created.json("$.modifierGroups[0].id");
        String optionId = created.json("$.modifierGroups[0].options[0].id");

        assertThat(api.send("DELETE", PRODUCTS + "/" + id, casaAdmin, null).status()).isEqualTo(204);

        assertThat(api.get(PRODUCTS + "/" + id, casaAdmin).status()).isEqualTo(404);
        assertThat(api.send("DELETE", PRODUCTS + "/" + id, casaAdmin, null).status()).isEqualTo(404);
        assertThat(api.send("PUT", PRODUCTS + "/" + id, casaAdmin, requestFrom(created)).status()).isEqualTo(404);
        assertThat(api.send("PATCH", PRODUCTS + "/" + id + "/availability", casaAdmin,
                Map.of("available", false)).status()).isEqualTo(404);
        assertThat(api.get(PRODUCTS, casaAdmin).<List<Object>>json("$.items")).isEmpty();
        assertThat(deleted("products", id)).isTrue();
        assertThat(deleted("modifier_groups", groupId)).isTrue();
        assertThat(deleted("modifier_options", optionId)).isTrue();
    }

    @Test
    void availabilityCanBeToggledWithAPatch() {
        String category = createCategory(casaAdmin, "Mains", 0);
        String id = createProduct(casaAdmin, product(category, "Sisig", 100));
        String path = PRODUCTS + "/" + id + "/availability";

        Response off = api.send("PATCH", path, casaAdmin, Map.of("available", false));
        assertThat(off.status()).isEqualTo(200);
        assertThat(off.<Boolean>json("$.available")).isFalse();
        assertThat(api.get(PRODUCTS + "/" + id, casaAdmin).<Boolean>json("$.available")).isFalse();
        assertThat(api.send("PATCH", path, casaAdmin, Map.of("available", true)).<Boolean>json("$.available"))
                .isTrue();

        assertThat(api.send("PATCH", path, casaAdmin, "{}").status()).isEqualTo(400);
        assertThat(api.send("PATCH", path, casaAdmin, "{\"available\":\"yes\"}").status()).isEqualTo(400);
        assertThat(api.send("PATCH", path, casaAdmin, "{\"available\":true,\"price\":1}").status()).isEqualTo(400);
        assertThat(api.send("PATCH", PRODUCTS + "/" + UUID.randomUUID() + "/availability", casaAdmin,
                Map.of("available", true)).status()).isEqualTo(404);
    }

    // ----------------------------------------------------------------------------- tenant isolation

    @Test
    void aTenantCannotReadChangeOrDeleteAnotherTenantsCatalog() {
        String category = createCategory(casaAdmin, "Mains", 0);
        Response product = api.send("POST", PRODUCTS, casaAdmin, withGroups(product(category, "Sisig", 18_000),
                group("G", 0, 1, 0, option("O", 100, 0, true))));
        String productId = product.json("$.id");
        long azulVersion = menuVersion(azulId);

        assertThat(api.get(CATEGORIES + "/" + category, azulAdmin).status()).isEqualTo(404);
        assertThat(api.send("PUT", CATEGORIES + "/" + category, azulAdmin, category("Hijacked", 0, true)).status())
                .isEqualTo(404);
        assertThat(api.send("DELETE", CATEGORIES + "/" + category, azulAdmin, null).status()).isEqualTo(404);
        assertThat(api.get(PRODUCTS + "/" + productId, azulAdmin).status()).isEqualTo(404);
        assertThat(api.send("PUT", PRODUCTS + "/" + productId, azulAdmin, requestFrom(product)).status())
                .isEqualTo(404);
        assertThat(api.send("PATCH", PRODUCTS + "/" + productId + "/availability", azulAdmin,
                Map.of("available", false)).status()).isEqualTo(404);
        assertThat(api.send("DELETE", PRODUCTS + "/" + productId, azulAdmin, null).status()).isEqualTo(404);
        assertThat(api.get(CATEGORIES, azulAdmin).<List<Object>>json("$.items")).isEmpty();
        assertThat(api.get(PRODUCTS, azulAdmin).<List<Object>>json("$.items")).isEmpty();

        assertThat(api.get(PRODUCTS + "/" + productId, casaAdmin).body()).isEqualTo(product.body());
        assertThat(api.get(CATEGORIES + "/" + category, casaAdmin).<String>json("$.name")).isEqualTo("Mains");
        assertThat(menuVersion(azulId)).isEqualTo(azulVersion);
    }

    @Test
    void theTenantComesFromTheTokenAndNeverFromTheRequest() {
        createCategory(casaAdmin, "Mains", 0);

        Response headerSpoof = api.send("POST", CATEGORIES, azulAdmin, category("Azul only", 0, true));

        assertThat(headerSpoof.status()).isEqualTo(201);
        assertThat(count("categories", azulId)).isEqualTo(1);
        assertThat(count("categories", casaId)).isEqualTo(1);
        assertThat(api.get(CATEGORIES + "?restaurantId=" + casaId, azulAdmin).<List<String>>json("$.items[*].name"))
                .containsExactly("Azul only");
    }

    @Test
    void everyRepositoryQueryIsRestrictedToTheRestaurantItIsGiven() {
        String category = createCategory(casaAdmin, "Mains", 0);
        Response product = api.send("POST", PRODUCTS, casaAdmin, withGroups(product(category, "Sisig", 100),
                group("G", 0, 1, 0, option("O", 0, 0, true))));
        UUID categoryId = UUID.fromString(category);
        UUID productId = UUID.fromString(product.json("$.id"));
        UUID groupId = UUID.fromString(product.json("$.modifierGroups[0].id"));
        UUID imageId = seedImage(casaId, "png");
        jdbc.update("update products set image_id = ? where id = ?", imageId, productId);
        PageRequest page = PageRequest.of(0, 50);
        Sort sort = Sort.by("displayPosition", "createdAt", "id");

        // Control: the right restaurant finds everything.
        assertThat(categories.findByIdAndRestaurantIdAndDeletedAtIsNull(categoryId, casaId)).isPresent();
        assertThat(categories.findByRestaurantIdAndDeletedAtIsNull(casaId, page).getTotalElements()).isEqualTo(1);
        assertThat(categories.findByRestaurantIdAndAvailableTrueAndDeletedAtIsNull(casaId, sort)).hasSize(1);
        assertThat(products.findByIdAndRestaurantIdAndDeletedAtIsNull(productId, casaId)).isPresent();
        assertThat(products.findByRestaurantIdAndDeletedAtIsNull(casaId, page).getTotalElements()).isEqualTo(1);
        assertThat(products.findByRestaurantIdAndCategoryIdAndDeletedAtIsNull(casaId, categoryId, page)
                .getTotalElements()).isEqualTo(1);
        assertThat(products.existsByRestaurantIdAndCategoryIdAndDeletedAtIsNull(casaId, categoryId)).isTrue();
        assertThat(products.findByRestaurantIdAndAvailableTrueAndDeletedAtIsNull(casaId, sort)).hasSize(1);
        assertThat(products.existsByRestaurantIdAndImageId(casaId, imageId)).isTrue();
        assertThat(groups.findByRestaurantIdAndProductIdInAndDeletedAtIsNull(casaId, Set.of(productId))).hasSize(1);
        assertThat(options.findByRestaurantIdAndGroupIdInAndDeletedAtIsNull(casaId, Set.of(groupId))).hasSize(1);
        assertThat(images.findByIdAndRestaurantId(imageId, casaId)).isPresent();

        // The same ids with another restaurant's id find nothing.
        assertThat(categories.findByIdAndRestaurantIdAndDeletedAtIsNull(categoryId, azulId)).isEmpty();
        assertThat(categories.findByRestaurantIdAndDeletedAtIsNull(azulId, page).getTotalElements()).isZero();
        assertThat(categories.findByRestaurantIdAndAvailableTrueAndDeletedAtIsNull(azulId, sort)).isEmpty();
        assertThat(products.findByIdAndRestaurantIdAndDeletedAtIsNull(productId, azulId)).isEmpty();
        assertThat(products.findByRestaurantIdAndDeletedAtIsNull(azulId, page).getTotalElements()).isZero();
        assertThat(products.findByRestaurantIdAndCategoryIdAndDeletedAtIsNull(azulId, categoryId, page)
                .getTotalElements()).isZero();
        assertThat(products.existsByRestaurantIdAndCategoryIdAndDeletedAtIsNull(azulId, categoryId)).isFalse();
        assertThat(products.findByRestaurantIdAndAvailableTrueAndDeletedAtIsNull(azulId, sort)).isEmpty();
        assertThat(products.existsByRestaurantIdAndImageId(azulId, imageId)).isFalse();
        assertThat(groups.findByRestaurantIdAndProductIdInAndDeletedAtIsNull(azulId, Set.of(productId))).isEmpty();
        assertThat(options.findByRestaurantIdAndGroupIdInAndDeletedAtIsNull(azulId, Set.of(groupId))).isEmpty();
        assertThat(images.findByIdAndRestaurantId(imageId, azulId)).isEmpty();
        assertThat(images.deleteByIdAndRestaurantId(imageId, azulId)).isZero();
        assertThat(images.findByIdAndRestaurantId(imageId, casaId)).isPresent();
    }

    @Test
    void theDatabaseRefusesRowsThatPointAtAnotherRestaurantsRows() {
        UUID azulCategory = UUID.fromString(createCategory(azulAdmin, "Azul", 0));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update(
                "insert into products (id, restaurant_id, category_id, name, price_centavos, display_position, "
                        + "available) values (?, ?, ?, 'Cross tenant', 1, 0, true)",
                UUID.randomUUID(), casaId, azulCategory))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    // --------------------------------------------------------------------------------- menu version

    @Test
    void everySuccessfulMutationRaisesTheMenuVersionByExactlyOne() {
        assertThat(menuVersion(casaId)).isZero();

        String category = createCategory(casaAdmin, "Mains", 0);
        assertThat(menuVersion(casaId)).isEqualTo(1);
        api.send("PUT", CATEGORIES + "/" + category, casaAdmin, category("Big plates", 1, true));
        assertThat(menuVersion(casaId)).isEqualTo(2);
        Response product = api.send("POST", PRODUCTS, casaAdmin, withGroups(product(category, "Sisig", 100),
                group("G", 0, 1, 0, option("O", 0, 0, true))));
        assertThat(menuVersion(casaId)).isEqualTo(3);
        String id = product.json("$.id");
        Map<String, Object> changed = requestFrom(product);
        changed.put("priceCentavos", 200);
        api.send("PUT", PRODUCTS + "/" + id, casaAdmin, changed);
        assertThat(menuVersion(casaId)).isEqualTo(4);
        api.send("PATCH", PRODUCTS + "/" + id + "/availability", casaAdmin, Map.of("available", false));
        assertThat(menuVersion(casaId)).isEqualTo(5);
        api.send("DELETE", PRODUCTS + "/" + id, casaAdmin, null);
        assertThat(menuVersion(casaId)).isEqualTo(6);
        api.send("DELETE", CATEGORIES + "/" + category, casaAdmin, null);
        assertThat(menuVersion(casaId)).isEqualTo(7);
        assertThat(catalog.getPublishedMenu(new TenantId(casaId)).menuVersion()).isEqualTo(7);
        assertThat(menuVersion(azulId)).isZero();
    }

    @Test
    void failedAndNoOpMutationsDoNotChangeTheMenuVersion() {
        String category = createCategory(casaAdmin, "Mains", 0);
        Response product = api.send("POST", PRODUCTS, casaAdmin, product(category, "Sisig", 100));
        String id = product.json("$.id");
        long version = menuVersion(casaId);

        // Rejected input.
        assertThat(api.send("POST", CATEGORIES, casaAdmin, category(" ", 0, true)).status()).isEqualTo(400);
        assertThat(api.send("POST", PRODUCTS, casaAdmin, product(category, "Bad", -1)).status()).isEqualTo(400);
        // Unknown targets.
        assertThat(api.send("PUT", CATEGORIES + "/" + UUID.randomUUID(), casaAdmin, category("X", 0, true)).status())
                .isEqualTo(404);
        assertThat(api.send("DELETE", PRODUCTS + "/" + UUID.randomUUID(), casaAdmin, null).status()).isEqualTo(404);
        // Blocked deletion.
        assertThat(api.send("DELETE", CATEGORIES + "/" + category, casaAdmin, null).status()).isEqualTo(409);
        // Requests that change nothing.
        assertThat(api.send("PUT", PRODUCTS + "/" + id, casaAdmin, requestFrom(product)).status()).isEqualTo(200);
        assertThat(api.send("PUT", CATEGORIES + "/" + category, casaAdmin, category("Mains", 0, true)).status())
                .isEqualTo(200);
        assertThat(api.send("PATCH", PRODUCTS + "/" + id + "/availability", casaAdmin, Map.of("available", true))
                .status()).isEqualTo(200);
        // Failed authorization.
        assertThat(api.send("POST", CATEGORIES, casaKitchen, category("Nope", 0, true)).status()).isEqualTo(403);

        assertThat(menuVersion(casaId)).isEqualTo(version);
    }

    @Test
    void aFailureAfterTheIncrementRollsTheWholeMutationBack() {
        String category = createCategory(casaAdmin, "Mains", 0);
        long version = menuVersion(casaId);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new IllegalStateException("simulated failure after the version was incremented");
        }).when(menuVersions).bump(any());

        Response failed = api.send("POST", PRODUCTS, casaAdmin, product(category, "Sisig", 100));

        assertThat(failed.status()).isEqualTo(500);
        assertThat(failed.body()).doesNotContain("simulated");
        assertThat(menuVersion(casaId)).isEqualTo(version);
        assertThat(count("products", casaId)).isZero();
    }

    @Test
    void concurrentMutationsProduceDistinctMonotonicVersions() throws Exception {
        String category = createCategory(casaAdmin, "Mains", 0);
        long before = menuVersion(casaId);
        int threads = 12;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<Response>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                String name = "Dish " + i;
                Callable<Response> task = () -> api.send("POST", PRODUCTS, casaAdmin, product(category, name, 100));
                results.add(pool.submit(task));
            }
            for (Future<Response> result : results) {
                assertThat(result.get().status()).isEqualTo(201);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(menuVersion(casaId)).isEqualTo(before + threads);
        assertThat(count("products", casaId)).isEqualTo(threads);
    }

    @Test
    void aBrandNewRestaurantsFirstConcurrentMutationsDoNotCollide() throws Exception {
        UUID fresh = restaurant("fresh-start");
        String token = token(fresh, "ADMIN");
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<Response>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                String name = "Category " + i;
                results.add(pool.submit(() -> api.send("POST", CATEGORIES, token, category(name, 0, true))));
            }
            for (Future<Response> result : results) {
                assertThat(result.get().status()).isEqualTo(201);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(menuVersion(fresh)).isEqualTo(threads);
    }

    // ---------------------------------------------------------------------------- published menu

    @Test
    void publishedMenuRanksTheTopFiveQualifyingOrdersWithinOneTenantAfterOrderabilityFiltering() {
        String category = createCategory(casaAdmin, "Mains", 0);
        List<String> ids = IntStream.rangeClosed(1, 7)
                .mapToObj(index -> createProduct(casaAdmin, product(category, "Dish " + index, 100, index)))
                .toList();
        Map<String, Object> recommended = requestFrom(api.get(PRODUCTS + "/" + ids.get(0), casaAdmin));
        recommended.put("chefRecommended", true);
        api.send("PUT", PRODUCTS + "/" + ids.get(0), casaAdmin, recommended);
        String hidden = createProduct(casaAdmin, product(category, "Hidden", 100, 20, false));
        String azulCategory = createCategory(azulAdmin, "Mains", 0);
        String azulProduct = createProduct(azulAdmin, product(azulCategory, "Dish 1", 100));
        Instant base = Instant.parse("2026-11-29T08:00:00Z");

        seedOrderedQuantity(casaId, ids.get(0), "NEW", 10, 1, base.plusSeconds(60));
        seedOrderedQuantity(casaId, ids.get(1), "COMPLETED", 10, 2, base);
        seedOrderedQuantity(casaId, ids.get(2), "ACCEPTED", 8, 3, base);
        seedOrderedQuantity(casaId, ids.get(3), "PREPARING", 7, 4, base);
        seedOrderedQuantity(casaId, ids.get(4), "READY", 6, 5, base);
        seedOrderedQuantity(casaId, ids.get(5), "NEW", 5, 6, base);
        seedOrderedQuantity(casaId, ids.get(6), "AWAITING_PAYMENT", 99, 7, base);
        seedOrderedQuantity(casaId, ids.get(6), "PAYMENT_FAILED", 99, 8, base);
        seedOrderedQuantity(casaId, hidden, "COMPLETED", 99, 9, base);
        seedOrderedQuantity(azulId, azulProduct, "COMPLETED", 99, 10, base);

        List<PublishedMenu.PublishedProduct> published = catalog.getPublishedMenu(new TenantId(casaId)).categories()
                .stream().flatMap(item -> item.products().stream()).toList();

        assertThat(published).extracting(PublishedMenu.PublishedProduct::name)
                .containsExactly("Dish 1", "Dish 2", "Dish 3", "Dish 4", "Dish 5", "Dish 6", "Dish 7");
        assertThat(published).extracting(PublishedMenu.PublishedProduct::mostOrderedRank)
                .containsExactly(1, 2, 3, 4, 5, null, null);
        assertThat(published).extracting(PublishedMenu.PublishedProduct::chefRecommended)
                .containsExactly(true, false, false, false, false, false, false);
    }

    @Test
    void theMenuContainsOnlyAvailableOrderableItemsInDisplayOrder() {
        String drinks = createCategory(casaAdmin, "Drinks", 0);
        String mains = createCategory(casaAdmin, "Mains", 1);
        String hidden = createCategory(casaAdmin, "Hidden category", 2);
        String empty = createCategory(casaAdmin, "Empty", 3);
        String onlySoldOut = createCategory(casaAdmin, "Sold out", 4);
        createProduct(casaAdmin, product(drinks, "Iced tea", 6_000, 0));
        Response sisig = api.send("POST", PRODUCTS, casaAdmin, withGroups(product(mains, "Sisig", 18_000, 1),
                group("Extras", 0, 2, 1, option("Egg", 1_500, 0, true), option("Cheese", 2_000, 1, true)),
                group("Rice", 1, 1, 0, option("Plain", 0, 0, true), option("Garlic", 2_500, 1, true),
                        option("Java", 3_000, 2, false))));
        createProduct(casaAdmin, product(mains, "Adobo", 15_000, 0));
        createProduct(casaAdmin, product(mains, "Sold out dish", 100, 2, false));
        createProduct(casaAdmin, withGroups(product(mains, "Unorderable", 100, 3),
                group("Required", 1, 1, 0, option("Gone", 0, 0, false))));
        createProduct(casaAdmin, withGroups(product(mains, "Needs two", 100, 4),
                group("Pick two", 2, 2, 0, option("A", 0, 0, true), option("B", 0, 1, false))));
        String removed = createProduct(casaAdmin, product(mains, "Removed", 100, 5));
        api.send("DELETE", PRODUCTS + "/" + removed, casaAdmin, null);
        createProduct(casaAdmin, product(hidden, "In hidden category", 100, 0));
        createProduct(casaAdmin, product(onlySoldOut, "Also sold out", 100, 0, false));
        api.send("PUT", CATEGORIES + "/" + hidden, casaAdmin, category("Hidden category", 2, false));
        assertThat(empty).isNotBlank();

        PublishedMenu menu = catalog.getPublishedMenu(new TenantId(casaId));

        assertThat(menu.menuVersion()).isEqualTo(menuVersion(casaId));
        assertThat(menu.categories()).extracting(PublishedMenu.PublishedCategory::name)
                .containsExactly("Drinks", "Mains");
        PublishedMenu.PublishedCategory publishedMains = menu.categories().get(1);
        assertThat(publishedMains.products()).extracting(PublishedMenu.PublishedProduct::name)
                .containsExactly("Adobo", "Sisig");
        PublishedMenu.PublishedProduct publishedSisig = publishedMains.products().get(1);
        assertThat(publishedSisig.id()).isEqualTo(UUID.fromString(sisig.json("$.id")));
        assertThat(publishedSisig.priceCentavos()).isEqualTo(18_000L);
        assertThat(publishedSisig.currency()).isEqualTo("PHP");
        assertThat(publishedSisig.modifierGroups()).extracting(PublishedMenu.PublishedModifierGroup::name)
                .containsExactly("Rice", "Extras");
        PublishedMenu.PublishedModifierGroup rice = publishedSisig.modifierGroups().get(0);
        assertThat(rice.required()).isTrue();
        assertThat(rice.minSelections()).isEqualTo(1);
        assertThat(rice.maxSelections()).isEqualTo(1);
        assertThat(rice.options()).extracting(PublishedMenu.PublishedModifierOption::name)
                .containsExactly("Plain", "Garlic");
        assertThat(rice.options()).extracting(PublishedMenu.PublishedModifierOption::priceDeltaCentavos)
                .containsExactly(0L, 2_500L);
        assertThat(publishedSisig.modifierGroups().get(1).required()).isFalse();
    }

    @Test
    void theMenuOfOneRestaurantNeverContainsAnotherRestaurantsItems() {
        String casaCategory = createCategory(casaAdmin, "Casa mains", 0);
        createProduct(casaAdmin, product(casaCategory, "Casa dish", 100));
        String azulCategory = createCategory(azulAdmin, "Azul mains", 0);
        createProduct(azulAdmin, product(azulCategory, "Azul dish", 100));

        PublishedMenu casa = catalog.getPublishedMenu(new TenantId(casaId));
        PublishedMenu azul = catalog.getPublishedMenu(new TenantId(azulId));

        assertThat(casa.categories()).extracting(PublishedMenu.PublishedCategory::name).containsExactly("Casa mains");
        assertThat(azul.categories()).extracting(PublishedMenu.PublishedCategory::name).containsExactly("Azul mains");
        assertThat(casa.categories().get(0).products()).extracting(PublishedMenu.PublishedProduct::name)
                .containsExactly("Casa dish");
        assertThat(casa.menuVersion()).isEqualTo(2);
        assertThat(azul.menuVersion()).isEqualTo(2);
    }

    @Test
    void anEmptyRestaurantHasAnEmptyMenuAtVersionZero() {
        PublishedMenu menu = catalog.getPublishedMenu(new TenantId(casaId));

        assertThat(menu.menuVersion()).isZero();
        assertThat(menu.categories()).isEmpty();
    }

    // ------------------------------------------------------------------------------ product images

    @Test
    void productsCanOnlyUseImagesUploadedByTheirOwnRestaurant() {
        String category = createCategory(casaAdmin, "Mains", 0);
        UUID own = seedImage(casaId, "png");
        UUID foreign = seedImage(azulId, "png");

        assertThat(api.send("POST", PRODUCTS, casaAdmin, withImage(product(category, "Foreign", 1), foreign)).status())
                .isEqualTo(400);
        assertThat(api.send("POST", PRODUCTS, casaAdmin,
                withImage(product(category, "Unknown", 1), UUID.randomUUID())).status()).isEqualTo(400);
        Response ok = api.send("POST", PRODUCTS, casaAdmin, withImage(product(category, "Own", 1), own));

        assertThat(ok.status()).isEqualTo(201);
        assertThat(ok.<String>json("$.imageId")).isEqualTo(own.toString());
        assertThat(ok.<String>json("$.imageUrl")).isEqualTo("/api/public/v1/product-images/" + own);
        assertThat(ok.body()).doesNotContain("restaurants/").doesNotContain(".png").doesNotContain(casaId.toString());
        assertThat(count("products", casaId)).isEqualTo(1);
        assertThat(images.findByIdAndRestaurantId(foreign, azulId)).isPresent();
    }

    @Test
    void anImageCanBelongToOnlyOneProduct() {
        String category = createCategory(casaAdmin, "Mains", 0);
        UUID image = seedImage(casaId, "jpg");
        assertThat(api.send("POST", PRODUCTS, casaAdmin, withImage(product(category, "First", 1), image)).status())
                .isEqualTo(201);

        Response second = api.send("POST", PRODUCTS, casaAdmin, withImage(product(category, "Second", 1), image));

        assertThat(second.status()).isEqualTo(409);
        assertThat(count("products", casaId)).isEqualTo(1);
    }

    @Test
    void replacingOrClearingAnImageReleasesTheOldOneOnlyAfterCommit() {
        String category = createCategory(casaAdmin, "Mains", 0);
        UUID first = seedImage(casaId, "png");
        UUID second = seedImage(casaId, "webp");
        String firstKey = objectKey(first);
        Response created = api.send("POST", PRODUCTS, casaAdmin, withImage(product(category, "Sisig", 1), first));
        String id = created.json("$.id");

        Map<String, Object> replace = requestFrom(created);
        replace.put("imageId", second.toString());
        Response replaced = api.send("PUT", PRODUCTS + "/" + id, casaAdmin, replace);

        assertThat(replaced.status()).isEqualTo(200);
        assertThat(replaced.<String>json("$.imageId")).isEqualTo(second.toString());
        assertThat(images.findByIdAndRestaurantId(first, casaId)).isEmpty();
        assertThat(images.findByIdAndRestaurantId(second, casaId)).isPresent();
        assertThat(storage.deletedKeys()).containsExactly(firstKey);

        Map<String, Object> clear = requestFrom(replaced);
        clear.put("imageId", null);
        Response cleared = api.send("PUT", PRODUCTS + "/" + id, casaAdmin, clear);

        assertThat(cleared.status()).isEqualTo(200);
        assertThat(cleared.<Object>json("$.imageId")).isNull();
        assertThat(cleared.<Object>json("$.imageUrl")).isNull();
        assertThat(images.findByIdAndRestaurantId(second, casaId)).isEmpty();
        assertThat(storage.deletedKeys()).containsExactly(firstKey, objectKey(second));
    }

    @Test
    void keepingTheSameImageReleasesNothing() {
        String category = createCategory(casaAdmin, "Mains", 0);
        UUID image = seedImage(casaId, "png");
        Response created = api.send("POST", PRODUCTS, casaAdmin, withImage(product(category, "Sisig", 1), image));
        Map<String, Object> rename = requestFrom(created);
        rename.put("name", "Renamed");

        assertThat(api.send("PUT", PRODUCTS + "/" + created.json("$.id"), casaAdmin, rename).status()).isEqualTo(200);

        assertThat(images.findByIdAndRestaurantId(image, casaId)).isPresent();
        assertThat(storage.deletedKeys()).isEmpty();
    }

    @Test
    void aRolledBackReplacementKeepsTheOldImageAndItsObject() {
        String category = createCategory(casaAdmin, "Mains", 0);
        UUID first = seedImage(casaId, "png");
        UUID second = seedImage(casaId, "png");
        Response created = api.send("POST", PRODUCTS, casaAdmin, withImage(product(category, "Sisig", 1), first));
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new IllegalStateException("boom");
        }).when(menuVersions).bump(any());
        Map<String, Object> replace = requestFrom(created);
        replace.put("imageId", second.toString());

        Response failed = api.send("PUT", PRODUCTS + "/" + created.json("$.id"), casaAdmin, replace);

        assertThat(failed.status()).isEqualTo(500);
        assertThat(images.findByIdAndRestaurantId(first, casaId)).isPresent();
        assertThat(storage.objects()).containsKey(objectKey(first));
        assertThat(storage.deletedKeys()).isEmpty();
        assertThat(api.get(PRODUCTS + "/" + created.json("$.id"), casaAdmin).<String>json("$.imageId"))
                .isEqualTo(first.toString());
    }

    @Test
    void deletingAProductReleasesItsImageWithoutTouchingOtherRestaurants() {
        String category = createCategory(casaAdmin, "Mains", 0);
        UUID image = seedImage(casaId, "png");
        UUID azulImage = seedImage(azulId, "png");
        Response created = api.send("POST", PRODUCTS, casaAdmin, withImage(product(category, "Sisig", 1), image));

        assertThat(api.send("DELETE", PRODUCTS + "/" + created.json("$.id"), casaAdmin, null).status())
                .isEqualTo(204);

        assertThat(images.findByIdAndRestaurantId(image, casaId)).isEmpty();
        assertThat(storage.deletedKeys()).containsExactly(objectKey(image));
        assertThat(images.findByIdAndRestaurantId(azulImage, azulId)).isPresent();
        assertThat(storage.objects()).containsKey(objectKey(azulImage));
    }

    // ------------------------------------------------------------------------------------ helpers

    private void seedOrderedQuantity(UUID restaurantId, String productId, String status, int quantity,
            int sequence, Instant createdAt) {
        UUID tableId = KitchenFixtures.table(jdbc, restaurantId, "Popularity " + sequence);
        KitchenFixtures.Seeded order = KitchenFixtures.order(jdbc, restaurantId, tableId,
                "Popularity " + sequence, sequence, status, quantity * 100L, createdAt);
        jdbc.update("update products set available = false where id in "
                + "(select product_id from order_items where order_id = ?)", order.orderId());
        jdbc.update("insert into order_items (id, restaurant_id, order_id, position, product_id, product_name, "
                + "unit_price_centavos, quantity, note, line_total_centavos) values (?, ?, ?, 2, ?::uuid, "
                + "'Ranked dish', 100, ?, null, ?)", UUID.randomUUID(), restaurantId, order.orderId(), productId,
                quantity, quantity * 100L);
    }

    private UUID restaurant(String slug) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, ?, true)", id, slug, slug);
        return id;
    }

    private String token(UUID restaurantId, String... roles) {
        return StaffTestTokens.issueFor(jwtService, jdbc, restaurantId, List.of(roles));
    }

    private long menuVersion(UUID restaurantId) {
        return jdbc.queryForObject(
                "select coalesce(max(version), 0) from restaurant_menu_versions where restaurant_id = ?",
                Long.class, restaurantId);
    }

    private long count(String table, UUID restaurantId) {
        return jdbc.queryForObject("select count(*) from " + table + " where restaurant_id = ?", Long.class,
                restaurantId);
    }

    private boolean deleted(String table, String id) {
        return jdbc.queryForObject("select deleted_at is not null from " + table + " where id = ?::uuid",
                Boolean.class, id);
    }

    private UUID seedImage(UUID restaurantId, String extension) {
        UUID id = UUID.randomUUID();
        String key = "restaurants/%s/products/%s.%s".formatted(restaurantId, id, extension);
        jdbc.update("insert into product_images (id, restaurant_id, object_key, content_type, size_bytes) "
                + "values (?, ?, ?, ?, 10)", id, restaurantId, key, switch (extension) {
                    case "jpg" -> "image/jpeg";
                    case "webp" -> "image/webp";
                    default -> "image/png";
                });
        storage.put(key, new byte[10], "image/png");
        seededKeys.put(id, key);
        return id;
    }

    private String objectKey(UUID imageId) {
        return seededKeys.get(imageId);
    }

    private String createStation(String token, String name) {
        Response response = api.send("POST", STATIONS, token,
                Map.of("name", name, "displayPosition", 0));
        assertThat(response.status()).as(response.body()).isEqualTo(201);
        return response.json("$.id");
    }

    private String createCategory(String token, String name, int position) {
        Response response = api.send("POST", CATEGORIES, token, category(name, position, true));
        assertThat(response.status()).as(response.body()).isEqualTo(201);
        return response.json("$.id");
    }

    private String createProduct(String token, Map<String, Object> body) {
        Response response = api.send("POST", PRODUCTS, token, body);
        assertThat(response.status()).as(response.body()).isEqualTo(201);
        return response.json("$.id");
    }

    private static Map<String, Object> category(String name, int position, boolean available) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("position", position);
        body.put("available", available);
        return body;
    }

    private static Map<String, Object> product(String categoryId, String name, long price) {
        return product(categoryId, name, price, 0, true);
    }

    private static Map<String, Object> product(String categoryId, String name, long price, int position) {
        return product(categoryId, name, price, position, true);
    }

    private static Map<String, Object> product(
            String categoryId, String name, long price, int position, boolean available) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("categoryId", categoryId);
        body.put("name", name);
        body.put("priceCentavos", price);
        body.put("position", position);
        body.put("available", available);
        body.put("chefRecommended", false);
        body.put("taxTreatment", "VATABLE");
        body.put("statutoryDiscountEligible", true);
        body.put("modifierGroups", List.of());
        return body;
    }

    private static String productJson(String categoryId, String name, String rawPrice) {
        return "{\"categoryId\":\"%s\",\"name\":\"%s\",\"priceCentavos\":%s,\"position\":0,\"available\":true,"
                + "\"chefRecommended\":false,\"taxTreatment\":\"VATABLE\","
                + "\"statutoryDiscountEligible\":true,\"modifierGroups\":[]}".formatted(categoryId, name, rawPrice);
    }

    @SafeVarargs
    private static Map<String, Object> withGroups(Map<String, Object> product, Map<String, Object>... groups) {
        product.put("modifierGroups", List.of(groups));
        return product;
    }

    private static Map<String, Object> withImage(Map<String, Object> product, UUID imageId) {
        product.put("imageId", imageId.toString());
        return product;
    }

    @SafeVarargs
    private static Map<String, Object> group(
            String name, int min, int max, int position, Map<String, Object>... options) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("minSelections", min);
        body.put("maxSelections", max);
        body.put("position", position);
        body.put("options", List.of(options));
        return body;
    }

    private static Map<String, Object> option(String name, long delta, int position, boolean available) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("priceDeltaCentavos", delta);
        body.put("position", position);
        body.put("available", available);
        return body;
    }

    private static Map<String, Object> withId(Map<String, Object> body, Object id) {
        if (id != null) {
            body.put("id", id.toString());
        }
        return body;
    }

    private static Map<String, Object> withExtra(Map<String, Object> body) {
        body.put("surprise", true);
        return body;
    }

    /** Turns a product response into the equivalent PUT body (drops read-only fields, keeps child ids). */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> requestFrom(Response response) {
        Map<String, Object> body = JSON.readValue(response.body(), Map.class);
        body.remove("id");
        body.remove("currency");
        body.remove("imageUrl");
        // Derived from stockQuantity and lowStockThreshold, so they are read-only like currency.
        body.remove("lowStock");
        body.remove("soldOut");
        for (Map<String, Object> group : (List<Map<String, Object>>) body.get("modifierGroups")) {
            group.remove("required");
        }
        return body;
    }
}
