package ph.quickdish.api.tab;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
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
import ph.quickdish.api.payment.SettlementLedger;
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * One receipt per paid share and none for the bill, against a real Postgres.
 *
 * <p>The reason is the Philippine rule that an invoice is issued to the <em>purchaser</em> for the amount of the
 * sale to them: four diners paying four shares through four instruments are four purchasers, and one tab receipt
 * for the whole bill would overstate one diner's purchase fourfold and leave three with nothing. Issuing both
 * would report the same gross receipts twice.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles({"test", "local-e2e"})
@Testcontainers
class TabReceiptIT {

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
    private SettlementLedger ledger;
    @Autowired
    private TransactionTemplate transactions;
    @LocalServerPort
    private int port;

    private StaffHttp http;
    private TabItFixtures.Scene scene;
    private TenantId tenant;
    private UUID adobo;
    private String admin;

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
    }

    @Test
    void everyPaidShareGetsItsOwnReceiptAndTheySumToTheBill() {
        Bill bill = bill(4);
        Response split = split(bill, 4);
        List<String> shareIds = split.json("$.shares[*].id");
        List<Number> amounts = split.json("$.shares[*].amountDueCentavos");
        for (int index = 0; index < 4; index++) {
            payAndSettle(UUID.fromString(shareIds.get(index)), "1-S" + (index + 1),
                    amounts.get(index).longValue());
        }

        for (int index = 0; index < 4; index++) {
            Response receipt = http.send("GET", "/api/public/v1/tabs/" + bill.publicId() + "/shares/"
                    + shareIds.get(index) + "/receipt", null, null, Map.of("X-Tab-Token", bill.token()));

            assertThat(receipt.status()).as(receipt.body()).isEqualTo(200);
            assertThat(receipt.header("Cache-Control")).contains("no-store");
            assertThat(((Number) receipt.json("$.amounts.totalDueCentavos")).longValue())
                    .isEqualTo(amounts.get(index).longValue());
            assertThat((String) receipt.json("$.order.orderNumber"))
                    .as("the document names the bill it is a part of, and which part")
                    .isEqualTo("Tab 1 - Share %d of 4".formatted(index + 1));
            assertThat(receipt.body())
                    .as("a diner's copy never carries the claim holder's name")
                    .doesNotContain("customerName");
        }

        assertThat(jdbc.queryForObject("select count(*) from receipts", Integer.class))
                .as("one receipt per paid share, and none for the bill")
                .isEqualTo(4);
        assertThat(jdbc.queryForObject(
                "select count(*) from receipts where order_id is not null", Integer.class))
                .as("a round has no payment, so it never qualifies for one")
                .isZero();
        assertThat(jdbc.queryForObject(
                "select coalesce(sum(total_due_centavos), 0) from receipts", Long.class))
                .as("the share receipts sum to the bill exactly")
                .isEqualTo(100_000L);
        List<Long> numbers = jdbc.queryForList("select sequence_number from receipts order by sequence_number",
                Long.class);
        assertThat(numbers).as("the restaurant's series is gap-free").containsExactly(1L, 2L, 3L, 4L);
    }

    @Test
    void aSecondReadReturnsTheSameDocumentAndConsumesNoNumber() {
        Bill bill = bill(1);
        Response split = split(bill, 1);
        UUID shareId = UUID.fromString(split.json("$.shares[0].id"));
        payAndSettle(shareId, "1-S1", 25_000);
        String path = "/api/public/v1/tabs/" + bill.publicId() + "/shares/" + shareId + "/receipt";

        Response first = http.send("GET", path, null, null, Map.of("X-Tab-Token", bill.token()));
        Response again = http.send("GET", path, null, null, Map.of("X-Tab-Token", bill.token()));

        assertThat((String) again.json("$.receiptNumber")).isEqualTo(first.json("$.receiptNumber"));
        assertThat(jdbc.queryForObject("select count(*) from receipts", Integer.class)).isEqualTo(1);
    }

    @Test
    void anUnpaidShareHasNoReceiptAndTheStaffCopyAddsTheTrail() {
        Bill bill = bill(2);
        Response split = split(bill, 2);
        List<String> shareIds = split.json("$.shares[*].id");
        UUID paid = UUID.fromString(shareIds.getFirst());
        UUID unpaid = UUID.fromString(shareIds.get(1));
        payAndSettle(paid, "1-S1", 25_000);
        UUID tabId = jdbc.queryForObject("select id from tabs", UUID.class);

        Response refused = http.send("GET", "/api/public/v1/tabs/" + bill.publicId() + "/shares/" + unpaid
                + "/receipt", null, null, Map.of("X-Tab-Token", bill.token()));
        Response staff = http.get("/api/staff/v1/tabs/" + tabId + "/shares/" + paid + "/receipt", admin);

        assertThat(refused.status()).isEqualTo(409);
        assertThat(staff.status()).as(staff.body()).isEqualTo(200);
        assertThat((List<?>) staff.json("$.prints")).as("the staff copy carries the print trail").isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from receipts", Integer.class)).isEqualTo(1);
    }

    @Test
    void theStaffTabDetailShowsEachSharesReceiptNumberWithoutIssuingOne() {
        Bill bill = bill(2);
        Response split = split(bill, 2);
        List<String> shareIds = split.json("$.shares[*].id");
        payAndSettle(UUID.fromString(shareIds.getFirst()), "1-S1", 25_000);
        UUID tabId = jdbc.queryForObject("select id from tabs", UUID.class);

        Response detail = http.get("/api/staff/v1/tabs/" + tabId, admin);

        assertThat(detail.status()).as(detail.body()).isEqualTo(200);
        assertThat(jdbc.queryForObject("select count(*) from receipts", Integer.class))
                .as("listing shares must not allocate a gap-free receipt number as a side effect")
                .isZero();
        List<Object> receiptNumbers = detail.json("$.shares[*].receiptNumber");
        assertThat(receiptNumbers).containsOnlyNulls();
        assertThat((String) detail.json("$.shares[0].paymentReference")).isEqualTo("1-S1");
    }

    // ------------------------------------------------------------------------------------------ helpers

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
        String body = shareCount == 1
                ? "{\"clientRequestId\":\"%s\",\"mode\":\"FULL\"}".formatted(UUID.randomUUID())
                : "{\"clientRequestId\":\"%s\",\"mode\":\"EVEN\",\"shareCount\":%d}"
                        .formatted(UUID.randomUUID(), shareCount);
        Response split = http.send("POST", "/api/public/v1/tabs/" + bill.publicId() + "/splits", null, body,
                Map.of("X-Tab-Token", bill.token()));
        assertThat(split.status()).as(split.body()).isEqualTo(201);
        return split;
    }

    /**
     * Settles one share as a verified provider event does, and gives its payment the method and provider id such
     * an event carries: a receipt prints the method, and without one the document would be true but silent.
     */
    private void payAndSettle(UUID shareId, String reference, long amountCentavos) {
        // The tender is recorded against the share's bill first, which is what the settler does before it
        // releases anything: a receipt exists once the allocations have reached the amount due, so a fixture that
        // released without allocating would be simulating a share nobody has finished paying for.
        jdbc.update("insert into payments (id, restaurant_id, tab_id, tab_share_id, calculation_snapshot_id, "
                        + "provider, environment, status, amount_centavos, provider_session_id, checkout_url, "
                        + "checkout_expires_at, provider_payment_id, payment_method, created_at, updated_at) "
                        + "select ?, s.restaurant_id, s.tab_id, s.id, s.calculation_snapshot_id, 'FAKE', 'TEST', "
                        + "'PENDING', s.amount_due_centavos, ?, 'https://checkout.paymongo.com/fake', "
                        + "now() + interval '1 hour', ?, 'gcash', now(), now() "
                        + "from tab_shares s where s.id = ?",
                UUID.randomUUID(), "cs_fake_" + token(), "pay_" + token(), shareId);
        TabPaymentRelease.Result settled = transactions.execute(status -> {
            ledger.lockIfPresentForShare(tenant, shareId).ifPresent(bill ->
                    ledger.addAllocation(tenant, bill.settlementId(), amountCentavos, Instant.now()));
            return release.release(tenant, shareId, reference, amountCentavos);
        });
        assertThat(settled).isEqualTo(TabPaymentRelease.Result.RELEASED);
        jdbc.update("update payments set status = 'PAID', paid_at = now() where tab_share_id = ?", shareId);
    }

    /** A provider-shaped identifier: letters and digits only, which the format check requires. */
    private static String token() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private record Bill(UUID publicId, String token) {
    }
}
