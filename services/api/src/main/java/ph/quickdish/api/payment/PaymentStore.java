package ph.quickdish.api.payment;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.shift.ShiftRef;
import ph.quickdish.api.tenant.PaymentEnvironment;

/**
 * The database side of starting a payment, in three short transactions that never span the provider call:
 * <ol>
 *   <li>{@link #claim}: make sure the order's payment row exists (one per order, enforced by a unique key), lock it
 *       and decide what the caller may do: use the existing session, call the provider (the caller now holds a
 *       lease), wait (another caller holds a live lease), or stop (the payment is past checkout).</li>
 *   <li>{@link #complete}: after the provider answered, store the session, unless a concurrent caller already stored
 *       one, in which case that one is kept and returned.</li>
 *   <li>{@link #release}: after a failed attempt, give the lease back so the next caller can try at once.</li>
 * </ol>
 * Every statement is scoped by restaurant id. Nothing here changes an order: a pending payment never releases an order
 * to the kitchen.
 */
@Component
class PaymentStore {

    private static final Logger LOG = LoggerFactory.getLogger(PaymentStore.class);

    private final PaymentRepository payments;
    private final JdbcClient jdbc;
    private final Clock clock;

    PaymentStore(PaymentRepository payments, JdbcClient jdbc, Clock clock) {
        this.payments = payments;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** What a caller may do about an order's payment. */
    sealed interface Claim {

        /** The payment already has a session: use it, call nothing. */
        record Existing(HostedCheckoutSession session) implements Claim {
        }

        /** The caller reserved the payment and must call the provider, then {@link #complete} or {@link #release}. */
        record Reserved(UUID paymentId) implements Claim {
        }

        /** Another caller's reservation is live: wait and look again. */
        record Busy() implements Claim {
        }

        /** The payment is paid, failed or expired: no new session may be created for this order. */
        record Closed(PaymentStatus status) implements Claim {
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    Claim claim(TenantId tenant, UUID orderId, long amountCentavos, String provider,
            PaymentEnvironment environment, Duration lease) {
        return claim(tenant, orderId, null, amountCentavos, provider, environment, lease);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    Claim claim(TenantId tenant, UUID orderId, UUID calculationSnapshotId, long amountCentavos, String provider,
            PaymentEnvironment environment, Duration lease) {
        Instant now = clock.instant();
        jdbc.sql("insert into payments (id, restaurant_id, order_id, calculation_snapshot_id, provider, environment, status, amount_centavos, "
                        + "created_at, updated_at) "
                        + "select :id, :restaurantId, :orderId, :snapshotId, :provider, :environment, 'CREATING', :amount, "
                        + ":now, :now "
                        // A spent attempt is left behind by design (the settleable index no longer forbids it), so
                        // the insert has to say what the index no longer can: one hosted checkout per order, ever.
                        // Without this an order whose first attempt failed would get a second CREATING row, and a
                        // second session the provider-session key then refuses with a 500.
                        + "where not exists (select 1 from payments "
                        + "where restaurant_id = :restaurantId and order_id = :orderId) "
                        + "on conflict (restaurant_id, order_id) "
                        // The conflict target names the live index's whole predicate, status included; it is what
                        // keeps two callers racing on a first attempt to a single row. Since V42 that predicate
                        // is the two live states: a stated predicate wider than the index's infers no index at
                        // all, so naming PAID here would make every first checkout a 500.
                        + "where order_id is not null and status in ('CREATING', 'PENDING') do nothing")
                .param("id", UUID.randomUUID())
                .param("restaurantId", tenant.value())
                .param("orderId", orderId)
                .param("snapshotId", calculationSnapshotId)
                .param("provider", provider)
                .param("environment", environment.name())
                .param("amount", amountCentavos)
                .param("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
                .update();
        // The live row, not "the payment of this order": since V42 a subject may also carry settled tenders, and
        // a hosted checkout has nothing to say about one. An order the counter has already taken part of in cash
        // reads as closed here, which is what refuses the diner a second rail for a bill the counter is finishing.
        Optional<Payment> live = payments.lockLiveByRestaurantIdAndOrderId(tenant.value(), orderId);
        if (live.isEmpty()) {
            return closed(tenant, "order_id", orderId);
        }
        Payment payment = live.get();
        if (payment.getAmountCentavos() != amountCentavos) {
            throw new IllegalStateException("The existing payment amount differs from the frozen order calculation");
        }
        if (payment.getCalculationSnapshotId() != null
                && !payment.getCalculationSnapshotId().equals(calculationSnapshotId)) {
            throw new IllegalStateException("The existing payment belongs to a different calculation snapshot");
        }
        return decide(payment, provider, environment, lease, now);
    }

    /**
     * The attempt a subject already spent, as a {@link Claim.Closed}. It is reached only when the subject has a
     * payment row and none of them is settleable, which is one shape: an earlier attempt that failed or expired.
     * Cash is still accepted for such a subject — that is what the narrowed index is for — but a second hosted
     * checkout is not, exactly as it was before the index was narrowed.
     */
    private Claim closed(TenantId tenant, String subjectColumn, UUID subjectId) {
        PaymentStatus status = jdbc.sql("select status from payments where restaurant_id = :restaurantId "
                        + "and " + subjectColumn + " = :subjectId order by created_at desc, id desc limit 1")
                .param("restaurantId", tenant.value())
                .param("subjectId", subjectId)
                .query((rs, row) -> PaymentStatus.valueOf(rs.getString("status")))
                .optional()
                .orElseThrow(() -> new IllegalStateException("The payment row of a subject could not be reserved"));
        return new Claim.Closed(status);
    }

    /** What the locked payment row allows, which is the same question whichever subject the payment names. */
    private Claim decide(Payment payment, String provider, PaymentEnvironment environment, Duration lease,
            Instant now) {
        return switch (payment.getStatus()) {
            case PENDING -> new Claim.Existing(payment.session());
            case CREATING -> {
                if (payment.isLeased(now)) {
                    yield new Claim.Busy();
                }
                payment.reserve(provider, environment, now, now.plus(lease));
                LOG.debug("Payment reserved attempt={}", payment.getAttemptCount());
                yield new Claim.Reserved(payment.getId());
            }
            case PAID, FAILED, EXPIRED -> new Claim.Closed(payment.getStatus());
        };
    }

    /**
     * The same three steps for one share of a tab. The row is an ordinary {@code payments} row with
     * {@code tab_share_id} set and {@code order_id} null, so it flows through verification, settlement, expiry and
     * the reconciliation pass with no new plumbing: the webhook locator finds a session by provider, environment
     * and provider session id and never joins orders at all.
     *
     * <p>The only difference is the conflict target, which is the partial unique index on the share rather than
     * the one on the order.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    Claim claimShare(TenantId tenant, UUID tabId, UUID shareId, UUID calculationSnapshotId, long amountCentavos,
            String provider, PaymentEnvironment environment, Duration lease) {
        Instant now = clock.instant();
        jdbc.sql("""
                insert into payments (id, restaurant_id, tab_id, tab_share_id, calculation_snapshot_id, provider,
                        environment, status, amount_centavos, created_at, updated_at)
                select :id, :restaurantId, :tabId, :shareId, :snapshotId, :provider, :environment, 'CREATING',
                        :amount, :now, :now
                 where not exists (select 1 from payments
                                    where restaurant_id = :restaurantId and tab_share_id = :shareId)
                on conflict (restaurant_id, tab_share_id)
                where tab_share_id is not null and status in ('CREATING', 'PENDING') do nothing
                """)
                .param("id", UUID.randomUUID())
                .param("restaurantId", tenant.value())
                .param("tabId", tabId)
                .param("shareId", shareId)
                .param("snapshotId", calculationSnapshotId)
                .param("provider", provider)
                .param("environment", environment.name())
                .param("amount", amountCentavos)
                .param("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
                .update();
        Optional<Payment> live = payments.lockLiveByRestaurantIdAndTabShareId(tenant.value(), shareId);
        if (live.isEmpty()) {
            return closed(tenant, "tab_share_id", shareId);
        }
        Payment payment = live.get();
        if (payment.getAmountCentavos() != amountCentavos) {
            throw new IllegalStateException("The existing payment amount differs from the share's amount due");
        }
        return decide(payment, provider, environment, lease, now);
    }

    /**
     * Reserves one <em>allocation</em> of a bill the counter is settling across several tenders: an ordinary
     * {@code payments} row for part of the amount due, which then flows through the same provider call, webhook,
     * expiry and reconciliation plumbing as any other.
     *
     * <p>It differs from {@link #claim} and {@link #claimShare} in one predicate. Those refuse a second hosted
     * checkout for a subject that already spent an attempt ("one hosted checkout per order, ever"), which is right
     * for a diner's own link; a split bill needs the opposite, because PHP 500 in cash followed by PHP 300 online
     * is two rows against one subject. What is still forbidden is a second <em>live</em> session, which the
     * narrowed {@code payments_restaurant_order_key} and {@code payments_restaurant_share_key} enforce at the
     * database and the {@code not exists} guard states here.
     *
     * <p>The request key is written onto the row, so a repeat of the same key is answered from the session it
     * already opened rather than reaching the unique index.
     *
     * @param orderId the order this allocation settles, or null for a share
     * @param shareId the share this allocation settles, or null for an order
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    Claim claimAllocation(TenantId tenant, UUID orderId, UUID tabId, UUID shareId, UUID calculationSnapshotId,
            long amountCentavos, UUID clientRequestId, String provider, PaymentEnvironment environment,
            Duration lease) {
        Instant now = clock.instant();
        String subjectColumn = orderId != null ? "order_id" : "tab_share_id";
        UUID subjectId = orderId != null ? orderId : shareId;
        jdbc.sql("""
                insert into payments (id, restaurant_id, order_id, tab_id, tab_share_id,
                        calculation_snapshot_id, provider, environment, status, amount_centavos,
                        client_request_id, created_at, updated_at)
                select :id, :restaurantId, :orderId, :tabId, :shareId, :snapshotId, :provider, :environment,
                        'CREATING', :amount, :clientRequestId, :now, :now
                 where not exists (select 1 from payments
                                    where restaurant_id = :restaurantId and %s = :subjectId
                                      and status in ('CREATING', 'PENDING'))
                on conflict (restaurant_id, %s)
                where %s is not null and status in ('CREATING', 'PENDING') do nothing
                """.formatted(subjectColumn, subjectColumn, subjectColumn))
                .param("id", UUID.randomUUID())
                .param("restaurantId", tenant.value())
                .param("orderId", orderId)
                .param("tabId", tabId)
                .param("shareId", shareId)
                .param("subjectId", subjectId)
                .param("snapshotId", calculationSnapshotId)
                .param("provider", provider)
                .param("environment", environment.name())
                .param("amount", amountCentavos)
                .param("clientRequestId", clientRequestId)
                .param("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
                .update();
        Optional<Payment> live = orderId != null
                ? payments.lockLiveByRestaurantIdAndOrderId(tenant.value(), orderId)
                : payments.lockLiveByRestaurantIdAndTabShareId(tenant.value(), shareId);
        if (live.isEmpty()) {
            // The insert was refused by its own guard and nothing live is there to find, which only a row that
            // closed between the two statements produces. The caller tries again.
            return new Claim.Busy();
        }
        Payment payment = live.get();
        if (payment.getAmountCentavos() != amountCentavos) {
            // A live session for a different slice of the same bill. One subject may hold only one, so this is
            // the counter being told to wait rather than a defect.
            LOG.info("An allocation found a live session for another amount");
            return new Claim.Busy();
        }
        return decide(payment, provider, environment, lease, now);
    }

    /** Stores the provider's session on a reserved share payment, or keeps the one a concurrent caller stored. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    Claim completeShare(TenantId tenant, UUID shareId, HostedCheckoutSession session) {
        Payment payment = payments.lockByRestaurantIdAndTabShareId(tenant.value(), shareId)
                .orElseThrow(() -> new IllegalStateException("The payment of a share disappeared"));
        return store(payment, session);
    }

    /** Gives an allocation's reservation back after a failed attempt, whichever subject it names. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    void releaseAllocation(TenantId tenant, UUID orderId, UUID shareId, String failureCode) {
        if (orderId != null) {
            release(tenant, orderId, failureCode);
            return;
        }
        releaseShare(tenant, shareId, failureCode);
    }

    /**
     * The payment a stored session belongs to. The session id is the provider's and is unique per provider and
     * environment, which is how the webhook locator already finds a payment from an event.
     */
    @Transactional(readOnly = true)
    Optional<UUID> findPaymentIdOfSession(TenantId tenant, String providerSessionId) {
        return jdbc.sql("""
                select id from payments
                 where restaurant_id = :restaurantId and provider_session_id = :sessionId
                """)
                .param("restaurantId", tenant.value())
                .param("sessionId", providerSessionId)
                .query((rs, row) -> rs.getObject("id", UUID.class))
                .optional();
    }

    /** Gives a share payment's reservation back after a failed attempt and records why, as a short code. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    void releaseShare(TenantId tenant, UUID shareId, String failureCode) {
        payments.lockByRestaurantIdAndTabShareId(tenant.value(), shareId)
                .filter(payment -> payment.getStatus() == PaymentStatus.CREATING)
                .ifPresent(payment -> payment.releaseAfterFailure(failureCode, clock.instant()));
    }

    /** The share's hosted checkout session, or empty when its payment has none yet. A read only. */
    @Transactional(readOnly = true)
    Optional<HostedCheckoutSession> findShareSession(TenantId tenant, UUID shareId) {
        return payments.findByRestaurantIdAndTabShareId(tenant.value(), shareId)
                .filter(payment -> payment.getProviderSessionId() != null)
                .map(Payment::session);
    }

    /**
     * Stores the provider's session on the reserved payment. When a concurrent caller stored a session first (a
     * lease that lapsed during a slow call), that earlier session wins and is returned: one payment, one session.
     * A payment that was closed meanwhile has no session to hand out.
     */
    /**
     * The order's hosted checkout session, or empty when its payment has none yet. A read only: it takes no lock
     * and changes nothing, so it is safe to ask before deciding whether a paused restaurant may refuse this order.
     */
    @Transactional(readOnly = true)
    Optional<HostedCheckoutSession> findSession(TenantId tenant, UUID orderId) {
        return payments.findByRestaurantIdAndOrderId(tenant.value(), orderId)
                .filter(payment -> payment.getProviderSessionId() != null)
                .map(Payment::session);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    Claim complete(TenantId tenant, UUID orderId, HostedCheckoutSession session) {
        Payment payment = payments.lockByRestaurantIdAndOrderId(tenant.value(), orderId)
                .orElseThrow(() -> new IllegalStateException("The payment of an order disappeared"));
        return store(payment, session);
    }

    private Claim store(Payment payment, HostedCheckoutSession session) {
        if (payment.getStatus() == PaymentStatus.CREATING) {
            payment.markPending(session, clock.instant());
            return new Claim.Existing(session);
        }
        if (payment.getProviderSessionId() == null) {
            return new Claim.Closed(payment.getStatus());
        }
        if (!session.providerSessionId().equals(payment.getProviderSessionId())) {
            LOG.warn("A second hosted checkout session was discarded status={}", payment.getStatus());
        }
        return new Claim.Existing(payment.session());
    }

    /**
     * Writes one cash payment: it is paid the moment it is written, because the money is already in the drawer.
     *
     * <p>There is no {@code CREATING}, no lease and no session, so the insert is the whole of it. The database
     * checks the shape — a cash row is {@code PAID}, carries no provider identity, and its change follows from its
     * tender — and the settleable unique index is what makes two cashiers taking cash for one subject a race only
     * one of them can win.
     *
     * <p>It must run inside the caller's transaction: the payment, the order or share it releases and the audit
     * row commit together or not at all.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    void insertCashPayment(CashPayment payment) {
        jdbc.sql("""
                insert into payments (id, restaurant_id, order_id, tab_id, tab_share_id,
                        calculation_snapshot_id, provider, environment, status, amount_centavos, currency,
                        payment_method, paid_at, tendered_centavos, change_centavos, collected_by,
                        client_request_id, shift_id, created_at, updated_at)
                values (:id, :restaurantId, :orderId, :tabId, :shareId, :snapshotId, 'CASH', 'NONE', 'PAID',
                        :amount, :currency, 'cash', :now, :tendered, :change, :collectedBy, :clientRequestId,
                        :shiftId, :now, :now)
                """)
                .param("shiftId", payment.shift().shiftId())
                .param("id", payment.paymentId())
                .param("restaurantId", payment.tenant().value())
                .param("orderId", payment.orderId())
                .param("tabId", payment.tabId())
                .param("shareId", payment.shareId())
                .param("snapshotId", payment.calculationSnapshotId())
                .param("amount", payment.amountCentavos())
                .param("currency", payment.currency())
                .param("tendered", payment.tenderedCentavos())
                .param("change", payment.changeCentavos())
                .param("collectedBy", payment.collectedBy())
                .param("clientRequestId", payment.clientRequestId())
                .param("now", OffsetDateTime.ofInstant(payment.paidAt(), ZoneOffset.UTC))
                .update();
        LOG.info("Cash payment recorded amountCentavos={} changeCentavos={}", payment.amountCentavos(),
                payment.changeCentavos());
    }

    /**
     * The tender this request key already took, if any. It is read before anything else a cash tender does, so a
     * double-tapped Confirm answers with the money it already took rather than reaching the settleable unique
     * index, which would read as "somebody else already took this money".
     */
    @Transactional(readOnly = true)
    Optional<CollectedCash> findCashPaymentByRequestKey(TenantId tenant, UUID clientRequestId) {
        return jdbc.sql("""
                select id, order_id, tab_share_id, amount_centavos, tendered_centavos, change_centavos, paid_at
                  from payments
                 where restaurant_id = :restaurantId and client_request_id = :clientRequestId
                """)
                .param("restaurantId", tenant.value())
                .param("clientRequestId", clientRequestId)
                .query((rs, row) -> new CollectedCash(rs.getObject("id", UUID.class),
                        rs.getObject("order_id", UUID.class), rs.getObject("tab_share_id", UUID.class),
                        rs.getLong("amount_centavos"), rs.getLong("tendered_centavos"),
                        rs.getLong("change_centavos"),
                        rs.getObject("paid_at", OffsetDateTime.class).toInstant()))
                .optional();
    }

    /**
     * One cash payment to write. Exactly one subject is named: an order, or a tab and one of its shares.
     *
     * @param calculationSnapshotId the frozen calculation this tender settles
     * @param collectedBy the staff member who took the money
     * @param clientRequestId the key this tender was taken under, which is what a replay is answered from
     * @param shift the open drawer this money went into. It is required rather than nullable, so a cash row with
     *        no drawer behind it cannot be expressed at all: cash nobody counted is the gap the shift feature
     *        exists to close, and a rule spread over the five services that take cash is a rule the sixth misses
     */
    record CashPayment(UUID paymentId, TenantId tenant, UUID orderId, UUID tabId, UUID shareId,
            UUID calculationSnapshotId, long amountCentavos, String currency, long tenderedCentavos,
            long changeCentavos, UUID collectedBy, UUID clientRequestId, ShiftRef shift, Instant paidAt) {

        CashPayment {
            java.util.Objects.requireNonNull(shift, "shift");
        }
    }

    /** A tender that was already taken, as the replay branch reads it back. */
    record CollectedCash(UUID paymentId, UUID orderId, UUID shareId, long amountCentavos, long tenderedCentavos,
            long changeCentavos, Instant paidAt) {
    }

    /** Gives the reservation back after a failed attempt and records why, as a short code. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    void release(TenantId tenant, UUID orderId, String failureCode) {
        payments.lockByRestaurantIdAndOrderId(tenant.value(), orderId)
                .filter(payment -> payment.getStatus() == PaymentStatus.CREATING)
                .ifPresent(payment -> payment.releaseAfterFailure(failureCode, clock.instant()));
    }
}
