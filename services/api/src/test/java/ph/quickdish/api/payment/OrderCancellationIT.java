package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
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
 * {@code cancelStaffOrder} end to end: the unpaid cancel and its two provider refusals, the paid cancel's two legs,
 * the zero-pay order a campaign covered completely, the replay in all four shapes, and the pair rule 3 and §5.4
 * exist to keep apart — a second cancel of a cancelled order refused while a refund of its owed money still
 * succeeds.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class OrderCancellationIT {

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
        acceptEveryRefund();
        doReturn(HostedCheckoutExpiry.EXPIRED).when(gateway).expireHostedCheckout(any());
        http = new StaffHttp(port);
        casa = RefundItFixtures.restaurant(jdbc, "casa-verde-" + UUID.randomUUID());
        casaTable = RefundItFixtures.table(jdbc, casa, "Table 7");
        admin = StaffTestTokens.issueFor(jwtService, jdbc, casa, List.of("ADMIN"));
        sequence = 0;
    }

    // ------------------------------------------------------------------------------------ the unpaid cancel

    @Test
    void anUnpaidOrderIsCancelledOnceTheProviderConfirmsItsSessionIsClosed() {
        SeededOrder order = unpaidOrder();

        Response response = cancel(order, "CUSTOMER_CANCELLED", null);

        assertThat(response.status()).isEqualTo(200);
        assertThat((String) response.json("$.status")).isEqualTo("CANCELLED");
        assertThat((String) response.json("$.cancelledAt")).isNotNull();
        assertThat(actionsOf(order)).containsExactly("CANCEL_UNPAID");
        assertThat(refundCount(order)).isZero();
        assertThat(timelineOf(order)).endsWith("CANCELLED");
        verify(gateway, never()).createRefund(any());
    }

    @Test
    void anUnpaidCancelIsRefusedWhenTheProviderSaysTheSessionWasJustPaid() {
        SeededOrder order = unpaidOrder();
        doReturn(HostedCheckoutExpiry.PAID).when(gateway).expireHostedCheckout(any());

        Response response = cancel(order, "CUSTOMER_CANCELLED", null);

        assertThat(response.status()).isEqualTo(409);
        assertThat((String) response.json("$.type")).endsWith("order-already-paid");
        assertThat(statusOf(order)).isEqualTo("AWAITING_PAYMENT");
        assertThat(actionsOf(order)).isEmpty();
    }

    @Test
    void anUnpaidCancelIsRefusedWhileTheProviderStillReportsTheSessionAsLive() {
        SeededOrder order = unpaidOrder();
        doReturn(HostedCheckoutExpiry.ONGOING).when(gateway).expireHostedCheckout(any());

        Response response = cancel(order, "CUSTOMER_CANCELLED", null);

        assertThat(response.status()).isEqualTo(409);
        assertThat((String) response.json("$.type")).endsWith("order-payment-live");
        assertThat(statusOf(order)).isEqualTo("AWAITING_PAYMENT");
        assertThat(actionsOf(order)).isEmpty();
    }

    @Test
    void anUnpaidCancelIsRefusedWhenTheProviderCannotBeReachedAtAll() {
        SeededOrder order = unpaidOrder();
        doThrow(new PaymentGatewayException(Kind.RETRYABLE, "TIMEOUT", "PayMongo did not answer in time"))
                .when(gateway).expireHostedCheckout(any());

        Response response = cancel(order, "CUSTOMER_CANCELLED", null);

        assertThat(response.status()).isIn(409, 503);
        assertThat(statusOf(order)).isEqualTo("AWAITING_PAYMENT");
        assertThat(actionsOf(order)).isEmpty();
    }

    // -------------------------------------------------------------------------------------- the paid cancel

    @Test
    void aPaidOrderIsCancelledAndItsWholeRemainingAmountGoesBack() {
        SeededOrder order = paidOrder(List.of(new Line("Adobo", 2, 40_000), new Line("Soft drink", 1, 5_000)));

        Response response = cancel(order, "KITCHEN_ERROR", null);

        assertThat(response.status()).isEqualTo(200);
        assertThat((String) response.json("$.status")).isEqualTo("CANCELLED");
        assertThat(((Number) response.json("$.refundableCentavos")).longValue()).isZero();
        assertThat(((Number) response.json("$.refundedCentavos")).longValue()).isEqualTo(45_000);
        assertThat(actionsOf(order)).containsExactly("CANCEL_PAID");
        assertThat(refundModesOf(order)).containsExactly("FULL");
        assertThat(actionRefundIds(order)).doesNotContainNull();
    }

    @Test
    void aPaidCancelWhoseRefundIsOnlyAcceptedAnswersThatNoDecisionIsKnownYet() {
        SeededOrder order = paidOrder(List.of(new Line("Adobo", 1, 20_000)));
        doThrow(new PaymentGatewayException(Kind.RETRYABLE, "TIMEOUT", "PayMongo did not answer in time"))
                .when(gateway).createRefund(any());

        Response response = cancel(order, "KITCHEN_ERROR", null);

        assertThat(response.status()).isEqualTo(202);
        assertThat((String) response.json("$.status")).isEqualTo("CANCELLED");
        assertThat(refundStatusesOf(order)).containsExactly("REQUESTED");
    }

    @Test
    void aProviderRejectionStillLeavesTheOrderCancelledAndTheFailedRefundLoud() {
        SeededOrder order = paidOrder(List.of(new Line("Adobo", 1, 20_000)));
        doThrow(new PaymentGatewayException(Kind.REJECTED, "BALANCE_INSUFFICIENT", "PayMongo refused the refund"))
                .when(gateway).createRefund(any());

        Response response = cancel(order, "KITCHEN_ERROR", null);

        assertThat(response.status()).isEqualTo(200);
        assertThat((String) response.json("$.status")).isEqualTo("CANCELLED");
        assertThat(refundStatusesOf(order)).containsExactly("FAILED");
        assertThat(((Number) response.json("$.refundableCentavos")).longValue()).isEqualTo(20_000);
    }

    @Test
    void aCancelWithARefundAlreadyInFlightDropsItsMoneyLegAndSaysWhatIsOwed() {
        SeededOrder order = paidOrder(List.of(new Line("Adobo", 2, 40_000)));
        pendingEveryRefund();
        assertThat(refund(order, amountBody(order, 10_000)).status()).isEqualTo(201);

        Response response = cancel(order, "KITCHEN_ERROR", null);

        assertThat(response.status()).isEqualTo(202);
        assertThat((String) response.json("$.status")).isEqualTo("CANCELLED");
        assertThat(((Number) response.json("$.refundableCentavos")).longValue()).isEqualTo(30_000);
        // The money leg was dropped: one action row, no second refund, and no second provider call.
        assertThat(actionsOf(order)).containsExactly("REFUND_AMOUNT", "CANCEL_PAID");
        assertThat(refundCount(order)).isEqualTo(1);
        assertThat(actionRefundIds(order)).containsNull();
        verify(gateway).createRefund(any());
    }

    @Test
    void aSixtyCentavoResidueStaysOwedAndIsReportedRatherThanRefusedOrSent() {
        SeededOrder order = paidOrder(List.of(new Line("Coffee", 1, 20_060)));
        assertThat(refund(order, amountBody(order, 20_000)).status()).isEqualTo(201);

        Response response = cancel(order, "KITCHEN_ERROR", null);

        assertThat(response.status()).isEqualTo(202);
        assertThat((String) response.json("$.status")).isEqualTo("CANCELLED");
        assertThat(((Number) response.json("$.refundableCentavos")).longValue()).isEqualTo(60);
        assertThat(refundCount(order)).isEqualTo(1);
        verify(gateway).createRefund(any());
    }

    @Test
    void aStaleExpectedVersionRefusesTheWholeCancelAndWritesNothing() {
        SeededOrder order = paidOrder(List.of(new Line("Adobo", 1, 20_000)));

        Response response = http.post(ORDERS + "/" + order.orderId() + "/cancel", admin, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"KITCHEN_ERROR"}
                """.formatted(UUID.randomUUID(), order.version() + 5));

        assertThat(response.status()).isEqualTo(409);
        assertThat((String) response.json("$.type")).endsWith("order-changed");
        assertThat(statusOf(order)).isEqualTo("NEW");
        assertThat(actionsOf(order)).isEmpty();
        assertThat(refundCount(order)).isZero();
        verify(gateway, never()).createRefund(any());
    }

    @Test
    void aCompletedOrderCannotBeCancelledWhileItsMoneyCanStillGoBack() {
        SeededOrder order = RefundItFixtures.order(jdbc, casa, casaTable, ++sequence, PAID_AT,
                List.of(new Line("Adobo", 1, 20_000)), "COMPLETED", "PAID", "gcash", true);

        Response response = cancel(order, "KITCHEN_ERROR", null);

        assertThat(response.status()).isEqualTo(409);
        assertThat((String) response.json("$.type")).endsWith("order-not-cancellable");
        assertThat(statusOf(order)).isEqualTo("COMPLETED");
        assertThat(refund(order, fullBody(order)).status()).isEqualTo(201);
    }

    // ------------------------------------------------------------------------------------ the zero-pay order

    @Test
    void anOrderACampaignCoveredCompletelyTakesThePaidFlowWithAnEmptyMoneyLeg() {
        // No payment row at all, which is what ZeroPayOrderRelease leaves behind.
        SeededOrder order = RefundItFixtures.order(jdbc, casa, casaTable, ++sequence, PAID_AT,
                List.of(new Line("Adobo", 1, 20_000)), "NEW", null, null, false);

        Response response = cancel(order, "KITCHEN_ERROR", null);

        assertThat(response.status()).isEqualTo(200);
        assertThat((String) response.json("$.status")).isEqualTo("CANCELLED");
        assertThat(actionsOf(order)).containsExactly("CANCEL_PAID");
        assertThat(actionRefundIds(order)).containsOnlyNulls();
        assertThat(refundCount(order)).isZero();
        assertThat(remainderSnapshotCount(order)).isZero();
        assertThat(((Number) response.json("$.refundableCentavos")).longValue()).isZero();
        verify(gateway, never()).createRefund(any());
    }

    // ----------------------------------------------------------------------------------------- the replays

    @Test
    void aReplayedUnpaidCancelReturnsTheCancelledOrderWithOneActionRowAndNoSecondProviderCall() {
        SeededOrder order = unpaidOrder();
        UUID key = UUID.randomUUID();

        Response first = cancelWithKey(order, key, order.version());
        Response replay = cancelWithKey(order, key, order.version());

        assertThat(first.status()).isEqualTo(200);
        assertThat(replay.status()).isEqualTo(200);
        assertThat((String) replay.json("$.status")).isEqualTo("CANCELLED");
        assertThat(actionsOf(order)).containsExactly("CANCEL_UNPAID");
        verify(gateway).expireHostedCheckout(any());
    }

    @Test
    void aReplayedZeroPayCancelReturnsTheCancelledOrderRatherThanRefusingIt() {
        SeededOrder order = RefundItFixtures.order(jdbc, casa, casaTable, ++sequence, PAID_AT,
                List.of(new Line("Adobo", 1, 20_000)), "NEW", null, null, false);
        UUID key = UUID.randomUUID();

        assertThat(cancelWithKey(order, key, order.version()).status()).isEqualTo(200);
        Response replay = cancelWithKey(order, key, order.version());

        assertThat(replay.status()).isEqualTo(200);
        assertThat((String) replay.json("$.status")).isEqualTo("CANCELLED");
        assertThat(actionsOf(order)).containsExactly("CANCEL_PAID");
    }

    @Test
    void aReplayedPaidCancelWhoseMoneyLegWasDroppedAnswersTheOwedAmountAndWritesNothingNew() {
        SeededOrder order = paidOrder(List.of(new Line("Adobo", 2, 40_000)));
        pendingEveryRefund();
        refund(order, amountBody(order, 10_000));
        UUID key = UUID.randomUUID();

        assertThat(cancelWithKey(order, key, versionOf(order)).status()).isEqualTo(202);
        Response replay = cancelWithKey(order, key, versionOf(order));

        assertThat(replay.status()).isEqualTo(202);
        assertThat(((Number) replay.json("$.refundableCentavos")).longValue()).isEqualTo(30_000);
        assertThat(actionsOf(order)).containsExactly("REFUND_AMOUNT", "CANCEL_PAID");
        assertThat(refundCount(order)).isEqualTo(1);
    }

    @Test
    void aReplayedPaidCancelThatDidRefundReturnsTheSameOrderWithTheSameRefund() {
        SeededOrder order = paidOrder(List.of(new Line("Adobo", 1, 20_000)));
        UUID key = UUID.randomUUID();

        Response first = cancelWithKey(order, key, order.version());
        Response replay = cancelWithKey(order, key, order.version());

        assertThat(first.status()).isEqualTo(200);
        assertThat(replay.status()).isEqualTo(200);
        assertThat(refundCount(order)).isEqualTo(1);
        assertThat((String) replay.json("$.refunds[0].id")).isEqualTo(first.json("$.refunds[0].id"));
        verify(gateway).createRefund(any());
    }

    @Test
    void theSameKeyAgainstADifferentOrderIsAReusedKey() {
        SeededOrder first = paidOrder(List.of(new Line("Adobo", 1, 20_000)));
        SeededOrder other = paidOrder(List.of(new Line("Adobo", 1, 20_000)));
        UUID key = UUID.randomUUID();
        cancelWithKey(first, key, first.version());

        Response reused = cancelWithKey(other, key, other.version());

        assertThat(reused.status()).isEqualTo(409);
        assertThat((String) reused.json("$.type")).endsWith("request-key-reused");
        assertThat(statusOf(other)).isEqualTo("NEW");
        assertThat(actionsOf(other)).isEmpty();
    }

    // ------------------------------------------------------------------- cancelling an already-cancelled order

    @Test
    void aSecondCancelIsRefusedWhileARefundOfTheOwedMoneyStillSucceeds() {
        SeededOrder settled = paidOrder(List.of(new Line("Adobo", 1, 20_000)));
        assertThat(cancel(settled, "KITCHEN_ERROR", null).status()).isEqualTo(200);

        Response secondOfSettled = http.post(ORDERS + "/" + settled.orderId() + "/cancel", admin, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"KITCHEN_ERROR"}
                """.formatted(UUID.randomUUID(), versionOf(settled)));
        assertThat(secondOfSettled.status()).isEqualTo(409);
        assertThat((String) secondOfSettled.json("$.type")).endsWith("order-not-cancellable");
        assertThat(actionsOf(settled)).containsExactly("CANCEL_PAID");

        SeededOrder owed = paidOrder(List.of(new Line("Adobo", 2, 40_000)));
        pendingEveryRefund();
        refund(owed, amountBody(owed, 10_000));
        assertThat(cancel(owed, "KITCHEN_ERROR", null).status()).isEqualTo(202);

        Response secondOfOwed = http.post(ORDERS + "/" + owed.orderId() + "/cancel", admin, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"KITCHEN_ERROR"}
                """.formatted(UUID.randomUUID(), versionOf(owed)));
        assertThat(secondOfOwed.status()).isEqualTo(409);
        assertThat((String) secondOfOwed.json("$.type")).endsWith("order-not-cancellable");

        // The money leg is finished with a refund rather than with a second cancel. The refund row and the
        // payment's counters move in one statement, because the reconciliation trigger is deferred to commit.
        jdbc.update("""
                with settled as (
                    update order_refunds
                       set status = 'SUCCEEDED', settled_at = now(), lease_expires_at = null,
                           next_attempt_at = null, updated_at = now()
                     where order_id = ? and status = 'PENDING'
                 returning payment_id, amount_centavos
                )
                update payments p
                   set refunded_centavos = p.refunded_centavos + s.amount_centavos,
                       refund_pending_centavos = p.refund_pending_centavos - s.amount_centavos,
                       updated_at = now()
                  from settled s
                 where p.id = s.payment_id
                """, owed.orderId());
        acceptEveryRefund();

        Response finishing = refund(owed, fullBody(owed));

        assertThat(finishing.status()).isEqualTo(201);
        assertThat(((Number) finishing.json("$.amountCentavos")).longValue()).isEqualTo(30_000);
    }

    // ------------------------------------------------------------------------------------------- the caps

    @Test
    void anOrderAtThePerOrderCapIsStillCancellableWhileAnEleventhRefundIsRefused() {
        SeededOrder order = paidOrder(List.of(new Line("Adobo", 1, 2_000_000)));
        for (int taken = 0; taken < 10; taken++) {
            assertThat(refund(order, amountBody(order, 100)).status()).isEqualTo(201);
        }
        assertThat(actionsOf(order)).hasSize(10);

        Response eleventh = refund(order, amountBody(order, 100));
        assertThat(eleventh.status()).isEqualTo(429);
        assertThat((String) eleventh.json("$.type")).endsWith("refund-rate-limited");

        Response cancel = cancel(order, "KITCHEN_ERROR", null);

        assertThat(cancel.status()).isIn(200, 202);
        assertThat((String) cancel.json("$.status")).isEqualTo("CANCELLED");
        assertThat(actionsOf(order)).hasSize(11);
    }

    // --------------------------------------------------------------------------------------------- helpers

    private SeededOrder paidOrder(List<Line> lines) {
        return RefundItFixtures.paidOrder(jdbc, casa, casaTable, ++sequence, PAID_AT, lines);
    }

    private SeededOrder unpaidOrder() {
        return RefundItFixtures.order(jdbc, casa, casaTable, ++sequence, PAID_AT,
                List.of(new Line("Adobo", 1, 20_000)), "AWAITING_PAYMENT", "PENDING", null, false);
    }

    private Response cancel(SeededOrder order, String reasonCode, String note) {
        return http.post(ORDERS + "/" + order.orderId() + "/cancel", admin, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"%s"%s}
                """.formatted(UUID.randomUUID(), versionOf(order), reasonCode,
                note == null ? "" : ",\"note\":\"" + note + "\""));
    }

    private Response cancelWithKey(SeededOrder order, UUID key, long version) {
        return http.post(ORDERS + "/" + order.orderId() + "/cancel", admin, """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"KITCHEN_ERROR"}
                """.formatted(key, version));
    }

    private Response refund(SeededOrder order, String body) {
        return http.post(ORDERS + "/" + order.orderId() + "/refunds", admin, body);
    }

    private String fullBody(SeededOrder order) {
        return """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"WRONG_ORDER","mode":"FULL"}
                """.formatted(UUID.randomUUID(), versionOf(order));
    }

    private String amountBody(SeededOrder order, long amountCentavos) {
        return """
                {"clientRequestId":"%s","expectedVersion":%d,"reasonCode":"PRICE_DISPUTE","mode":"AMOUNT",
                 "amountCentavos":%d}
                """.formatted(UUID.randomUUID(), versionOf(order), amountCentavos);
    }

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

    private long versionOf(SeededOrder order) {
        return jdbc.queryForObject("select version from orders where id = ?", Long.class, order.orderId());
    }

    private String statusOf(SeededOrder order) {
        return jdbc.queryForObject("select status from orders where id = ?", String.class, order.orderId());
    }

    private List<String> timelineOf(SeededOrder order) {
        return jdbc.queryForList("select status from order_status_events where order_id = ? order by sequence",
                String.class, order.orderId());
    }

    private List<String> actionsOf(SeededOrder order) {
        return jdbc.queryForList("select action from order_staff_actions where order_id = ? order by created_at",
                String.class, order.orderId());
    }

    private List<UUID> actionRefundIds(SeededOrder order) {
        return jdbc.queryForList("select refund_id from order_staff_actions where order_id = ? order by created_at",
                UUID.class, order.orderId());
    }

    private List<String> refundStatusesOf(SeededOrder order) {
        return jdbc.queryForList("select status from order_refunds where order_id = ? order by created_at",
                String.class, order.orderId());
    }

    private List<String> refundModesOf(SeededOrder order) {
        return jdbc.queryForList("select kind from order_refunds where order_id = ? order by created_at",
                String.class, order.orderId());
    }

    private int refundCount(SeededOrder order) {
        return jdbc.queryForObject("select count(*) from order_refunds where order_id = ?", Integer.class,
                order.orderId());
    }

    private int remainderSnapshotCount(SeededOrder order) {
        return jdbc.queryForObject(
                "select count(*) from calculation_snapshots where order_id = ? and kind = 'REFUND_REMAINDER'",
                Integer.class, order.orderId());
    }
}
