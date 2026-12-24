package ph.quickdish.api.payment;

import java.time.Duration;
import java.time.Instant;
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
import ph.quickdish.api.discount.StatutoryClaimStatus;
import ph.quickdish.api.discount.StatutoryDiscountService;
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
import ph.quickdish.api.tab.TabPaymentRelease;
import ph.quickdish.api.tab.TabQuery;
import ph.quickdish.api.tab.TabShareFacts;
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
    private final TabQuery tabs;
    private final TabPaymentRelease tabRelease;
    private final StatutoryDiscountService discounts;

    PaymentCheckoutService(CheckoutService checkouts, PayableOrderService orders, ZeroPayOrderRelease zeroPay,
            PaymentStore store, PaymentGateway gateway, PaymentProperties properties, CustomerLinks links,
            QuickDishMetrics metrics, OrderingAvailability ordering, TabQuery tabs,
            TabPaymentRelease tabRelease, StatutoryDiscountService discounts) {
        this.tabs = tabs;
        this.tabRelease = tabRelease;
        this.discounts = discounts;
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

    /**
     * Opens the hosted checkout for one share of a tab. The share is paid as its own PayMongo payment through the
     * existing gateway, webhook inbox, reconciliation pass and expiry pass, so two diners paying two shares at the
     * same moment never contend: each has its own payment row, its own provider session and its own lease.
     *
     * <p>Nothing about the tab changes here. The share is marked {@code PAYING} so the console and the other
     * diners can see that someone is settling it, but only a verified webhook marks it paid and only the paid
     * shares adding up closes the bill.
     *
     * <p>The provider is sent the share's own payment reference and one aggregate line naming the bill, never the
     * dishes: a share's lines are a portion of several rounds and a line list of portions would not add up to the
     * amount being charged.
     *
     * @throws ApiProblemException {@code 404} when this restaurant has no such share, {@code 409} when the share
     *         can no longer be paid, {@code 422} when payment cannot be started, {@code 423} when ordering is
     *         paused and the share has no session yet
     * @throws ServiceUnavailableException {@code 503} when the provider is unavailable or busy; repeating is safe
     */
    public TabShareCheckout startShare(TenantId tenant, UUID shareId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(shareId, "shareId");
        TabShareFacts share = tabs.findShare(tenant, shareId).orElseThrow(() -> new ApiProblemException(
                HttpStatus.NOT_FOUND, "The requested resource was not found."));
        if (!share.status().isPayable()) {
            LOG.info("Share payment refused: the share is {}", share.status());
            throw shareNotPayable();
        }
        if (share.calculationSnapshotId() == null) {
            throw new IllegalStateException("A planned share has no calculation to charge");
        }
        if (share.claimId() != null && awaitingVerification(tenant, shareId)) {
            // The same gate a claimed order has: the evidence is reviewed before the money is taken, so the
            // diner is told to wait rather than charged an amount a rejection would change.
            return new TabShareCheckout(CheckoutStart.State.AWAITING_VERIFICATION, shareId, null,
                    share.amountDueCentavos());
        }
        OrderingState state = ordering.state(tenant);
        if (!state.acceptingOrders() && store.findShareSession(tenant, shareId).isEmpty()) {
            LOG.info("Share payment refused: ordering is paused");
            throw OrderingAvailability.paused(state.note());
        }
        if (share.amountDueCentavos() == 0 && share.merchantDiscountCentavos() > 0) {
            // A promotion covered this share completely. PayMongo is never called for it and no payment row is
            // created, because the amount check would refuse a zero one; the share settles on its own calculation.
            tabRelease.confirmFree(tenant, shareId, share.paymentReference());
            return new TabShareCheckout(CheckoutStart.State.ORDER_CONFIRMED, shareId, null, 0);
        }
        if (share.amountDueCentavos() <= 0) {
            LOG.warn("Share payment refused: nothing to pay shareIndex={}", share.shareIndex());
            throw paymentUnavailable();
        }
        HostedCheckoutSession session = obtainShareSession(tenant, share);
        if (!tabRelease.markPaying(tenant, shareId)) {
            throw shareNotPayable();
        }
        return new TabShareCheckout(CheckoutStart.State.READY_FOR_PAYMENT, shareId, session.checkoutUrl(),
                share.amountDueCentavos());
    }

    /** What one share's checkout answers: a state, the share, the hosted page when there is one, and the amount. */
    public record TabShareCheckout(CheckoutStart.State state, UUID shareId, String checkoutUrl,
            long amountCentavos) {
    }

    /**
     * The hosted checkout one allocation of a split bill opened.
     *
     * @param checkoutUrl a capability: it is never logged and never answered by any query but the one that made it
     */
    public record AllocationCheckout(UUID paymentId, long amountCentavos, String checkoutUrl, Instant expiresAt) {
    }

    /**
     * Opens a hosted checkout for part of one bill, which is the same provider request a whole bill uses with a
     * smaller integer amount in it: {@code line_items[].amount} is centavos, and nothing about the body, the
     * headers or the response parsing differs. No new provider endpoint, request field or status reading is
     * introduced, and the subject stays unsettled until that allocation's own verified webhook arrives, because
     * the provider is the authority on whether it was paid.
     *
     * <p>A subject may hold only one live session at a time, which the narrowed
     * {@code payments_restaurant_order_key} and {@code payments_restaurant_share_key} enforce at the database and
     * {@link PaymentStore#claimAllocation} states in its guard. A second one is {@code 409 payment-in-progress}.
     *
     * <p>Like every other provider path it runs with no transaction open.
     *
     * @param lineName what the provider shows the customer: the bill, never the dishes, because an allocation is
     *        a portion of a bill and a line list of portions would not add up to the amount being charged
     * @throws ApiProblemException {@code 409 payment-in-progress} when a session is already open for this bill,
     *         {@code 422} when payment cannot be started
     * @throws ServiceUnavailableException {@code 503} when the provider is unavailable or busy; repeating is safe
     */
    public AllocationCheckout startAllocation(AllocationSubject subject, long amountCentavos,
            UUID clientRequestId, String lineName) {
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(clientRequestId, "clientRequestId");
        PaymentProperties.Reservation reservation = properties.reservation();
        long deadline = System.nanoTime() + reservation.maxWait().toNanos();
        while (true) {
            Claim claim = store.claimAllocation(subject.tenant(), subject.orderId(), subject.tabId(),
                    subject.shareId(), subject.calculationSnapshotId(), amountCentavos, clientRequestId,
                    gateway.provider(), properties.environment(), reservation.lease());
            switch (claim) {
                case Claim.Existing existing -> {
                    return answer(subject, existing.session(), amountCentavos);
                }
                case Claim.Reserved reserved -> {
                    return answer(subject, createAllocationSession(subject, amountCentavos, lineName),
                            amountCentavos);
                }
                case Claim.Closed closed -> {
                    LOG.info("An allocation was refused: the payment is closed paymentStatus={}", closed.status());
                    throw paymentUnavailable();
                }
                case Claim.Busy busy -> {
                    if (System.nanoTime() - deadline >= 0) {
                        LOG.info("An allocation was refused: this bill already has a live checkout");
                        throw CashRules.paymentInProgress();
                    }
                    pause(reservation.pollInterval());
                }
            }
        }
    }

    /**
     * The bill an allocation settles, as the allocation path needs it. Exactly one of {@code orderId} and
     * {@code shareId} is set, which is what the settlement row and the payment row both say.
     *
     * @param reference the restaurant's own reference for the bill: an order number, or a share's payment
     *        reference. It is the number the provider reports back, which the webhook settler compares
     */
    public record AllocationSubject(TenantId tenant, UUID orderId, UUID tabId, UUID shareId,
            UUID calculationSnapshotId, UUID publicId, String reference) {

        public AllocationSubject {
            Objects.requireNonNull(tenant, "tenant");
            Objects.requireNonNull(reference, "reference");
            if ((orderId == null) == (shareId == null)) {
                throw new IllegalArgumentException("An allocation settles exactly one order or one share");
            }
        }

        UUID subjectId() {
            return orderId != null ? orderId : shareId;
        }
    }

    private AllocationCheckout answer(AllocationSubject subject, HostedCheckoutSession session,
            long amountCentavos) {
        UUID paymentId = store.findPaymentIdOfSession(subject.tenant(), session.providerSessionId())
                .orElseThrow(() -> new IllegalStateException("The payment of a stored session disappeared"));
        return new AllocationCheckout(paymentId, amountCentavos, session.checkoutUrl(), session.expiresAt());
    }

    private HostedCheckoutSession createAllocationSession(AllocationSubject subject, long amountCentavos,
            String lineName) {
        CreateHostedCheckoutCommand command = new CreateHostedCheckoutCommand(subject.tenant(),
                properties.environment(), subject.subjectId(), subject.publicId(), subject.reference(),
                amountCentavos, List.of(new Line(lineName, null, amountCentavos, 1)),
                subject.orderId() != null ? links.orderReturnUrl(subject.publicId(), false)
                        : links.tabShareReturnUrl(subject.shareId(), false),
                subject.orderId() != null ? links.orderReturnUrl(subject.publicId(), true)
                        : links.tabShareReturnUrl(subject.shareId(), true));
        HostedCheckoutSession session;
        try {
            session = gateway.createHostedCheckout(command);
        } catch (PaymentGatewayException e) {
            store.releaseAllocation(subject.tenant(), subject.orderId(), subject.shareId(), e.failureCode());
            metrics.paymentStartFailed(e.kind() == PaymentGatewayException.Kind.RETRYABLE ? "timeout" : "provider");
            throw e.kind() == PaymentGatewayException.Kind.RETRYABLE ? busyException() : paymentUnavailable();
        } catch (RuntimeException e) {
            store.releaseAllocation(subject.tenant(), subject.orderId(), subject.shareId(), "INTERNAL_ERROR");
            metrics.paymentStartFailed("other");
            throw e;
        }
        Claim stored = subject.orderId() != null
                ? store.complete(subject.tenant(), subject.orderId(), session)
                : store.completeShare(subject.tenant(), subject.shareId(), session);
        if (stored instanceof Claim.Existing existing) {
            return existing.session();
        }
        throw paymentUnavailable();
    }

    private boolean awaitingVerification(TenantId tenant, UUID shareId) {
        return discounts.findForShare(tenant, shareId)
                .filter(claim -> claim.status() == StatutoryClaimStatus.PENDING)
                .isPresent();
    }

    private HostedCheckoutSession obtainShareSession(TenantId tenant, TabShareFacts share) {
        PaymentProperties.Reservation reservation = properties.reservation();
        long deadline = System.nanoTime() + reservation.maxWait().toNanos();
        while (true) {
            Claim claim = store.claimShare(tenant, share.tabId(), share.shareId(),
                    share.calculationSnapshotId(), share.amountDueCentavos(), gateway.provider(),
                    properties.environment(), reservation.lease());
            switch (claim) {
                case Claim.Existing existing -> {
                    return existing.session();
                }
                case Claim.Reserved reserved -> {
                    return createShareSession(tenant, share);
                }
                case Claim.Closed closed -> {
                    LOG.info("Share payment refused: payment is closed paymentStatus={}", closed.status());
                    throw shareNotPayable();
                }
                case Claim.Busy busy -> {
                    if (System.nanoTime() - deadline >= 0) {
                        LOG.warn("Share checkout still being prepared by another request shareIndex={}",
                                share.shareIndex());
                        throw busyException();
                    }
                    pause(reservation.pollInterval());
                }
            }
        }
    }

    private HostedCheckoutSession createShareSession(TenantId tenant, TabShareFacts share) {
        CreateHostedCheckoutCommand command = new CreateHostedCheckoutCommand(tenant, properties.environment(),
                share.shareId(), share.shareId(), share.paymentReference(), share.amountDueCentavos(),
                List.of(new Line(share.providerLineName(), null, share.amountDueCentavos(), 1)),
                links.tabShareReturnUrl(share.shareId(), false), links.tabShareReturnUrl(share.shareId(), true));
        HostedCheckoutSession session;
        try {
            session = gateway.createHostedCheckout(command);
        } catch (PaymentGatewayException e) {
            store.releaseShare(tenant, share.shareId(), e.failureCode());
            metrics.paymentStartFailed(e.kind() == PaymentGatewayException.Kind.RETRYABLE ? "timeout" : "provider");
            throw e.kind() == PaymentGatewayException.Kind.RETRYABLE ? busyException() : paymentUnavailable();
        } catch (RuntimeException e) {
            store.releaseShare(tenant, share.shareId(), "INTERNAL_ERROR");
            metrics.paymentStartFailed("other");
            throw e;
        }
        Claim stored = store.completeShare(tenant, share.shareId(), session);
        if (stored instanceof Claim.Existing existing) {
            return existing.session();
        }
        throw shareNotPayable();
    }

    private static ApiProblemException shareNotPayable() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This share can no longer be paid. Refresh the bill.", "tab-share-not-payable");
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
