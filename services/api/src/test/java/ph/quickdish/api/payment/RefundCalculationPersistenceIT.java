package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.diningtable.TableResolution;
import ph.quickdish.api.discount.StatutoryClaimType;
import ph.quickdish.api.discount.StatutoryDiscountService;
import ph.quickdish.api.kitchen.StaffHttp;
import ph.quickdish.api.kitchen.StaffHttp.Response;
import ph.quickdish.api.ordering.CheckoutItems;
import ph.quickdish.api.ordering.CheckoutItems.Line;
import ph.quickdish.api.ordering.CheckoutService;
import ph.quickdish.api.ordering.OrderPaymentRelease;
import ph.quickdish.api.ordering.PayableOrderService;
import ph.quickdish.api.ordering.PendingCheckout;
import ph.quickdish.api.ordering.StartCheckoutCommand;
import ph.quickdish.api.promotion.PromotionReservationService;
import ph.quickdish.api.testing.StaffTestTokens;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a refund writes into {@code calculation_snapshots}: a {@code REFUND_REMAINDER} row of the same order that
 * satisfies every constraint of that table for a plain order, a promoted one, a verified claim and a rejected one,
 * and that carries the two identities no constraint covers (§4.1 statement 7) — {@code vat_exempt = eligible_gross
 * - eligible_base} and {@code eligible_base >= 0} — including on the case that has both a promotion and a verified
 * statutory claim and is refunded by amount, where three independent prorations would break them.
 *
 * <p>The orders are built through the real pipeline (checkout, the claim decision, the freeze, the release and the
 * redemption) because the remainder is priced from what was actually charged; only the paid payment row is seeded,
 * the way the settlement leaves it.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class RefundCalculationPersistenceIT {

    private static final String ORDERS = "/api/staff/v1/orders";
    private static final String PROMOTIONS = "/api/staff/v1/promotions";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    /** An hour ago, so every method's refund window is open and the test does not rot with the calendar. */
    private static final Instant PAID_AT = Instant.now().minus(Duration.ofHours(1));

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @MockitoBean
    private PaymentGateway gateway;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private JwtService jwtService;
    @Autowired
    private CheckoutService checkout;
    @Autowired
    private StatutoryDiscountService discounts;
    @Autowired
    private PayableOrderService payableOrders;
    @Autowired
    private OrderPaymentRelease release;
    @Autowired
    private PromotionReservationService reservations;
    @Autowired
    private TransactionTemplate transaction;
    @LocalServerPort
    private int port;

    private StaffHttp http;
    private UUID casa;
    private TableResolution table;
    private UUID meal;
    private UUID beer;
    private String admin;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        reset(gateway);
        when(gateway.provider()).thenReturn("FAKE");
        doAnswer(call -> {
            CreateRefundCommand command = call.getArgument(0);
            return new ProviderRefund("ref_" + command.refundId().toString().replace("-", ""),
                    RefundStatus.SUCCEEDED, command.amountCentavos(), null);
        }).when(gateway).createRefund(any());
        http = new StaffHttp(port);
        casa = restaurant();
        table = table(casa);
        UUID mains = category(casa);
        meal = product(casa, mains, "Lauriat set", 112_000);
        beer = notStatutoryEligible(product(casa, mains, "San Miguel", 15_000));
        admin = StaffTestTokens.issueFor(jwtService, jdbc, casa, List.of("ADMIN"));
    }

    @Test
    void aPlainOrdersRemainderIsAnOrdinarySnapshotOfTheSameOrder() {
        UUID orderId = paid(start("plain", new Line(meal, 2, null, List.of())));
        UUID charged = frozenSnapshotOf(orderId);

        Response response = refundLines(orderId, 1);

        assertThat(response.status()).isEqualTo(201);
        Snapshot remainder = remainderOf(orderId);
        assertThat(remainder.kind()).isEqualTo("REFUND_REMAINDER");
        assertThat(remainder.claimId()).isNull();
        assertThat(remainder.payableCentavos()).isEqualTo(112_000);
        assertRemainderIsWellFormed(remainder, snapshot(charged));
        assertTheChargeIsHistory(orderId, charged);
    }

    @Test
    void aPromotedOrdersRemainderKeepsTheMerchantLayerAndItsPolicy() {
        publish(percentage("Merienda 10", 1_000));
        UUID orderId = paid(start("promoted", new Line(meal, 2, null, List.of())));
        UUID charged = frozenSnapshotOf(orderId);
        Snapshot chargedRow = snapshot(charged);
        assertThat(chargedRow.merchantDiscountCentavos()).isEqualTo(22_400);

        assertThat(refundLines(orderId, 1).status()).isEqualTo(201);

        Snapshot remainder = remainderOf(orderId);
        assertThat(remainder.merchantDiscountCentavos()).isEqualTo(11_200);
        assertThat(remainder.promotionPolicyVersion()).isEqualTo(chargedRow.promotionPolicyVersion());
        assertRemainderIsWellFormed(remainder, chargedRow);
        assertTheChargeIsHistory(orderId, charged);
    }

    @Test
    void aVerifiedClaimsRemainderKeepsTheClaimItsTypeAndItsStatus() {
        UUID orderId = paid(claimed("verified", StatutoryClaimType.SENIOR_CITIZEN,
                new Line(meal, 2, null, List.of())), true);
        UUID charged = frozenSnapshotOf(orderId);
        Snapshot chargedRow = snapshot(charged);
        assertThat(chargedRow.discountCentavos()).isPositive();

        assertThat(refundLines(orderId, 1).status()).isEqualTo(201);

        Snapshot remainder = remainderOf(orderId);
        assertThat(remainder.claimId()).isEqualTo(chargedRow.claimId());
        assertThat(remainder.claimType()).isEqualTo("SENIOR_CITIZEN");
        assertThat(remainder.claimStatus()).isEqualTo("VERIFIED");
        assertThat(remainder.provisional()).isFalse();
        assertThat(remainder.discountCentavos()).isPositive();
        assertRemainderIsWellFormed(remainder, chargedRow);
        assertTheChargeIsHistory(orderId, charged);
    }

    @Test
    void aRejectedClaimsRemainderCarriesTheRejectionAndNoStatutoryDiscount() {
        UUID orderId = paid(claimed("rejected", StatutoryClaimType.PWD, new Line(meal, 2, null, List.of())), false);
        UUID charged = frozenSnapshotOf(orderId);
        Snapshot chargedRow = snapshot(charged);
        assertThat(chargedRow.discountCentavos()).isZero();

        assertThat(refundLines(orderId, 1).status()).isEqualTo(201);

        Snapshot remainder = remainderOf(orderId);
        assertThat(remainder.claimStatus()).isEqualTo("REJECTED");
        assertThat(remainder.claimType()).isEqualTo("PWD");
        assertThat(remainder.discountCentavos()).isZero();
        assertThat(remainder.vatExemptCentavos()).isZero();
        assertRemainderIsWellFormed(remainder, chargedRow);
        assertTheChargeIsHistory(orderId, charged);
    }

    @Test
    void anAmountRefundOfAPromotedAndClaimedOrderWritesEveryColumnAndBothIdentities() {
        // The deal is aimed at the one line no statutory benefit reaches, so the order really carries both layers
        // rather than the better of the two.
        publish(fixedAmount("Beer night", 5_000, beer));
        UUID orderId = paid(claimed("both", StatutoryClaimType.SENIOR_CITIZEN,
                new Line(meal, 1, null, List.of()), new Line(beer, 2, null, List.of())), true);
        UUID charged = frozenSnapshotOf(orderId);
        Snapshot chargedRow = snapshot(charged);
        assertThat(chargedRow.merchantDiscountCentavos()).isPositive();
        assertThat(chargedRow.discountCentavos()).isPositive();

        Response response = http.post(ORDERS + "/" + orderId + "/refunds", admin, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"PRICE_DISPUTE","mode":"AMOUNT",
                 "amountCentavos":10000}
                """.formatted(UUID.randomUUID(), versionOf(orderId)));

        assertThat(response.status()).as(response.body()).isEqualTo(201);
        Snapshot remainder = remainderOf(orderId);
        // Every column of the three the amount mode has to write by hand, and the generated column they reconcile
        // against (§6.4): two prorated, the third derived.
        assertThat(remainder.eligibleGrossCentavos()).isPositive();
        assertThat(remainder.eligibleBaseCentavos()).isPositive();
        assertThat(remainder.nonEligibleCentavos())
                .isEqualTo(remainder.postPromotionGrossCentavos() - remainder.eligibleGrossCentavos());
        assertThat(remainder.payableCentavos()).isEqualTo(chargedRow.payableCentavos() - 10_000);
        assertRemainderIsWellFormed(remainder, chargedRow);
        assertTheChargeIsHistory(orderId, charged);
    }

    @Test
    void aSecondRefundIsPricedFromTheFirstsRemainderAndNotFromTheCharge() {
        UUID orderId = paid(start("chained", new Line(meal, 3, null, List.of())));
        UUID charged = frozenSnapshotOf(orderId);

        assertThat(refundLines(orderId, 1).status()).isEqualTo(201);
        Snapshot first = remainderOf(orderId);
        assertThat(refundLines(orderId, 1).status()).isEqualTo(201);

        List<Snapshot> remainders = remaindersOf(orderId);
        assertThat(remainders).hasSize(2);
        Snapshot second = remainders.get(1);
        assertThat(second.payableCentavos()).isLessThan(first.payableCentavos());
        assertRemainderIsWellFormed(second, first);
        assertTheChargeIsHistory(orderId, charged);
    }

    // ------------------------------------------------------------------------------------- the assertions

    /**
     * The bounds and identities a written remainder has to hold (D45, §4.1 statement 7): every component within
     * the snapshot it was priced from, and the two identities the database cannot check.
     */
    private void assertRemainderIsWellFormed(Snapshot remainder, Snapshot previous) {
        assertThat(remainder.kind()).isEqualTo("REFUND_REMAINDER");
        assertThat(remainder.provisional()).isFalse();
        assertThat(remainder.calculationVersion()).isEqualTo(previous.calculationVersion());
        assertThat(remainder.policyVersion()).isEqualTo(previous.policyVersion());
        assertThat(remainder.vatExemptCentavos())
                .isEqualTo(remainder.eligibleGrossCentavos() - remainder.eligibleBaseCentavos());
        assertThat(remainder.eligibleBaseCentavos()).isNotNegative();
        assertThat(remainder.grossCentavos()).isNotNegative().isLessThanOrEqualTo(previous.grossCentavos());
        assertThat(remainder.merchantDiscountCentavos()).isNotNegative()
                .isLessThanOrEqualTo(previous.merchantDiscountCentavos());
        assertThat(remainder.eligibleGrossCentavos()).isNotNegative()
                .isLessThanOrEqualTo(previous.eligibleGrossCentavos());
        assertThat(remainder.eligibleBaseCentavos()).isLessThanOrEqualTo(previous.eligibleBaseCentavos());
        assertThat(remainder.vatExemptCentavos()).isNotNegative()
                .isLessThanOrEqualTo(previous.vatExemptCentavos());
        assertThat(remainder.discountCentavos()).isNotNegative()
                .isLessThanOrEqualTo(previous.discountCentavos());
        assertThat(remainder.nonEligibleCentavos()).isNotNegative()
                .isLessThanOrEqualTo(previous.nonEligibleCentavos());
        assertThat(remainder.payableCentavos()).isNotNegative()
                .isLessThanOrEqualTo(previous.payableCentavos());
        // The two the table's own constraints cover, read back from the written row.
        assertThat(remainder.nonEligibleCentavos())
                .isEqualTo(remainder.postPromotionGrossCentavos() - remainder.eligibleGrossCentavos());
        assertThat(remainder.payableCentavos()).isEqualTo(remainder.grossCentavos()
                - remainder.merchantDiscountCentavos() - remainder.vatExemptCentavos()
                - remainder.discountCentavos());
    }

    /** What was charged is history: the order's pointers, its total and the payment's amount are untouched. */
    private void assertTheChargeIsHistory(UUID orderId, UUID chargedSnapshotId) {
        Map<String, Object> order = jdbc.queryForMap("select current_calculation_snapshot_id, "
                + "frozen_calculation_snapshot_id, total_centavos from orders where id = ?", orderId);
        assertThat(order.get("frozen_calculation_snapshot_id")).isEqualTo(chargedSnapshotId);
        assertThat(order.get("current_calculation_snapshot_id")).isEqualTo(chargedSnapshotId);
        Snapshot charged = snapshot(chargedSnapshotId);
        assertThat(((Number) order.get("total_centavos")).longValue()).isEqualTo(charged.payableCentavos());
        // D7's telescoping assumes the payment was taken for exactly the frozen snapshot's payable.
        assertThat(jdbc.queryForObject("select amount_centavos from payments where order_id = ?", Long.class,
                orderId)).isEqualTo(charged.payableCentavos());
        // A remainder is priced, never selected: the charged selection stays the only one.
        assertThat(jdbc.queryForObject("select count(*) from order_discount_selections s "
                + "join calculation_snapshots c on c.id = s.snapshot_id "
                + "where c.order_id = ? and c.kind = 'REFUND_REMAINDER'", Integer.class, orderId)).isZero();
    }

    // ----------------------------------------------------------------------------------------- the orders

    /** A checkout with no statutory claim. */
    private PendingCheckout start(String keyLabel, Line... lines) {
        return checkout.start(new StartCheckoutCommand(table, key(keyLabel), new CheckoutItems(List.of(lines))));
    }

    /** A checkout carrying a statutory claim, which the caller then has decided one way or the other. */
    private PendingCheckout claimed(String keyLabel, StatutoryClaimType type, Line... lines) {
        return checkout.start(new StartCheckoutCommand(table, key(keyLabel), new CheckoutItems(List.of(lines)),
                new StartCheckoutCommand.StatutoryClaim(type, "Juan Dela Cruz", "NCSC", "NCSC-12345678")));
    }

    private UUID paid(PendingCheckout pending) {
        return pay(pending);
    }

    /** Decides the order's claim first, because a pending one cannot be paid at all. */
    private UUID paid(PendingCheckout pending, boolean verify) {
        UUID claimId = jdbc.queryForObject("select id from statutory_claims where order_id = ?", UUID.class,
                pending.orderId());
        if (verify) {
            discounts.verify(new TenantId(casa), claimId, 0, UUID.randomUUID());
        } else {
            discounts.reject(new TenantId(casa), claimId, 0, UUID.randomUUID(), "The ID could not be read.");
        }
        return pay(pending);
    }

    /**
     * Pays one order the way the settlement does — freeze, release, redeem — and then seeds the paid payment row
     * it leaves behind, with the provider payment id a refund needs.
     */
    private UUID pay(PendingCheckout pending) {
        TenantId tenant = new TenantId(casa);
        long payable = payableOrders.freezeForPayment(tenant, pending.orderId()).orElseThrow().totalCentavos();
        transaction.executeWithoutResult(status -> {
            assertThat(release.release(tenant, pending.orderId(), pending.orderNumber(), payable))
                    .isEqualTo(OrderPaymentRelease.Result.RELEASED);
            reservations.redeem(tenant, pending.orderId(), PAID_AT);
        });
        RefundItFixtures.payment(jdbc, casa, pending.orderId(), "PAID", payable, "gcash",
                "pay_" + UUID.randomUUID().toString().replace("-", ""), PAID_AT);
        return pending.orderId();
    }

    private Response refundLines(UUID orderId, int quantity) {
        UUID itemId = jdbc.queryForObject("select id from order_items where order_id = ? order by position limit 1",
                UUID.class, orderId);
        return http.post(ORDERS + "/" + orderId + "/refunds", admin, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"ITEM_UNAVAILABLE","mode":"LINES",
                 "lines":[{"orderItemId":"%s","quantity":%d}]}
                """.formatted(UUID.randomUUID(), versionOf(orderId), itemId, quantity));
    }

    // ------------------------------------------------------------------------------------------- the rows

    /** One row of {@code calculation_snapshots}, every column a remainder has to get right. */
    private record Snapshot(UUID id, String kind, UUID claimId, String claimType, String claimStatus,
            boolean provisional, String calculationVersion, String policyVersion, String promotionPolicyVersion,
            long grossCentavos, long merchantDiscountCentavos, long postPromotionGrossCentavos,
            long eligibleGrossCentavos, long eligibleBaseCentavos, long vatExemptCentavos, long discountCentavos,
            long nonEligibleCentavos, long payableCentavos) {
    }

    private Snapshot snapshot(UUID snapshotId) {
        return jdbc.queryForObject("select * from calculation_snapshots where id = ?", this::readSnapshot,
                snapshotId);
    }

    private Snapshot remainderOf(UUID orderId) {
        List<Snapshot> remainders = remaindersOf(orderId);
        assertThat(remainders).hasSize(1);
        return remainders.getFirst();
    }

    private List<Snapshot> remaindersOf(UUID orderId) {
        return jdbc.query("select * from calculation_snapshots where order_id = ? and kind = 'REFUND_REMAINDER' "
                + "order by created_at, id", this::readSnapshot, orderId);
    }

    private Snapshot readSnapshot(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new Snapshot(rs.getObject("id", UUID.class), rs.getString("kind"),
                rs.getObject("claim_id", UUID.class), rs.getString("claim_type"), rs.getString("claim_status"),
                rs.getBoolean("provisional"), rs.getString("calculation_version"), rs.getString("policy_version"),
                rs.getString("promotion_policy_version"), rs.getLong("gross_centavos"),
                rs.getLong("merchant_discount_centavos"), rs.getLong("post_promotion_gross_centavos"),
                rs.getLong("eligible_gross_centavos"), rs.getLong("eligible_base_centavos"),
                rs.getLong("vat_exempt_centavos"), rs.getLong("discount_centavos"),
                rs.getLong("non_eligible_centavos"), rs.getLong("payable_centavos"));
    }

    private UUID frozenSnapshotOf(UUID orderId) {
        return jdbc.queryForObject("select frozen_calculation_snapshot_id from orders where id = ?", UUID.class,
                orderId);
    }

    private long versionOf(UUID orderId) {
        return jdbc.queryForObject("select version from orders where id = ?", Long.class, orderId);
    }

    // ------------------------------------------------------------------------------------------ the tenant

    private static UUID key(String label) {
        return UUID.nameUUIDFromBytes(label.getBytes(StandardCharsets.UTF_8));
    }

    private String publish(Map<String, Object> request) {
        Response created = send("POST", PROMOTIONS, request);
        assertThat(created.status()).as(created.body()).isEqualTo(201);
        String id = created.json("$.id");
        assertThat(send("POST", PROMOTIONS + "/" + id + "/publish", Map.of("expectedVersion", 0)).status())
                .isEqualTo(200);
        return id;
    }

    private Response send(String method, String path, Object body) {
        return http.send(method, path, admin, JSON.writeValueAsString(body));
    }

    /** An automatic fixed-amount campaign aimed at one product, so its discount lands on that line alone. */
    private Map<String, Object> fixedAmount(String name, long amount, UUID targetProductId) {
        Map<String, Object> body = percentage(name, 1_000);
        body.put("type", "FIXED_AMOUNT");
        body.put("targets", List.of(Map.of("purpose", "INCLUDE", "type", "PRODUCT",
                "targetId", targetProductId.toString())));
        Map<String, Object> reward = new LinkedHashMap<>();
        reward.put("percentageBasisPoints", null);
        reward.put("fixedDiscountCentavos", amount);
        reward.put("maximumDiscountCentavos", null);
        body.put("reward", reward);
        return body;
    }

    /** An automatic percentage campaign over everything, so the order's merchant layer is non-zero. */
    private Map<String, Object> percentage(String name, int basisPoints) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("type", "PERCENTAGE");
        body.put("activation", "AUTOMATIC");
        body.put("code", null);
        body.put("stacking", "COMPATIBLE");
        body.put("priority", 100);
        body.put("startsAt", Instant.now().minus(Duration.ofHours(2)).toString());
        body.put("endsAt", Instant.now().plus(Duration.ofDays(1)).toString());
        body.put("minimumSpendCentavos", 0);
        body.put("includeAddOns", false);
        body.put("targets", List.of());
        body.put("schedules", List.of());
        Map<String, Object> reward = new LinkedHashMap<>();
        reward.put("percentageBasisPoints", basisPoints);
        reward.put("fixedDiscountCentavos", null);
        reward.put("maximumDiscountCentavos", null);
        body.put("reward", reward);
        Map<String, Object> limits = new LinkedHashMap<>();
        limits.put("maximumRedemptions", null);
        limits.put("maximumBudgetCentavos", null);
        body.put("usageLimits", limits);
        Map<String, Object> compliance = new LinkedHashMap<>();
        compliance.put("permitRequirement", "NOT_SURE");
        compliance.put("agency", null);
        compliance.put("permitNumber", null);
        compliance.put("validFrom", null);
        compliance.put("validUntil", null);
        body.put("compliance", compliance);
        return body;
    }

    private UUID restaurant() {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into restaurants (id, slug, name, active) values (?, ?, 'Casa Verde', true)", id,
                "casa-verde-" + id);
        return id;
    }

    private TableResolution table(UUID restaurantId) {
        UUID tableId = UUID.randomUUID();
        jdbc.update("insert into dining_tables (id, restaurant_id, label, scene_token_hash, "
                + "scene_token_key_version, scene_token_nonce, scene_token_ciphertext) "
                + "values (?, ?, 'Table 7', sha256(gen_random_uuid()::text::bytea), 1, "
                + "decode('000000000000000000000000', 'hex'), '\\x01'::bytea)", tableId, restaurantId);
        UUID chairId = UUID.randomUUID();
        jdbc.update("insert into dining_chairs (id, restaurant_id, table_id, label, display_order, "
                + "ordering_enabled, scene_token_hash, scene_token_key_version, scene_token_nonce, "
                + "scene_token_ciphertext, scene_token_issued_at) values (?, ?, ?, 'Chair 01', 0, true, "
                + "sha256(gen_random_uuid()::text::bytea), 1, decode('000000000000000000000000', 'hex'), "
                + "'\\x01'::bytea, now())", chairId, restaurantId, tableId);
        return new TableResolution(new TenantId(restaurantId), tableId, "Table 7", chairId, "Chair 01", true,
                "Casa Verde", "casa-verde");
    }

    private UUID category(UUID restaurantId) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into categories (id, restaurant_id, name, display_position, available) "
                + "values (?, ?, 'Mains', 0, true)", id, restaurantId);
        return id;
    }

    /** A product no statutory benefit reaches, so a deal on its line competes with nothing. */
    private UUID notStatutoryEligible(UUID productId) {
        jdbc.update("update products set statutory_discount_eligible = false where id = ?", productId);
        return productId;
    }

    private UUID product(UUID restaurantId, UUID categoryId, String name, long price) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into products (id, restaurant_id, category_id, name, price_centavos, "
                + "display_position, available) values (?, ?, ?, ?, ?, 0, true)", id, restaurantId, categoryId,
                name, price);
        return id;
    }
}
