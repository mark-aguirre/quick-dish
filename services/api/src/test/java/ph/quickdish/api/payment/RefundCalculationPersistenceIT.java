package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

import java.time.Duration;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.kitchen.StaffHttp;
import ph.quickdish.api.kitchen.StaffHttp.Response;
import ph.quickdish.api.payment.RefundItFixtures.Line;
import ph.quickdish.api.payment.RefundItFixtures.SeededOrder;
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * The remainder snapshot a refund writes, column by column, against the real {@code calculation_snapshots}
 * constraints — including the two generated-column ones — and against the two identities no constraint covers:
 * {@code vat_exempt = eligible_gross - eligible_base} and {@code eligible_base >= 0}.
 *
 * <p>It also holds the properties the whole chain rests on: the order's charged snapshot and total never move, the
 * payment's amount stays equal to the charged payable, no selection row is written for a remainder, and the
 * refunds of one order plus what it still owes add up to what the diner paid, however the refunds were split.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class RefundCalculationPersistenceIT {

    private static final String ORDERS = "/api/staff/v1/orders";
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
    @LocalServerPort
    private int port;

    private StaffHttp http;
    private UUID casa;
    private UUID casaTable;
    private String admin;
    private int sequence;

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
        casa = RefundItFixtures.restaurant(jdbc, "casa-verde-" + UUID.randomUUID());
        casaTable = RefundItFixtures.table(jdbc, casa, "Table 7");
        admin = StaffTestTokens.issueFor(jwtService, jdbc, casa, List.of("ADMIN"));
        sequence = 0;
    }

    // ----------------------------------------------------------------------------- the row that is written

    @Test
    void aLineRefundWritesARemainderSnapshotThatSatisfiesEveryConstraintAndBothIdentities() {
        SeededOrder order = paidOrder(List.of(new Line("Adobo", 2, 40_000), new Line("Soft drink", 1, 5_000)));

        assertThat(refundLine(order, 0, 1).status()).isEqualTo(201);

        Map<String, Object> remainder = onlyRemainder(order);
        assertThat(remainder.get("kind")).isEqualTo("REFUND_REMAINDER");
        assertThat(remainder.get("provisional")).isEqualTo(false);
        assertThat(((Number) remainder.get("gross_centavos")).longValue()).isEqualTo(25_000);
        assertThat(((Number) remainder.get("payable_centavos")).longValue()).isEqualTo(25_000);
        assertEveryIdentityHolds(remainder);
        // It copies the labels of the snapshot it followed, which the calculator's own reproduction check earns.
        assertThat(remainder.get("calculation_version")).isEqualTo(RefundItFixtures.CALCULATION_VERSION);
        assertThat(remainder.get("policy_version")).isEqualTo(RefundItFixtures.POLICY_VERSION);
    }

    @Test
    void anAmountRefundWritesEveryMoneyColumnAndTheGeneratedOnesReconcile() {
        SeededOrder order = paidOrder(List.of(new Line("Pancit", 3, 45_000)));

        assertThat(refundAmount(order, 10_000).status()).isEqualTo(201);

        Map<String, Object> remainder = onlyRemainder(order);
        assertThat(((Number) remainder.get("payable_centavos")).longValue()).isEqualTo(35_000);
        assertThat(((Number) remainder.get("gross_centavos")).longValue()).isEqualTo(35_000);
        assertThat(((Number) remainder.get("non_eligible_centavos")).longValue())
                .as("non_eligible is derived last, which is the only value the generated column accepts")
                .isEqualTo(((Number) remainder.get("post_promotion_gross_centavos")).longValue()
                        - ((Number) remainder.get("eligible_gross_centavos")).longValue());
        assertEveryIdentityHolds(remainder);
    }

    @Test
    void theOrdersOwnChargedSnapshotAndTotalNeverMove() {
        SeededOrder order = paidOrder(List.of(new Line("Adobo", 2, 40_000)));
        Map<String, Object> before = jdbc.queryForMap(
                "select total_centavos, frozen_calculation_snapshot_id, current_calculation_snapshot_id "
                        + "from orders where id = ?", order.orderId());

        assertThat(refundAmount(order, 10_000).status()).isEqualTo(201);

        Map<String, Object> after = jdbc.queryForMap(
                "select total_centavos, frozen_calculation_snapshot_id, current_calculation_snapshot_id "
                        + "from orders where id = ?", order.orderId());
        assertThat(after).isEqualTo(before);
        // What D7's telescoping assumes: the payment took exactly the charged payable.
        assertThat(jdbc.queryForObject("select p.amount_centavos from payments p where p.id = ?", Long.class,
                order.paymentId()))
                .isEqualTo(jdbc.queryForObject(
                        "select payable_centavos from calculation_snapshots where id = ?", Long.class,
                        order.snapshotId()));
    }

    @Test
    void noDiscountSelectionRowIsWrittenForARemainder() {
        SeededOrder order = paidOrder(List.of(new Line("Adobo", 2, 40_000)));
        assertThat(refundLine(order, 0, 1).status()).isEqualTo(201);

        UUID remainderId = (UUID) onlyRemainder(order).get("id");

        assertThat(jdbc.queryForObject(
                "select count(*) from order_discount_selections where snapshot_id = ?", Integer.class,
                remainderId)).isZero();
    }

    @Test
    void theRemainderChainFollowsTheRefundsAndSkipsNothingWhileTheyAllSucceed() {
        SeededOrder order = paidOrder(List.of(new Line("Adobo", 3, 60_000)));

        assertThat(refundLine(order, 0, 1).status()).isEqualTo(201);
        assertThat(refundLine(order, 0, 1).status()).isEqualTo(201);

        List<Long> payables = jdbc.queryForList("""
                select payable_centavos from calculation_snapshots
                 where order_id = ? and kind = 'REFUND_REMAINDER'
                 order by created_at, id
                """, Long.class, order.orderId());
        assertThat(payables).containsExactly(40_000L, 20_000L);
        // Each refund points at the remainder it produced, so the chain is readable from the refunds alone.
        assertThat(jdbc.queryForList("""
                select s.payable_centavos from order_refunds r
                  join calculation_snapshots s on s.id = r.resulting_snapshot_id
                 where r.order_id = ? order by r.created_at
                """, Long.class, order.orderId())).containsExactly(40_000L, 20_000L);
    }

    // ------------------------------------------------------------------- the property the whole chain rests on

    @Test
    void theRefundsPlusWhatIsStillOwedAddUpToWhatTheDinerPaidHoweverTheySplit() {
        for (List<Integer> split : List.of(List.of(1, 1, 1), List.of(2, 1), List.of(3))) {
            SeededOrder order = paidOrder(List.of(new Line("Adobo", 3, 60_000), new Line("Drink", 1, 5_000)));
            long charged = jdbc.queryForObject("select amount_centavos from payments where id = ?", Long.class,
                    order.paymentId());

            long refunded = 0;
            for (int units : split) {
                Response response = refundLine(order, 0, units);
                assertThat(response.status()).as("split %s", split).isEqualTo(201);
                refunded += ((Number) response.json("$.amountCentavos")).longValue();
            }

            long remaining = jdbc.queryForObject("""
                    select payable_centavos from calculation_snapshots
                     where order_id = ? and kind = 'REFUND_REMAINDER' order by created_at desc, id desc limit 1
                    """, Long.class, order.orderId());
            assertThat(refunded + remaining).as("split %s telescopes", split).isEqualTo(charged);
            assertThat(refunded).isEqualTo(60_000);
            assertThat(remaining).isEqualTo(5_000);
        }
    }

    @Test
    void everyRemainderOfAnOrderSatisfiesTheTwoIdentitiesOverEveryAmountRefundedOneAtATime() {
        SeededOrder order = paidOrder(List.of(new Line("Adobo", 1, 2_000)));

        // Twenty refunds of one peso each, which walks the amount mode's proration across the whole payable.
        for (int taken = 0; taken < 10; taken++) {
            assertThat(refundAmount(order, 100).status()).isEqualTo(201);
        }

        List<Map<String, Object>> remainders = jdbc.queryForList("""
                select * from calculation_snapshots
                 where order_id = ? and kind = 'REFUND_REMAINDER' order by created_at, id
                """, order.orderId());
        assertThat(remainders).hasSize(10);
        remainders.forEach(RefundCalculationPersistenceIT::assertEveryIdentityHolds);
        assertThat(((Number) remainders.getLast().get("payable_centavos")).longValue()).isEqualTo(1_000);
    }

    // --------------------------------------------------------------------------------------------- helpers

    private SeededOrder paidOrder(List<Line> lines) {
        return RefundItFixtures.paidOrder(jdbc, casa, casaTable, ++sequence, PAID_AT, lines);
    }

    private Response refundLine(SeededOrder order, int position, int quantity) {
        return http.post(ORDERS + "/" + order.orderId() + "/refunds", admin, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"ITEM_UNAVAILABLE","mode":"LINES",
                 "lines":[{"orderItemId":"%s","quantity":%d}]}
                """.formatted(UUID.randomUUID(), versionOf(order), order.line(position), quantity));
    }

    private Response refundAmount(SeededOrder order, long amountCentavos) {
        return http.post(ORDERS + "/" + order.orderId() + "/refunds", admin, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"PRICE_DISPUTE","mode":"AMOUNT",
                 "amountCentavos":%d}
                """.formatted(UUID.randomUUID(), versionOf(order), amountCentavos));
    }

    private long versionOf(SeededOrder order) {
        return jdbc.queryForObject("select version from orders where id = ?", Long.class, order.orderId());
    }

    private Map<String, Object> onlyRemainder(SeededOrder order) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "select * from calculation_snapshots where order_id = ? and kind = 'REFUND_REMAINDER'",
                order.orderId());
        assertThat(rows).hasSize(1);
        return rows.getFirst();
    }

    /** The two the database cannot see, plus the three it can, asserted on the written row itself. */
    private static void assertEveryIdentityHolds(Map<String, Object> snapshot) {
        long gross = number(snapshot, "gross_centavos");
        long merchant = number(snapshot, "merchant_discount_centavos");
        long postPromotion = number(snapshot, "post_promotion_gross_centavos");
        long eligibleGross = number(snapshot, "eligible_gross_centavos");
        long eligibleBase = number(snapshot, "eligible_base_centavos");
        long vatExempt = number(snapshot, "vat_exempt_centavos");
        long discount = number(snapshot, "discount_centavos");
        long nonEligible = number(snapshot, "non_eligible_centavos");
        long payable = number(snapshot, "payable_centavos");

        assertThat(postPromotion).isEqualTo(gross - merchant);
        assertThat(nonEligible).isEqualTo(postPromotion - eligibleGross);
        assertThat(payable).isEqualTo(postPromotion - vatExempt - discount);
        assertThat(eligibleGross).isLessThanOrEqualTo(postPromotion);
        // The two no check constraint covers.
        assertThat(vatExempt).as("vat_exempt = eligible_gross - eligible_base").isEqualTo(eligibleGross
                - eligibleBase);
        assertThat(eligibleBase).as("eligible_base is never negative").isGreaterThanOrEqualTo(0);
    }

    private static long number(Map<String, Object> row, String column) {
        return ((Number) row.get(column)).longValue();
    }
}
