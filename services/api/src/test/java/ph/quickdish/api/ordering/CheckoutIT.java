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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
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
import ph.quickdish.api.testing.StaffTestTokens;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.json.JsonMapper;
import ph.quickdish.api.common.crypto.AssociatedData;
import ph.quickdish.api.common.crypto.CredentialCipher;
import ph.quickdish.api.common.crypto.CredentialCipherException;
import ph.quickdish.api.common.crypto.EncryptedValue;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.discount.DiscountPreference;
import ph.quickdish.api.discount.StatutoryClaimType;
import ph.quickdish.api.discount.StatutoryDiscountService;
import ph.quickdish.api.ordering.CheckoutItems.Line;
import ph.quickdish.api.ordering.OrderingHttpClient.Response;

/**
 * Pending-order creation against a real PostgreSQL: server-side pricing from the live catalog, immutable snapshots,
 * idempotency, daily order numbers under concurrency, the token-protected status route, and tenant isolation.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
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
    private StatutoryDiscountService discounts;
    @Autowired
    private OrderNumbers numbers;
    @Autowired
    private JwtService jwtService;

    @Autowired
    private CredentialCipher cipher;

    @Autowired
    private JsonMapper json;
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
    void chairSnapshotColumnsRemainNullableForLegacyOrdersAndUseACompositeForeignKey() {
        assertThat(jdbc.queryForObject("""
                select string_agg(column_name || ':' || is_nullable, ',' order by ordinal_position)
                from information_schema.columns
                where table_schema = 'public' and table_name = 'orders'
                  and column_name in ('chair_id', 'chair_label')
                """, String.class)).isEqualTo("chair_id:YES,chair_label:YES");
        assertThat(jdbc.queryForObject("""
                select pg_get_constraintdef(oid)
                from pg_constraint
                where conname = 'orders_chair_fk'
                """, String.class))
                .contains("FOREIGN KEY (restaurant_id, table_id, chair_id)")
                .contains("dining_chairs(restaurant_id, table_id, id)");
    }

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
        Map<String, Object> context = jdbc.queryForMap(
                "select chair_id, chair_label from orders where id = ?", pending.orderId());
        assertThat(context.get("chair_id")).isNotNull();
        assertThat(context.get("chair_label")).isEqualTo("Chair 01");
        Response status = status(pending.publicId(), pending.orderToken());
        assertThat((Object) status.json("$.statutoryClaim")).isNull();
        assertThat(status.<Boolean>json("$.calculation.provisional")).isFalse();
        assertThat(status.<Number>json("$.calculation.payableCentavos").longValue())
                .isEqualTo(pending.totalCentavos());
    }

    @Test
    void claimedCheckoutStoresOnePendingClaimAndReplaysOnlyIdenticalEvidence(CapturedOutput output) {
        UUID key = key("claim-1");
        StartCheckoutCommand.StatutoryClaim claim = new StartCheckoutCommand.StatutoryClaim(
                StatutoryClaimType.SENIOR_CITIZEN, "Juan Dela Cruz", "NCSC", "NCSC-12345678");

        PendingCheckout first = checkout.start(new StartCheckoutCommand(casaTable, key,
                new CheckoutItems(List.of(new Line(adobo, 1, null, List.of()))), claim));
        PendingCheckout replay = checkout.start(new StartCheckoutCommand(casaTable, key,
                new CheckoutItems(List.of(new Line(adobo, 1, null, List.of()))), claim));

        assertThat(first.claimStatus()).isEqualTo(ph.quickdish.api.discount.StatutoryClaimStatus.PENDING);
        assertThat(first.calculationSnapshotId()).isNotNull().isEqualTo(replay.calculationSnapshotId());
        assertThat(first.calculation().payableCentavos()).isEqualTo(replay.calculation().payableCentavos());
        assertThat(first.replayed()).isFalse();
        assertThat(replay.replayed()).isTrue();
        assertThat(count("select count(*) from statutory_claims where order_id = ?", first.orderId())).isEqualTo(1);
        assertThat(count("select count(*) from calculation_snapshots where order_id = ?", first.orderId()))
                .isEqualTo(1);
        assertThat(output.getAll()).doesNotContain("NCSC-12345678");

        Response pendingView = status(first.publicId(), first.orderToken());
        assertThat(pendingView.<String>json("$.statutoryClaim.type")).isEqualTo("SENIOR_CITIZEN");
        assertThat(pendingView.<String>json("$.statutoryClaim.status")).isEqualTo("PENDING");
        assertThat(pendingView.<String>json("$.statutoryClaim.maskedIdReference")).isEqualTo("••••5678");
        assertThat(pendingView.body()).doesNotContain("Juan Dela Cruz").doesNotContain("NCSC-12345678");
        assertThat(pendingView.<Boolean>json("$.calculation.provisional")).isTrue();
        assertThat(pendingView.<Number>json("$.calculation.vatExemptCentavos").longValue()).isEqualTo(1_607L);
        assertThat(pendingView.<Number>json("$.calculation.statutoryDiscountCentavos").longValue())
                .isEqualTo(2_679L);
        assertThat(pendingView.<Number>json("$.calculation.payableCentavos").longValue()).isEqualTo(10_714L);

        UUID claimId = jdbc.queryForObject("select id from statutory_claims where order_id = ?", UUID.class,
                first.orderId());
        discounts.verify(new TenantId(casaId), claimId, 0, UUID.randomUUID());
        Response verifiedView = status(first.publicId(), first.orderToken());
        assertThat(verifiedView.<String>json("$.statutoryClaim.status")).isEqualTo("VERIFIED");
        assertThat(verifiedView.<Boolean>json("$.calculation.provisional")).isFalse();
        assertThat(count("select count(*) from calculation_snapshots where order_id = ?", first.orderId()))
                .isEqualTo(2);

        StartCheckoutCommand.StatutoryClaim changed = new StartCheckoutCommand.StatutoryClaim(
                StatutoryClaimType.SENIOR_CITIZEN, "Juan Dela Cruz", "NCSC", "NCSC-87654321");
        assertThat(rejection(() -> checkout.start(new StartCheckoutCommand(casaTable, key,
                new CheckoutItems(List.of(new Line(adobo, 1, null, List.of()))), changed))).status())
                .isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void rejectedClaimStatusShowsReasonAndStoredRegularCalculationWithoutEvidence() {
        StartCheckoutCommand.StatutoryClaim claim = new StartCheckoutCommand.StatutoryClaim(
                StatutoryClaimType.PWD, "Maria Santos", "PWD_ID", "PWD-87654321");
        PendingCheckout pending = checkout.start(new StartCheckoutCommand(casaTable, key("claim-rejected"),
                new CheckoutItems(List.of(new Line(adobo, 1, null, List.of()))), claim));
        UUID claimId = jdbc.queryForObject("select id from statutory_claims where order_id = ?", UUID.class,
                pending.orderId());
        discounts.reject(new TenantId(casaId), claimId, 0, UUID.randomUUID(), "ID could not be verified");
        jdbc.update("update products set price_centavos = 99999 where id = ?", adobo);

        Response view = status(pending.publicId(), pending.orderToken());

        assertThat(view.<String>json("$.statutoryClaim.status")).isEqualTo("REJECTED");
        assertThat(view.<String>json("$.statutoryClaim.rejectionReason")).isEqualTo("ID could not be verified");
        assertThat(view.<Number>json("$.calculation.grossCentavos").longValue()).isEqualTo(15_000L);
        assertThat(view.<Number>json("$.calculation.vatExemptCentavos").longValue()).isZero();
        assertThat(view.<Number>json("$.calculation.statutoryDiscountCentavos").longValue()).isZero();
        assertThat(view.<Number>json("$.calculation.payableCentavos").longValue()).isEqualTo(15_000L);
        assertThat(view.body()).doesNotContain("Maria Santos").doesNotContain("PWD-87654321");
    }

    /**
     * Release 2: the one lawful refusal of a checkout. The diner asked to keep today's deal while it costs them
     * more than the discount their own order qualifies for, so the refusal names that amount - the statutory
     * payable of this order, not a fixed figure - and the whole checkout rolls back.
     */
    @Test
    void aMerchantPreferenceThatCostsMoreIsRefusedWithA422NamingTheStatutoryPayable() {
        StartCheckoutCommand.StatutoryClaim keepTheDeal = new StartCheckoutCommand.StatutoryClaim(
                StatutoryClaimType.SENIOR_CITIZEN, DiscountPreference.MERCHANT, "Juan Dela Cruz", "NCSC",
                "NCSC-12345678");

        ApiProblemException refused = rejection(() -> checkout.start(new StartCheckoutCommand(casaTable,
                key("preference-unlawful"), new CheckoutItems(List.of(new Line(adobo, 1, null, List.of()))),
                keepTheDeal)));

        assertThat(refused.status()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        // One Adobo at 15000: the statutory candidate pays 10714, which is what the detail must name.
        assertThat(refused.getMessage()).contains("107.14").doesNotContain("150.00");
        assertNothingStored();
        assertThat(count("select count(*) from statutory_claims")).isZero();
        assertThat(count("select count(*) from calculation_snapshots")).isZero();
        assertThat(count("select count(*) from order_discount_selections")).isZero();
    }

    /**
     * The status discrimination of design 17: the two selector failures must not collapse onto one HTTP code.
     * {@code start} catches {@code UnlawfulDiscountPreferenceException} and nothing wider, so every other failure
     * of the same call - the {@code CANCELLED} precondition of the selector, {@code requireOrder} and the evidence
     * checks, all of which throw {@link IllegalArgumentException} - escapes uncaught, which the global handler
     * answers with a {@code 500} rather than a {@code 422} naming an amount that was never computed.
     */
    @Test
    void aDefectInsideTheSameCallIsNotCollapsedOntoTheLawfulRefusal() {
        StartCheckoutCommand.StatutoryClaim blankEvidence = new StartCheckoutCommand.StatutoryClaim(
                StatutoryClaimType.SENIOR_CITIZEN, DiscountPreference.BEST, "   ", "NCSC", "NCSC-12345678");

        assertThatThrownBy(() -> checkout.start(new StartCheckoutCommand(casaTable, key("preference-defect"),
                new CheckoutItems(List.of(new Line(adobo, 1, null, List.of()))), blankEvidence)))
                .isInstanceOf(IllegalArgumentException.class)
                .isNotInstanceOf(ApiProblemException.class)
                .hasMessageContaining("customerName");

        assertNothingStored();
        assertThat(count("select count(*) from statutory_claims")).isZero();
        assertThat(count("select count(*) from order_discount_selections")).isZero();
    }

    @Test
    void twoChairsOrderIndependentlyAndOneChairCanOrderRepeatedlyWithImmutableSnapshots() {
        TableResolution secondChair = addChair(casaTable, "Chair 02");

        PendingCheckout first = start(casaTable, "req-chair-001", new Line(adobo, 1, null, List.of()));
        PendingCheckout second = start(secondChair, "req-chair-002", new Line(adobo, 1, null, List.of()));
        PendingCheckout repeatSeat = start(casaTable, "req-chair-003", new Line(adobo, 1, null, List.of()));

        assertThat(orderChairId(first.orderId())).isEqualTo(casaTable.chairId());
        assertThat(orderChairId(second.orderId())).isEqualTo(secondChair.chairId()).isNotEqualTo(casaTable.chairId());
        assertThat(orderChairId(repeatSeat.orderId())).isEqualTo(casaTable.chairId());

        jdbc.update("update dining_tables set label = 'Patio 9' where id = ?", casaTable.tableId());
        jdbc.update("update dining_chairs set label = 'Window Seat' where id = ?", casaTable.chairId());

        assertThat(jdbc.queryForMap("select table_label, chair_label from orders where id = ?", first.orderId()))
                .containsEntry("table_label", "Table 7").containsEntry("chair_label", "Chair 01");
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
    void theOrderTokenIsRandomAndStoredOnlyAsItsSha256AndASealedCopyBoundToTheOrder() throws Exception {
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
        // The sealed copy: 12-byte nonce, 43 token bytes + 16-byte tag, no plaintext, bound to restaurant and order.
        Map<String, Object> row = jdbc.queryForMap("select access_token_key_version, access_token_nonce, "
                + "access_token_ciphertext from orders where id = ?", first.orderId());
        EncryptedValue sealed = new EncryptedValue(((Number) row.get("access_token_key_version")).intValue(),
                (byte[]) row.get("access_token_nonce"), (byte[]) row.get("access_token_ciphertext"));
        assertThat(sealed.nonce()).hasSize(12);
        assertThat(sealed.ciphertext()).hasSize(43 + 16);
        assertThat(new String(sealed.ciphertext(), StandardCharsets.ISO_8859_1)).doesNotContain(first.orderToken());
        AssociatedData context = AssociatedData.forSubject("order-status-token", casaId, first.orderId());
        assertThat(cipher.decrypt(sealed, context)).isEqualTo(first.orderToken());
        assertThatThrownBy(() -> cipher.decrypt(sealed,
                AssociatedData.forSubject("order-status-token", casaId, UUID.randomUUID())))
                .as("another order").isInstanceOf(CredentialCipherException.class);
        assertThatThrownBy(() -> cipher.decrypt(sealed,
                AssociatedData.forSubject("order-status-token", azulId, first.orderId())))
                .as("another restaurant").isInstanceOf(CredentialCipherException.class);
        assertThatThrownBy(() -> cipher.decrypt(sealed,
                AssociatedData.forSubject("scene-token", casaId, first.orderId())))
                .as("another purpose").isInstanceOf(CredentialCipherException.class);
    }

    @Test
    void theClientRequestIdIsARequiredUuidAndTheColumnRefusesAnyOtherText() {
        assertThat(rejection(() -> startWithKey(casaTable, null, new Line(adobo, 1, null, List.of()))).status())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertNothingStored();
        assertThat(jdbc.queryForObject("select data_type from information_schema.columns "
                + "where table_name = 'orders' and column_name = 'client_request_id'", String.class))
                .isEqualTo("uuid");
        PendingCheckout pending = start(casaTable, "req-0000001", new Line(adobo, 1, null, List.of()));
        for (String bad : List.of("short-key", "req-0000001", "", "A".repeat(64))) {
            assertThatThrownBy(() -> jdbc.update("update orders set client_request_id = ?::uuid where id = ?", bad,
                    pending.orderId())).as("key %s", bad).isInstanceOf(DataAccessException.class);
        }
    }

    @Test
    void theAppsJsonReaderRefusesEveryNoncanonicalKeyBeforeAnythingCanBeClaimed() {
        String body = "{\"clientRequestId\":%s,\"items\":[{\"productId\":\"%s\",\"quantity\":1}]}";
        UUID canonical = key("json-canonical");
        CheckoutRequest parsed = json.readValue(body.formatted("\"" + canonical + "\"", adobo),
                CheckoutRequest.class);
        assertThat(parsed.clientRequestId()).isEqualTo(canonical);
        assertThat(checkout.start(parsed.toCommand(casaTable)).replayed()).isFalse();
        for (String bad : List.of("\"short-key\"", "\"req-0000001\"", "\"" + canonical.toString().toUpperCase() + "\"",
                "\"" + canonical.toString().replace("-", "") + "\"", "\"1-1-1-1-1\"", "\"{" + canonical + "}\"",
                "\"urn:uuid:" + canonical + "\"", "\" " + canonical + "\"", "\"AAAAAAAAAAAAAAAAAAAAAA==\"", "\"\"",
                "123", "true", "[]", "{}")) {
            assertThatThrownBy(() -> json.readValue(body.formatted(bad, adobo), CheckoutRequest.class))
                    .as("key %s", bad).isInstanceOf(DatabindException.class);
        }
        assertThatThrownBy(() -> json.readValue("{\"clientRequestId\":\"" + canonical + "\",\"items\":[],"
                + "\"totalCentavos\":1}", CheckoutRequest.class)).as("a client price field")
                .isInstanceOf(DatabindException.class);
        assertThat(count("select count(*) from orders")).isEqualTo(1);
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
        assertThat(again.orderToken()).as("a matching repeat returns the same token, not a new one")
                .isEqualTo(first.orderToken());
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
    void aReplayIsRefusedOnceTheRestaurantCancelledTheOrder() {
        PendingCheckout first = start(casaTable, "req-0000001", new Line(adobo, 1, null, List.of()));
        cancel(first.orderId());

        ApiProblemException problem = rejection(() ->
                start(casaTable, "req-0000001", new Line(adobo, 1, null, List.of())));

        assertThat(problem.status()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(problem.problemCode()).isEqualTo("order-cancelled");
        assertThat(problem.getMessage()).doesNotContain(first.orderToken());
        // A fresh request key is the remedy: it starts a real order of its own.
        PendingCheckout fresh = start(casaTable, "req-0000002", new Line(adobo, 1, null, List.of()));
        assertThat(fresh.orderId()).isNotEqualTo(first.orderId());
        assertThat(fresh.replayed()).isFalse();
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
        assertThat(results).extracting(PendingCheckout::orderToken).doesNotContainNull()
                .containsOnly(results.get(0).orderToken());
        for (PendingCheckout result : results) {
            assertThat(status(result.publicId(), result.orderToken()).status()).isEqualTo(200);
        }
        assertThat(count("select count(distinct access_token_hash) from orders")).isEqualTo(1);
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

    // ----------------------------------------------------------------- lost responses and the order token
    @Test
    void aLostResponseIsRecoveredByRepeatingTheRequestAndTheSameTokenWorks(CapturedOutput output) {
        Line line = new Line(sisig, 1, "n", List.of(plain, egg));
        PendingCheckout first = start(casaTable, "req-0000001", line);
        String firstToken = first.orderToken();
        Map<String, Object> before = tokenColumns(first.orderId());
        // The response never reached the customer, so only the request is repeated, any number of times.
        for (int attempt = 0; attempt < 3; attempt++) {
            PendingCheckout recovered = start(casaTable, "req-0000001", line);
            assertThat(recovered.replayed()).isTrue();
            assertThat(recovered.orderId()).isEqualTo(first.orderId());
            assertThat(recovered.orderToken()).isEqualTo(firstToken);
            assertThat(status(recovered.publicId(), recovered.orderToken()).status()).isEqualTo(200);
        }
        assertThat(status(first.publicId(), firstToken).status()).isEqualTo(200);
        assertThat(tokenColumns(first.orderId())).as("nothing was minted or rotated").isEqualTo(before);
        assertThat(output.getAll()).as("the token is never logged").doesNotContain(firstToken);
    }

    @Test
    void aMatchingRepeatAfterTheOrderMovedOnReturnsTheSameTokenAndTheCurrentStatus() {
        PendingCheckout first = start(casaTable, "req-0000001", new Line(adobo, 1, null, List.of()));
        jdbc.update("update orders set status = 'NEW' where id = ?", first.orderId());
        PendingCheckout again = start(casaTable, "req-0000001", new Line(adobo, 1, null, List.of()));
        assertThat(again.replayed()).isTrue();
        assertThat(again.status()).isEqualTo(OrderStatus.NEW);
        assertThat(again.orderToken()).isEqualTo(first.orderToken());
        assertThat(status(again.publicId(), again.orderToken()).<String>json("$.status")).isEqualTo("NEW");
    }

    @Test
    void aRepeatWithDifferentContentIsRefusedAndNeverLearnsTheToken() {
        PendingCheckout first = start(casaTable, "req-0000001", new Line(adobo, 1, null, List.of()));
        ApiProblemException problem = rejection(() ->
                start(casaTable, "req-0000001", new Line(adobo, 2, null, List.of())));
        assertThat(problem.status()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(problem.getMessage()).doesNotContain(first.orderToken());
    }

    @Test
    void aSealedTokenMovedToAnotherOrderOrNotMatchingItsHashIsNeverReturned() {
        PendingCheckout a = start(casaTable, "req-0000001", new Line(adobo, 1, null, List.of()));
        PendingCheckout b = start(casaTable, "req-0000002", new Line(adobo, 1, null, List.of()));
        // Order b's sealed copy is valid, but only for order b: it must not open as order a's.
        jdbc.update("update orders set access_token_key_version = b.access_token_key_version, "
                + "access_token_nonce = b.access_token_nonce, access_token_ciphertext = b.access_token_ciphertext "
                + "from orders b where b.id = ? and orders.id = ?", b.orderId(), a.orderId());
        assertThatThrownBy(() -> start(casaTable, "req-0000001", new Line(adobo, 1, null, List.of())))
                .isInstanceOf(CredentialCipherException.class);
        // A copy that decrypts for its own order but no longer matches the stored hash is refused as well.
        jdbc.update("update orders set access_token_hash = sha256('another token'::bytea) where id = ?",
                b.orderId());
        assertThatThrownBy(() -> start(casaTable, "req-0000002", new Line(adobo, 1, null, List.of())))
                .isInstanceOf(IllegalStateException.class);
    }

    // ------------------------------------------------------------------------- stock and sold out

    /**
     * The one assertion the stock feature rests on: when two diners order the last unit at the same instant,
     * exactly one order exists afterwards and the count is zero, never minus one. Both requests are real checkouts
     * against the same tracked product, started together, so the conditional UPDATE in {@code ProductStockService}
     * is what has to hold -- nothing in the test serialises them.
     */
    @Test
    void twoOrdersRacingForTheLastUnitCannotBothHaveIt() throws Exception {
        seedMenuVersion();
        jdbc.update("update products set stock_quantity = 1 where id = ?", adobo);

        List<Object> outcomes = runConcurrentlyCapturing(2, index -> () ->
                start(casaTable, "req-stock-" + index, new Line(adobo, 1, null, List.of())));

        List<Object> created = outcomes.stream().filter(PendingCheckout.class::isInstance).toList();
        List<Object> refused = outcomes.stream().filter(ApiProblemException.class::isInstance).toList();
        assertThat(created).as("exactly one diner gets the last Adobo").hasSize(1);
        assertThat(refused).hasSize(1);
        ApiProblemException problem = (ApiProblemException) refused.getFirst();
        assertThat(problem.status()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(problem.problemCode()).isEqualTo("product-sold-out");
        assertThat(problem.getMessage()).contains("Adobo");
        assertThat(jdbc.queryForObject("select stock_quantity from products where id = ?", Integer.class, adobo))
                .as("the count can reach zero and never pass it").isZero();
        assertThat(jdbc.queryForObject("select count(*) from order_items where product_id = ?", Integer.class,
                adobo)).as("the refused checkout left no order behind").isEqualTo(1);
    }

    // --------------------------------------------------------------- one catalog version per order
    @Test
    void aCatalogWriteInFlightHoldsBackCheckoutSoTheOrderIsPricedFromOneCommittedMenu() throws Exception {
        seedMenuVersion();
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // A staff catalog write: takes the version row exclusively (as Task 5 does), changes two prices, and
            // keeps the transaction open.
            Future<?> writer = pool.submit(() -> transaction.executeWithoutResult(status -> {
                jdbc.queryForObject("select version from restaurant_menu_versions where restaurant_id = ? "
                        + "for update", Long.class, casaId);
                jdbc.update("update products set price_centavos = 16_500 where id = ?", adobo);
                jdbc.update("update modifier_options set price_delta_centavos = 4_000 where id = ?", garlic);
                locked.countDown();
                await(release);
                jdbc.update("update restaurant_menu_versions set version = version + 1 where restaurant_id = ?",
                        casaId);
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            Future<PendingCheckout> order = pool.submit(() -> start(casaTable, "req-0000001",
                    new Line(adobo, 1, null, List.of()), new Line(sisig, 1, null, List.of(garlic))));
            Thread.sleep(750);
            assertThat(order.isDone()).as("checkout waits for the catalog write instead of reading half of it")
                    .isFalse();
            release.countDown();
            writer.get(10, TimeUnit.SECONDS);
            // Both lines carry the new prices: the order saw the committed menu, never a mix of old and new.
            assertThat(order.get(10, TimeUnit.SECONDS).totalCentavos()).isEqualTo(16_500L + 18_000L + 4_000L);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void checkoutsShareTheMenuVersionLockSoOneInFlightCheckoutNeverBlocksAnother() throws Exception {
        seedMenuVersion();
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // Stands for a checkout that is mid-transaction: the same shared lock on the version row.
            Future<?> inFlight = pool.submit(() -> transaction.executeWithoutResult(status -> {
                jdbc.queryForObject("select version from restaurant_menu_versions where restaurant_id = ? "
                        + "for share", Long.class, casaId);
                locked.countDown();
                await(release);
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            Future<PendingCheckout> other = pool.submit(() ->
                    start(casaTable, "req-0000001", new Line(adobo, 1, null, List.of())));
            assertThat(other.get(10, TimeUnit.SECONDS).totalCentavos()).isEqualTo(15_000L);
            assertThat(inFlight.isDone()).as("the first transaction was still open").isFalse();
            release.countDown();
            inFlight.get(10, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void anInFlightCheckoutHoldsBackTheRealStaffCatalogWriteThroughTheSameVersionRow() throws Exception {
        seedMenuVersion();
        String admin = StaffTestTokens.issueFor(jwtService, jdbc, casaId, List.of("ADMIN"));
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> inFlight = pool.submit(() -> transaction.executeWithoutResult(status -> {
                jdbc.queryForObject("select version from restaurant_menu_versions where restaurant_id = ? "
                        + "for share", Long.class, casaId);
                locked.countDown();
                await(release);
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            Future<Response> edit = pool.submit(() -> api.staff("PUT", "/api/staff/v1/products/" + adobo, admin,
                    Map.of("categoryId", mains.toString(), "name", "Adobo", "priceCentavos", 16_500,
                            "position", 0, "available", true, "chefRecommended", false, "taxTreatment", "VATABLE", "statutoryDiscountEligible", true,
                            "modifierGroups", List.of())));
            Thread.sleep(750);
            assertThat(edit.isDone()).as("the catalog write waits for the order in flight").isFalse();
            release.countDown();
            inFlight.get(10, TimeUnit.SECONDS);
            assertThat(edit.get(10, TimeUnit.SECONDS).status()).isEqualTo(200);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    // ------------------------------------------------------- the table is checked inside the transaction
    @Test
    void aTableSwitchedOffAfterTheScanIsRefusedAndNothingIsStored() {
        jdbc.update("update dining_tables set active = false where id = ?", casaTable.tableId());
        ApiProblemException problem = rejection(() ->
                start(casaTable, "req-0000001", new Line(adobo, 1, null, List.of())));
        assertThat(problem.status()).isEqualTo(HttpStatus.NOT_FOUND);
        assertNothingStored();
    }

    @Test
    void aChairDisabledAfterTheScanIsRefusedWithoutAffectingOtherChairs() {
        TableResolution secondChair = addChair(casaTable, "Chair 02");
        jdbc.update("update dining_chairs set ordering_enabled = false where id = ?", casaTable.chairId());

        assertThat(rejection(() -> start(casaTable, "req-chair-off", new Line(adobo, 1, null, List.of()))).status())
                .isEqualTo(HttpStatus.NOT_FOUND);
        PendingCheckout allowed = start(secondChair, "req-chair-on", new Line(adobo, 1, null, List.of()));
        assertThat(orderChairId(allowed.orderId())).isEqualTo(secondChair.chairId());
    }

    @Test
    void aRestaurantSwitchedOffAfterTheScanIsRefusedAndNothingIsStored() {
        jdbc.update("update restaurants set active = false where id = ?", casaId);
        assertThat(rejection(() -> start(casaTable, "req-0000001", new Line(adobo, 1, null, List.of()))).status())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertNothingStored();
    }

    @Test
    void aTableOfAnotherRestaurantNamedByTheResolutionIsRefused() {
        TableResolution forged = new TableResolution(new TenantId(casaId), azulTable.tableId(), "Table 1",
                azulTable.chairId(), "Chair 01", true, "Casa Verde", "casa-verde");
        assertThat(rejection(() -> start(forged, "req-0000001", new Line(adobo, 1, null, List.of()))).status())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertNothingStored();
    }

    @Test
    void aChairThatDoesNotBelongToTheResolvedTableIsRefused() {
        TableResolution mismatched = new TableResolution(casaTable.tenantId(), casaTable.tableId(),
                casaTable.tableLabel(), azulTable.chairId(), azulTable.chairLabel(), true,
                casaTable.restaurantName(), casaTable.restaurantSlug());
        assertThat(rejection(() -> start(mismatched, "req-chair-mismatch",
                new Line(adobo, 1, null, List.of()))).status()).isEqualTo(HttpStatus.NOT_FOUND);
        assertNothingStored();
    }

    @Test
    void theOrderStoresTheTableAndRestaurantNamesReadInsideTheTransactionNotTheScannedOnes() {
        jdbc.update("update dining_tables set label = 'Patio 3' where id = ?", casaTable.tableId());
        jdbc.update("update restaurants set name = 'Casa Verde Grill' where id = ?", casaId);
        TableResolution stale = new TableResolution(new TenantId(casaId), casaTable.tableId(), "Stale label",
                casaTable.chairId(), "Stale chair", true, "Stale name", "casa-verde");
        PendingCheckout pending = start(stale, "req-0000001", new Line(adobo, 1, null, List.of()));
        Response view = status(pending.publicId(), pending.orderToken());
        assertThat(view.<String>json("$.table.label")).isEqualTo("Patio 3");
        assertThat(view.<String>json("$.chair.label")).isEqualTo("Chair 01");
        assertThat(view.<String>json("$.restaurant.name")).isEqualTo("Casa Verde Grill");
        assertThat(jdbc.queryForObject("select table_label || '/' || restaurant_name from orders where id = ?",
                String.class, pending.orderId())).isEqualTo("Patio 3/Casa Verde Grill");
    }

    @Test
    void aRepeatedRequestStillAnswersAfterTheTableWasSwitchedOffAndCreatesNothingNew() {
        PendingCheckout first = start(casaTable, "req-0000001", new Line(adobo, 1, null, List.of()));
        jdbc.update("update dining_tables set active = false where id = ?", casaTable.tableId());
        PendingCheckout again = start(casaTable, "req-0000001", new Line(adobo, 1, null, List.of()));
        assertThat(again.orderId()).isEqualTo(first.orderId());
        assertThat(again.orderToken()).isEqualTo(first.orderToken());
        assertThat(rejection(() -> start(casaTable, "req-0000002", new Line(adobo, 1, null, List.of()))).status())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(count("select count(*) from orders")).isEqualTo(1);
    }

    @Test
    void aTableSwitchOffInFlightHoldsBackCheckoutThenRefusesIt() throws Exception {
        assertCheckoutWaitsForThenIsRefusedBy("update dining_tables set active = false where id = ?",
                casaTable.tableId());
    }

    @Test
    void aRestaurantSwitchOffInFlightHoldsBackCheckoutThenRefusesIt() throws Exception {
        assertCheckoutWaitsForThenIsRefusedBy("update restaurants set active = false where id = ?", casaId);
    }

    private void assertCheckoutWaitsForThenIsRefusedBy(String switchOff, UUID id) throws Exception {
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> staff = pool.submit(() -> transaction.executeWithoutResult(status -> {
                jdbc.update(switchOff, id);
                locked.countDown();
                await(release);
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            Future<PendingCheckout> order = pool.submit(() ->
                    start(casaTable, "req-0000001", new Line(adobo, 1, null, List.of())));
            Thread.sleep(750);
            assertThat(order.isDone()).as("checkout waits for the uncommitted switch-off").isFalse();
            release.countDown();
            staff.get(10, TimeUnit.SECONDS);
            assertThatThrownBy(() -> order.get(10, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                    .cause().isInstanceOfSatisfying(ApiProblemException.class,
                            problem -> assertThat(problem.status()).isEqualTo(HttpStatus.NOT_FOUND));
            assertNothingStored();
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }
    // --------------------------------------------------------------------- history survives catalog edits

    @Test
    void orderSnapshotsSurviveCatalogEditsAndSoftDeletion() {
        String admin = StaffTestTokens.issueFor(jwtService, jdbc, casaId, List.of("ADMIN"));
        Response created = api.staff("POST", "/api/staff/v1/products", admin, Map.of(
                "categoryId", mains.toString(), "name", "Pancit", "priceCentavos", 12_000, "position", 0,
                "available", true, "chefRecommended", false, "taxTreatment", "VAT_EXEMPT",
                "statutoryDiscountEligible", false, "modifierGroups", List.of(Map.of(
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
        assertThat(itemsBefore).singleElement().satisfies(item -> {
            assertThat(item.get("tax_treatment")).isEqualTo("VAT_EXEMPT");
            assertThat(item.get("statutory_discount_eligible")).isEqualTo(false);
        });
        List<Map<String, Object>> modifiersBefore = jdbc.queryForList("select * from order_item_modifiers");

        // Rename, reprice and strip every modifier (soft-deleting the group and its options) ...
        Response edited = api.staff("PUT", "/api/staff/v1/products/" + pancit, admin, Map.of(
                "categoryId", mains.toString(), "name", "Renamed", "priceCentavos", 99_900, "position", 0,
                "available", true, "chefRecommended", false, "taxTreatment", "ZERO_RATED",
                "statutoryDiscountEligible", true, "modifierGroups", List.of()));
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
        assertThat(response.<Map<String, Object>>json("$").keySet()).doesNotContain("version");
        assertThat(response.body())
                .doesNotContain(casaId.toString()).doesNotContain(casaTable.tableId().toString())
                .doesNotContain(pending.orderId().toString()).doesNotContain(sisig.toString())
                .doesNotContain(garlic.toString()).doesNotContain(pending.orderToken())
                .doesNotContain("restaurantId").doesNotContain("tenant").doesNotContain("casa-verde")
                .doesNotContain("hash").doesNotContain("clientRequestId");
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

    /** Starts a checkout with a stable, canonical UUID key derived from a readable label. */
    private PendingCheckout start(TableResolution table, String keyLabel, Line... lines) {
        return startWithKey(table, key(keyLabel), lines);
    }

    private PendingCheckout startWithKey(TableResolution table, UUID key, Line... lines) {
        return checkout.start(new StartCheckoutCommand(table, key, new CheckoutItems(List.of(lines))));
    }

    private static UUID key(String label) {
        return UUID.nameUUIDFromBytes(label.getBytes(StandardCharsets.UTF_8));
    }

    private Response status(UUID publicId, String token) {
        return api.get(STATUS_PATH + publicId, Map.of(TOKEN_HEADER, token));
    }

    /** Cancels one order the way the staff route leaves it: the status and one more timeline entry. */
    private void cancel(UUID orderId) {
        jdbc.update("update orders set status = 'CANCELLED', version = version + 1, updated_at = now() "
                + "where id = ?", orderId);
        jdbc.update("insert into order_status_events (id, restaurant_id, order_id, sequence, status, occurred_at) "
                + "select ?, restaurant_id, id, (select count(*) + 1 from order_status_events where order_id = ?), "
                + "'CANCELLED', now() from orders where id = ?", UUID.randomUUID(), orderId, orderId);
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

    private Map<String, Object> tokenColumns(UUID orderId) {
        return jdbc.queryForMap("select encode(access_token_hash, 'hex') as hash, access_token_key_version as key, "
                + "encode(access_token_nonce, 'hex') as nonce, encode(access_token_ciphertext, 'hex') as sealed "
                + "from orders where id = ?", orderId);
    }

    private void seedMenuVersion() {
        jdbc.update("insert into restaurant_menu_versions (restaurant_id, version) values (?, 0) "
                + "on conflict (restaurant_id) do nothing", casaId);
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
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
        UUID tableId = UUID.randomUUID();
        jdbc.update("insert into dining_tables (id, restaurant_id, label, scene_token_hash, "
                + "scene_token_key_version, scene_token_nonce, scene_token_ciphertext) "
                + "values (?, ?, ?, sha256(gen_random_uuid()::text::bytea), 1, "
                + "decode('000000000000000000000000', 'hex'), '\\x01'::bytea)", tableId, restaurantId, label);
        UUID chairId = UUID.randomUUID();
        jdbc.update("insert into dining_chairs (id, restaurant_id, table_id, label, display_order, ordering_enabled, "
                + "scene_token_hash, scene_token_key_version, scene_token_nonce, scene_token_ciphertext, "
                + "scene_token_issued_at) values (?, ?, ?, 'Chair 01', 0, true, "
                + "sha256(gen_random_uuid()::text::bytea), 1, "
                + "decode('000000000000000000000000', 'hex'), '\\x01'::bytea, now())",
                chairId, restaurantId, tableId);
        return new TableResolution(new TenantId(restaurantId), tableId, label, chairId, "Chair 01", true,
                restaurantName, slug);
    }

    private TableResolution addChair(TableResolution table, String label) {
        UUID chairId = UUID.randomUUID();
        int position = jdbc.queryForObject("select count(*) from dining_chairs where table_id = ?", Integer.class,
                table.tableId());
        jdbc.update("insert into dining_chairs (id, restaurant_id, table_id, label, display_order, ordering_enabled, "
                + "scene_token_hash, scene_token_key_version, scene_token_nonce, scene_token_ciphertext, "
                + "scene_token_issued_at) values (?, ?, ?, ?, ?, true, sha256(gen_random_uuid()::text::bytea), 1, "
                + "decode('000000000000000000000000', 'hex'), '\\x01'::bytea, now())",
                chairId, table.tenantId().value(), table.tableId(), label, position);
        return new TableResolution(table.tenantId(), table.tableId(), table.tableLabel(), chairId, label, true,
                table.restaurantName(), table.restaurantSlug());
    }

    private UUID orderChairId(UUID orderId) {
        return jdbc.queryForObject("select chair_id from orders where id = ?", UUID.class, orderId);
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
