package ph.quickdish.api.tab;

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
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.PublicRateLimitFilter;
import ph.quickdish.api.diningtable.SceneTokenService;
import ph.quickdish.api.kitchen.StaffHttp;
import ph.quickdish.api.kitchen.StaffHttp.Response;
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * A tab restaurant's day in the reports, against a real Postgres.
 *
 * <p>This is the case that would have been missed by a column change: the {@code paid} expression every figure an
 * owner trusts is built from used to inner-join {@code orders} on the payment's order, and a share payment has no
 * order, so net sales, the payment methods, the hourly curve, the reconciliation header and the item breakdown
 * would each have understated a tab restaurant's day by the whole of it. It is a union of two subjects, and this
 * asserts that the two add without overlap and that nothing is counted twice.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles({"test", "local-e2e"})
@Testcontainers
class TabReportIT {

    private static final String REPORTS = "/api/staff/v1/reports";
    private static final ZoneId MANILA = ZoneId.of("Asia/Manila");

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private SceneTokenService scenes;
    @Autowired
    private JwtService jwtService;
    @Autowired
    private PublicRateLimitFilter rateLimit;
    @Autowired
    private TabPaymentRelease release;
    @Autowired
    private TransactionTemplate transactions;
    @LocalServerPort
    private int port;

    private StaffHttp http;
    private TabItFixtures.Scene scene;
    private TenantId tenant;
    private UUID adobo;
    private String admin;
    private LocalDate today;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        rateLimit.reset();
        http = new StaffHttp(port);
        scene = TabItFixtures.restaurant(jdbc, scenes, "TABLE_TAB");
        tenant = new TenantId(scene.restaurantId());
        UUID mains = TabItFixtures.category(jdbc, scene.restaurantId(), "Mains");
        adobo = TabItFixtures.dish(jdbc, scene.restaurantId(), mains, "Adobo", 25_000);
        admin = StaffTestTokens.issueFor(jwtService, jdbc, scene.restaurantId(), List.of("ADMIN"));
        today = LocalDate.now(MANILA);
    }

    @Test
    void thePaidSharesOfATabAreInNetSalesAndInEveryFigureBuiltFromIt() {
        settleThreeSharesOfOneTab();

        Response sales = http.get(REPORTS + "/sales?from=" + today + "&to=" + today, admin);
        Response methods = http.get(REPORTS + "/payments?from=" + today + "&to=" + today, admin);
        Response hours = http.get(REPORTS + "/breakdown?from=" + today + "&to=" + today + "&dimension=HOUR",
                admin);

        assertThat(sales.status()).as(sales.body()).isEqualTo(200);
        assertThat(((Number) sales.json("$.totals.netSalesCentavos")).longValue())
                .as("three paid shares of one bill are three sales, and together they are the bill")
                .isEqualTo(75_000);
        assertThat(((Number) sales.json("$.totals.grossCentavos")).longValue()).isEqualTo(75_000);
        assertThat(((Number) sales.json("$.totals.paidOrderCount")).longValue()).isEqualTo(3);
        assertThat(((Number) sales.json("$.totals.tabsSettledCentavos")).longValue())
                .as("and the money the bills settled is stated as its own figure")
                .isEqualTo(75_000);
        assertThat(((Number) methods.json("$.collectedCentavos")).longValue()).isEqualTo(75_000);
        List<Number> hourNet = hours.json("$.rows[*].netCentavos");
        assertThat(hourNet.stream().mapToLong(Number::longValue).sum())
                .as("the hourly curve is built from the same subjects as net sales")
                .isEqualTo(75_000);
    }

    @Test
    void theItemBreakdownExplainsTheSameMoneyAsNetSales() {
        settleThreeSharesOfOneTab();

        Response items = http.get(REPORTS + "/breakdown?from=" + today + "&to=" + today + "&dimension=ITEM",
                admin);

        assertThat(items.status()).as(items.body()).isEqualTo(200);
        assertThat((String) items.json("$.rows[0].label")).isEqualTo("Adobo");
        assertThat(((Number) items.json("$.rows[0].netCentavos")).longValue())
                .as("the breakdown explains the money net sales counted, share by share")
                .isEqualTo(75_000);
        assertThat(((Number) items.json("$.rows[0].quantity")).longValue())
                .as("an evenly split share holds a portion of a dish, not a unit of one, so its count is zero")
                .isZero();
    }

    @Test
    void anOrderPaymentAndASharePaymentAddWithoutOverlap() {
        settleThreeSharesOfOneTab();
        // One ordinary pay-per-order sale of the same restaurant on the same day, seeded the way the reports'
        // own fixtures seed one: it must add to the shares rather than replace or double them.
        seedOrderSale(40_000);

        Response sales = http.get(REPORTS + "/sales?from=" + today + "&to=" + today, admin);
        Response items = http.get(REPORTS + "/breakdown?from=" + today + "&to=" + today + "&dimension=ITEM",
                admin);

        assertThat(((Number) sales.json("$.totals.netSalesCentavos")).longValue()).isEqualTo(115_000);
        assertThat(((Number) sales.json("$.totals.paidOrderCount")).longValue()).isEqualTo(4);
        assertThat(((Number) sales.json("$.totals.tabsSettledCentavos")).longValue())
                .as("only the shares are tab money")
                .isEqualTo(75_000);
        List<Number> itemNet = items.json("$.rows[*].netCentavos");
        assertThat(itemNet.stream().mapToLong(Number::longValue).sum())
                .as("the two subjects add in the breakdown too, with nothing counted twice")
                .isEqualTo(115_000);
    }

    @Test
    void aWalkoutsUnpaidRemainderIsStatedRatherThanHidden() {
        Bill bill = bill(4);
        Response split = split(bill, 4);
        List<String> shareIds = split.json("$.shares[*].id");
        List<Number> amounts = split.json("$.shares[*].amountDueCentavos");
        settle(UUID.fromString(shareIds.getFirst()), "1-S1", amounts.getFirst().longValue());
        UUID tabId = jdbc.queryForObject("select id from tabs", UUID.class);
        Response closed = http.post("/api/staff/v1/tabs/" + tabId + "/close", admin,
                "{\"clientRequestId\":\"%s\",\"reason\":\"WALKOUT\"}".formatted(UUID.randomUUID()));
        assertThat(closed.status()).as(closed.body()).isEqualTo(200);

        Response sales = http.get(REPORTS + "/sales?from=" + today + "&to=" + today, admin);
        Response items = http.get(REPORTS + "/breakdown?from=" + today + "&to=" + today + "&dimension=ITEM",
                admin);

        assertThat(((Number) sales.json("$.totals.netSalesCentavos")).longValue())
                .as("the one share that paid is the day's net sales")
                .isEqualTo(25_000);
        assertThat(((Number) sales.json("$.totals.tabsUnsettledCentavos")).longValue())
                .as("and what the walkout never paid is a number in the report rather than a missing row")
                .isEqualTo(75_000);
        assertThat(((Number) sales.json("$.totals.openTabCount")).longValue()).isZero();
        assertThat(((Number) items.json("$.rows[0].netCentavos")).longValue())
                .as("the breakdown is keyed on paid shares, so a walkout's close does not change what it explains")
                .isEqualTo(25_000);
    }

    @Test
    void anOpenTabIsCountedAsOpenAndContributesNoSales() {
        bill(4);

        Response sales = http.get(REPORTS + "/sales?from=" + today + "&to=" + today, admin);

        assertThat(((Number) sales.json("$.totals.openTabCount")).longValue()).isEqualTo(1);
        assertThat(((Number) sales.json("$.totals.netSalesCentavos")).longValue())
                .as("food served is not money collected, which is the difference these figures exist to explain")
                .isZero();
    }

    @Test
    void anotherRestaurantsTabMoneyIsNeverInTheseNumbers() {
        settleThreeSharesOfOneTab();
        TabItFixtures.Scene other = TabItFixtures.restaurant(jdbc, scenes, "TABLE_TAB");
        String otherAdmin = StaffTestTokens.issueFor(jwtService, jdbc, other.restaurantId(), List.of("ADMIN"));

        Response theirs = http.get(REPORTS + "/sales?from=" + today + "&to=" + today, otherAdmin);

        assertThat(((Number) theirs.json("$.totals.netSalesCentavos")).longValue()).isZero();
        assertThat(((Number) theirs.json("$.totals.tabsSettledCentavos")).longValue()).isZero();
        assertThat(((Number) theirs.json("$.totals.openTabCount")).longValue()).isZero();
    }

    // ------------------------------------------------------------------------------------------ helpers

    /** One bill of PHP 1,000 split four ways, with three of the four shares settled. */
    private void settleThreeSharesOfOneTab() {
        Bill bill = bill(4);
        Response split = split(bill, 4);
        List<String> shareIds = split.json("$.shares[*].id");
        List<Number> amounts = split.json("$.shares[*].amountDueCentavos");
        for (int index = 0; index < 3; index++) {
            settle(UUID.fromString(shareIds.get(index)), "1-S" + (index + 1),
                    amounts.get(index).longValue());
        }
    }

    private Bill bill(int quantity) {
        Response opened = http.send("POST", "/api/public/v1/tables/" + scene.firstScene() + "/tab", null, null,
                Map.of());
        assertThat(opened.status()).as(opened.body()).isEqualTo(200);
        String token = opened.json("$.tabToken");
        Response placed = http.send("POST", "/api/public/v1/tables/" + scene.firstScene() + "/rounds", null,
                TabItFixtures.roundBody(UUID.randomUUID(), adobo, quantity), Map.of("X-Tab-Token", token));
        assertThat(placed.status()).isEqualTo(201);
        return new Bill(UUID.fromString(opened.json("$.tab.publicId")), token);
    }

    private Response split(Bill bill, int shareCount) {
        Response split = http.send("POST", "/api/public/v1/tabs/" + bill.publicId() + "/splits", null,
                "{\"clientRequestId\":\"%s\",\"mode\":\"EVEN\",\"shareCount\":%d}"
                        .formatted(UUID.randomUUID(), shareCount),
                Map.of("X-Tab-Token", bill.token()));
        assertThat(split.status()).as(split.body()).isEqualTo(201);
        return split;
    }

    private void settle(UUID shareId, String reference, long amountCentavos) {
        jdbc.update("insert into payments (id, restaurant_id, tab_id, tab_share_id, calculation_snapshot_id, "
                        + "provider, environment, status, amount_centavos, provider_session_id, checkout_url, "
                        + "checkout_expires_at, provider_payment_id, payment_method, created_at, updated_at) "
                        + "select ?, s.restaurant_id, s.tab_id, s.id, s.calculation_snapshot_id, 'FAKE', 'TEST', "
                        + "'PENDING', s.amount_due_centavos, ?, 'https://checkout.paymongo.com/fake', "
                        + "now() + interval '1 hour', ?, 'gcash', now(), now() "
                        + "from tab_shares s where s.id = ?",
                UUID.randomUUID(), "cs_fake_" + token(), "pay_" + token(), shareId);
        TabPaymentRelease.Result settled = transactions.execute(status ->
                release.release(tenant, shareId, reference, amountCentavos));
        assertThat(settled).isEqualTo(TabPaymentRelease.Result.RELEASED);
        jdbc.update("update payments set status = 'PAID', paid_at = now() where tab_share_id = ?", shareId);
    }

    /** One ordinary paid order of the same restaurant, so the union has both subjects to add. */
    private void seedOrderSale(long payableCentavos) {
        UUID orderId = UUID.randomUUID();
        UUID snapshotId = UUID.randomUUID();
        jdbc.update("insert into orders (id, restaurant_id, public_id, table_id, table_label, chair_id, "
                        + "chair_label, restaurant_name, order_number, order_date, status, total_centavos, "
                        + "client_request_id, request_fingerprint, access_token_hash, access_token_key_version, "
                        + "access_token_nonce, access_token_ciphertext) "
                        + "values (?, ?, ?, ?, 'Table 7', ?, 'Chair 01', 'Casa Verde', ?, current_date, 'NEW', ?, "
                        + "?, ?, ?, 1, decode('000000000000000000000000', 'hex'), ?)",
                orderId, scene.restaurantId(), UUID.randomUUID(), scene.tableId(), scene.firstChairId(),
                today.format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE) + "-%04d".formatted(
                        jdbc.queryForObject("select count(*) + 1 from orders", Integer.class)),
                payableCentavos, UUID.randomUUID(), new byte[32], new byte[32], new byte[59]);
        jdbc.update("insert into calculation_snapshots (id, kind, restaurant_id, order_id, calculation_version, "
                        + "policy_version, provisional, gross_centavos, merchant_discount_centavos, "
                        + "eligible_gross_centavos, eligible_base_centavos, vat_exempt_centavos, "
                        + "discount_centavos, non_eligible_centavos, payable_centavos, vat_registration, created_at) "
                        + "values (?, 'CHARGE', ?, ?, 'QUICKDISH_CALCULATION_3.0', 'PH_STATUTORY_DISCOUNT_1.0', "
                        + "false, ?, 0, 0, 0, 0, 0, ?, ?, 'VAT_REGISTERED', now())",
                snapshotId, scene.restaurantId(), orderId, payableCentavos, payableCentavos, payableCentavos);
        jdbc.update("update orders set current_calculation_snapshot_id = ?, frozen_calculation_snapshot_id = ?, "
                + "calculation_frozen_at = now() where id = ?", snapshotId, snapshotId, orderId);
        jdbc.update("insert into order_items (id, restaurant_id, order_id, position, product_id, product_name, "
                        + "unit_price_centavos, quantity, line_total_centavos, tax_treatment, "
                        + "statutory_discount_eligible, source) "
                        + "values (?, ?, ?, 0, ?, 'Adobo', ?, 1, ?, 'VATABLE', true, 'CUSTOMER')",
                UUID.randomUUID(), scene.restaurantId(), orderId, adobo, payableCentavos, payableCentavos);
        jdbc.update("insert into payments (id, restaurant_id, order_id, calculation_snapshot_id, provider, "
                        + "environment, status, amount_centavos, provider_session_id, checkout_url, "
                        + "checkout_expires_at, provider_payment_id, payment_method, paid_at, created_at, "
                        + "updated_at) values (?, ?, ?, ?, 'FAKE', 'TEST', 'PAID', ?, ?, "
                        + "'https://checkout.paymongo.com/fake', now() + interval '1 hour', ?, 'card', now(), "
                        + "now(), now())",
                UUID.randomUUID(), scene.restaurantId(), orderId, snapshotId, payableCentavos,
                "cs_fake_" + token(), "pay_" + token());
    }

    private static String token() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private record Bill(UUID publicId, String token) {
    }
}
