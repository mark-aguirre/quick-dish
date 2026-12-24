package ph.quickdish.api.payment;

import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.common.web.TooManyRequestsException;

/**
 * Every deliberate refusal of a refund, each carrying the stable problem code a console branches on. They live
 * here rather than beside the order refusals because the eligibility list runs in {@link RefundService}, and the
 * order-shaped refusals it also raises are the three public ones on {@code OrderRules}.
 *
 * <p>No message repeats a rejected value, names a provider identifier, or says anything about another order,
 * another restaurant or another caller. The one number a message does state is the caller's own refundable
 * amount, which is the restaurant's own money.
 */
final class RefundRules {

    /** The provider's documented minimum: a refund of 1 to 99 centavos could never have been sent. */
    static final long PROVIDER_MINIMUM_CENTAVOS = 100;

    private RefundRules() {
    }

    static ApiProblemException invalid(String message) {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, message);
    }

    /**
     * A cancel was asked for an unpaid order whose payment arrived meanwhile. Nothing was changed: the money is
     * the restaurant's to refund, which is a different act with a different remedy.
     */
    static ApiProblemException orderAlreadyPaid() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This order was paid just now, so it can't be cancelled without a refund. Refund it instead.",
                "order-already-paid");
    }

    /**
     * The provider would not confirm the checkout session is closed, so nothing was changed: a session it still
     * reports as payable may be paid a second later, and that payment must still be able to release its order.
     */
    static ApiProblemException orderPaymentLive() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This order is still being paid. Try again in a moment.", "order-payment-live");
    }

    /** A refund was asked for an order with no confirmed payment; a cancel is the remedy instead. */
    static ApiProblemException orderNotPaid() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This order has no confirmed payment. Cancel it instead.", "order-not-paid");
    }

    /**
     * The payment cannot be refunded through this product at all: it is paid but carries no provider payment id,
     * it was refunded outside QuickDish, or it belongs to the other payment environment. In all three the
     * remaining amount is not something to offer a staff member.
     */
    static ApiProblemException refundUnavailable() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This payment cannot be refunded here. Check your PayMongo dashboard.", "refund-unavailable");
    }

    /**
     * The order's stored discount selection is missing, so what the diner was charged cannot be reproduced and no
     * refund amount can be computed honestly. Nothing is written and the provider is never reached.
     */
    static ApiProblemException refundCalculationUnavailable() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "We can't work out this order's refund. Ask your administrator to contact support.",
                "refund-calculation-unavailable");
    }

    /** The payment is older than the configured window for its method. */
    static ApiProblemException refundWindowClosed() {
        return new ApiProblemException(HttpStatus.CONFLICT, "This payment is too old to refund.",
                "refund-window-closed");
    }

    /** The method cannot be refunded under the capability policy. */
    static ApiProblemException refundNotSupportedForMethod() {
        return new ApiProblemException(HttpStatus.CONFLICT, "This payment method can't be refunded.",
                "refund-not-supported-for-method");
    }

    /** The method allows full refunds only, or allows partial ones only from the day after payment. */
    static ApiProblemException partialRefundNotSupportedForMethod(String clientMessage) {
        return new ApiProblemException(HttpStatus.CONFLICT, clientMessage,
                "partial-refund-not-supported-for-method");
    }

    /** The order already has refunds of the other mode, whose definition of "what remains" is a different one. */
    static ApiProblemException refundModeConflict(String clientMessage) {
        return new ApiProblemException(HttpStatus.CONFLICT, clientMessage, "refund-mode-conflict");
    }

    /**
     * The bill was settled by more than one tender, so "refund this bill" does not name an amount: every refund
     * targets one payment, and its ceiling is that tender's own amount less what it has already given back. The
     * console names the tender; this refuses the request that does not.
     */
    static ApiProblemException allocationRequired() {
        return allocationRequired("This bill was paid with more than one tender. "
                + "Choose which tender to refund.");
    }

    /** The same refusal with the sentence that fits the act, which for a cancel is not "choose a tender". */
    static ApiProblemException allocationRequired(String message) {
        return new ApiProblemException(HttpStatus.CONFLICT, message, "refund-allocation-required");
    }

    /** More than what is left to refund. The sentence states the real number, which is the caller's own money. */
    static ApiProblemException refundExceedsRefundable(long refundableCentavos) {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "You can only refund up to %s.".formatted(pesos(refundableCentavos)), "refund-exceeds-refundable");
    }

    /**
     * The order's charged payable or gross is above the configured arithmetic guard, so the exact proration of a
     * refund's components could overflow. Nothing is computed and nothing is written: it is an operator's case.
     */
    static ApiProblemException refundOrderTooLarge() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This order is too large to refund here. Ask your administrator to contact support.",
                "refund-order-too-large");
    }

    /** A line id is not this order's, or the quantity exceeds what is left on it. The id is never echoed. */
    static ApiProblemException refundLineUnknown() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "One of those items is no longer refundable. Refresh the order and try again.",
                "refund-line-unknown");
    }

    /**
     * Another refund of this payment is still waiting. The provider refuses concurrent refunds of one payment, so
     * refusing first turns a rejection that would leave a failed row into a sentence and no row at all.
     */
    static ApiProblemException refundInProgress() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "A refund for this order is still being processed. Wait for it to finish.", "refund-in-progress");
    }

    /** The computed amount is between 1 and 99 centavos, which the provider's documented minimum forbids. */
    static ApiProblemException refundBelowProviderMinimum() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "A refund has to be at least %s. Refund more items or cancel the order."
                        .formatted(pesos(PROVIDER_MINIMUM_CENTAVOS)), "refund-below-provider-minimum");
    }

    /** The provider refused the refund; the row is failed and another refund may be created. */
    static ApiProblemException refundProviderRejected() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "PayMongo refused this refund. Nothing was sent back to the diner.", "refund-provider-rejected");
    }

    /**
     * The caller key was already used for a different order. The sentence is the one the checkout path already
     * uses; only the code is new, because the established refusal carries none and renders as the status slug.
     */
    static ApiProblemException requestKeyReused() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This request key was already used for a different request.", "request-key-reused");
    }

    /** A money-action cap is exhausted. It says nothing about which cap, how much is left, or any other order. */
    static TooManyRequestsException rateLimited(long retryAfterSeconds) {
        return new TooManyRequestsException("That's too many refunds for now. Try again later.", retryAfterSeconds,
                "refund-rate-limited");
    }

    /** Whole pesos and centavos with the peso sign, for the one amount a refusal is allowed to state. */
    private static String pesos(long centavos) {
        return "\u20b1%d.%02d".formatted(centavos / 100, Math.abs(centavos % 100));
    }
}
