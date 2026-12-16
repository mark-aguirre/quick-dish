package ph.quickdish.api.payment;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import ph.quickdish.api.common.observability.QuickDishMetrics;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.common.web.ServiceUnavailableException;
import ph.quickdish.api.diningtable.CustomerLinks;
import ph.quickdish.api.ordering.CheckoutService;
import ph.quickdish.api.ordering.OrderRules;
import ph.quickdish.api.ordering.OrderStatus;
import ph.quickdish.api.ordering.PayableOrder;
import ph.quickdish.api.ordering.PayableOrderService;
import ph.quickdish.api.ordering.PendingCheckout;
import ph.quickdish.api.ordering.StartCheckoutCommand;
import ph.quickdish.api.ordering.ZeroPayOrderRelease;
import ph.quickdish.api.payment.CreateHostedCheckoutCommand.Line;
import ph.quickdish.api.payment.PaymentStore.Claim;
import ph.quickdish.api.tenant.OrderingAvailability;
import ph.quickdish.api.tenant.OrderingState;

/**
 * Starts a customer's checkout end to end: the payment-pending order, then its hosted payment session.
 *
 * <ol>
 *   <li>{@link CheckoutService#start} prices the order and stores it (its own transaction, committed before anything
 *       else happens). A repeat of the same request returns the same order and the same access token.</li>
 *   <li>An order a promotion left nothing to pay for takes no payment path at all: it is released on its own frozen
 *       zero-pay calculation and answers {@code ORDER_CONFIRMED}. An order that costs nothing without a promotion
 *       is still refused, exactly as before.</li>
 *   <li>A payment is created or reused only for an order that is still {@code AWAITING_PAYMENT}. An order that is
 *       already paid, failed or in the kitchen's hands never gets another session.</li>
 *   <li>The order's payment row is reserved ({@link PaymentStore#claim}). The one caller that holds the reservation
 *       calls the provider; no database transaction is open during that network call. Concurrent callers of the same
 *       order wait for the session instead of calling again, and a caller that finds a session uses it.</li>
 *   <li>The session is stored ({@link PaymentStore#complete}) and the order's checkout URL is returned.</li>
 * </ol>
 *
 * <p>A retry of the whole request after a timeout, a crash or a lost response is always safe: the order, its token
 * and its single payment already exist, and the provider call repeats with the same idempotency key. This class never
 * changes an order: a pending payment does not release anything to the kitchen (only the verified webhook does).
 * Failures reach the caller as {@code 409} (order no longer payable), {@code 422} (payment cannot be started; safe
 * text, nothing from the provider) or {@code 503} (try again shortly).
 */
@Service
public class PaymentCheckoutService {

    private static final Logger LOG = LoggerFactory.getLogger(PaymentCheckoutService.class);
    private static final long RETRY_AFTER_SECONDS = 3;

    private final CheckoutService checkouts;
    private final PayableOrderService orders;
    private final ZeroPayOrderRelease zeroPay;
    private final PaymentStore store;
    private final PaymentGateway gateway;
    private final PaymentProperties properties;
    private final CustomerLinks links;
    private final QuickDishMetrics metrics;
    private final OrderingAvailability ordering;

    PaymentCheckoutService(CheckoutService checkouts, PayableOrderService orders, ZeroPayOrderRelease zeroPay,
            PaymentStore store, PaymentGateway gateway, PaymentProperties properties, CustomerLinks links,
            QuickDishMetrics metrics, OrderingAvailability ordering) {
        this.checkouts = checkouts;
        this.orders = orders;
        this.zeroPay = zeroPay;
        this.store = store;
        this.gateway = gateway;
        this.properties = properties;
        this.links = links;
        this.metrics = metrics;
        this.ordering = ordering;
    }

    /** The outcome for the controller: the response and whether this request created the order. */
    public record Started(CheckoutStart checkout, boolean created) {
    }

    /**
     * @throws ApiProblemException {@code 400}, {@code 404} and {@code 409} from pricing and idempotency (see
     *         {@link CheckoutService#start}); {@code 409} when the order is no longer awaiting payment; {@code 422}
     *         when payment cannot be started for this order
     * @throws ServiceUnavailableException {@code 503} when the provider is unavailable or busy; repeating the same
     *         request is safe
     */
    public Started start(StartCheckoutCommand command) {
        Objects.requireNonNull(command, "command");
        PendingCheckout pending = checkouts.start(command);
        if (pending.awaitingVerification()) {
            return new Started(CheckoutStart.awaitingVerification(pending.publicId(), pending.orderToken(),
                    pending.calculation(), pending.selection(), pending.serviceChargeRateBasisPoints()),
                    !pending.replayed());
        }
        PayableOrder order = orders.freezeForPayment(pending.tenantId(), pending.orderId())
                .orElseThrow(() -> new IllegalStateException("A just-created order cannot be read"));
        return new Started(startPayment(pending, order), !pending.replayed());
    }

    /** Starts or reuses payment for a token-authorized order after its claim decision. */
    public CheckoutStart startExisting(TenantId tenant, UUID orderId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(orderId, "orderId");
        PendingCheckout pending = checkouts.resume(tenant, orderId)
                .orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND,
                        "The requested resource was not found."));
        if (pending.awaitingVerification()) {
            throw new ApiProblemException(HttpStatus.CONFLICT,
                    "The statutory discount claim is still waiting for verification.");
        }
        PayableOrder order = orders.freezeForPayment(tenant, orderId)
                .orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND,
                        "The requested resource was not found."));
        OrderingState state = ordering.state(tenant);
        if (!state.acceptingOrders() && store.findSession(tenant, orderId).isEmpty()) {
            // A paused restaurant refuses this route only when there is nothing to return: without a session this
            // call would have to create one, which is exactly what the pause forbids. A diner who is already at
            // the provider, or who comes back to the tab, keeps their session.
            LOG.info("Payment start refused: ordering is paused orderNumber={}", order.orderNumber());
            throw OrderingAvailability.paused(state.note());
        }
        return startPayment(pending, order);
    }

    private CheckoutStart startPayment(PendingCheckout pending, PayableOrder order) {
        if (order.status() == OrderStatus.CANCELLED) {
            // Checked before anything else, and explicitly rather than through the payment row: a zero-pay order
            // a campaign covered completely has no payment row at all, so the closed-payment branch below would
            // never see it and the zero-pay branch would cheerfully confirm it a second time.
            LOG.info("Checkout refused: the order was cancelled orderNumber={}", order.orderNumber());
            throw OrderRules.orderCancelled();
        }
        if (order.amountDueCentavos() == 0 && order.merchantDiscountCentavos() > 0) {
            // A promotion covered the whole order. PayMongo is never called for it; the order is released on its
            // own frozen zero-pay calculation, and a repeat of this request finds it already confirmed.
            zeroPay.confirm(pending.tenantId(), order.orderId());
            return CheckoutStart.confirmed(order.publicId(), pending.orderToken(), pending.calculation(),
                    pending.selection(), pending.serviceChargeRateBasisPoints());
        }
        if (order.status() != OrderStatus.AWAITING_PAYMENT) {
            LOG.info("Checkout refused: order is not awaiting payment orderNumber={} status={}",
                    order.orderNumber(), order.status());
            throw orderNotPayable();
        }
        if (order.amountDueCentavos() <= 0) {
            LOG.warn("Checkout refused: nothing to pay orderNumber={}", order.orderNumber());
            throw paymentUnavailable();
        }
        HostedCheckoutSession session = obtainSession(pending.tenantId(), order);
        return CheckoutStart.ready(order.publicId(), pending.orderToken(), session.checkoutUrl(),
                pending.calculation(), pending.selection(), pending.serviceChargeRateBasisPoints());
    }

    private HostedCheckoutSession obtainSession(TenantId tenant, PayableOrder order) {
        PaymentProperties.Reservation reservation = properties.reservation();
        long deadline = System.nanoTime() + reservation.maxWait().toNanos();
        while (true) {
            Claim claim = store.claim(tenant, order.orderId(), order.calculationSnapshotId(),
                    order.amountDueCentavos(), gateway.provider(), properties.environment(), reservation.lease());
            switch (claim) {
                case Claim.Existing existing -> {
                    return existing.session();
                }
                case Claim.Reserved reserved -> {
                    return createSession(tenant, order);
                }
                case Claim.Closed closed -> {
                    LOG.info("Checkout refused: payment is closed orderNumber={} paymentStatus={}",
                            order.orderNumber(), closed.status());
                    throw orderNotPayable();
                }
                case Claim.Busy busy -> {
                    if (System.nanoTime() - deadline >= 0) {
                        LOG.warn("Checkout still being prepared by another request orderNumber={}",
                                order.orderNumber());
                        throw busyException();
                    }
                    pause(reservation.pollInterval());
                }
            }
        }
    }

    /** Calls the provider (no transaction open), then stores the session or gives the reservation back. */
    private HostedCheckoutSession createSession(TenantId tenant, PayableOrder order) {
        CreateHostedCheckoutCommand command = toCommand(tenant, order);
        HostedCheckoutSession session;
        try {
            session = gateway.createHostedCheckout(command);
        } catch (PaymentGatewayException e) {
            store.release(tenant, order.orderId(), e.failureCode());
            metrics.paymentStartFailed(e.kind() == PaymentGatewayException.Kind.RETRYABLE ? "timeout" : "provider");
            throw e.kind() == PaymentGatewayException.Kind.RETRYABLE ? busyException() : paymentUnavailable();
        } catch (RuntimeException e) {
            store.release(tenant, order.orderId(), "INTERNAL_ERROR");
            metrics.paymentStartFailed("other");
            throw e;
        }
        Claim stored = store.complete(tenant, order.orderId(), session);
        if (stored instanceof Claim.Existing existing) {
            return existing.session();
        }
        throw orderNotPayable();
    }

    private CreateHostedCheckoutCommand toCommand(TenantId tenant, PayableOrder order) {
        List<Line> lines = order.lines().stream()
                .map(line -> new Line(line.name(), line.description(), line.unitAmountCentavos(), line.quantity()))
                .toList();
        UUID publicId = order.publicId();
        return new CreateHostedCheckoutCommand(tenant, properties.environment(), order.orderId(), publicId,
                order.orderNumber(), order.amountDueCentavos(), lines, links.orderReturnUrl(publicId, false),
                links.orderReturnUrl(publicId, true));
    }

    private static void pause(Duration interval) {
        try {
            Thread.sleep(interval);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw busyException();
        }
    }

    private static ApiProblemException orderNotPayable() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This order is no longer waiting for payment. Check the order status.");
    }

    private static ApiProblemException paymentUnavailable() {
        return new ApiProblemException(HttpStatus.UNPROCESSABLE_CONTENT,
                "Payment could not be started for this order. Ask the restaurant staff for help.");
    }

    private static ServiceUnavailableException busyException() {
        return new ServiceUnavailableException("Payment is temporarily unavailable. Try again in a moment.",
                RETRY_AFTER_SECONDS);
    }
}
