package ph.quickdish.api.payment;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.discount.StatutoryDiscountService;
import ph.quickdish.api.ordering.OrderPaymentRelease;
import ph.quickdish.api.tenant.PaymentEnvironment;

/**
 * Closes the unpaid checkout of one order, so that whatever the order was holding can be given back.
 *
 * <p>It is deliberately three steps, never one transaction around a network call:
 * <ol>
 *   <li>the order's payment row is locked and read, which decides whether there is a provider session to close at
 *       all;</li>
 *   <li>the provider is asked to expire that session, with no database transaction open;</li>
 *   <li>only a confirmed close is written: the payment becomes {@code EXPIRED}, the order
 *       {@code PAYMENT_FAILED}, and a statutory claim still waiting for verification is cancelled.</li>
 * </ol>
 *
 * <p>Nothing is closed on a guess. A paid payment, a payment whose provider call is still in flight, a session the
 * provider still reports as payable, and any answer the provider would not give are all reported as such, and the
 * caller keeps what it holds. A payment stored for the other payment environment is never touched. Repeating the
 * whole call is safe: an order that is already closed is simply closed again with nothing left to change.
 */
@Service
public class PaymentExpiryService {

    private static final Logger LOG = LoggerFactory.getLogger(PaymentExpiryService.class);

    /** What became of one order's unpaid checkout. */
    public enum Outcome {
        /** The checkout is closed: nobody can pay this order any more. */
        CLOSED,
        /** The payment was already made; the verified webhook decides what it does. */
        PAID,
        /** The customer may still be paying, or the provider would not say. Nothing was changed. */
        ONGOING
    }

    private final PaymentRepository payments;
    private final PaymentGateway gateway;
    private final PaymentProperties properties;
    private final OrderPaymentRelease orders;
    private final StatutoryDiscountService claims;
    private final TransactionTemplate transaction;
    private final Clock clock;

    PaymentExpiryService(PaymentRepository payments, PaymentGateway gateway, PaymentProperties properties,
            OrderPaymentRelease orders, StatutoryDiscountService claims,
            PlatformTransactionManager transactionManager, Clock clock) {
        this.payments = payments;
        this.gateway = gateway;
        this.properties = properties;
        this.orders = orders;
        this.claims = claims;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /** Must be called without a transaction: it opens its own around the provider call. */
    public Outcome expireUnpaidCheckout(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        Unpaid unpaid = transaction.execute(status -> inspect(tenant, orderId));
        return switch (Objects.requireNonNull(unpaid, "unpaid")) {
            case Unpaid.Paid ignored -> Outcome.PAID;
            case Unpaid.Live ignored -> Outcome.ONGOING;
            case Unpaid.NoSession ignored -> {
                close(tenant, orderId);
                yield Outcome.CLOSED;
            }
            case Unpaid.Session session -> closeAtProvider(tenant, orderId, session);
        };
    }

    private Outcome closeAtProvider(TenantId tenant, UUID orderId, Unpaid.Session session) {
        HostedCheckoutExpiry expiry;
        try {
            expiry = gateway.expireHostedCheckout(new ExpireHostedCheckoutCommand(tenant, session.environment(),
                    orderId, session.providerSessionId()));
        } catch (PaymentGatewayException e) {
            LOG.warn("An unpaid checkout could not be closed at the provider kind={} code={}", e.kind(),
                    e.failureCode());
            return Outcome.ONGOING;
        }
        return switch (expiry) {
            case EXPIRED -> {
                close(tenant, orderId);
                yield Outcome.CLOSED;
            }
            case PAID -> Outcome.PAID;
            case ONGOING -> Outcome.ONGOING;
        };
    }

    /** Reads what may be done about the order's payment, with the row locked for the rest of the transaction. */
    private Unpaid inspect(TenantId tenant, UUID orderId) {
        Payment payment = payments.lockByRestaurantIdAndOrderId(tenant.value(), orderId).orElse(null);
        if (payment == null) {
            return new Unpaid.NoSession();
        }
        if (payment.getEnvironment() != properties.environment()) {
            // Stored before the deployment switched between TEST and LIVE: not this deployment's to close.
            return new Unpaid.Live();
        }
        return switch (payment.getStatus()) {
            case PAID -> new Unpaid.Paid();
            case FAILED, EXPIRED -> new Unpaid.NoSession();
            case PENDING -> payment.getProviderSessionId() == null ? new Unpaid.NoSession()
                    : new Unpaid.Session(payment.getProviderSessionId(), payment.getEnvironment());
            case CREATING -> {
                if (payment.isLeased(clock.instant())) {
                    yield new Unpaid.Live();
                }
                yield payment.getProviderSessionId() == null ? new Unpaid.NoSession()
                        : new Unpaid.Session(payment.getProviderSessionId(), payment.getEnvironment());
            }
        };
    }

    /** The one write: the payment, the order and any pending claim are closed together or not at all. */
    private void close(TenantId tenant, UUID orderId) {
        transaction.executeWithoutResult(status -> {
            Instant now = clock.instant();
            payments.lockByRestaurantIdAndOrderId(tenant.value(), orderId)
                    .filter(payment -> payment.getStatus() == PaymentStatus.CREATING
                            || payment.getStatus() == PaymentStatus.PENDING)
                    .ifPresent(payment -> payment.markExpired(now));
            boolean failed = orders.failPayment(tenant, orderId);
            boolean cancelled = claims.cancelPendingClaim(tenant, orderId, now);
            LOG.info("Unpaid checkout closed orderFailed={} claimCancelled={}", failed, cancelled);
        });
    }

    /** What the payment row allows: a session to close, nothing to close, or nothing to do. */
    private sealed interface Unpaid {

        /** The provider has a session for this order that may still be open. */
        record Session(String providerSessionId, PaymentEnvironment environment) implements Unpaid {
        }

        /** There is no provider session to close: none was ever created, or the payment is already closed. */
        record NoSession() implements Unpaid {
        }

        /** The payment was made. */
        record Paid() implements Unpaid {
        }

        /** Someone else is working on this payment, or it is not this deployment's. */
        record Live() implements Unpaid {
        }
    }
}
