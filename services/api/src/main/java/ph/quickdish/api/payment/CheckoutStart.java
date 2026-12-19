package ph.quickdish.api.payment;

import java.util.UUID;
import ph.quickdish.api.discount.RecordedDiscountSelection;
import ph.quickdish.api.discount.ServiceCharge;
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

    /**
     * @param serviceChargeRateBasisPoints the rate the order snapshotted at creation, zero when the restaurant
     *        charges no service charge
     */
    public static CheckoutStart ready(UUID publicId, String token, String url, StatutoryCalculation calculation,
            RecordedDiscountSelection selection, int serviceChargeRateBasisPoints) {
        return start(State.READY_FOR_PAYMENT, publicId, token, url, calculation, selection,
                serviceChargeRateBasisPoints);
    }

    public static CheckoutStart awaitingVerification(UUID publicId, String token,
            StatutoryCalculation calculation, RecordedDiscountSelection selection,
            int serviceChargeRateBasisPoints) {
        return start(State.AWAITING_VERIFICATION, publicId, token, null, calculation, selection,
                serviceChargeRateBasisPoints);
    }

    /** A zero-pay order: no provider session exists and none will be created. */
    public static CheckoutStart confirmed(UUID publicId, String token, StatutoryCalculation calculation,
            RecordedDiscountSelection selection, int serviceChargeRateBasisPoints) {
        return start(State.ORDER_CONFIRMED, publicId, token, null, calculation, selection,
                serviceChargeRateBasisPoints);
    }

    /**
     * The one place the diner-facing amount is assembled: the food and drink payable plus the service charge on
     * it. Every state goes through it, so none of the three can state a different total from the others.
     */
    private static CheckoutStart start(State state, UUID publicId, String token, String url,
            StatutoryCalculation calculation, RecordedDiscountSelection selection, int rateBasisPoints) {
        Calculation amounts = Calculation.from(calculation, selection, rateBasisPoints);
        return new CheckoutStart(state, publicId, token, url, amounts.amountDueCentavos(), "PHP", amounts);
    }

    /**
     * Public-safe calculation components; claim evidence is intentionally absent.
     *
     * @param serviceChargeCentavos the service charge on {@code payableCentavos}; the statutory layer never
     *        reaches it, and a promotion or a statutory discount reduces it only by reducing that payable
     * @param amountDueCentavos {@code payableCentavos + serviceChargeCentavos}: what the diner pays
     * @param selection which of the two alternative benefits this calculation granted, or null when the order
     *        carries no claim
     */
    public record Calculation(long grossCentavos, long merchantDiscountCentavos, long postPromotionGrossCentavos,
            long eligibleGrossCentavos, long eligibleBaseCentavos, long vatExemptCentavos, long discountCentavos,
            long nonEligibleCentavos, long payableCentavos, int serviceChargeRateBasisPoints,
            long serviceChargeCentavos, long amountDueCentavos, RecordedDiscountSelection selection) {

        /**
         * The one place this amount block is assembled. The staff order-entry answer reuses it rather than
         * restating thirteen fields: a counter order of a cart is priced exactly as a QR order of it, so the two
         * responses must not be able to describe that pricing differently.
         */
        public static Calculation from(StatutoryCalculation value, RecordedDiscountSelection selection,
                int rateBasisPoints) {
            long serviceCharge = ServiceCharge.on(value.payableCentavos(), rateBasisPoints);
            return new Calculation(value.grossCentavos(), value.merchantDiscountCentavos(),
                    value.postPromotionGrossCentavos(), value.eligibleGrossCentavos(),
                    value.eligibleBaseCentavos(), value.vatExemptCentavos(), value.discountCentavos(),
                    value.nonEligibleCentavos(), value.payableCentavos(), rateBasisPoints, serviceCharge,
                    Math.addExact(value.payableCentavos(), serviceCharge), selection);
        }
    }

    /** Omits the token and URL so neither reaches logs. */
    @Override
    public String toString() {
        return "CheckoutStart[state=%s, orderPublicId=%s, amountCentavos=%d, currency=%s]"
                .formatted(state, orderPublicId, amountCentavos, currency);
    }
}
