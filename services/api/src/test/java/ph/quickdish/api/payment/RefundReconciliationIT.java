package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ph.quickdish.api.common.security.JwtService;
import ph.quickdish.api.payment.PaymentGatewayException.Kind;
import ph.quickdish.api.payment.RefundItFixtures.Line;
import ph.quickdish.api.payment.RefundItFixtures.SeededOrder;
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * The safety net, driven a pass at a time: a refund whose answer this product never heard is settled from the
 * provider's own listing, matched by the refund id this product sent as metadata rather than by an amount two
 * refunds could share; a refund the provider does not hold is resent with backoff and finally kept as failed; a
 * long-waiting refund the provider has finished is settled; two passes cannot take the same row; and the pass
 * leaves no terminal row holding a lease.
 *
 * <p>The listing is the net's only tool because a read moves no money and can therefore be repeated, which
 * resending could not.
 */
@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
class RefundReconciliationIT {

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
    private RefundReconciliationJob job;
    @Autowired
    private MeterRegistry meters;

    private UUID casa;
    private UUID casaTable;
    private UUID actor;
    private int sequence;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        reset(gateway);
        when(gateway.provider()).thenReturn("FAKE");
        doReturn(RefundListing.empty()).when(gateway).listRefunds(any());
        casa = RefundItFixtures.restaurant(jdbc, "casa-verde-" + UUID.randomUUID());
        casaTable = RefundItFixtures.table(jdbc, casa, "Table 7");
        StaffTestTokens.issueFor(jwtService, jdbc, casa, List.of("ADMIN"));
        actor = jdbc.queryForObject("select id from staff_users where restaurant_id = ? limit 1", UUID.class, casa);
        sequence = 0;
    }

    // --------------------------------------------------------------------- settling from the provider's list

    @Test
    void aStuckRefundIsSettledFromTheListingMatchedByItsOwnMetadata() {
        Stuck stuck = requested(20_000);
        listingHolds(new RefundListing.Entry(
                new ProviderRefund("ref_Settled000000001", RefundStatus.SUCCEEDED, 20_000, null),
                stuck.refundId()));

        RefundReconciliationJob.Summary summary = job.reconcile(Instant.now());

        assertThat(summary.settled()).isEqualTo(1);
        assertThat(statusOf(stuck.refundId())).isEqualTo("SUCCEEDED");
        assertThat(jdbc.queryForObject("select provider_refund_id from order_refunds where id = ?", String.class,
                stuck.refundId())).isEqualTo("ref_Settled000000001");
        assertThat(refundedCentavos(stuck)).isEqualTo(20_000);
        assertThat(pendingCentavos(stuck)).isZero();
        assertThat(leaseOf(stuck.refundId())).isNull();
    }

    @Test
    void twoRefundsOfTheSameAmountAreToldApartByMetadataAndNotByTheirAmount() {
        Stuck ours = requested(20_000);
        listingHolds(
                // Someone else's refund of exactly the same amount, which an amount match would have taken.
                new RefundListing.Entry(
                        new ProviderRefund("ref_SomeoneElse00001", RefundStatus.SUCCEEDED, 20_000, null), null),
                new RefundListing.Entry(
                        new ProviderRefund("ref_Ours00000000001", RefundStatus.SUCCEEDED, 20_000, null),
                        ours.refundId()));

        assertThat(job.reconcile(Instant.now()).settled()).isEqualTo(1);

        assertThat(jdbc.queryForObject("select provider_refund_id from order_refunds where id = ?", String.class,
                ours.refundId())).isEqualTo("ref_Ours00000000001");
    }

    @Test
    void anAmountOnlyMatchIsTakenWhenItIsUnambiguousAndRefusedWhenItIsNot() {
        Stuck unambiguous = requested(20_000);
        listingHolds(new RefundListing.Entry(
                new ProviderRefund("ref_Unambiguous00001", RefundStatus.SUCCEEDED, 20_000, null), null));
        assertThat(job.reconcile(Instant.now()).settled()).isEqualTo(1);
        assertThat(statusOf(unambiguous.refundId())).isEqualTo("SUCCEEDED");

        // Two entries of the same amount and neither carrying our id: nothing can be concluded, so nothing is.
        Stuck ambiguous = requested(5_000);
        listingHolds(
                new RefundListing.Entry(
                        new ProviderRefund("ref_Ambiguous0000001", RefundStatus.SUCCEEDED, 5_000, null), null),
                new RefundListing.Entry(
                        new ProviderRefund("ref_Ambiguous0000002", RefundStatus.SUCCEEDED, 5_000, null), null));

        job.reconcile(Instant.now());

        assertThat(statusOf(ambiguous.refundId())).isNotEqualTo("SUCCEEDED");
    }

    @Test
    void aPagedListingIsFollowedToTheEnd() {
        Stuck stuck = requested(20_000);
        // The match is on the second page, which a pass that stopped at the first would never reach.
        List<RefundListing.Entry> first = List.of(
                new RefundListing.Entry(new ProviderRefund("ref_Page1Entry000001", RefundStatus.SUCCEEDED, 100,
                        null), null));
        List<RefundListing.Entry> second = List.of(
                new RefundListing.Entry(new ProviderRefund("ref_Page2Entry000001", RefundStatus.SUCCEEDED, 20_000,
                        null), stuck.refundId()));
        doAnswer(call -> {
            ListRefundsCommand command = call.getArgument(0);
            return command.after() == null
                    ? new RefundListing(first, true)
                    : new RefundListing(second, false);
        }).when(gateway).listRefunds(any());

        assertThat(job.reconcile(Instant.now()).settled()).isEqualTo(1);

        assertThat(statusOf(stuck.refundId())).isEqualTo("SUCCEEDED");
    }

    @Test
    void aListingThatShowsTheRefundAsFailedSettlesItAsFailedAndReleasesTheAmount() {
        Stuck stuck = requested(20_000);
        listingHolds(new RefundListing.Entry(
                new ProviderRefund("ref_ProviderFailed01", RefundStatus.FAILED, 20_000, null), stuck.refundId()));

        assertThat(job.reconcile(Instant.now()).settled()).isEqualTo(1);

        assertThat(statusOf(stuck.refundId())).isEqualTo("FAILED");
        assertThat(refundedCentavos(stuck)).isZero();
        assertThat(pendingCentavos(stuck)).isZero();
        assertThat(leaseOf(stuck.refundId())).isNull();
    }

    // ------------------------------------------------------------------------------- resending and giving up

    @Test
    void aRefundTheProviderDoesNotHoldIsResentWithBackoff() {
        Stuck stuck = requested(20_000);
        doAnswer(call -> {
            CreateRefundCommand command = call.getArgument(0);
            return new ProviderRefund("ref_Resent0000000001", RefundStatus.SUCCEEDED, command.amountCentavos(),
                    null);
        }).when(gateway).createRefund(any());

        RefundReconciliationJob.Summary summary = job.reconcile(Instant.now());

        assertThat(summary.settled() + summary.resent()).isEqualTo(1);
        assertThat(attemptsOf(stuck.refundId())).isEqualTo(1);
        assertThat(statusOf(stuck.refundId())).isIn("SUCCEEDED", "REQUESTED");
    }

    @Test
    void aRefundThatHasUsedEveryAttemptIsKeptAsFailedWithItsOwnCode() {
        Stuck stuck = requested(20_000);
        jdbc.update("update order_refunds set attempt_count = 8 where id = ?", stuck.refundId());

        RefundReconciliationJob.Summary summary = job.reconcile(Instant.now());

        assertThat(summary.failed()).isEqualTo(1);
        assertThat(statusOf(stuck.refundId())).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("select failure_code from order_refunds where id = ?", String.class,
                stuck.refundId())).isEqualTo("RETRIES_EXHAUSTED");
        assertThat(refundedCentavos(stuck)).isZero();
        assertThat(pendingCentavos(stuck)).isZero();
    }

    @Test
    void anUnreachableProviderChangesNothingAndLeavesTheRefundForTheNextPass() {
        Stuck stuck = requested(20_000);
        doThrow(new PaymentGatewayException(Kind.RETRYABLE, "TIMEOUT", "PayMongo did not answer in time"))
                .when(gateway).listRefunds(any());

        RefundReconciliationJob.Summary summary = job.reconcile(Instant.now());

        assertThat(summary.unchanged()).isEqualTo(1);
        assertThat(statusOf(stuck.refundId())).isEqualTo("REQUESTED");
        assertThat(pendingCentavos(stuck)).isEqualTo(20_000);
        assertThat(attemptsOf(stuck.refundId())).isZero();
    }

    // ------------------------------------------------------------------------------------ the PENDING lease

    @Test
    void aStalePendingRefundIsLeasedAndSettledAndNoTerminalRowKeepsALease() {
        // Accepted by the provider three days ago and never finished, which is what pending-stale-after is for:
        // the window is measured from when the refund was requested, not from when it was last looked at.
        Stuck stuck = requested(20_000, PAID_AT.minus(Duration.ofDays(3)));
        jdbc.update("update order_refunds set status = 'PENDING', provider_refund_id = 'ref_LongPending00001' "
                + "where id = ?", stuck.refundId());
        listingHolds(new RefundListing.Entry(
                new ProviderRefund("ref_LongPending00001", RefundStatus.SUCCEEDED, 20_000, null),
                stuck.refundId()));

        assertThat(job.reconcile(Instant.now()).settled()).isEqualTo(1);

        assertThat(statusOf(stuck.refundId())).isEqualTo("SUCCEEDED");
        assertThat(refundedCentavos(stuck)).isEqualTo(20_000);
        assertThat(jdbc.queryForObject("select count(*) from order_refunds where status in ('SUCCEEDED', 'FAILED')"
                + " and lease_expires_at is not null", Integer.class)).isZero();
    }

    @Test
    void aSettledRefundIsNeverPickedUpAgain() {
        Stuck stuck = requested(20_000);
        listingHolds(new RefundListing.Entry(
                new ProviderRefund("ref_Settled000000002", RefundStatus.SUCCEEDED, 20_000, null),
                stuck.refundId()));
        assertThat(job.reconcile(Instant.now()).settled()).isEqualTo(1);

        RefundReconciliationJob.Summary second = job.reconcile(Instant.now());

        assertThat(second.settled() + second.resent() + second.failed() + second.unchanged()).isZero();
    }

    @Test
    void twoPassesCannotTakeTheSameRow() {
        Stuck stuck = requested(20_000);
        doThrow(new PaymentGatewayException(Kind.RETRYABLE, "TIMEOUT", "PayMongo did not answer in time"))
                .when(gateway).listRefunds(any());
        // The first pass leases it and releases it only for a future attempt, so the second pass sees nothing due.
        assertThat(job.reconcile(Instant.now()).unchanged()).isEqualTo(1);

        RefundReconciliationJob.Summary second = job.reconcile(Instant.now());

        assertThat(second.unchanged()).isZero();
        assertThat(statusOf(stuck.refundId())).isEqualTo("REQUESTED");
    }

    @Test
    void aRefundWhosePaymentTheProviderNeverNamedIsLeftAsAnOperatorsCase() {
        Stuck stuck = requested(20_000);
        jdbc.update("update payments set provider_payment_id = null where id = ?", stuck.paymentId());

        RefundReconciliationJob.Summary summary = job.reconcile(Instant.now());

        assertThat(summary.unchanged()).isEqualTo(1);
        assertThat(statusOf(stuck.refundId())).isEqualTo("REQUESTED");
        org.mockito.Mockito.verify(gateway, org.mockito.Mockito.never()).listRefunds(any());
    }

    @Test
    void theBacklogGaugesAreReadOnEveryPass() {
        requested(20_000);
        // A cancelled order whose payment still holds a refundable amount is what the owed gauge counts.
        SeededOrder owed = RefundItFixtures.paidOrder(jdbc, casa, casaTable, ++sequence, PAID_AT,
                List.of(new Line("Sinigang", 1, 30_000)));
        jdbc.update("update orders set status = 'CANCELLED' where id = ?", owed.orderId());
        // The provider cannot be read, so the pass decides nothing and the gauges are all this pass does.
        doThrow(new PaymentGatewayException(Kind.RETRYABLE, "TIMEOUT", "PayMongo did not answer in time"))
                .when(gateway).listRefunds(any());

        job.reconcile(Instant.now());

        assertThat(gauge("quickdish.refund.pending")).isEqualTo(1);
        assertThat(gauge("quickdish.refund.stuck")).isZero();
        assertThat(gauge("quickdish.refund.failed.count")).isZero();
        assertThat(gauge("quickdish.refund.owed")).isEqualTo(1);
    }

    // --------------------------------------------------------------------------------------------- helpers

    /** One refund committed here whose answer was never heard, with the payment counters that go with it. */
    private record Stuck(UUID refundId, UUID paymentId) {
    }

    private Stuck requested(long amountCentavos) {
        return requested(amountCentavos, PAID_AT);
    }

    /** What a refund records cannot change, so a refund that has waited is committed as having waited. */
    private Stuck requested(long amountCentavos, Instant requestedAt) {
        SeededOrder order = RefundItFixtures.paidOrder(jdbc, casa, casaTable, ++sequence, requestedAt,
                List.of(new Line("Adobo", 2, amountCentavos)));
        UUID refundId = UUID.randomUUID();
        // The row and the pending counter it explains, in one statement: the reconciliation check is deferred.
        jdbc.update("""
                with written as (
                    insert into order_refunds (id, restaurant_id, order_id, payment_id, resulting_snapshot_id,
                        kind, status, amount_centavos, gross_centavos, merchant_discount_centavos,
                        vat_exempt_centavos, statutory_discount_centavos, currency, reason_code, actor_id,
                        client_request_id, provider, environment, provider_reason, requested_at,
                        lease_expires_at, next_attempt_at)
                    values (?, ?, ?, ?, ?, 'FULL', 'REQUESTED', ?, ?, 0, 0, 0, 'PHP', 'WRONG_ORDER', ?,
                        gen_random_uuid(), 'FAKE', 'TEST', 'others', ?, null, ?)
                 returning payment_id, amount_centavos
                )
                update payments p
                   set refund_pending_centavos = p.refund_pending_centavos + w.amount_centavos, updated_at = now()
                  from written w
                 where p.id = w.payment_id
                """, refundId, casa, order.orderId(), order.paymentId(), order.snapshotId(), amountCentavos,
                amountCentavos, actor, Timestamp.from(requestedAt), Timestamp.from(requestedAt));
        return new Stuck(refundId, order.paymentId());
    }

    private void listingHolds(RefundListing.Entry... entries) {
        doReturn(new RefundListing(List.of(entries), false)).when(gateway).listRefunds(any());
    }

    private long gauge(String name) {
        return (long) meters.get(name).gauge().value();
    }

    private String statusOf(UUID refundId) {
        return jdbc.queryForObject("select status from order_refunds where id = ?", String.class, refundId);
    }

    private int attemptsOf(UUID refundId) {
        return jdbc.queryForObject("select attempt_count from order_refunds where id = ?", Integer.class, refundId);
    }

    private Instant leaseOf(UUID refundId) {
        Timestamp lease = jdbc.queryForObject("select lease_expires_at from order_refunds where id = ?",
                Timestamp.class, refundId);
        return lease == null ? null : lease.toInstant();
    }

    private long refundedCentavos(Stuck stuck) {
        return jdbc.queryForObject("select refunded_centavos from payments where id = ?", Long.class,
                stuck.paymentId());
    }

    private long pendingCentavos(Stuck stuck) {
        return jdbc.queryForObject("select refund_pending_centavos from payments where id = ?", Long.class,
                stuck.paymentId());
    }
}
