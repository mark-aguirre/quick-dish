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
import ph.quickdish.api.ordering.OrderAction;
import ph.quickdish.api.ordering.OrderActionReason;
import ph.quickdish.api.ordering.OrderAmendment;
import ph.quickdish.api.ordering.OrderPaymentRelease;
import ph.quickdish.api.ordering.OrderRules;
import ph.quickdish.api.promotion.PromotionReservationService;
import ph.quickdish.api.promotion.PromotionReservationService.ReleaseReason;
import ph.quickdish.api.tab.TabPaymentRelease;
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
    /** Money taken at the counter, which reached no provider: it has no session and no environment of its own. */
    static final String CASH_PROVIDER = "CASH";

    /** What became of one order's unpaid checkout. */
    public enum Outcome {
        /** The checkout is closed: nobody can pay this order any more. */
        CLOSED,
        /** The payment was already made; the verified webhook decides what it does. */
        PAID,
        /** The customer may still be paying, or the provider would not say. Nothing was changed. */
        ONGOING
    }

    /** What closing this checkout means for the order behind it. */
    public enum Closure {
        /** Nobody paid: the order becomes {@code PAYMENT_FAILED}, which the passes have always written. */
        ABANDONED,
        /** A named administrator decided against it: the order becomes {@code CANCELLED}. */
        CANCELLED_BY_STAFF
    }

    /**
     * What a staff cancel needs beyond the order id, so the act can be recorded with a person behind it.
     *
     * @param expectedVersion the order version the caller proved in step 1 and must still hold in step 3
     * @param clientRequestId the caller's key, stored on the action row so a double tap is a replay
     */
    public record StaffCancel(long expectedVersion, UUID actorId, OrderActionReason reason, String note,
            UUID clientRequestId) {
    }

    private final PaymentRepository payments;
    private final PaymentGateway gateway;
    private final PaymentProperties properties;
    private final OrderPaymentRelease orders;
    private final TabPaymentRelease tabs;
    private final OrderAmendment amendments;
    private final StatutoryDiscountService claims;
    private final PromotionReservationService reservations;
    private final TransactionTemplate transaction;
    private final Clock clock;

    PaymentExpiryService(PaymentRepository payments, PaymentGateway gateway, PaymentProperties properties,
            OrderPaymentRelease orders, TabPaymentRelease tabs, OrderAmendment amendments,
            StatutoryDiscountService claims, PromotionReservationService reservations,
            PlatformTransactionManager transactionManager, Clock clock) {
        this.tabs = tabs;
        this.payments = payments;
        this.gateway = gateway;
        this.properties = properties;
        this.orders = orders;
        this.amendments = amendments;
        this.claims = claims;
        this.reservations = reservations;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /**
     * Must be called without a transaction: it opens its own around the provider call. This is the expiry pass's
     * own entry point, which closes an abandoned checkout and names nobody.
     */
    public Outcome expireUnpaidCheckout(TenantId tenant, UUID orderId) {
        return expireUnpaidCheckout(tenant, orderId, Closure.ABANDONED, null);
    }

    /**
     * Must be called without a transaction: it opens its own around the provider call.
     *
     * <p>The three steps are the reason a staff cancel comes through here rather than through a copy of them:
     * nothing is closed on a guess, and a session the provider still reports as payable may be paid a second later.
     * Step 3 therefore locks the payment and then the order again and re-asserts both the cancellable status set
     * and {@code expectedVersion}, because the transaction that proved step 1 has committed and the kitchen can
     * have tapped the ticket twice in between.
     *
     * @param closure {@link Closure#ABANDONED} writes {@code PAYMENT_FAILED}; {@link Closure#CANCELLED_BY_STAFF}
     *        writes {@code CANCELLED}
     * @param cancel null for {@link Closure#ABANDONED}; for a staff cancel it carries what the act needs
     * @throws ph.quickdish.api.common.web.ApiProblemException on a staff cancel only: {@code 409 order-changed} or
     *         {@code 409 order-not-cancellable} when the order moved under it, having changed nothing
     */
    public Outcome expireUnpaidCheckout(TenantId tenant, UUID orderId, Closure closure, StaffCancel cancel) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(closure, "closure");
        if ((closure == Closure.CANCELLED_BY_STAFF) != (cancel != null)) {
            throw new IllegalArgumentException("A staff cancel carries its actor, and only a staff cancel does");
        }
        Unpaid unpaid = transaction.execute(status -> {
            if (cancel != null) {
                requireCancellable(tenant, orderId, cancel);
            }
            return inspect(tenant, orderId);
        });
        return switch (Objects.requireNonNull(unpaid, "unpaid")) {
            case Unpaid.Paid ignored -> Outcome.PAID;
            case Unpaid.Live ignored -> Outcome.ONGOING;
            case Unpaid.NoSession ignored -> {
                close(tenant, orderId, closure, cancel);
                yield Outcome.CLOSED;
            }
            case Unpaid.Session session -> closeAtProvider(tenant, orderId, session, closure, cancel);
        };
    }

    /**
     * Closes the unpaid checkout of one share of a tab, in the same three steps and for the same reason: nothing
     * is closed on a guess, because a session the provider still reports as payable may be paid a second later.
     * Only a confirmed close voids the share.
     *
     * <p>Must be called without a transaction: it opens its own around the provider call. A share that is already
     * paid, or whose provider call is still in flight, is reported as such and left exactly as it is, so this is
     * safe to repeat and safe to run while a diner is at the provider's page.
     */
    public Outcome expireUnpaidShareCheckout(TenantId tenant, UUID shareId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(shareId, "shareId");
        Unpaid unpaid = transaction.execute(status -> inspectShare(tenant, shareId));
        return switch (Objects.requireNonNull(unpaid, "unpaid")) {
            case Unpaid.Paid ignored -> Outcome.PAID;
            case Unpaid.Live ignored -> Outcome.ONGOING;
            case Unpaid.NoSession ignored -> {
                closeShare(tenant, shareId);
                yield Outcome.CLOSED;
            }
            case Unpaid.Session session -> {
                HostedCheckoutExpiry expiry;
                try {
                    expiry = gateway.expireHostedCheckout(new ExpireHostedCheckoutCommand(tenant,
                            session.environment(), shareId, session.providerSessionId()));
                } catch (PaymentGatewayException e) {
                    LOG.warn("A share's checkout could not be closed at the provider kind={} code={}", e.kind(),
                            e.failureCode());
                    yield Outcome.ONGOING;
                }
                yield switch (expiry) {
                    case EXPIRED -> {
                        closeShare(tenant, shareId);
                        yield Outcome.CLOSED;
                    }
                    case PAID -> Outcome.PAID;
                    case ONGOING -> Outcome.ONGOING;
                };
            }
        };
    }

    /**
     * Closes an order's live hosted checkout so cash can be taken for it at the counter, and nothing else: unlike
     * {@link Closure#ABANDONED} it writes no {@code PAYMENT_FAILED}, restores no stock, releases no promotion hold
     * and cancels no claim. The order stays {@code AWAITING_PAYMENT} and payable, which is the whole point — the
     * cashier is about to settle it.
     *
     * <p>It is the only safe way to take cash for an order whose session is live: the session is expired at
     * PayMongo first, and only a confirmed {@code EXPIRED} continues, so the order can never be paid twice. A
     * provider that reports the session paid answers {@link Outcome#PAID} and one that will not answer is
     * {@link Outcome#ONGOING}; neither changes anything.
     *
     * <p>Must be called without a transaction: it opens its own around the provider call.
     */
    public Outcome closeForCounterSettlement(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        Unpaid unpaid = transaction.execute(status -> inspect(tenant, orderId));
        return switch (Objects.requireNonNull(unpaid, "unpaid")) {
            case Unpaid.Paid ignored -> Outcome.PAID;
            case Unpaid.Live ignored -> Outcome.ONGOING;
            case Unpaid.NoSession ignored -> {
                expirePaymentOfOrder(tenant, orderId);
                yield Outcome.CLOSED;
            }
            case Unpaid.Session session -> {
                HostedCheckoutExpiry expiry = closeSessionAtProvider(tenant, orderId, session);
                yield switch (expiry) {
                    case EXPIRED -> {
                        expirePaymentOfOrder(tenant, orderId);
                        yield Outcome.CLOSED;
                    }
                    case PAID -> Outcome.PAID;
                    case ONGOING -> Outcome.ONGOING;
                };
            }
        };
    }

    /**
     * The same closure for one share of a tab, and for the same reason. It deliberately does <strong>not</strong>
     * void the share: {@code enforce_tab_share_transition} makes {@code PAID} unreachable from {@code VOID}, so
     * voiding a share to take cash for it would make it permanently unpayable. The share is left exactly as it is
     * — {@code PLANNED} or {@code PAYING}, both of which are payable, and the cash tender moves it to
     * {@code PAID} — and the split plan and the share's own calculation are untouched.
     *
     * <p>Must be called without a transaction: it opens its own around the provider call.
     */
    public Outcome closeShareForCounterSettlement(TenantId tenant, UUID shareId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(shareId, "shareId");
        Unpaid unpaid = transaction.execute(status -> inspectShare(tenant, shareId));
        return switch (Objects.requireNonNull(unpaid, "unpaid")) {
            case Unpaid.Paid ignored -> Outcome.PAID;
            case Unpaid.Live ignored -> Outcome.ONGOING;
            case Unpaid.NoSession ignored -> {
                expirePaymentOfShare(tenant, shareId);
                yield Outcome.CLOSED;
            }
            case Unpaid.Session session -> {
                HostedCheckoutExpiry expiry = closeSessionAtProvider(tenant, shareId, session);
                yield switch (expiry) {
                    case EXPIRED -> {
                        expirePaymentOfShare(tenant, shareId);
                        yield Outcome.CLOSED;
                    }
                    case PAID -> Outcome.PAID;
                    case ONGOING -> Outcome.ONGOING;
                };
            }
        };
    }

    /** Asks the provider to expire one session, with no transaction open. A refusal reads as still ongoing. */
    private HostedCheckoutExpiry closeSessionAtProvider(TenantId tenant, UUID subjectId, Unpaid.Session session) {
        try {
            return gateway.expireHostedCheckout(new ExpireHostedCheckoutCommand(tenant, session.environment(),
                    subjectId, session.providerSessionId()));
        } catch (PaymentGatewayException e) {
            LOG.warn("A checkout could not be closed for counter settlement kind={} code={}", e.kind(),
                    e.failureCode());
            return HostedCheckoutExpiry.ONGOING;
        }
    }

    /** The only write of a counter closure: the payment row expires, and the subject is left payable. */
    private void expirePaymentOfOrder(TenantId tenant, UUID orderId) {
        transaction.executeWithoutResult(status -> {
            Instant now = clock.instant();
            payments.lockByRestaurantIdAndOrderId(tenant.value(), orderId)
                    .filter(payment -> payment.getStatus() == PaymentStatus.CREATING
                            || payment.getStatus() == PaymentStatus.PENDING)
                    .ifPresent(payment -> payment.markExpired(now));
            LOG.info("An order's checkout was closed for counter settlement");
        });
    }

    private void expirePaymentOfShare(TenantId tenant, UUID shareId) {
        transaction.executeWithoutResult(status -> {
            Instant now = clock.instant();
            payments.lockByRestaurantIdAndTabShareId(tenant.value(), shareId)
                    .filter(payment -> payment.getStatus() == PaymentStatus.CREATING
                            || payment.getStatus() == PaymentStatus.PENDING)
                    .ifPresent(payment -> payment.markExpired(now));
            LOG.info("A share's checkout was closed for counter settlement");
        });
    }

    private Unpaid inspectShare(TenantId tenant, UUID shareId) {
        Payment payment = payments.lockByRestaurantIdAndTabShareId(tenant.value(), shareId).orElse(null);
        return payment == null ? new Unpaid.NoSession() : inspectPayment(payment);
    }

    /** The one write of a share close: the payment expires and the share is voided, together or not at all. */
    private void closeShare(TenantId tenant, UUID shareId) {
        transaction.executeWithoutResult(status -> {
            Instant now = clock.instant();
            payments.lockByRestaurantIdAndTabShareId(tenant.value(), shareId)
                    .filter(payment -> payment.getStatus() == PaymentStatus.CREATING
                            || payment.getStatus() == PaymentStatus.PENDING)
                    .ifPresent(payment -> payment.markExpired(now));
            boolean voided = tabs.voidUnpaidShare(tenant, shareId);
            LOG.info("A share's unpaid checkout was closed shareVoided={}", voided);
        });
    }

    /** Refuses before the provider is called what step 3 would otherwise refuse after it. */
    private void requireCancellable(TenantId tenant, UUID orderId, StaffCancel cancel) {
        OrderAmendment.LockedOrder order = amendments.lockedState(tenant, orderId);
        if (order.version() != cancel.expectedVersion()) {
            throw OrderRules.orderChanged();
        }
        if (!order.status().isCancellable()) {
            throw OrderRules.orderNotCancellable();
        }
    }

    private Outcome closeAtProvider(TenantId tenant, UUID orderId, Unpaid.Session session, Closure closure,
            StaffCancel cancel) {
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
                close(tenant, orderId, closure, cancel);
                yield Outcome.CLOSED;
            }
            case PAID -> Outcome.PAID;
            case ONGOING -> Outcome.ONGOING;
        };
    }

    /** Reads what may be done about the order's payment, with the row locked for the rest of the transaction. */
    private Unpaid inspect(TenantId tenant, UUID orderId) {
        Payment payment = payments.lockByRestaurantIdAndOrderId(tenant.value(), orderId).orElse(null);
        return payment == null ? new Unpaid.NoSession() : inspectPayment(payment);
    }

    /** The same reading whichever subject the payment names, because the question is about the session. */
    private Unpaid inspectPayment(Payment payment) {
        // Cash belongs to no credential set, so the environment comparison says nothing about it: a cash row is
        // PAID and is read as such below, whichever environment the deployment is configured for.
        if (!CASH_PROVIDER.equals(payment.getProvider()) && payment.getEnvironment() != properties.environment()) {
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

    /**
     * The one write: the payment, the order and any pending claim are closed together or not at all. For a staff
     * cancel the order's promotion holds go back to their campaigns in the same transaction, because the order can
     * never be paid now and holding capacity for it would keep a deal unavailable to the next diner for nothing.
     */
    private void close(TenantId tenant, UUID orderId, Closure closure, StaffCancel cancel) {
        transaction.executeWithoutResult(status -> {
            Instant now = clock.instant();
            // The payment is locked first and the order second, which is this product's one global lock order.
            payments.lockByRestaurantIdAndOrderId(tenant.value(), orderId)
                    .filter(payment -> payment.getStatus() == PaymentStatus.CREATING
                            || payment.getStatus() == PaymentStatus.PENDING)
                    .ifPresent(payment -> payment.markExpired(now));
            if (closure == Closure.CANCELLED_BY_STAFF) {
                // Re-asserts the status and the version under the lock, and rolls the whole step back otherwise.
                amendments.cancel(tenant, orderId, cancel.expectedVersion(), now);
                boolean claimCancelled = claims.cancelPendingClaim(tenant, orderId, now);
                int released = reservations.release(tenant, orderId, ReleaseReason.CANCELLED, now);
                amendments.recordAction(tenant, orderId, new OrderAmendment.StaffActionRecord(
                        OrderAction.CANCEL_UNPAID, cancel.reason(), cancel.note(), cancel.actorId(), null,
                        cancel.clientRequestId(), now));
                LOG.info("Unpaid order cancelled by staff claimCancelled={} holdsReleased={}", claimCancelled,
                        released);
                return;
            }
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
