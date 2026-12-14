package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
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
import ph.quickdish.api.payment.PaymentGatewayException.Kind;
import ph.quickdish.api.payment.RefundItFixtures.Line;
import ph.quickdish.api.payment.RefundItFixtures.SeededOrder;
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * {@code createOrderRefund} end to end against a stubbed gateway: the three modes, the mode rules, every refusal of
 * the eligibility list that is about the money, what a provider rejection and a provider timeout leave behind, the
 * two caps, the zero-amount void that never reaches the provider, and the two arithmetic ceilings.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class OrderRefundIT {

    private static final String ORDERS = "/api/staff/v1/orders";
    /** An hour ago, so every method's window is open and the test does not rot with the calendar. */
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
        acceptEveryRefund();
        http = new StaffHttp(port);
        casa = RefundItFixtures.restaurant(jdbc, "casa-verde-" + UUID.randomUUID());
        casaTable = RefundItFixtures.table(jdbc, casa, "Table 7");
        admin = StaffTestTokens.issueFor(jwtService, jdbc, casa, List.of("ADMIN"));
        sequence = 0;
    }

    // ------------------------------------------------------------------------------------- the three modes

    @Test
    void aFullRefundTakesBackEveryUnitAndDrivesTheRefundableAmountToZero() {
        SeededOrder order = paidOrder(List.of(new Line("Chicken adobo", 2, 40_000), new Line("Soft drink", 1, 5_000)));

        Response response = refund(order, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"WRONG_ORDER","mode":"FULL"}
                """.formatted(UUID.randomUUID(), order.version()));

        assertThat(response.status()).isEqualTo(201);
        assertThat(((Number) response.json("$.amountCentavos")).longValue()).isEqualTo(45_000);
        assertThat((String) response.json("$.status")).isEqualTo("SUCCEEDED");
        assertThat((String) response.json("$.mode")).isEqualTo("FULL");
        assertThat(response.<List<Integer>>json("$.lines[*].quantity")).containsExactly(2, 1);
        assertThat(refundableCentavos(order)).isZero();
        assertThat(refundedCentavos(order)).isEqualTo(45_000);
        assertThat(actionsOf(order)).containsExactly("REFUND_FULL");
    }

    @Test
    void anAmountRefundReducesTheRemainderWithoutTouchingAnyLine() {
        SeededOrder order = paidOrder(List.of(new Line("Pancit", 3, 45_000)));

        Response response = refund(order, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"PRICE_DISPUTE","mode":"AMOUNT",
                 "amountCentavos":10000}
                """.formatted(UUID.randomUUID(), order.version()));

        assertThat(response.status()).isEqualTo(201);
        assertThat(((Number) response.json("$.amountCentavos")).longValue()).isEqualTo(10_000);
        assertThat(response.<List<Object>>json("$.lines")).isEmpty();
        assertThat(refundableCentavos(order)).isEqualTo(35_000);
        assertThat(refundableQuantity(order, 0)).isEqualTo(3);
        assertThat(cancelledQuantity(order, 0)).isZero();
    }

    @Test
    void aLineRefundTakesTheNamedUnitsOffTheTicketAndPricesThemFromTheStoredLine() {
        SeededOrder order = paidOrder(List.of(new Line("Chicken adobo", 2, 40_000), new Line("Soft drink", 1, 5_000)));

        Response response = refund(order, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"ITEM_UNAVAILABLE","mode":"LINES",
                 "lines":[{"orderItemId":"%s","quantity":1}]}
                """.formatted(UUID.randomUUID(), order.version(), order.line(0)));

        assertThat(response.status()).isEqualTo(201);
        assertThat(((Number) response.json("$.amountCentavos")).longValue()).isEqualTo(20_000);
        assertThat(((Number) response.json("$.lines[0].quantity")).intValue()).isEqualTo(1);
        assertThat(((Number) response.json("$.lines[0].amountCentavos")).longValue()).isEqualTo(20_000);
        assertThat(refundableCentavos(order)).isEqualTo(25_000);
        assertThat(cancelledQuantity(order, 0)).isEqualTo(1);
        assertThat(refundableQuantity(order, 0)).isEqualTo(1);
        // The units left the ticket, so the order's own version moved.
        assertThat(versionOf(order)).isGreaterThan(order.version());
    }

    @Test
    void aReplayedCallerKeyReturnsTheSameRefundWithoutCreatingAnother() {
        SeededOrder order = paidOrder(List.of(new Line("Pancit", 1, 15_000)));
        UUID key = UUID.randomUUID();
        String body = """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"WRONG_ORDER","mode":"FULL"}
                """.formatted(key, order.version());

        Response first = refund(order, body);
        Response replay = refund(order, body);

        assertThat(first.status()).isEqualTo(201);
        assertThat(replay.status()).isEqualTo(200);
        assertThat((String) replay.json("$.id")).isEqualTo(first.json("$.id"));
        assertThat(refundCount(order)).isEqualTo(1);
        verify(gateway).createRefund(any());
    }

    @Test
    void theSameKeyAgainstADifferentOrderIsAReusedKey() {
        SeededOrder first = paidOrder(List.of(new Line("Pancit", 1, 15_000)));
        SeededOrder other = paidOrder(List.of(new Line("Pancit", 1, 15_000)));
        UUID key = UUID.randomUUID();
        refund(first, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"WRONG_ORDER","mode":"FULL"}
                """.formatted(key, first.version()));

        Response reused = refund(other, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"WRONG_ORDER","mode":"FULL"}
                """.formatted(key, other.version()));

        assertThat(reused.status()).isEqualTo(409);
        assertThat((String) reused.json("$.type")).endsWith("request-key-reused");
        assertThat(refundCount(other)).isZero();
    }

    // ------------------------------------------------------------------------------------- the mode rules

    @Test
    void amountAfterLinesAndLinesAfterAmountAreBothRefusedWhileFullIsAcceptedAfterEither() {
        SeededOrder lineFirst = paidOrder(List.of(new Line("Adobo", 2, 40_000)));
        refund(lineFirst, lines(lineFirst, 1));
        Response amountAfterLines = refund(lineFirst, amount(lineFirst, 5_000));
        assertThat(amountAfterLines.status()).isEqualTo(409);
        assertThat((String) amountAfterLines.json("$.type")).endsWith("refund-mode-conflict");
        assertThat(refund(lineFirst, full(lineFirst)).status()).isEqualTo(201);

        SeededOrder amountFirst = paidOrder(List.of(new Line("Adobo", 2, 40_000)));
        refund(amountFirst, amount(amountFirst, 5_000));
        Response linesAfterAmount = refund(amountFirst, lines(amountFirst, 1));
        assertThat(linesAfterAmount.status()).isEqualTo(409);
        assertThat((String) linesAfterAmount.json("$.type")).endsWith("refund-mode-conflict");
        assertThat(refund(amountFirst, full(amountFirst)).status()).isEqualTo(201);
    }

    @Test
    void aFailedAttemptEstablishesNoModeAtAll() {
        SeededOrder order = paidOrder(List.of(new Line("Adobo", 2, 40_000)));
        rejectEveryRefund("REFUND_NOT_ALLOWED");
        assertThat(refund(order, lines(order, 1)).status()).isEqualTo(409);
        assertThat(statusesOf(order)).containsExactly("FAILED");

        acceptEveryRefund();
        Response amountAfterFailure = refund(order, amount(order, 5_000));

        assertThat(amountAfterFailure.status()).isEqualTo(201);
        assertThat(statusesOf(order)).containsExactlyInAnyOrder("FAILED", "SUCCEEDED");
    }

    @Test
    void anAcceptedLineRefundFollowedByAnAmountOneIsStillAModeConflict() {
        SeededOrder order = paidOrder(List.of(new Line("Adobo", 2, 40_000)));
        assertThat(refund(order, lines(order, 1)).status()).isEqualTo(201);

        assertThat((String) refund(order, amount(order, 5_000)).json("$.type")).endsWith("refund-mode-conflict");
    }

    // --------------------------------------------------------------------------------------- the refusals

    @Test
    void anOrderWithNoConfirmedPaymentIsRefusedAndACancelIsNamedAsTheRemedy() {
        SeededOrder unpaid = RefundItFixtures.order(jdbc, casa, casaTable, ++sequence, PAID_AT,
                List.of(new Line("Adobo", 1, 20_000)), "AWAITING_PAYMENT", "PENDING", null, false);

        Response response = refund(unpaid, full(unpaid));

        assertThat(response.status()).isEqualTo(409);
        assertThat((String) response.json("$.type")).endsWith("order-not-paid");
        verify(gateway, never()).createRefund(any());
    }

    @Test
    void aPaidPaymentWithNoProviderIdCannotBeRefundedHereAtAll() {
        SeededOrder order = RefundItFixtures.order(jdbc, casa, casaTable, ++sequence, PAID_AT,
                List.of(new Line("Adobo", 1, 20_000)), "NEW", "PAID", "gcash", false);

        Response response = refund(order, full(order));

        assertThat(response.status()).isEqualTo(409);
        assertThat((String) response.json("$.type")).endsWith("refund-unavailable");
        verify(gateway, never()).createRefund(any());
    }

    @Test
    void aPaymentOlderThanItsMethodsWindowIsRefused() {
        SeededOrder order = paidOrder(List.of(new Line("Adobo", 1, 20_000)));
        // GCash is documented at 180 days; the two-day margin takes effect before that.
        RefundItFixtures.paidAt(jdbc, order.paymentId(), Instant.now().minus(Duration.ofDays(179)));

        Response response = refund(order, full(order));

        assertThat(response.status()).isEqualTo(409);
        assertThat((String) response.json("$.type")).endsWith("refund-window-closed");
        verify(gateway, never()).createRefund(any());
    }

    @Test
    void aComputedAmountBelowTheProvidersMinimumIsRefusedAndNothingIsSentOrWritten() {
        // One line worth 60 centavos, which is what a 99% voucher leaves behind.
        SeededOrder order = paidOrder(List.of(new Line("Coffee", 1, 60)));

        Response response = refund(order, full(order));

        assertThat(response.status()).isEqualTo(409);
        assertThat((String) response.json("$.type")).endsWith("refund-below-provider-minimum");
        assertThat(refundCount(order)).isZero();
        verify(gateway, never()).createRefund(any());
    }

    @Test
    void anAmountAboveWhatIsLeftIsRefusedWithTheRealNumber() {
        SeededOrder order = paidOrder(List.of(new Line("Adobo", 1, 20_000)));
        refund(order, amount(order, 15_000));

        Response response = refund(order, amount(order, 10_000));

        assertThat(response.status()).isEqualTo(409);
        assertThat((String) response.json("$.type")).endsWith("refund-exceeds-refundable");
        assertThat((String) response.json("$.detail")).contains("\u20b150.00");
    }

    @Test
    void aLineThatIsNoLongerRefundableIsRefusedWithoutItsIdBeingEchoed() {
        SeededOrder order = paidOrder(List.of(new Line("Adobo", 1, 20_000)));
        UUID stranger = UUID.randomUUID();

        Response response = refund(order, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"ITEM_UNAVAILABLE","mode":"LINES",
                 "lines":[{"orderItemId":"%s","quantity":1}]}
                """.formatted(UUID.randomUUID(), order.version(), stranger));

        assertThat(response.status()).isEqualTo(409);
        assertThat((String) response.json("$.type")).endsWith("refund-line-unknown");
        assertThat((String) response.json("$.detail")).doesNotContain(stranger.toString());
    }

    @Test
    void aSecondRefundIsRefusedWhileOneIsStillWaiting() {
        SeededOrder order = paidOrder(List.of(new Line("Adobo", 2, 40_000)));
        pendingEveryRefund();
        assertThat(refund(order, amount(order, 5_000)).status()).isEqualTo(201);

        Response response = refund(order, amount(order, 5_000));

        assertThat(response.status()).isEqualTo(409);
        assertThat((String) response.json("$.type")).endsWith("refund-in-progress");
    }

    // -------------------------------------------------------------------------- the provider's two answers

    @Test
    void aProviderRejectionLeavesAFailedRefundWithItsCountersReleased() {
        SeededOrder order = paidOrder(List.of(new Line("Adobo", 1, 20_000)));
        rejectEveryRefund("BALANCE_INSUFFICIENT");

        Response response = refund(order, full(order));

        assertThat(response.status()).isEqualTo(409);
        assertThat((String) response.json("$.type")).endsWith("refund-provider-rejected");
        assertThat(statusesOf(order)).containsExactly("FAILED");
        assertThat(failureCodeOf(order)).isEqualTo("BALANCE_INSUFFICIENT");
        assertThat(refundedCentavos(order)).isZero();
        assertThat(pendingCentavos(order)).isZero();
        // The amount is refundable again, so the restaurant can try once more.
        assertThat(refundableCentavos(order)).isEqualTo(20_000);
    }

    @Test
    void aProviderTimeoutLeavesTheRefundRequestedAndAnswersThatNoDecisionIsKnown() {
        SeededOrder order = paidOrder(List.of(new Line("Adobo", 1, 20_000)));
        timeOutEveryRefund();

        Response response = refund(order, full(order));

        assertThat(response.status()).isEqualTo(202);
        assertThat((String) response.json("$.status")).isEqualTo("REQUESTED");
        assertThat(statusesOf(order)).containsExactly("REQUESTED");
        // The amount is held as pending, so a second refund cannot over-refund it.
        assertThat(pendingCentavos(order)).isEqualTo(20_000);
        assertThat(refundableCentavos(order)).isZero();
    }

    @Test
    void aProviderAcceptanceThatIsStillPendingAnswersThatTheMoneyIsOnItsWay() {
        SeededOrder order = paidOrder(List.of(new Line("Adobo", 1, 20_000)));
        pendingEveryRefund();

        Response response = refund(order, full(order));

        assertThat(response.status()).isEqualTo(201);
        assertThat((String) response.json("$.status")).isEqualTo("PENDING");
        assertThat(pendingCentavos(order)).isEqualTo(20_000);
    }

    @Test
    void aRejectedLineRefundCanBeRetriedWithAFreshKeyAndTheSecondOneReachesTheProvider() {
        SeededOrder order = paidOrder(List.of(new Line("Adobo", 2, 40_000)));
        rejectEveryRefund("PROVIDER_PROCESSING_ERROR");
        assertThat(refund(order, lines(order, 1)).status()).isEqualTo(409);

        acceptEveryRefund();
        Response retry = refund(order, lines(order, 1));

        assertThat(retry.status()).isEqualTo(201);
        assertThat(((Number) retry.json("$.amountCentavos")).longValue()).isEqualTo(20_000);
        assertThat(refundCount(order)).isEqualTo(2);
        // The cook stopped making both units; only the second one's money moved.
        assertThat(cancelledQuantity(order, 0)).isEqualTo(2);
        assertThat(refundableQuantity(order, 0)).isEqualTo(1);
        assertThat(refundedCentavos(order) + pendingCentavos(order)).isLessThanOrEqualTo(40_000);
    }

    // ------------------------------------------------------------------------------------ the zero-amount void

    @Test
    void aLineSelectionWorthNothingIsVoidedWithoutTheProviderBeingCalled() {
        // A free reward line is worth nothing, so its share of the payable is zero.
        SeededOrder order = paidOrder(List.of(new Line("Coffee", 2, 20_000), new Line("Biscuit", 1, 0, 0)));

        Response response = refund(order, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"ITEM_UNAVAILABLE","mode":"LINES",
                 "lines":[{"orderItemId":"%s","quantity":1}]}
                """.formatted(UUID.randomUUID(), order.version(), order.line(1)));

        assertThat(response.status()).isEqualTo(201);
        assertThat(((Number) response.json("$.amountCentavos")).longValue()).isZero();
        assertThat((String) response.json("$.status")).isEqualTo("SUCCEEDED");
        assertThat((String) response.json("$.providerRefundId")).isNull();
        assertThat((String) response.json("$.settledAt")).isNotNull();
        assertThat(cancelledQuantity(order, 1)).isEqualTo(1);
        verify(gateway, never()).createRefund(any());
    }

    // ----------------------------------------------------------------------------------------- the caps

    @Test
    void theEleventhRefundOfOneOrderIsRefusedWhileTheOrderStaysCancellable() {
        SeededOrder order = paidOrder(List.of(new Line("Adobo", 1, 2_000_000)));
        for (int taken = 0; taken < 10; taken++) {
            assertThat(refund(order, amount(order, 100)).status()).isEqualTo(201);
        }

        Response response = refund(order, amount(order, 100));

        assertThat(response.status()).isEqualTo(429);
        assertThat((String) response.json("$.type")).endsWith("refund-rate-limited");
        assertThat(response.header("Retry-After")).isEqualTo("300");
        assertThat(http.post(ORDERS + "/" + order.orderId() + "/cancel", admin, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"KITCHEN_ERROR"}
                """.formatted(UUID.randomUUID(), versionOf(order))).status()).isIn(200, 202);
    }

    // ------------------------------------------------------------------------------- the arithmetic ceiling

    @Test
    void aTwoMillionPesoOrderIsRefundedByAmountRatherThanRefusedAsTooLarge() {
        SeededOrder order = paidOrder(List.of(new Line("Lechon", 2, 200_000_000)));

        Response response = refund(order, amount(order, 150_000_000));

        assertThat(response.status()).isEqualTo(201);
        assertThat(((Number) response.json("$.amountCentavos")).longValue()).isEqualTo(150_000_000);
        assertThat(refundableCentavos(order)).isEqualTo(50_000_000);
    }

    @Test
    void anOrderAboveTheGuardIsRefusedWithNoProviderCallWhileACancelStillLeavesTheAmountOwed() {
        // A high gross with a 99% campaign: the payable passes a payable-only guard while the product overflows.
        long gross = RefundProperties.ABSOLUTE_AMOUNT_BOUND + 1;
        SeededOrder order = RefundItFixtures.order(jdbc, casa, casaTable, ++sequence, PAID_AT,
                List.of(new Line("Banquet", 1, gross, 100_000_000)), "NEW", "PAID", "gcash", true,
                new RefundItFixtures.Charged(gross - 20_000_000, 20_000_000));

        Response refusal = refund(order, full(order));
        assertThat(refusal.status()).isEqualTo(409);
        assertThat((String) refusal.json("$.type")).endsWith("refund-order-too-large");
        verify(gateway, never()).createRefund(any());

        Response cancel = http.post(ORDERS + "/" + order.orderId() + "/cancel", admin, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"KITCHEN_ERROR"}
                """.formatted(UUID.randomUUID(), versionOf(order)));

        assertThat(cancel.status()).isEqualTo(202);
        assertThat((String) cancel.json("$.status")).isEqualTo("CANCELLED");
        assertThat(((Number) cancel.json("$.refundableCentavos")).longValue()).isEqualTo(20_000_000);
        assertThat(refundCount(order)).isZero();
        verify(gateway, never()).createRefund(any());
    }

    // --------------------------------------------------------------------------------------------- helpers

    private SeededOrder paidOrder(List<Line> lines) {
        return RefundItFixtures.paidOrder(jdbc, casa, casaTable, ++sequence, PAID_AT, lines);
    }

    private Response refund(SeededOrder order, String body) {
        return http.post(ORDERS + "/" + order.orderId() + "/refunds", admin, body);
    }

    private String full(SeededOrder order) {
        return """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"WRONG_ORDER","mode":"FULL"}
                """.formatted(UUID.randomUUID(), versionOf(order));
    }

    private String amount(SeededOrder order, long amountCentavos) {
        return """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"PRICE_DISPUTE","mode":"AMOUNT",
                 "amountCentavos":%d}
                """.formatted(UUID.randomUUID(), versionOf(order), amountCentavos);
    }

    private String lines(SeededOrder order, int quantity) {
        return """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"ITEM_UNAVAILABLE","mode":"LINES",
                 "lines":[{"orderItemId":"%s","quantity":%d}]}
                """.formatted(UUID.randomUUID(), versionOf(order), order.line(0), quantity);
    }

    /** Re-stubbing uses {@code doAnswer}, because {@code when(...)} would call the previous stub with nulls. */
    private void acceptEveryRefund() {
        answerWith(RefundStatus.SUCCEEDED);
    }

    private void pendingEveryRefund() {
        answerWith(RefundStatus.PENDING);
    }

    private void answerWith(RefundStatus status) {
        doAnswer(call -> {
            CreateRefundCommand command = call.getArgument(0);
            return new ProviderRefund("ref_" + command.refundId().toString().replace("-", ""), status,
                    command.amountCentavos(), null);
        }).when(gateway).createRefund(any());
    }

    private void rejectEveryRefund(String failureCode) {
        doThrow(new PaymentGatewayException(Kind.REJECTED, failureCode, "PayMongo refused the refund"))
                .when(gateway).createRefund(any());
    }

    private void timeOutEveryRefund() {
        doThrow(new PaymentGatewayException(Kind.RETRYABLE, "TIMEOUT", "PayMongo did not answer in time"))
                .when(gateway).createRefund(any());
    }

    private long versionOf(SeededOrder order) {
        return jdbc.queryForObject("select version from orders where id = ?", Long.class, order.orderId());
    }

    private long refundableCentavos(SeededOrder order) {
        Map<String, Object> row = jdbc.queryForMap(
                "select amount_centavos, refunded_centavos, refund_pending_centavos from payments where id = ?",
                order.paymentId());
        return ((Number) row.get("amount_centavos")).longValue()
                - ((Number) row.get("refunded_centavos")).longValue()
                - ((Number) row.get("refund_pending_centavos")).longValue();
    }

    private long refundedCentavos(SeededOrder order) {
        return jdbc.queryForObject("select refunded_centavos from payments where id = ?", Long.class,
                order.paymentId());
    }

    private long pendingCentavos(SeededOrder order) {
        return jdbc.queryForObject("select refund_pending_centavos from payments where id = ?", Long.class,
                order.paymentId());
    }

    private int refundCount(SeededOrder order) {
        return jdbc.queryForObject("select count(*) from order_refunds where order_id = ?", Integer.class,
                order.orderId());
    }

    private List<String> statusesOf(SeededOrder order) {
        return jdbc.queryForList("select status from order_refunds where order_id = ? order by created_at",
                String.class, order.orderId());
    }

    private String failureCodeOf(SeededOrder order) {
        return jdbc.queryForObject("select failure_code from order_refunds where order_id = ?", String.class,
                order.orderId());
    }

    private List<String> actionsOf(SeededOrder order) {
        return jdbc.queryForList("select action from order_staff_actions where order_id = ? order by created_at",
                String.class, order.orderId());
    }

    private int cancelledQuantity(SeededOrder order, int position) {
        return jdbc.queryForObject("""
                select coalesce(sum(l.quantity), 0) from order_refund_lines l
                 where l.order_id = ? and l.order_item_id = ?
                """, Integer.class, order.orderId(), order.line(position));
    }

    private int refundableQuantity(SeededOrder order, int position) {
        return jdbc.queryForObject("""
                select i.quantity - coalesce((select sum(l.quantity) from order_refund_lines l
                                               join order_refunds r on r.id = l.refund_id
                                              where l.order_item_id = i.id and r.status <> 'FAILED'), 0)
                  from order_items i where i.id = ?
                """, Integer.class, order.line(position));
    }
}
