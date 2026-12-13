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
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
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
                        + "values (:id, :restaurantId, :orderId, :snapshotId, :provider, :environment, 'CREATING', :amount, "
                        + ":now, :now) on conflict (restaurant_id, order_id) do nothing")
                .param("id", UUID.randomUUID())
                .param("restaurantId", tenant.value())
                .param("orderId", orderId)
                .param("snapshotId", calculationSnapshotId)
                .param("provider", provider)
                .param("environment", environment.name())
                .param("amount", amountCentavos)
                .param("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
                .update();
        Payment payment = payments.lockByRestaurantIdAndOrderId(tenant.value(), orderId)
                .orElseThrow(() -> new IllegalStateException("The payment row of an order could not be reserved"));
        if (payment.getAmountCentavos() != amountCentavos) {
            throw new IllegalStateException("The existing payment amount differs from the frozen order calculation");
        }
        if (payment.getCalculationSnapshotId() != null
                && !payment.getCalculationSnapshotId().equals(calculationSnapshotId)) {
            throw new IllegalStateException("The existing payment belongs to a different calculation snapshot");
        }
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

    /** Gives the reservation back after a failed attempt and records why, as a short code. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    void release(TenantId tenant, UUID orderId, String failureCode) {
        payments.lockByRestaurantIdAndOrderId(tenant.value(), orderId)
                .filter(payment -> payment.getStatus() == PaymentStatus.CREATING)
                .ifPresent(payment -> payment.releaseAfterFailure(failureCode, clock.instant()));
    }
}
