package ph.quickdish.api.tab;

import static org.assertj.core.api.Assertions.assertThat;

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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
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
 * Refunding a paid share against a real Postgres.
 *
 * <p>Every refund invariant that matters is a property of the payment — its refunded total, the deferred reconcile
 * trigger behind it, the per-method window, the mode conflict and the remainder chain — and a share has its own
 * payment, so all of them hold unchanged. What differs is the subject: the act goes in the tab's own trail, no
 * promotion is reversed, and a line refund is offered only when the named units belong to one payer.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles({"test", "local-e2e"})
@Testcontainers
class TabRefundIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @DynamicPropertySource
    static void fakeGateway(DynamicPropertyRegistry registry) {
        registry.add("quickdish.payment.gateway", () -> "fake");
        registry.add("quickdish.payment.fake.checkout-base-url", () -> "http://localhost:4173/fake-checkout");
    }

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
    private UUID sisig;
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
        sisig = TabItFixtures.dish(jdbc, scene.restaurantId(), mains, "Sisig", 35_000);
        admin = StaffTestTokens.issueFor(jwtService, jdbc, scene.restaurantId(), List.of("ADMIN"));
    }

    @Test
    void aPaidShareIsRefundedInFullAndTheActGoesInTheTabsOwnTrail() {
        Paid paid = evenSplitWithOnePaidShare();

        Response refund = refund(paid, "{\"clientRequestId\":\"%s\",\"expectedVersion\":0,"
                + "\"reasonCode\":\"CUSTOMER_CANCELLED\",\"mode\":\"FULL\"}");

        assertThat(refund.status()).as(refund.body()).isIn(201, 202);
        assertThat(((Number) refund.json("$.amountCentavos")).longValue()).isEqualTo(paid.amountCentavos());

        Map<String, Object> row = jdbc.queryForMap("select * from order_refunds");
        assertThat(row.get("tab_share_id")).isEqualTo(paid.shareId());
        assertThat(row.get("order_id"))
                .as("a share refund of money names no round: the money was paid against the bill")
                .isNull();
        assertThat(jdbc.queryForObject(
                "select refunded_centavos + refund_pending_centavos from payments where tab_share_id = ?",
                Long.class, paid.shareId()))
                .as("the payment's own counters are what a refund moves")
                .isEqualTo(paid.amountCentavos());

        Map<String, Object> act = jdbc.queryForMap("select * from tab_staff_actions");
        assertThat(act.get("action")).isEqualTo("REFUND_SHARE");
        assertThat(act.get("share_id")).isEqualTo(paid.shareId());
        assertThat(act.get("refund_id")).isEqualTo(row.get("id"));
        assertThat(jdbc.queryForObject("select count(*) from order_staff_actions", Integer.class))
                .as("a tab act is recorded against the tab, never against an arbitrary round")
                .isZero();

        assertThat(jdbc.queryForObject("select status from tabs", String.class))
                .as("a refund is money, not a settlement state, so the bill is where the shares left it")
                .isEqualTo("SETTLING");
        assertThat(jdbc.queryForObject("select paid_centavos from tabs", Long.class))
                .as("and what was paid stays paid")
                .isEqualTo(paid.amountCentavos());
    }

    @Test
    void refundingMoreThanTheShareWasPaidIsRefused() {
        Paid paid = evenSplitWithOnePaidShare();

        Response refused = refund(paid, ("{\"clientRequestId\":\"%s\",\"expectedVersion\":0,"
                + "\"reasonCode\":\"CUSTOMER_CANCELLED\",\"mode\":\"AMOUNT\",\"amountCentavos\":"
                + (paid.amountCentavos() + 1) + "}"));

        assertThat(refused.status()).isEqualTo(409);
        assertThat(jdbc.queryForObject("select count(*) from order_refunds", Integer.class)).isZero();
    }

    @Test
    void aSecondRefundCannotTakeMoreThanIsLeftOfTheShare() {
        Paid paid = evenSplitWithOnePaidShare();
        Response first = refund(paid, "{\"clientRequestId\":\"%s\",\"expectedVersion\":0,"
                + "\"reasonCode\":\"CUSTOMER_CANCELLED\",\"mode\":\"AMOUNT\",\"amountCentavos\":10000}");
        assertThat(first.status()).as(first.body()).isIn(201, 202);

        Response second = refund(paid, "{\"clientRequestId\":\"%s\",\"expectedVersion\":0,"
                + "\"reasonCode\":\"CUSTOMER_CANCELLED\",\"mode\":\"AMOUNT\",\"amountCentavos\":"
                + (paid.amountCentavos() - 10_000 + 1) + "}");

        assertThat(second.status()).isEqualTo(409);
        assertThat(jdbc.queryForObject("select count(*) from order_refunds", Integer.class)).isEqualTo(1);
    }

    @Test
    void aReplayedRefundReturnsTheOneItAlreadyNamed() {
        Paid paid = evenSplitWithOnePaidShare();
        UUID key = UUID.randomUUID();
        String body = ("{\"clientRequestId\":\"" + key + "\",\"expectedVersion\":0,"
                + "\"reasonCode\":\"CUSTOMER_CANCELLED\",\"mode\":\"AMOUNT\",\"amountCentavos\":10000}");

        Response first = http.post(refundPath(paid), admin, body);
        Response again = http.post(refundPath(paid), admin, body);

        assertThat(first.status()).as(first.body()).isIn(201, 202);
        assertThat(again.status()).isEqualTo(200);
        assertThat((String) again.json("$.id")).isEqualTo(first.json("$.id"));
        assertThat(jdbc.queryForObject("select count(*) from order_refunds", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from tab_staff_actions", Integer.class)).isEqualTo(1);
    }

    @Test
    void aLineRefundIsRefusedOnAnEvenSplitBecauseEveryShareBoughtPartOfTheDish() {
        Paid paid = evenSplitWithOnePaidShare();
        UUID orderItemId = jdbc.queryForObject("select id from order_items limit 1", UUID.class);

        Response refused = http.post(refundPath(paid), admin,
                ("{\"clientRequestId\":\"%s\",\"expectedVersion\":0,\"reasonCode\":\"CUSTOMER_CANCELLED\","
                        + "\"mode\":\"LINES\",\"lines\":[{\"orderItemId\":\"" + orderItemId
                        + "\",\"quantity\":1}]}").formatted(UUID.randomUUID()));

        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.body()).contains("urn:quickdish:problem:tab-line-shared");
        assertThat(jdbc.queryForObject("select count(*) from order_refunds", Integer.class)).isZero();
    }

    @Test
    void aLineRefundIsOfferedOnAnItemsSplitWhereTheDishBelongsToOnePayer() {
        Bill bill = bill();
        UUID adoboLine = jdbc.queryForObject(
                "select id from order_items where product_id = ?", UUID.class, adobo);
        UUID sisigLine = jdbc.queryForObject(
                "select id from order_items where product_id = ?", UUID.class, sisig);
        UUID adoboRound = jdbc.queryForObject(
                "select order_id from order_items where id = ?", UUID.class, adoboLine);
        UUID sisigRound = jdbc.queryForObject(
                "select order_id from order_items where id = ?", UUID.class, sisigLine);
        UUID adoboRoundPublicId = jdbc.queryForObject(
                "select public_id from orders where id = ?", UUID.class, adoboRound);
        UUID sisigRoundPublicId = jdbc.queryForObject(
                "select public_id from orders where id = ?", UUID.class, sisigRound);
        Response split = http.send("POST", "/api/public/v1/tabs/" + bill.publicId() + "/splits", null,
                ("{\"clientRequestId\":\"%s\",\"mode\":\"ITEMS\",\"assignments\":["
                        + "{\"roundPublicId\":\"" + adoboRoundPublicId + "\",\"orderItemId\":\"" + adoboLine
                        + "\",\"quantity\":1,\"shareIndex\":0},"
                        + "{\"roundPublicId\":\"" + sisigRoundPublicId + "\",\"orderItemId\":\"" + sisigLine
                        + "\",\"quantity\":1,\"shareIndex\":1}]}").formatted(UUID.randomUUID()),
                Map.of("X-Tab-Token", bill.token()));
        assertThat(split.status()).as(split.body()).isEqualTo(201);
        UUID shareId = UUID.fromString(split.json("$.shares[0].id"));
        long amount = ((Number) split.json("$.shares[0].amountDueCentavos")).longValue();
        settle(shareId, "1-S1", amount);
        UUID tabId = jdbc.queryForObject("select id from tabs", UUID.class);
        Paid paid = new Paid(tabId, shareId, amount);

        Response refund = http.post(refundPath(paid), admin,
                ("{\"clientRequestId\":\"%s\",\"expectedVersion\":0,\"reasonCode\":\"ITEM_UNAVAILABLE\","
                        + "\"mode\":\"LINES\",\"lines\":[{\"orderItemId\":\"" + adoboLine
                        + "\",\"quantity\":1}]}").formatted(UUID.randomUUID()));

        assertThat(refund.status()).as(refund.body()).isIn(201, 202);
        Map<String, Object> row = jdbc.queryForMap("select * from order_refunds");
        assertThat(row.get("tab_share_id")).isEqualTo(shareId);
        assertThat(row.get("order_id"))
                .as("a line refund also names the round whose units leave the ticket")
                .isEqualTo(adoboRound);
        assertThat(jdbc.queryForObject("select count(*) from order_refund_lines", Integer.class)).isEqualTo(1);
    }

    @Test
    void anUnpaidShareCannotBeRefunded() {
        Bill bill = bill();
        Response split = http.send("POST", "/api/public/v1/tabs/" + bill.publicId() + "/splits", null,
                "{\"clientRequestId\":\"%s\",\"mode\":\"EVEN\",\"shareCount\":2}".formatted(UUID.randomUUID()),
                Map.of("X-Tab-Token", bill.token()));
        UUID tabId = jdbc.queryForObject("select id from tabs", UUID.class);
        UUID unpaid = UUID.fromString(split.json("$.shares[1].id"));
        Paid subject = new Paid(tabId, unpaid, 30_000);

        Response refused = refund(subject, "{\"clientRequestId\":\"%s\",\"expectedVersion\":0,"
                + "\"reasonCode\":\"CUSTOMER_CANCELLED\",\"mode\":\"FULL\"}");

        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.body()).contains("urn:quickdish:problem:tab-share-not-payable");
        assertThat(jdbc.queryForObject("select count(*) from order_refunds", Integer.class)).isZero();
    }

    // ------------------------------------------------------------------------------------------ helpers

    /** One tab of PHP 600 in one round, so an even split of two gives each payer PHP 300. */
    private Bill bill() {
        Response opened = http.send("POST", "/api/public/v1/tables/" + scene.firstScene() + "/tab", null, null,
                Map.of());
        assertThat(opened.status()).as(opened.body()).isEqualTo(200);
        String token = opened.json("$.tabToken");
        Response first = http.send("POST", "/api/public/v1/tables/" + scene.firstScene() + "/rounds", null,
                TabItFixtures.roundBody(UUID.randomUUID(), adobo, 1), Map.of("X-Tab-Token", token));
        assertThat(first.status()).isEqualTo(201);
        Response second = http.send("POST", "/api/public/v1/tables/" + scene.firstScene() + "/rounds", null,
                TabItFixtures.roundBody(UUID.randomUUID(), sisig, 1), Map.of("X-Tab-Token", token));
        assertThat(second.status()).isEqualTo(201);
        return new Bill(UUID.fromString(opened.json("$.tab.publicId")), token);
    }

    /** An even split of two, with the first share paid, which is the subject of most of these cases. */
    private Paid evenSplitWithOnePaidShare() {
        Bill bill = bill();
        Response split = http.send("POST", "/api/public/v1/tabs/" + bill.publicId() + "/splits", null,
                "{\"clientRequestId\":\"%s\",\"mode\":\"EVEN\",\"shareCount\":2}".formatted(UUID.randomUUID()),
                Map.of("X-Tab-Token", bill.token()));
        assertThat(split.status()).as(split.body()).isEqualTo(201);
        UUID shareId = UUID.fromString(split.json("$.shares[0].id"));
        long amount = ((Number) split.json("$.shares[0].amountDueCentavos")).longValue();
        settle(shareId, "1-S1", amount);
        return new Paid(jdbc.queryForObject("select id from tabs", UUID.class), shareId, amount);
    }

    /** Settles one share as a verified provider event does, with the identifiers a refund then addresses. */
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

    private Response refund(Paid paid, String bodyTemplate) {
        return http.post(refundPath(paid), admin, bodyTemplate.formatted(UUID.randomUUID()));
    }

    private static String refundPath(Paid paid) {
        return "/api/staff/v1/tabs/" + paid.tabId() + "/shares/" + paid.shareId() + "/refunds";
    }

    private static String token() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private record Bill(UUID publicId, String token) {
    }

    private record Paid(UUID tabId, UUID shareId, long amountCentavos) {
    }
}
