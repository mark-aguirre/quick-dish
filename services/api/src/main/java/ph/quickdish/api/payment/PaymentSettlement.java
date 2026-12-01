package ph.quickdish.api.payment;

import java.time.Clock;
import java.time.Instant;
import org.springframework.stereotype.Component;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.ordering.OrderPaymentRelease;
import ph.quickdish.api.payment.WebhookInboxStore.InboxEvent;
import ph.quickdish.api.promotion.PromotionReservationService;
import ph.quickdish.api.tenant.PaymentEnvironment;

/**
 * Decides what a stored, verified paid event does, and does it. The caller ({@link PaymentWebhookWorker}) runs this in
 * one transaction that also holds the inbox row's lock, so the payment turning PAID, the order turning NEW, its
 * timeline entry, the domain event and the inbox row's outcome commit together or not at all.
 *
 * <p>The payment is looked up by restaurant and id together and locked, so two events about one payment are settled
 * one after the other. First the payment and the event must both belong to the deployment's active payment environment
 * ({@link PaymentProperties#environment()}), otherwise the event fails as {@code ENVIRONMENT_NOT_ACTIVE} (this protects
 * rows stored before the deployment switched between TEST and LIVE). Before anything changes the event is checked
 * against the payment and the order: the session, the environment, the amount and currency, and the order's number and total must all agree. Only a payment that is
 * still {@code PENDING} is released; an event about a payment that is already {@code PAID} is a harmless repeat. A
 * payment in any other state is never released: money was reported for a payment that was closed, which an operator has
 * to look at. No branch here returns {@code PAID} or {@code NEW} for a mismatch.
 *
 * <p>Releasing the order also turns the capacity its merchant promotions were holding into redemptions, in the same
 * transaction, so a paid order and its redemption can never disagree and a repeated event cannot count one twice.
 *
 * <p>A returned {@link Outcome} is final (the worker stores it); an exception means "try again" (the worker rolls
 * back, counts the attempt and schedules a retry).
 */
@Component
class PaymentSettlement {

    /** The recorded result of settling one event. */
    record Outcome(boolean processed, String code) {

        static Outcome processed(String code) {
            return new Outcome(true, code);
        }

        static Outcome failed(String code) {
            return new Outcome(false, code);
        }
    }

    private static final String PROVIDER = "PAYMONGO";
    private static final String CURRENCY = "PHP";

    private final PaymentRepository payments;
    private final OrderPaymentRelease orders;
    private final PromotionReservationService reservations;
    private final PaymentProperties properties;
    private final Clock clock;

    PaymentSettlement(PaymentRepository payments, OrderPaymentRelease orders,
            PromotionReservationService reservations, PaymentProperties properties, Clock clock) {
        this.payments = payments;
        this.orders = orders;
        this.reservations = reservations;
        this.properties = properties;
        this.clock = clock;
    }

    /** Must be called inside a transaction. */
    Outcome settle(InboxEvent event) {
        TenantId tenant = new TenantId(event.restaurantId());
        Payment payment = payments.lockByRestaurantIdAndId(event.restaurantId(), event.paymentId()).orElse(null);
        if (payment == null) {
            return Outcome.failed("PAYMENT_NOT_FOUND");
        }
        // A row stored before the deployment switched between TEST and LIVE must not release anything now.
        PaymentEnvironment active = properties.environment();
        if (payment.getEnvironment() != active || event.environment() != active) {
            return Outcome.failed("ENVIRONMENT_NOT_ACTIVE");
        }
        if (!PROVIDER.equals(payment.getProvider()) || payment.getEnvironment() != event.environment()
                || !event.sessionId().equals(payment.getProviderSessionId())) {
            return Outcome.failed("SESSION_MISMATCH");
        }
        if (event.amountCentavos() == null || event.currency() == null || event.reference() == null) {
            return Outcome.failed("MALFORMED_EVENT");
        }
        if (!CURRENCY.equals(event.currency()) || !CURRENCY.equals(payment.getCurrency())) {
            return Outcome.failed("CURRENCY_MISMATCH");
        }
        if (event.amountCentavos() != payment.getAmountCentavos()) {
            return Outcome.failed("AMOUNT_MISMATCH");
        }
        switch (payment.getStatus()) {
            case PAID -> {
                return Outcome.processed("ALREADY_PAID");
            }
            case PENDING -> {
                // Continue below.
            }
            default -> {
                return Outcome.failed("PAYMENT_NOT_PENDING");
            }
        }
        OrderPaymentRelease.Result result = orders.release(tenant, payment.getOrderId(), event.reference(),
                payment.getAmountCentavos());
        return switch (result) {
            case RELEASED -> {
                Instant paidAt = clock.instant();
                payment.markPaid(event.providerPaymentId(), event.paymentMethod(), paidAt);
                // The order is paid, so the capacity its promotions were holding is now really used. This runs in
                // the same transaction as the release, and a repeated event never reaches it.
                reservations.redeem(tenant, payment.getOrderId(), paidAt);
                yield Outcome.processed("RELEASED");
            }
            case ORDER_NOT_FOUND -> Outcome.failed("ORDER_NOT_FOUND");
            case REFERENCE_MISMATCH -> Outcome.failed("REFERENCE_MISMATCH");
            case AMOUNT_MISMATCH -> Outcome.failed("AMOUNT_MISMATCH");
            case NOT_AWAITING_PAYMENT -> Outcome.failed("ORDER_NOT_AWAITING_PAYMENT");
        };
    }
}
