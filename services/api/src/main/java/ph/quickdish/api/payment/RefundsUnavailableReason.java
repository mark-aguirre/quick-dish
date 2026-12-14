package ph.quickdish.api.payment;

/**
 * Why an order's payment cannot be refunded through this product at all, as opposed to how much of it is left.
 * Derived, never stored, and null in every ordinary case.
 *
 * <p>It exists because {@code refundableCentavos} is otherwise the only signal a console has, and in both of these
 * states that number is not something to offer a staff member.
 */
public enum RefundsUnavailableReason {
    /**
     * The payment was refunded in the provider's own dashboard. The counters here can only know this product's own
     * refunds, so the remaining amount is unknowable and the provider is the binding limit instead.
     */
    EXTERNAL_REFUND,
    /** The paid event carried no provider payment id, so there is nothing to address a refund to. */
    NO_PROVIDER_PAYMENT_ID
}
