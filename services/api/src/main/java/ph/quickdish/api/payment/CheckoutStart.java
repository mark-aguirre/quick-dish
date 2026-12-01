package ph.quickdish.api.payment;

import java.util.UUID;
import ph.quickdish.api.discount.StatutoryCalculation;

/** Discriminated result of creating an order and, when allowed, its hosted payment session. */
public record CheckoutStart(
        State state,
        UUID orderPublicId,
        String orderAccessToken,
        String checkoutUrl,
        long amountCentavos,
        String currency,
        Calculation calculation) {

    public enum State {
        READY_FOR_PAYMENT,
        AWAITING_VERIFICATION,
        /** A merchant promotion left nothing to pay; the order is already with the kitchen. */
        ORDER_CONFIRMED
    }

    public static CheckoutStart ready(UUID publicId, String token, String url, StatutoryCalculation calculation) {
        return new CheckoutStart(State.READY_FOR_PAYMENT, publicId, token, url, calculation.payableCentavos(),
                "PHP", Calculation.from(calculation));
    }

    public static CheckoutStart awaitingVerification(UUID publicId, String token, StatutoryCalculation calculation) {
        return new CheckoutStart(State.AWAITING_VERIFICATION, publicId, token, null,
                calculation.payableCentavos(), "PHP", Calculation.from(calculation));
    }

    /** A zero-pay order: no provider session exists and none will be created. */
    public static CheckoutStart confirmed(UUID publicId, String token, StatutoryCalculation calculation) {
        return new CheckoutStart(State.ORDER_CONFIRMED, publicId, token, null, calculation.payableCentavos(),
                "PHP", Calculation.from(calculation));
    }

    /** Public-safe calculation components; claim evidence is intentionally absent. */
    public record Calculation(long grossCentavos, long merchantDiscountCentavos, long postPromotionGrossCentavos,
            long eligibleGrossCentavos, long eligibleBaseCentavos, long vatExemptCentavos, long discountCentavos,
            long nonEligibleCentavos, long payableCentavos) {
        static Calculation from(StatutoryCalculation value) {
            return new Calculation(value.grossCentavos(), value.merchantDiscountCentavos(),
                    value.postPromotionGrossCentavos(), value.eligibleGrossCentavos(),
                    value.eligibleBaseCentavos(), value.vatExemptCentavos(), value.discountCentavos(),
                    value.nonEligibleCentavos(), value.payableCentavos());
        }
    }

    /** Omits the token and URL so neither reaches logs. */
    @Override
    public String toString() {
        return "CheckoutStart[state=%s, orderPublicId=%s, amountCentavos=%d, currency=%s]"
                .formatted(state, orderPublicId, amountCentavos, currency);
    }
}
