package ph.quickdish.api.payment;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Objects;
import org.springframework.stereotype.Component;
import ph.quickdish.api.common.time.BusinessZone;
import ph.quickdish.api.ordering.OrderActionReason;
import ph.quickdish.api.payment.RefundProperties.Method;

/**
 * The one place that decides what a payment method may have refunded, from {@code quickdish.refund.methods.*}.
 *
 * <p>There is deliberately no gateway method reporting the same thing: a port that answered it would give a
 * provider a second, silent way to widen what this product offers, and a test that wants a method refused
 * configures the property instead, which is the code path a real deployment runs.
 *
 * <p>A payment whose method the provider never reported is refunded under the tightest documented window rather
 * than refused: the stored method is nullable by design, so refusing those would block refunds for a provider-side
 * gap the restaurant cannot fix, and the provider stays the final word on anything our window lets through.
 */
@Component
class RefundPolicy {

    private final RefundProperties properties;

    RefundPolicy(RefundProperties properties) {
        this.properties = properties;
    }

    /** The entry for a stored payment method, falling back for a method that is absent or not in the table. */
    Method forMethod(String paymentMethod) {
        Method configured = paymentMethod == null ? null
                : properties.methods().get(paymentMethod.toLowerCase(Locale.ROOT));
        return configured != null ? configured : properties.methods().get(RefundProperties.FALLBACK_METHOD);
    }

    /** False when this method cannot be refunded at all under the policy. */
    boolean isRefundable(String paymentMethod) {
        return forMethod(paymentMethod).refundable();
    }

    /**
     * True while the payment is young enough to refund: inside its documented window less
     * {@code quickdish.refund.window-margin}, because the provider's clock, not ours, decides whether a refund is
     * too old.
     */
    boolean isWithinWindow(String paymentMethod, Instant paidAt, Instant now) {
        Objects.requireNonNull(paidAt, "paidAt");
        Objects.requireNonNull(now, "now");
        return !paidAt.plus(forMethod(paymentMethod).window().minus(properties.windowMargin())).isBefore(now);
    }

    /**
     * True when a partial refund of this payment is allowed now. One method allows a partial refund only from
     * midnight after the day it was paid, and that boundary is evaluated in the one business time zone this
     * product has; the margin does not apply to it, because the provider states it exactly.
     */
    boolean allowsPartial(String paymentMethod, Instant paidAt, Instant now) {
        Method method = forMethod(paymentMethod);
        if (!method.partial()) {
            return false;
        }
        if (method.partialOnDayOfPayment()) {
            return true;
        }
        LocalDate paidOn = LocalDate.ofInstant(paidAt, BusinessZone.ID);
        return LocalDate.ofInstant(now, BusinessZone.ID).isAfter(paidOn);
    }

    /** Which of the provider's four reason values one of our reason codes is sent as. */
    String providerReason(OrderActionReason reason) {
        return properties.providerReasons().get(reason);
    }
}
