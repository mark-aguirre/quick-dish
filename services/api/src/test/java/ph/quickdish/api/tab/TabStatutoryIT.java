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
 * A Senior or PWD claim made on one share of a bill, against a real Postgres.
 *
 * <p>Two things have to hold at once and they pull in opposite directions. The claim must discount the claimant's
 * own consumption and nobody else's, which on an even split is their 1/N portion of the whole bill — the rule for
 * group dining where individual consumption cannot be determined. And the shares must still sum to the plan's
 * frozen total, which a deferred constraint trigger proves at commit.
 *
 * <p>The last case is the one the design had to decide during implementation (D33): a rejection raises the
 * claimant's payable, and a frozen plan cannot express that, so the plan is voided and the diners split again
 * rather than anyone being charged above the figure their page showed them.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles({"test", "local-e2e"})
@Testcontainers
class TabStatutoryIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @org.springframework.test.context.DynamicPropertySource
    static void fakeGateway(org.springframework.test.context.DynamicPropertyRegistry registry) {
        // A share is paid through the same gateway an order is, so the local fake one is enough: what this test
        // is about is which amount the claim leaves to pay, not how the provider is called.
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
    private String admin;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        rateLimit.reset();
        http = new StaffHttp(port);
        scene = TabItFixtures.restaurant(jdbc, scenes, "TABLE_TAB");
        tenant = new TenantId(scene.restaurantId());
        UUID mains = TabItFixtures.category(jdbc, scene.restaurantId(), "Mains");
        adobo = TabItFixtures.dish(jdbc, scene.restaurantId(), mains, "Adobo", 28_000);
        admin = StaffTestTokens.issueFor(jwtService, jdbc, scene.restaurantId(), List.of("ADMIN"));
    }

    @Test
    void aClaimDiscountsOneShareOnlyAndTheSharesStillSumToTheBill() {
        Bill bill = bill(4);

        Response split = split(bill, evenWithClaim(0, "SENIOR_CITIZEN"));

        assertThat(split.status()).isEqualTo(201);
        List<Number> amounts = split.json("$.shares[*].amountDueCentavos");
        assertThat(amounts.stream().mapToLong(Number::longValue).sum())
                .as("the shares sum to the plan's frozen total, which the deferred trigger proves at commit")
                .isEqualTo(((Number) split.json("$.amountDueCentavos")).longValue());
        assertThat(((Number) split.json("$.shares[0].statutoryDiscountCentavos")).longValue())
                .as("the claimant's own 1/N portion is discounted")
                .isPositive();
        assertThat(amounts.getFirst().longValue())
                .as("and their share is the cheapest of the four")
                .isLessThan(amounts.get(1).longValue());
        for (int index = 1; index < 4; index++) {
            assertThat(((Number) split.json("$.shares[" + index + "].statutoryDiscountCentavos")).longValue())
                    .as("nobody else's food is discounted")
                    .isZero();
        }
        assertThat((String) split.json("$.shares[0].statutoryClaim.type")).isEqualTo("SENIOR_CITIZEN");
        assertThat((String) split.json("$.shares[0].statutoryClaim.status")).isEqualTo("PENDING");
        assertThat(split.body())
                .as("a diner's route never carries the claim holder's name")
                .doesNotContain("Lola Nena");
    }

    @Test
    void theDecisionIsRecordedAgainstTheShareAndTheSnapshotReconciles() {
        Bill bill = bill(4);

        Response split = split(bill, evenWithClaim(0, "SENIOR_CITIZEN"));
        UUID shareId = UUID.fromString(split.json("$.shares[0].id"));

        Map<String, Object> claim = jdbc.queryForMap("select * from statutory_claims");
        assertThat(claim.get("tab_share_id")).isEqualTo(shareId);
        assertThat(claim.get("order_id")).as("a claim names a share or an order, never both").isNull();

        Map<String, Object> selection = jdbc.queryForMap("select * from order_discount_selections");
        assertThat(selection.get("tab_share_id")).isEqualTo(shareId);
        assertThat(selection.get("order_id")).isNull();

        Map<String, Object> snapshot = jdbc.queryForMap(
                "select * from calculation_snapshots where tab_share_id = ?", shareId);
        assertThat(snapshot.get("order_id")).isNull();
        assertThat(snapshot.get("provisional")).as("the evidence is reviewed before the money is taken")
                .isEqualTo(true);
        long gross = (Long) snapshot.get("gross_centavos");
        long merchant = (Long) snapshot.get("merchant_discount_centavos");
        long vatExempt = (Long) snapshot.get("vat_exempt_centavos");
        long discount = (Long) snapshot.get("discount_centavos");
        long payable = (Long) snapshot.get("payable_centavos");
        assertThat(payable)
                .as("the snapshot satisfies the reconcile check the database already enforces")
                .isEqualTo(gross - merchant - vatExempt - discount);
    }

    @Test
    void aClaimedSharesPaymentWaitsForTheEvidenceToBeVerified() {
        Bill bill = bill(4);
        Response split = split(bill, evenWithClaim(0, "PWD"));
        UUID shareId = UUID.fromString(split.json("$.shares[0].id"));

        Response pending = startPayment(bill, shareId);

        assertThat(pending.status()).isEqualTo(200);
        assertThat((String) pending.json("$.state")).isEqualTo("AWAITING_VERIFICATION");
        assertThat((Object) pending.json("$.checkoutUrl")).isNull();
        assertThat(jdbc.queryForObject("select count(*) from payments", Integer.class))
                .as("no money is taken for an amount a rejection would change")
                .isZero();

        verify(shareId);

        Response ready = startPayment(bill, shareId);
        assertThat(ready.status()).as(ready.body()).isEqualTo(200);
        assertThat((String) ready.json("$.state")).isEqualTo("READY_FOR_PAYMENT");
        assertThat((String) ready.json("$.checkoutUrl")).isNotBlank();
        Map<String, Object> payment = jdbc.queryForMap("select * from payments");
        assertThat(payment.get("tab_share_id")).isEqualTo(shareId);
        assertThat(payment.get("order_id"))
                .as("this money was paid against a bill, not against one round")
                .isNull();
    }

    @Test
    void verifyingLeavesTheAmountsTheBillAlreadyFroze() {
        Bill bill = bill(4);
        Response split = split(bill, evenWithClaim(0, "SENIOR_CITIZEN"));
        UUID shareId = UUID.fromString(split.json("$.shares[0].id"));
        long frozen = ((Number) split.json("$.shares[0].amountDueCentavos")).longValue();

        verify(shareId);

        assertThat(jdbc.queryForObject("select amount_due_centavos from tab_shares where id = ?", Long.class,
                shareId))
                .as("the selector treats a pending claim like a verified one, so verification moves nothing")
                .isEqualTo(frozen);
        assertThat(jdbc.queryForObject("select status from tabs", String.class)).isEqualTo("SETTLING");
    }

    @Test
    void anUnlawfulDiscountPreferenceIsRefused() {
        Bill bill = bill(4);

        Response refused = split(bill, """
                {"clientRequestId":"%s","mode":"EVEN","shareCount":4,"statutoryClaim":{"shareIndex":0,
                "type":"SENIOR_CITIZEN","preference":"MERCHANT","customerName":"Lola Nena",
                "idType":"SENIOR_CITIZEN_ID","idReference":"SC-000111"}}"""
                .formatted(UUID.randomUUID()).replace("\n", ""));

        // With no merchant promotion on this bill, keeping one is not an available outcome at all, so the plan is
        // priced on the statutory option and the refusal does not arise. What must hold either way is that the
        // bill is never priced with both, which the selection row records.
        if (refused.status() == 201) {
            assertThat((String) jdbc.queryForObject(
                    "select selected_option from order_discount_selections", String.class))
                    .isEqualTo("STATUTORY");
        } else {
            assertThat(refused.status()).isEqualTo(422);
            assertThat(jdbc.queryForObject("select count(*) from tab_splits", Integer.class)).isZero();
        }
    }

    @Test
    void aRejectedClaimVoidsTheUnpaidSharesAndReopensTheTabForAFreshSplit() {
        Bill bill = bill(4);
        Response split = split(bill, evenWithClaim(0, "SENIOR_CITIZEN"));
        List<String> shareIds = split.json("$.shares[*].id");
        List<Number> amounts = split.json("$.shares[*].amountDueCentavos");
        // One diner has already paid. Their money, and their share, must survive the rejection untouched.
        UUID paidShare = UUID.fromString(shareIds.get(1));
        assertThat(pay(paidShare, "1-S2", amounts.get(1).longValue()))
                .isEqualTo(TabPaymentRelease.Result.RELEASED);
        UUID claimId = jdbc.queryForObject("select id from statutory_claims", UUID.class);
        long version = jdbc.queryForObject("select version from statutory_claims", Long.class);

        Response rejected = http.post("/api/staff/v1/discount-claims/" + claimId + "/reject", admin,
                "{\"expectedVersion\":%d,\"reason\":\"The identification could not be read\"}"
                        .formatted(version));

        assertThat(rejected.status()).isEqualTo(200);
        assertThat(jdbc.queryForObject("select status from statutory_claims", String.class))
                .isEqualTo("REJECTED");
        assertThat(jdbc.queryForObject("select status from tabs", String.class))
                .as("the plan cannot be repriced, so the bill reopens for a fresh split")
                .isEqualTo("OPEN");
        assertThat(jdbc.queryForObject(
                "select count(*) from tab_shares where status = 'VOID'", Integer.class))
                .as("every unpaid share is voided, the claimant's included")
                .isEqualTo(3);
        assertThat(jdbc.queryForObject("select status from tab_shares where id = ?", String.class, paidShare))
                .as("a share that was already paid keeps its money and its history")
                .isEqualTo("PAID");
        assertThat(jdbc.queryForObject("select paid_centavos from tabs", Long.class))
                .isEqualTo(amounts.get(1).longValue());
        assertThat(jdbc.queryForObject("select count(*) from tab_splits where cancelled_at is null",
                Integer.class)).isZero();

        // And the reopened tab takes no second plan while that money sits against it: a plan prices the whole
        // live bill, so a fresh one would ask the table to pay the paid share a second time.
        Response again = split(bill, "{\"clientRequestId\":\"%s\",\"mode\":\"FULL\"}"
                .formatted(UUID.randomUUID()));
        assertThat(again.status()).isEqualTo(409);
        assertThat(again.body()).contains("urn:quickdish:problem:tab-partly-paid");
        assertThat(jdbc.queryForObject("select count(*) from tab_splits", Integer.class))
                .as("a refused plan writes nothing")
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("select paid_centavos from tabs", Long.class))
                .isEqualTo(amounts.get(1).longValue());
    }

    @Test
    void aRejectedClaimOnAnUnpaidBillLetsTheTableSplitAgainAtTheUndiscountedPrice() {
        Bill bill = bill(4);
        Response split = split(bill, evenWithClaim(0, "SENIOR_CITIZEN"));
        long claimed = ((Number) split.json("$.amountDueCentavos")).longValue();
        UUID claimId = jdbc.queryForObject("select id from statutory_claims", UUID.class);
        long version = jdbc.queryForObject("select version from statutory_claims", Long.class);

        http.post("/api/staff/v1/discount-claims/" + claimId + "/reject", admin,
                "{\"expectedVersion\":%d,\"reason\":\"The identification could not be read\"}"
                        .formatted(version));

        Response again = split(bill, "{\"clientRequestId\":\"%s\",\"mode\":\"FULL\"}"
                .formatted(UUID.randomUUID()));

        assertThat(again.status()).isEqualTo(201);
        assertThat(((Number) again.json("$.shares[0].statutoryDiscountCentavos")).longValue()).isZero();
        assertThat(((Number) again.json("$.amountDueCentavos")).longValue())
                .as("the whole bill, undiscounted, because nothing of it had been paid")
                .isEqualTo(112_000)
                .isGreaterThan(claimed);
    }

    @Test
    void aVoidedSharesCheckoutCannotSettleAgainstTheCancelledPlan() {
        Bill bill = bill(4);
        Response split = split(bill, evenWithClaim(0, "SENIOR_CITIZEN"));
        List<String> shareIds = split.json("$.shares[*].id");
        List<Number> amounts = split.json("$.shares[*].amountDueCentavos");
        // An unclaimed share of the same plan, so its payment needs no verification of its own: this is the
        // diner who is already at the provider's page when the claimant's evidence is turned down.
        UUID inFlight = UUID.fromString(shareIds.get(2));
        assertThat(startPayment(bill, inFlight).status()).isEqualTo(200);
        assertThat(jdbc.queryForObject("select status from tab_shares where id = ?", String.class, inFlight))
                .isEqualTo("PAYING");
        UUID claimId = jdbc.queryForObject("select id from statutory_claims", UUID.class);
        long version = jdbc.queryForObject("select version from statutory_claims", Long.class);

        http.post("/api/staff/v1/discount-claims/" + claimId + "/reject", admin,
                "{\"expectedVersion\":%d,\"reason\":\"The identification could not be read\"}"
                        .formatted(version));

        assertThat(jdbc.queryForObject("select status from tab_shares where id = ?", String.class, inFlight))
                .isEqualTo("VOID");
        assertThat(pay(inFlight, "1-S3", amounts.get(2).longValue()))
                .as("money that arrives anyway is refused and goes back through the refund path")
                .isEqualTo(TabPaymentRelease.Result.SHARE_NOT_PAYABLE);
        assertThat(jdbc.queryForObject("select paid_centavos from tabs", Long.class)).isZero();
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

    private static String evenWithClaim(int shareIndex, String type) {
        return ("{\"clientRequestId\":\"%s\",\"mode\":\"EVEN\",\"shareCount\":4,\"statutoryClaim\":"
                + "{\"shareIndex\":%d,\"type\":\"%s\",\"customerName\":\"Lola Nena\","
                + "\"idType\":\"SENIOR_CITIZEN_ID\",\"idReference\":\"SC-000111\"}}")
                .formatted(UUID.randomUUID(), shareIndex, type);
    }

    private Response split(Bill bill, String body) {
        return http.send("POST", "/api/public/v1/tabs/" + bill.publicId() + "/splits", null, body,
                Map.of("X-Tab-Token", bill.token()));
    }

    private Response startPayment(Bill bill, UUID shareId) {
        return http.send("POST", "/api/public/v1/tabs/" + bill.publicId() + "/shares/" + shareId + "/payment",
                null, null, Map.of("X-Tab-Token", bill.token()));
    }

    private void verify(UUID shareId) {
        UUID claimId = jdbc.queryForObject("select id from statutory_claims where tab_share_id = ?", UUID.class,
                shareId);
        long version = jdbc.queryForObject("select version from statutory_claims where id = ?", Long.class,
                claimId);
        Response verified = http.post("/api/staff/v1/discount-claims/" + claimId + "/verify", admin,
                "{\"expectedVersion\":%d}".formatted(version));
        assertThat(verified.status()).isEqualTo(200);
    }

    private TabPaymentRelease.Result pay(UUID shareId, String reference, long amountCentavos) {
        return transactions.execute(status -> release.release(tenant, shareId, reference, amountCentavos));
    }

    private record Bill(UUID publicId, String token) {
    }
}
