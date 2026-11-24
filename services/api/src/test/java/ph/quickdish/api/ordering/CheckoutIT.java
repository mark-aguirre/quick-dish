package ph.quickdish.api.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.ordering.CheckoutItems.Line;
import ph.quickdish.api.ordering.OrderingHttpClient.Response;

/**
 * Pending-order creation against a real PostgreSQL: server-side pricing from the live catalog, immutable snapshots,
 * idempotency, daily order numbers under concurrency, the token-protected status route, and tenant isolation.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class CheckoutIT {

    private static final ZoneId MANILA = ZoneId.of("Asia/Manila");
    private static final String STATUS_PATH = "/api/public/v1/orders/";
    private static final String TOKEN_HEADER = "X-Order-Token";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private CheckoutService checkout;
    @Autowired
    private OrderNumbers numbers;
    @Autowired
    private JwtService jwtService;
    @Autowired
    private TransactionTemplate transaction;

    @LocalServerPort
    private int port;

    private OrderingHttpClient api;
    private UUID casaId;
    private UUID azulId;
    private TableResolution casaTable;
    private TableResolution azulTable;
    private UUID mains;
    private UUID sisig;
    private UUID adobo;
    private UUID riceGroup;
    private UUID plain;
    private UUID garlic;
    private UUID extrasGroup;
    private UUID egg;
    private UUID bacon;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        api = new OrderingHttpClient(port);
        casaId = restaurant("casa-verde", "Casa Verde");
        azulId = restaurant("casa-azul", "Casa Azul");
        casaTable = table(casaId, "Casa Verde", "casa-verde", "Table 7");
        azulTable = table(azulId, "Casa Azul", "casa-azul", "Table 1");

        mains = category(casaId, "Mains", true);
        sisig = product(casaId, mains, "Sisig", 18_000, true);
        adobo = product(casaId, mains, "Adobo", 15_000, true);
        riceGroup = group(casaId, sisig, "Rice", 1, 1);
        plain = option(casaId, riceGroup, "Plain", 0, true);
        garlic = option(casaId, riceGroup, "Garlic", 2_500, true);
        extrasGroup = group(casaId, sisig, "Extras", 0, 2);
        egg = option(casaId, extrasGroup, "Egg", 1_500, true);
        bacon = option(casaId, extrasGroup, "Bacon", 3_000, true);
    }

    // ------------------------------------------------------------------------------- creation and total

    @Test
    void startCreatesAPaymentPendingOrderPricedFromTheCatalog() {
        PendingCheckout pending = start(casaTable, "req-0000001",
                new Line(sisig, 2, "extra spicy", List.of(garlic, egg)), new Line(adobo, 1, null, List.of()));

        assertThat(pending.status()).isEqualTo(OrderStatus.AWAITING_PAYMENT);
        assertThat(pending.totalCentavos()).isEqualTo(2 * (18_000 + 2_500 + 1_500) + 15_000L);
        assertThat(pending.replayed()).isFalse();
        assertThat(pending.tenantId()).isEqualTo(new TenantId(casaId));
        assertThat(pending.orderNumber()).isEqualTo(todayNumber(1));
        assertThat(count("select count(*) from orders where restaurant_id = ?", casaId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select status from orders where id = ?", String.class, pending.orderId()))
                .isEqualTo("AWAITING_PAYMENT");
        assertThat(jdbc.queryForObject("select version from orders where id = ?", Long.class, pending.orderId()))
                .isZero();
        assertThat(jdbc.queryForObject("select table_label from orders where id = ?", String.class,
                pending.orderId())).isEqualTo("Table 7");
    }

    @Test
    void itemsAndModifiersAreStoredAsSnapshotsOfWhatWasChargedAndNamed() {
        PendingCheckout pending = start(casaTable, "req-0000001",
                new Line(sisig, 2, "extra spicy", List.of(garlic, egg)));

        Map<String, Object> item = jdbc.queryForMap(
                "select * from order_items where order_id = ?", pending.orderId());
        assertThat(item.get("product_name")).isEqualTo("Sisig");
        assertThat(((Number) item.get("unit_price_centavos")).longValue()).isEqualTo(18_000L);
        assertThat(((Number) item.get("quantity")).intValue()).isEqualTo(2);
        assertThat(item.get("note")).isEqualTo("extra spicy");
        assertThat(((Number) item.get("line_total_centavos")).longValue()).isEqualTo(44_000L);
        List<Map<String, Object>> modifiers = jdbc.queryForList(
                "select * from order_item_modifiers where order_id = ? order by position", pending.orderId());
        assertThat(modifiers).extracting(row -> row.get("group_name")).containsExactly("Rice", "Extras");
        assertThat(modifiers).extracting(row -> row.get("option_name")).containsExactly("Garlic", "Egg");
        assertThat(modifiers).extracting(row -> ((Number) row.get("price_delta_centavos")).longValue())
                .containsExactly(2_500L, 1_500L);
        assertThat(jdbc.queryForList("select status from order_status_events where order_id = ?", String.class,
                pending.orderId())).containsExactly("AWAITING_PAYMENT");
    }

    @Test
    void theOrderTokenIsRandomReturnedOnceAndOnlyItsSha256IsStored() throws Exception {
        PendingCheckout first = start(casaTable, "req-0000001", new Line(adobo, 1, null, List.of()));
        PendingCheckout second = start(casaTable, "req-0000002", new Line(adobo, 1, null, List.of()));

        assertThat(first.orderToken()).isNotNull().isNotEqualTo(second.orderToken());
        assertThat(Base64.getUrlDecoder().decode(first.orderToken())).hasSize(32); // 256 bits
        assertThat(first.orderToken()).matches("^[A-Za-z0-9_-]{43}$");
        byte[] expected = MessageDigest.getInstance("SHA-256")
                .digest(first.orderToken().getBytes(StandardCharsets.US_ASCII));
        assertThat(jdbc.queryForObject("select access_token_hash from orders where id = ?", byte[].class,
                first.orderId())).isEqualTo(expected);
        assertThat(count("select count(*) from orders where orders::text like '%' || ? || '%'",
                first.orderToken())).isZero();
        assertThat(first.toString()).doesNotContain(first.orderToken());
    }

    @Test
    void theClientRequestIdMustBeAWellFormedKey() {
        for (String bad : new String[] {null, "", "short", "has space in it", "x".repeat(65), "semi;colon-key1"}) {
            assertThat(rejection(() -> start(casaTable, bad, new Line(adobo, 1, null, List.of()))).status())
                    .as("key %s", bad).isEqualTo(HttpStatus.BAD_REQUEST);
        }
        assertThat(count("select count(*) from orders")).isZero();
    }

    // ----------------------------------------------------------------------------- tampering and tenants

    @Test
    void aProductOfAnotherRestaurantIsRefusedAndNothingIsStored() {
        UUID azulCategory = category(azulId, "Mains", true);
        UUID foreign = product(azulId, azulCategory, "Foreign dish", 100, true);

        ApiProblemException problem = rejection(() ->
                start(casaTable, "req-0000001", new Line(foreign, 1, null, List.of())));

        assertThat(problem.status()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(problem.getMessage()).doesNotContain(foreign.toString()).doesNotContain("Foreign");
        assertNothingStored();
    }

    @Test
    void anOptionOfAnotherRestaurantIsRefused() {
        UUID azulCategory = category(azulId, "Mains", true);
        UUID azulProduct = product(azulId, azulCategory, "Foreign dish", 100, true);
        UUID azulGroup = group(azulId, azulProduct, "Side", 0, 1);
        UUID foreignOption = option(azulId, azulGroup, "Foreign side", 0, true);

        assertThat(rejection(() -> start(casaTable, "req-0000001",
                new Line(sisig, 1, null, List.of(plain, foreignOption)))).status()).isEqualTo(HttpStatus.CONFLICT);
        assertNothingStored();
    }

    @Test
    void aProductOrderedThroughAnotherRestaurantsTableIsRefused() {
        assertThat(rejection(() -> start(azulTable, "req-0000001", new Line(adobo, 1, null, List.of()))).status())
                .isEqualTo(HttpStatus.CONFLICT);
        assertNothingStored();
    }

    @Test
    void unavailableDeletedAndUncategorizedProductsAreRefused() {
        UUID soldOut = product(casaId, mains, "Sold out", 1_000, false);
        UUID deleted = product(casaId, mains, "Deleted", 1_000, true);
        jdbc.update("update products set deleted_at = now() where id = ?", deleted);
        UUID hiddenCategory = category(casaId, "Hidden", false);
        UUID inHidden = product(casaId, hiddenCategory, "In hidden", 1_000, true);
        UUID deletedCategory = category(casaId, "Deleted category", true);
        UUID inDeletedCategory = product(casaId, deletedCategory, "In deleted category", 1_000, true);
        jdbc.update("update categories set deleted_at = now() where id = ?", deletedCategory);

        for (UUID id : List.of(soldOut, deleted, inHidden, inDeletedCategory, UUID.randomUUID())) {
            assertThat(rejection(() -> start(casaTable, "req-" + UUID.randomUUID().toString().substring(0, 12),
                    new Line(id, 1, null, List.of()))).status()).as("product %s", id).isEqualTo(HttpStatus.CONFLICT);
        }
        assertNothingStored();
    }

    @Test
    void staleDeletedOrUnavailableOptionsAreRefused() {
        UUID deletedOption = option(casaId, extrasGroup, "Deleted extra", 500, true);
        jdbc.update("update modifier_options set deleted_at = now() where id = ?", deletedOption);
        UUID offOption = option(casaId, extrasGroup, "Off extra", 500, false);
        UUID deletedGroup = group(casaId, sisig, "Deleted group", 0, 1);
        UUID inDeletedGroup = option(casaId, deletedGroup, "In deleted group", 500, true);
        jdbc.update("update modifier_groups set deleted_at = now() where id = ?", deletedGroup);

        int n = 0;
        for (UUID stale : List.of(deletedOption, offOption, inDeletedGroup)) {
            assertThat(rejection(() -> start(casaTable, "req-stale-" + stale.toString().substring(0, 8),
                    new Line(sisig, 1, null, List.of(plain, stale)))).status()).isEqualTo(HttpStatus.CONFLICT);
            n++;
        }
        assertThat(n).isEqualTo(3);
        assertNothingStored();
    }

    @Test
    void requiredAndMaximumSelectionsAreEnforcedAgainstTheLiveCatalog() {
        assertThat(rejection(() -> start(casaTable, "req-0000001", new Line(sisig, 1, null, List.of()))).status())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(rejection(() -> start(casaTable, "req-0000002",
                new Line(sisig, 1, null, List.of(plain, garlic)))).status()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(rejection(() -> start(casaTable, "req-0000003",
                new Line(sisig, 1, null, List.of(plain, egg, bacon, option(casaId, extrasGroup, "Third", 1, true)))))
                .status()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertNothingStored();
    }

    @Test
    void aCatalogChangeBetweenTwoOrdersIsPickedUpBecauseTheCatalogIsReadInsideEveryCheckout() {
        assertThat(start(casaTable, "req-0000001", new Line(adobo, 1, null, List.of())).totalCentavos())
                .isEqualTo(15_000L);

        jdbc.update("update products set price_centavos = 16_500 where id = ?", adobo);

        assertThat(start(casaTable, "req-0000002", new Line(adobo, 1, null, List.of())).totalCentavos())
                .isEqualTo(16_500L);
    }

    // -------------------------------------------------------------------------------------- idempotency

    @Test
    void repeatingTheSameRequestReturnsTheSamePendingOrderWithoutANewNumberOrRows() {
        Line[] lines = {new Line(sisig, 2, "no egg", List.of(egg, garlic)), new Line(adobo, 1, null, List.of())};
        PendingCheckout first = start(casaTable, "req-0000001", lines);

        PendingCheckout again = start(casaTable, "req-0000001", lines);

        assertThat(again.orderId()).isEqualTo(first.orderId());
        assertThat(again.publicId()).isEqualTo(first.publicId());
        assertThat(again.orderNumber()).isEqualTo(first.orderNumber());
        assertThat(again.totalCentavos()).isEqualTo(first.totalCentavos());
        assertThat(again.status()).isEqualTo(OrderStatus.AWAITING_PAYMENT);
        assertThat(again.replayed()).isTrue();
        assertThat(again.orderToken()).as("the plaintext token is returned once").isNull();
        assertThat(count("select count(*) from orders")).isEqualTo(1);
        assertThat(count("select count(*) from order_items")).isEqualTo(2);
        assertThat(start(casaTable, "req-0000002", new Line(adobo, 1, null, List.of())).orderNumber())
                .isEqualTo(todayNumber(2));
    }

    @Test
    void theSameRequestWithItsOptionsInAnotherOrderIsTheSameRequest() {
        PendingCheckout first = start(casaTable, "req-0000001", new Line(sisig, 1, null, List.of(plain, egg, bacon)));

        PendingCheckout again = start(casaTable, "req-0000001", new Line(sisig, 1, null, List.of(bacon, plain, egg)));

        assertThat(again.orderId()).isEqualTo(first.orderId());
    }

    @Test
    void aRepeatedRequestIsNotPricedAgain() {
        PendingCheckout first = start(casaTable, "req-0000001", new Line(adobo, 1, null, List.of()));
        jdbc.update("update products set price_centavos = 99_000, available = false where id = ?", adobo);

        PendingCheckout again = start(casaTable, "req-0000001", new Line(adobo, 1, null, List.of()));

        assertThat(again.orderId()).isEqualTo(first.orderId());
        assertThat(again.totalCentavos()).isEqualTo(15_000L);
    }

    @Test
    void theSameKeyWithDifferentContentIsAConflict() {
        start(casaTable, "req-0000001", new Line(sisig, 1, "a", List.of(plain)));
        TableResolution otherTable = table(casaId, "Casa Verde", "casa-verde", "Table 8");

        List<Runnable> variations = List.of(
                () -> start(casaTable, "req-0000001", new Line(adobo, 1, null, List.of())),
                () -> start(casaTable, "req-0000001", new Line(sisig, 2, "a", List.of(plain))),
                () -> start(casaTable, "req-0000001", new Line(sisig, 1, "b", List.of(plain))),
                () -> start(casaTable, "req-0000001", new Line(sisig, 1, "a", List.of(garlic))),
                () -> start(casaTable, "req-0000001", new Line(sisig, 1, "a", List.of(plain, egg))),
                () -> start(casaTable, "req-0000001", new Line(sisig, 1, "a", List.of(plain)),
                        new Line(adobo, 1, null, List.of())),
                () -> start(otherTable, "req-0000001", new Line(sisig, 1, "a", List.of(plain))));
        for (Runnable variation : variations) {
            ApiProblemException problem = rejection(variation);
            assertThat(problem.status()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(problem.getMessage()).contains("request");
        }
        assertThat(count("select count(*) from orders")).isEqualTo(1);
    }

    @Test
    void theSameKeyIsIndependentInAnotherRestaurant() {
        PendingCheckout casa = start(casaTable, "req-0000001", new Line(adobo, 1, null, List.of()));
        UUID azulCategory = category(azulId, "Mains", true);
        UUID azulProduct = product(azulId, azulCategory, "Lechon", 20_000, true);

        PendingCheckout azul = start(azulTable, "req-0000001", new Line(azulProduct, 1, null, List.of()));

        assertThat(azul.orderId()).isNotEqualTo(casa.orderId());
        assertThat(azul.replayed()).isFalse();
        assertThat(azul.orderNumber()).isEqualTo(todayNumber(1));
    }

    @Test
    void simultaneousIdenticalRequestsCreateExactlyOneOrder() throws Exception {
        List<PendingCheckout> results = runConcurrently(8, i ->
                () -> start(casaTable, "req-0000001", new Line(sisig, 1, null, List.of(plain, egg))));

        assertThat(results).extracting(PendingCheckout::orderId).containsOnly(results.get(0).orderId());
        assertThat(results).filteredOn(r -> !r.replayed()).hasSize(1);
        assertThat(results).filteredOn(r -> r.orderToken() != null).hasSize(1);
        assertThat(count("select count(*) from orders")).isEqualTo(1);
        assertThat(count("select count(*) from order_items")).isEqualTo(1);
        assertThat(count("select count(*) from order_item_modifiers")).isEqualTo(2);
    }

    @Test
    void simultaneousRequestsWithOneKeyAndDifferentContentAcceptExactlyOne() throws Exception {
        UUID[] products = {adobo, sisig};
        List<Object> outcomes = runConcurrentlyCapturing(8, i -> () -> {
            Line line = i % 2 == 0
                    ? new Line(adobo, 1 + i, null, List.of())
                    : new Line(sisig, 1, "variant " + i, List.of(plain));
            return start(casaTable, "req-0000001", line);
        });

        List<PendingCheckout> accepted = outcomes.stream().filter(PendingCheckout.class::isInstance)
                .map(PendingCheckout.class::cast).toList();
        List<ApiProblemException> refused = outcomes.stream().filter(ApiProblemException.class::isInstance)
                .map(ApiProblemException.class::cast).toList();
        assertThat(products).hasSize(2);
        assertThat(accepted).filteredOn(r -> !r.replayed()).hasSize(1);
        assertThat(refused).isNotEmpty().allSatisfy(p -> assertThat(p.status()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(accepted.size() + refused.size()).isEqualTo(8);
        assertThat(count("select count(*) from orders")).isEqualTo(1);
    }

    // ----------------------------------------------------------------------------------- order numbers

    @Test
    void numbersAreReadablePerRestaurantAndStartAtOneEachDay() {
        PendingCheckout casa1 = start(casaTable, "req-0000001", new Line(adobo, 1, null, List.of()));
        PendingCheckout casa2 = start(casaTable, "req-0000002", new Line(adobo, 1, null, List.of()));
        UUID azulCategory = category(azulId, "Mains", true);
        UUID azulProduct = product(azulId, azulCategory, "Lechon", 20_000, true);
        PendingCheckout azul1 = start(azulTable, "req-0000001", new Line(azulProduct, 1, null, List.of()));

        assertThat(casa1.orderNumber()).matches("^\\d{8}-0001$").isEqualTo(todayNumber(1));
        assertThat(casa2.orderNumber()).isEqualTo(todayNumber(2));
        assertThat(azul1.orderNumber()).isEqualTo(todayNumber(1));

        LocalDate tomorrow = LocalDate.now(MANILA).plusDays(1);
        assertThat(nextNumber(tomorrow))
                .isEqualTo(tomorrow.format(DateTimeFormatter.BASIC_ISO_DATE) + "-0001");
        assertThat(nextNumber(tomorrow))
                .isEqualTo(tomorrow.format(DateTimeFormatter.BASIC_ISO_DATE) + "-0002");
    }

    @Test
    void numberFormatKeepsFourDigitsAndGrowsPastNineThousandNineHundredNinetyNine() {
        assertThat(OrderNumbers.format(LocalDate.of(2026, 3, 9), 7)).isEqualTo("20260309-0007");
        assertThat(OrderNumbers.format(LocalDate.of(2026, 3, 9), 9_999)).isEqualTo("20260309-9999");
        assertThat(OrderNumbers.format(LocalDate.of(2026, 3, 9), 10_000)).isEqualTo("20260309-10000");
    }

    @Test
    void simultaneousOrdersOfOneRestaurantReceiveDistinctConsecutiveNumbers() throws Exception {
        int orders = 12;
        List<PendingCheckout> results = runConcurrently(orders, i ->
                () -> start(casaTable, "req-%07d".formatted(i), new Line(adobo, 1, null, List.of())));

        Set<String> distinct = results.stream().map(PendingCheckout::orderNumber).collect(Collectors.toSet());
        assertThat(distinct).hasSize(orders);
        assertThat(distinct).containsExactlyInAnyOrderElementsOf(
                IntStream.rangeClosed(1, orders).mapToObj(this::todayNumber).toList());
    }

    @Test
    void aRefusedOrderDoesNotConsumeANumber() {
        rejection(() -> start(casaTable, "req-0000001", new Line(UUID.randomUUID(), 1, null, List.of())));

        assertThat(start(casaTable, "req-0000002", new Line(adobo, 1, null, List.of())).orderNumber())
                .isEqualTo(todayNumber(1));
    }

    // --------------------------------------------------------------------- history survives catalog edits

    @Test
    void orderSnapshotsSurviveCatalogEditsAndSoftDeletion() {
        String admin = jwtService.issue(UUID.randomUUID(), new TenantId(casaId), List.of("ADMIN")).value();
        Response created = api.staff("POST", "/api/staff/v1/products", admin, Map.of(
                "categoryId", mains.toString(), "name", "Pancit", "priceCentavos", 12_000, "position", 0,
                "available", true, "modifierGroups", List.of(Map.of(
                        "name", "Noodles", "minSelections", 1, "maxSelections", 1, "position", 0,
                        "options", List.of(
                                Map.of("name", "Canton", "priceDeltaCentavos", 1_000, "position", 0,
                                        "available", true),
                                Map.of("name", "Bihon", "priceDeltaCentavos", 0, "position", 1,
                                        "available", true))))));
        assertThat(created.status()).as(created.body()).isEqualTo(201);
        UUID pancit = UUID.fromString(created.json("$.id"));
        UUID canton = UUID.fromString(created.json("$.modifierGroups[0].options[0].id"));

        PendingCheckout pending = start(casaTable, "req-0000001", new Line(pancit, 3, "hot", List.of(canton)));
        String view = api.get(STATUS_PATH + pending.publicId(), Map.of(TOKEN_HEADER, pending.orderToken())).body();
        List<Map<String, Object>> itemsBefore = jdbc.queryForList("select * from order_items");
        List<Map<String, Object>> modifiersBefore = jdbc.queryForList("select * from order_item_modifiers");

        // Rename, reprice and strip every modifier (soft-deleting the group and its options) ...
        Response edited = api.staff("PUT", "/api/staff/v1/products/" + pancit, admin, Map.of(
                "categoryId", mains.toString(), "name", "Renamed", "priceCentavos", 99_900, "position", 0,
                "available", true, "modifierGroups", List.of()));
        assertThat(edited.status()).as(edited.body()).isEqualTo(200);
        assertThat(count("select count(*) from modifier_options where id = ? and deleted_at is not null", canton))
                .isEqualTo(1);
        // ... then soft-delete the product itself.
        Response deleted = api.staff("DELETE", "/api/staff/v1/products/" + pancit, admin, null);
        assertThat(deleted.status()).as(deleted.body()).isEqualTo(204);
        assertThat(count("select count(*) from products where id = ? and deleted_at is not null", pancit))
                .isEqualTo(1);

        assertThat(jdbc.queryForList("select * from order_items")).isEqualTo(itemsBefore);
        assertThat(jdbc.queryForList("select * from order_item_modifiers")).isEqualTo(modifiersBefore);
        assertThat(api.get(STATUS_PATH + pending.publicId(), Map.of(TOKEN_HEADER, pending.orderToken())).body())
                .isEqualTo(view);
        assertThat(view).contains("Pancit").contains("Canton").contains("hot").doesNotContain("Renamed");
        assertThat(jdbc.queryForObject("select total_centavos from orders where id = ?", Long.class,
                pending.orderId())).isEqualTo(3 * (12_000L + 1_000L));
        // The deleted product can no longer be ordered, so a new order for it is refused.
        assertThat(rejection(() -> start(casaTable, "req-0000002", new Line(pancit, 1, null, List.of(canton))))
                .status()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void theDatabaseItselfRefusesToChangeOrDeleteSnapshots() {
        PendingCheckout pending = start(casaTable, "req-0000001", new Line(sisig, 1, null, List.of(plain)));

        for (String sql : List.of(
                "update order_items set product_name = 'x'",
                "update order_items set unit_price_centavos = 1",
                "update order_items set quantity = 5",
                "delete from order_items",
                "update order_item_modifiers set option_name = 'x'",
                "update order_item_modifiers set price_delta_centavos = 1",
                "delete from order_item_modifiers")) {
            assertThatThrownBy(() -> jdbc.update(sql)).as(sql).isInstanceOf(DataAccessException.class);
        }
        assertThat(jdbc.queryForObject("select product_name from order_items where order_id = ?", String.class,
                pending.orderId())).isEqualTo("Sisig");
    }

    @Test
    void deletingARestaurantWithOrdersIsRefusedAndNeverCascadesFinancialHistory() {
        start(casaTable, "req-0000001", new Line(adobo, 1, null, List.of()));

        assertThatThrownBy(() -> jdbc.update("delete from restaurants where id = ?", casaId))
                .isInstanceOf(DataAccessException.class);
        assertThat(count("select count(*) from orders")).isEqualTo(1);
        assertThat(count("select count(*) from order_items")).isEqualTo(1);
        assertThat(count("select count(*) from order_status_events")).isEqualTo(1);
        assertThat(count("select count(*) from restaurant_daily_order_counters")).isEqualTo(1);
        assertThat(jdbc.queryForList("select tc.table_name from information_schema.table_constraints tc "
                + "join information_schema.referential_constraints rc on rc.constraint_name = tc.constraint_name "
                + "where tc.table_name in ('orders','order_items','order_item_modifiers','order_status_events',"
                + "'restaurant_daily_order_counters') and rc.delete_rule = 'CASCADE'", String.class)).isEmpty();
    }

    @Test
    void statusValuesAndMoneyAreConstrainedByTheDatabase() {
        PendingCheckout pending = start(casaTable, "req-0000001", new Line(adobo, 1, null, List.of()));

        for (String status : List.of("PAYMENT_FAILED", "NEW", "ACCEPTED", "PREPARING", "READY", "COMPLETED")) {
            assertThat(jdbc.update("update orders set status = ? where id = ?", status, pending.orderId()))
                    .isEqualTo(1);
        }
        assertThatThrownBy(() -> jdbc.update("update orders set status = 'BOGUS' where id = ?", pending.orderId()))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("update orders set total_centavos = -1 where id = ?",
                pending.orderId())).isInstanceOf(DataAccessException.class);
    }

    // --------------------------------------------------------------------------------- the status route

    @Test
    void theStatusRouteShowsTheOrderToItsHolderAndNothingInternal() {
        PendingCheckout pending = start(casaTable, "req-0000001",
                new Line(sisig, 2, "extra spicy", List.of(garlic, egg)));

        Response response = status(pending.publicId(), pending.orderToken());

        assertThat(response.status()).as(response.body()).isEqualTo(200);
        assertThat(response.header("Content-Type")).startsWith("application/json");
        assertThat(response.header("Cache-Control")).contains("no-store");
        assertThat(response.<String>json("$.id")).isEqualTo(pending.publicId().toString());
        assertThat(response.<String>json("$.orderNumber")).isEqualTo(pending.orderNumber());
        assertThat(response.<String>json("$.status")).isEqualTo("AWAITING_PAYMENT");
        assertThat(response.<Number>json("$.totalCentavos").longValue()).isEqualTo(44_000L);
        assertThat(response.<String>json("$.currency")).isEqualTo("PHP");
        assertThat(response.<String>json("$.restaurant.name")).isEqualTo("Casa Verde");
        assertThat(response.<String>json("$.table.label")).isEqualTo("Table 7");
        assertThat(response.<String>json("$.items[0].name")).isEqualTo("Sisig");
        assertThat(response.<Integer>json("$.items[0].quantity")).isEqualTo(2);
        assertThat(response.<String>json("$.items[0].note")).isEqualTo("extra spicy");
        assertThat(response.<Number>json("$.items[0].unitPriceCentavos").longValue()).isEqualTo(18_000L);
        assertThat(response.<Number>json("$.items[0].lineTotalCentavos").longValue()).isEqualTo(44_000L);
        assertThat(response.<List<String>>json("$.items[0].modifiers[*].name")).containsExactly("Garlic", "Egg");
        assertThat(response.<List<String>>json("$.items[0].modifiers[*].group")).containsExactly("Rice", "Extras");
        assertThat(response.<List<String>>json("$.timeline[*].status")).containsExactly("AWAITING_PAYMENT");
        assertThat(response.<String>json("$.timeline[0].at")).isNotBlank();
        assertThat(response.body())
                .doesNotContain(casaId.toString()).doesNotContain(casaTable.tableId().toString())
                .doesNotContain(pending.orderId().toString()).doesNotContain(sisig.toString())
                .doesNotContain(garlic.toString()).doesNotContain(pending.orderToken())
                .doesNotContain("restaurantId").doesNotContain("tenant").doesNotContain("casa-verde")
                .doesNotContain("hash").doesNotContain("clientRequestId").doesNotContain("version");
    }

    @Test
    void theSnapshotLabelsDoNotFollowLaterRenamesOfTheTable() {
        PendingCheckout pending = start(casaTable, "req-0000001", new Line(adobo, 1, null, List.of()));
        jdbc.update("update dining_tables set label = 'Renamed' where id = ?", casaTable.tableId());

        assertThat(status(pending.publicId(), pending.orderToken()).<String>json("$.table.label"))
                .isEqualTo("Table 7");
    }

    @Test
    void everyWayOfNotHoldingTheOrderGetsTheSameNotFound() {
        PendingCheckout casaOrder = start(casaTable, "req-0000001", new Line(adobo, 1, null, List.of()));
        UUID azulCategory = category(azulId, "Mains", true);
        UUID azulProduct = product(azulId, azulCategory, "Lechon", 20_000, true);
        PendingCheckout azulOrder = start(azulTable, "req-0000001", new Line(azulProduct, 1, null, List.of()));

        List<Response> refusals = List.of(
                api.get(STATUS_PATH + casaOrder.publicId()), // no token header at all
                status(casaOrder.publicId(), ""),
                status(casaOrder.publicId(), "short"),
                status(casaOrder.publicId(), flip(casaOrder.orderToken())),
                status(casaOrder.publicId(), azulOrder.orderToken()), // another restaurant's token
                status(azulOrder.publicId(), casaOrder.orderToken()),
                status(UUID.randomUUID(), casaOrder.orderToken()), // unknown order
                api.get(STATUS_PATH + "not-a-uuid", Map.of(TOKEN_HEADER, casaOrder.orderToken())),
                api.send("GET", STATUS_PATH + casaOrder.publicId(), null, null,
                        Map.of(TOKEN_HEADER, "a".repeat(1000))));

        for (Response refusal : refusals) {
            assertThat(refusal.status()).as(refusal.body()).isEqualTo(404);
            assertThat(refusal.<String>json("$.detail")).isEqualTo(refusals.get(0).<String>json("$.detail"));
            assertThat(refusal.<String>json("$.title")).isEqualTo(refusals.get(0).<String>json("$.title"));
            assertThat(refusal.<String>json("$.type")).isEqualTo(refusals.get(0).<String>json("$.type"));
            assertThat(refusal.body()).doesNotContain(casaOrder.orderToken()).doesNotContain("Casa Verde");
        }
        assertThat(status(azulOrder.publicId(), azulOrder.orderToken()).status()).isEqualTo(200);
    }

    @Test
    void theStatusRouteIsOpenOnlyForTheExactGetAndNothingElseUnderOrders() {
        PendingCheckout pending = start(casaTable, "req-0000001", new Line(adobo, 1, null, List.of()));
        Map<String, String> token = Map.of(TOKEN_HEADER, pending.orderToken());

        assertThat(api.send("POST", STATUS_PATH + pending.publicId(), null, "{}", token).status()).isEqualTo(401);
        assertThat(api.send("DELETE", STATUS_PATH + pending.publicId(), null, null, token).status()).isEqualTo(401);
        assertThat(api.send("PUT", STATUS_PATH + pending.publicId(), null, "{}", token).status()).isEqualTo(401);
        assertThat(api.get("/api/public/v1/orders", token).status()).isEqualTo(401);
        assertThat(api.get(STATUS_PATH + pending.publicId() + "/extra", token).status()).isEqualTo(401);
        assertThat(api.get(STATUS_PATH + pending.publicId() + "/events", token).status()).isEqualTo(401);
    }

    // ----------------------------------------------------------------------------------------- helpers

    private PendingCheckout start(TableResolution table, String key, Line... lines) {
        return checkout.start(new StartCheckoutCommand(table, key, new CheckoutItems(List.of(lines))));
    }

    private Response status(UUID publicId, String token) {
        return api.get(STATUS_PATH + publicId, Map.of(TOKEN_HEADER, token));
    }

    private static ApiProblemException rejection(Runnable action) {
        return (ApiProblemException) assertThatThrownBy(action::run).isInstanceOf(ApiProblemException.class)
                .actual();
    }

    private void assertNothingStored() {
        assertThat(count("select count(*) from orders")).isZero();
        assertThat(count("select count(*) from order_items")).isZero();
        assertThat(count("select count(*) from order_item_modifiers")).isZero();
        assertThat(count("select count(*) from order_status_events")).isZero();
        assertThat(count("select count(*) from restaurant_daily_order_counters")).isZero();
    }

    private String nextNumber(LocalDate day) {
        return transaction.execute(status -> numbers.next(new TenantId(casaId), day));
    }

    private String todayNumber(int sequence) {
        return LocalDate.now(MANILA).format(DateTimeFormatter.BASIC_ISO_DATE) + "-%04d".formatted(sequence);
    }

    private int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    private static String flip(String token) {
        char last = token.charAt(token.length() - 1);
        return token.substring(0, token.length() - 1) + (last == 'A' ? 'B' : 'A');
    }

    private <T> List<T> runConcurrently(int threads, java.util.function.IntFunction<Callable<T>> work)
            throws Exception {
        List<T> results = new ArrayList<>();
        for (Object outcome : runConcurrentlyCapturing(threads, work)) {
            if (outcome instanceof Throwable failure) {
                throw new AssertionError("A concurrent request failed", failure);
            }
            @SuppressWarnings("unchecked")
            T value = (T) outcome;
            results.add(value);
        }
        return results;
    }

    /** Runs the tasks at the same instant and returns each result, or the exception it threw. */
    private <T> List<Object> runConcurrentlyCapturing(int threads, java.util.function.IntFunction<Callable<T>> work)
            throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch ready = new CountDownLatch(threads);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Object>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                Callable<T> task = work.apply(i);
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    try {
                        return task.call();
                    } catch (Throwable failure) {
                        return failure;
                    }
                }));
            }
            ready.await();
            go.countDown();
            List<Object> outcomes = new ArrayList<>();
            for (Future<Object> future : futures) {
                outcomes.add(future.get());
            }
            return outcomes;
        } finally {
            pool.shutdownNow();
        }
    }

    private UUID restaurant(String slug, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, ?, true)", id, slug, name);
        return id;
    }

    private TableResolution table(UUID restaurantId, String restaurantName, String slug, String label) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into dining_tables (id, restaurant_id, label, scene_token_hash, "
                + "scene_token_key_version, scene_token_nonce, scene_token_ciphertext) "
                + "values (?, ?, ?, sha256(gen_random_uuid()::text::bytea), 1, "
                + "decode('000000000000000000000000', 'hex'), '\\x01'::bytea)", id, restaurantId, label);
        return new TableResolution(new TenantId(restaurantId), id, label, restaurantName, slug);
    }

    private UUID category(UUID restaurantId, String name, boolean available) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into categories (id, restaurant_id, name, display_position, available) "
                + "values (?, ?, ?, 0, ?)", id, restaurantId, name, available);
        return id;
    }

    private UUID product(UUID restaurantId, UUID categoryId, String name, long price, boolean available) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into products (id, restaurant_id, category_id, name, price_centavos, display_position, "
                + "available) values (?, ?, ?, ?, ?, 0, ?)", id, restaurantId, categoryId, name, price, available);
        return id;
    }

    private UUID group(UUID restaurantId, UUID productId, String name, int min, int max) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into modifier_groups (id, restaurant_id, product_id, name, min_selections, "
                + "max_selections, display_position) values (?, ?, ?, ?, ?, ?, 0)",
                id, restaurantId, productId, name, min, max);
        return id;
    }

    private UUID option(UUID restaurantId, UUID groupId, String name, long delta, boolean available) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into modifier_options (id, restaurant_id, group_id, name, price_delta_centavos, "
                + "display_position, available) values (?, ?, ?, ?, ?, 0, ?)",
                id, restaurantId, groupId, name, delta, available);
        return id;
    }
}
