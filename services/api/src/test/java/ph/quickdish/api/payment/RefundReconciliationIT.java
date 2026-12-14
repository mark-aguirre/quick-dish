package ph.quickdish.api.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
import ph.quickdish.api.payment.RefundItFixtures.Line;
import ph.quickdish.api.payment.RefundItFixtures.SeededOrder;
import ph.quickdish.api.payment.RefundListing.Entry;
import ph.quickdish.api.payment.RefundReconciliationJob.Summary;
import ph.quickdish.api.testing.StaffTestTokens;

/**
 * The safety net that finishes refunds whose answer this product never heard: what one pass settles from the
 * provider's own listing, how a listed refund is matched to our row (our metadata, then the provider's id, then an
 * amount that is unambiguous), when a request is sent again and when it is finally given up, that a stale
 * {@code PENDING} refund may be leased and committed, that two passes cannot take one row, and that the gauges
 * move.
 *
 * <p>The pass is driven by hand with an explicit {@code now}; the timer is off in the test profile.
 */
@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
class RefundReconciliationIT {

    /** An hour ago, so a refund committed "now" is already due by the time the pass runs. */
    private static final Instant NOW = Instant.now();
    private static final Instant LONG_AGO = NOW.minus(Duration.ofDays(3));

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
    private RefundProperties properties;
    @Autowired
    private MeterRegistry registry;

    private UUID casa;
    private UUID actor;
    private SeededOrder order;

    @BeforeEach
    void seed() {
        jdbc.execute("truncate table restaurants cascade");
        reset(gateway);
        when(gateway.provider()).thenReturn("FAKE");
        casa = RefundItFixtures.restaurant(jdbc, "casa-verde-" + UUID.randomUUID());
        UUID casaTable = RefundItFixtures.table(jdbc, casa, "Table 7");
        StaffTestTokens.issueFor(jwtService, jdbc, casa, List.of("ADMIN"));
        actor = jdbc.queryForObject("select id from staff_users where restaurant_id = ? limit 1", UUID.class, casa);
        order = RefundItFixtures.paidOrder(jdbc, casa, casaTable, 1, NOW.minus(Duration.ofDays(4)),
                List.of(new Line("Chicken adobo", 2, 40_000), new Line("Soft drink", 1, 5_000)));
    }

    // ----------------------------------------------------------------------------------- what it settles

    @Test
    void aStuckRequestedRefundIsSettledFromTheListingMatchedByOurOwnMetadata() {
        UUID refundId = refund("REQUESTED", 20_000, null, 1, NOW.minus(Duration.ofMinutes(10)));
        listing(entry("ref_Listed00000000001", RefundStatus.SUCCEEDED, 20_000, refundId));

        Summary summary = job.reconcile(NOW);

        assertThat(summary.settled()).isEqualTo(1);
        assertThat(statusOf(refundId)).isEqualTo("SUCCEEDED");
        assertThat(providerRefundIdOf(refundId)).isEqualTo("ref_Listed00000000001");
        assertThat(refundedCentavos()).isEqualTo(20_000);
        assertThat(pendingCentavos()).isZero();
        // A listing is a read; nothing was ever sent again.
        verify(gateway, never()).createRefund(any());
        assertNoTerminalRowHoldsALease();
    }

    @Test
    void twoListedRefundsOfOneAmountAreToldApartByOurMetadataAndNotByTheirAmount() {
        UUID refundId = refund("REQUESTED", 20_000, null, 1, NOW.minus(Duration.ofMinutes(10)));
        // The first entry is of the same amount and is not ours: only the metadata tells them apart.
        listing(entry("ref_SomeoneElse000001", RefundStatus.SUCCEEDED, 20_000, null),
                entry("ref_OurOwnRefund00001", RefundStatus.SUCCEEDED, 20_000, refundId));

        assertThat(job.reconcile(NOW).settled()).isEqualTo(1);

        assertThat(providerRefundIdOf(refundId)).isEqualTo("ref_OurOwnRefund00001");
        assertThat(refundedCentavos()).isEqualTo(20_000);
    }

    @Test
    void aPendingRefundIsMatchedByTheProvidersOwnIdWhenTheMetadataIsGone() {
        UUID refundId = refund("PENDING", 20_000, "ref_KnownToUs0000001", 1, LONG_AGO);
        listing(entry("ref_KnownToUs0000001", RefundStatus.SUCCEEDED, 20_000, null));

        assertThat(job.reconcile(NOW).settled()).isEqualTo(1);

        assertThat(statusOf(refundId)).isEqualTo("SUCCEEDED");
        assertThat(settledAtOf(refundId)).isNotNull();
        assertThat(refundedCentavos()).isEqualTo(20_000);
        assertNoTerminalRowHoldsALease();
    }

    @Test
    void anUnaccountedListedRefundOfOurAmountIsTakenWhenItIsTheOnlyOne() {
        UUID refundId = refund("REQUESTED", 20_000, null, 1, NOW.minus(Duration.ofMinutes(10)));
        listing(entry("ref_ByAmountAlone0001", RefundStatus.SUCCEEDED, 20_000, null),
                entry("ref_AnotherAmount0001", RefundStatus.SUCCEEDED, 25_000, null));

        assertThat(job.reconcile(NOW).settled()).isEqualTo(1);

        assertThat(providerRefundIdOf(refundId)).isEqualTo("ref_ByAmountAlone0001");
        assertThat(refundedCentavos()).isEqualTo(20_000);
    }

    @Test
    void twoUnaccountedRefundsOfOneAmountAreNotGuessedAt() {
        UUID refundId = refund("PENDING", 20_000, null, 1, LONG_AGO);
        listing(entry("ref_Ambiguous00000001", RefundStatus.SUCCEEDED, 20_000, null),
                entry("ref_Ambiguous00000002", RefundStatus.SUCCEEDED, 20_000, null));

        Summary summary = job.reconcile(NOW);

        assertThat(summary.settled()).isZero();
        assertThat(summary.unchanged()).isEqualTo(1);
        assertThat(statusOf(refundId)).isEqualTo("PENDING");
        assertThat(providerRefundIdOf(refundId)).isNull();
        assertThat(refundedCentavos()).isZero();
        assertThat(pendingCentavos()).isEqualTo(20_000);
        // Only the provider can finish a refund it accepted: nothing was sent again either.
        verify(gateway, never()).createRefund(any());
    }

    @Test
    void aFailedListedRefundGivesItsHeldAmountBack() {
        UUID refundId = refund("REQUESTED", 20_000, null, 1, NOW.minus(Duration.ofMinutes(10)));
        listing(entry("ref_ProviderFailed001", RefundStatus.FAILED, 20_000, refundId));

        assertThat(job.reconcile(NOW).settled()).isEqualTo(1);

        assertThat(statusOf(refundId)).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("select failure_code from order_refunds where id = ?", String.class,
                refundId)).isEqualTo("PROVIDER_FAILED");
        assertThat(pendingCentavos()).isZero();
        assertThat(refundedCentavos()).isZero();
        assertNoTerminalRowHoldsALease();
    }

    // -------------------------------------------------------------------- resending, and giving up on it

    @Test
    void aListingThatShowsNothingIsSentAgainWithTheAttemptCountedAndBackedOff() {
        UUID refundId = refund("REQUESTED", 20_000, null, 1, NOW.minus(Duration.ofMinutes(10)));
        listing();
        doAnswer(call -> new ProviderRefund("ref_SentAgain00000001", RefundStatus.PENDING, 20_000, null))
                .when(gateway).createRefund(any());

        Summary summary = job.reconcile(NOW);

        assertThat(summary.resent()).isEqualTo(1);
        verify(gateway, times(1)).createRefund(any());
        assertThat(statusOf(refundId)).isEqualTo("PENDING");
        assertThat(attemptCountOf(refundId)).isEqualTo(2);
        assertThat(nextAttemptOf(refundId)).isAfter(Timestamp.from(NOW));
        assertThat(pendingCentavos()).isEqualTo(20_000);
    }

    @Test
    void aRefundWhoseAttemptsAreUsedUpIsKeptAsFailedWithRetriesExhausted() {
        UUID refundId = refund("REQUESTED", 20_000, null, properties.maxAttempts(),
                NOW.minus(Duration.ofMinutes(10)));
        listing();

        Summary summary = job.reconcile(NOW);

        assertThat(summary.failed()).isEqualTo(1);
        assertThat(statusOf(refundId)).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("select failure_code from order_refunds where id = ?", String.class,
                refundId)).isEqualTo("RETRIES_EXHAUSTED");
        assertThat(pendingCentavos()).isZero();
        assertThat(refundedCentavos()).isZero();
        // Given up on without being sent one more time.
        verify(gateway, never()).createRefund(any());
        assertNoTerminalRowHoldsALease();
    }

    @Test
    void aProviderThatCannotBeReadLeavesTheRefundExactlyAsItWas() {
        UUID refundId = refund("PENDING", 20_000, "ref_Unreadable000001", 1, LONG_AGO);
        doThrow(new PaymentGatewayException(PaymentGatewayException.Kind.RETRYABLE, "PROVIDER_TIMEOUT",
                "the provider timed out")).when(gateway).listRefunds(any());

        Summary summary = job.reconcile(NOW);

        assertThat(summary.unchanged()).isEqualTo(1);
        assertThat(statusOf(refundId)).isEqualTo("PENDING");
        assertThat(pendingCentavos()).isEqualTo(20_000);
        verify(gateway, never()).createRefund(any());
    }

    // ------------------------------------------------------------------------------ paging and the lease

    @Test
    void aPagedListingOfMoreThanTenRefundsIsFollowedToTheEnd() {
        UUID refundId = refund("REQUESTED", 20_000, null, 1, NOW.minus(Duration.ofMinutes(10)));
        List<Entry> first = new ArrayList<>();
        for (int index = 0; index < 10; index++) {
            first.add(entry("ref_OtherPageOne%05d".formatted(index), RefundStatus.SUCCEEDED, 1_000 + index, null));
        }
        List<Entry> second = List.of(entry("ref_OnTheSecondPage01", RefundStatus.SUCCEEDED, 20_000, refundId));
        when(gateway.listRefunds(any())).thenAnswer(call -> {
            ListRefundsCommand command = call.getArgument(0);
            return command.after() == null ? new RefundListing(first, true) : new RefundListing(second, false);
        });

        assertThat(job.reconcile(NOW).settled()).isEqualTo(1);

        verify(gateway, times(2)).listRefunds(any());
        assertThat(providerRefundIdOf(refundId)).isEqualTo("ref_OnTheSecondPage01");
        assertThat(refundedCentavos()).isEqualTo(20_000);
    }

    @Test
    void aStalePendingRefundIsLeasedAndCommittedRatherThanRolledBack() throws Exception {
        UUID refundId = refund("PENDING", 20_000, "ref_LeasedWhileRead1", 1, LONG_AGO);
        // While the listing is in flight the row is leased, and the lease is committed: a second pass sees it.
        List<Long> leasedDuringTheCall = new ArrayList<>();
        when(gateway.listRefunds(any())).thenAnswer(call -> {
            leasedDuringTheCall.add(leasedCount());
            return new RefundListing(List.of(entry("ref_LeasedWhileRead1", RefundStatus.PENDING, 20_000, null)),
                    false);
        });

        Summary summary = job.reconcile(NOW);

        // The constraint allows a lease on a PENDING row, so the lease transaction committed instead of failing.
        assertThat(leasedDuringTheCall).containsExactly(1L);
        assertThat(summary.unchanged()).isEqualTo(1);
        assertThat(statusOf(refundId)).isEqualTo("PENDING");
        assertThat(leasedCount()).isZero();
        assertNoTerminalRowHoldsALease();
    }

    @Test
    void twoPassesCannotTakeTheSameRow() throws Exception {
        UUID refundId = refund("REQUESTED", 20_000, null, 1, NOW.minus(Duration.ofMinutes(10)));
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        when(gateway.listRefunds(any())).thenAnswer(call -> {
            reading.countDown();
            assertThat(finish.await(30, TimeUnit.SECONDS)).isTrue();
            return new RefundListing(List.of(entry("ref_OnePassOnly000001", RefundStatus.SUCCEEDED, 20_000,
                    refundId)), false);
        });

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Summary> first = pool.submit(() -> job.reconcile(NOW));
            // The first pass is at the provider, which it only reaches after its lease is committed.
            assertThat(reading.await(30, TimeUnit.SECONDS)).isTrue();

            Summary second = job.reconcile(NOW);

            assertThat(second).isEqualTo(new Summary(0, 0, 0, 0));
            finish.countDown();
            assertThat(first.get(30, TimeUnit.SECONDS).settled()).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }

        // One pass took the row; the other never even asked the provider about it.
        verify(gateway, times(1)).listRefunds(any());
        assertThat(statusOf(refundId)).isEqualTo("SUCCEEDED");
        assertThat(refundedCentavos()).isEqualTo(20_000);
    }

    @Test
    void theGaugesReportTheBacklogOfEveryPass() {
        refund("PENDING", 20_000, "ref_Gauged0000000001", 1, LONG_AGO);
        refund("REQUESTED", 5_000, null, 1, NOW.plus(Duration.ofHours(1)));
        listing(entry("ref_Gauged0000000001", RefundStatus.PENDING, 20_000, null));

        job.reconcile(NOW);

        assertThat(gauge("quickdish.refund.pending")).isEqualTo(2);
        assertThat(gauge("quickdish.refund.stuck")).isEqualTo(1);
        assertThat(gauge("quickdish.refund.failed.count")).isZero();
    }

    // --------------------------------------------------------------------------------------------- helpers

    /** One refund of this order's payment, with the payment's pending counter moved in the same statement. */
    private UUID refund(String status, long amountCentavos, String providerRefundId, int attemptCount,
            Instant nextAttemptAt) {
        UUID refundId = UUID.randomUUID();
        Instant requestedAt = "PENDING".equals(status) ? LONG_AGO : nextAttemptAt.minus(Duration.ofMinutes(1));
        jdbc.update("""
                with inserted as (
                    insert into order_refunds (id, restaurant_id, order_id, payment_id, resulting_snapshot_id,
                                               kind, status, amount_centavos, gross_centavos,
                                               merchant_discount_centavos, vat_exempt_centavos,
                                               statutory_discount_centavos, currency, reason_code, actor_id,
                                               client_request_id, provider, environment, provider_reason,
                                               provider_refund_id, attempt_count, requested_at, next_attempt_at,
                                               created_at, updated_at)
                    values (?, ?, ?, ?, ?, 'AMOUNT', ?, ?, ?, 0, 0, 0, 'PHP', 'WRONG_ORDER', ?, ?, 'FAKE',
                            'TEST', 'others', ?, ?, ?, ?, now(), now())
                 returning amount_centavos
                )
                update payments p
                   set refund_pending_centavos = p.refund_pending_centavos + i.amount_centavos,
                       updated_at = now()
                  from inserted i
                 where p.id = ?
                """, refundId, casa, order.orderId(), order.paymentId(), order.snapshotId(), status,
                amountCentavos, amountCentavos, actor, UUID.randomUUID(), providerRefundId, attemptCount,
                Timestamp.from(requestedAt), Timestamp.from(nextAttemptAt), order.paymentId());
        return refundId;
    }

    private static Entry entry(String providerRefundId, RefundStatus status, long amountCentavos,
            UUID quickdishRefundId) {
        return new Entry(new ProviderRefund(providerRefundId, status, amountCentavos, null), quickdishRefundId);
    }

    private void listing(Entry... entries) {
        when(gateway.listRefunds(any())).thenReturn(new RefundListing(List.of(entries), false));
    }

    private long leasedCount() {
        return jdbc.queryForObject("select count(*) from order_refunds where lease_expires_at is not null",
                Long.class);
    }

    private void assertNoTerminalRowHoldsALease() {
        assertThat(jdbc.queryForObject("select count(*) from order_refunds "
                + "where status in ('SUCCEEDED', 'FAILED') and lease_expires_at is not null", Integer.class))
                .isZero();
    }

    private int gauge(String name) {
        return (int) registry.get(name).gauge().value();
    }

    private String statusOf(UUID refundId) {
        return jdbc.queryForObject("select status from order_refunds where id = ?", String.class, refundId);
    }

    private String providerRefundIdOf(UUID refundId) {
        return jdbc.queryForObject("select provider_refund_id from order_refunds where id = ?", String.class,
                refundId);
    }

    private int attemptCountOf(UUID refundId) {
        return jdbc.queryForObject("select attempt_count from order_refunds where id = ?", Integer.class, refundId);
    }

    private Timestamp nextAttemptOf(UUID refundId) {
        return jdbc.queryForObject("select next_attempt_at from order_refunds where id = ?", Timestamp.class,
                refundId);
    }

    private Timestamp settledAtOf(UUID refundId) {
        return jdbc.queryForObject("select settled_at from order_refunds where id = ?", Timestamp.class, refundId);
    }

    private long refundedCentavos() {
        return jdbc.queryForObject("select refunded_centavos from payments where id = ?", Long.class,
                order.paymentId());
    }

    private long pendingCentavos() {
        return jdbc.queryForObject("select refund_pending_centavos from payments where id = ?", Long.class,
                order.paymentId());
    }
}
