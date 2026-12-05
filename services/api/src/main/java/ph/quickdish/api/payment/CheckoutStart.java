package ph.quickdish.api.payment;

import java.util.UUID;
import ph.quickdish.api.discount.RecordedDiscountSelection;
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

    public static CheckoutStart ready(UUID publicId, String token, String url, StatutoryCalculation calculation,
            RecordedDiscountSelection selection) {
        return new CheckoutStart(State.READY_FOR_PAYMENT, publicId, token, url, calculation.payableCentavos(),
                "PHP", Calculation.from(calculation, selection));
    }

    public static CheckoutStart awaitingVerification(UUID publicId, String token,
            StatutoryCalculation calculation, RecordedDiscountSelection selection) {
        return new CheckoutStart(State.AWAITING_VERIFICATION, publicId, token, null,
                calculation.payableCentavos(), "PHP", Calculation.from(calculation, selection));
    }

    /** A zero-pay order: no provider session exists and none will be created. */
    public static CheckoutStart confirmed(UUID publicId, String token, StatutoryCalculation calculation,
            RecordedDiscountSelection selection) {
        return new CheckoutStart(State.ORDER_CONFIRMED, publicId, token, null, calculation.payableCentavos(),
                "PHP", Calculation.from(calculation, selection));
    }

    /**
     * Public-safe calculation components; claim evidence is intentionally absent.
     *
     * @param selection which of the two alternative benefits this calculation granted, or null when the order
     *        carries no claim
     */
    public record Calculation(long grossCentavos, long merchantDiscountCentavos, long postPromotionGrossCentavos,
            long eligibleGrossCentavos, long eligibleBaseCentavos, long vatExemptCentavos, long discountCentavos,
            long nonEligibleCentavos, long payableCentavos, RecordedDiscountSelection selection) {
        static Calculation from(StatutoryCalculation value, RecordedDiscountSelection selection) {
            return new Calculation(value.grossCentavos(), value.merchantDiscountCentavos(),
                    value.postPromotionGrossCentavos(), value.eligibleGrossCentavos(),
                    value.eligibleBaseCentavos(), value.vatExemptCentavos(), value.discountCentavos(),
                    value.nonEligibleCentavos(), value.payableCentavos(), selection);
        }
    }

    /** Omits the token and URL so neither reaches logs. */
    @Override
    public String toString() {
        return "CheckoutStart[state=%s, orderPublicId=%s, amountCentavos=%d, currency=%s]"
                .formatted(state, orderPublicId, amountCentavos, currency);
    }
}
