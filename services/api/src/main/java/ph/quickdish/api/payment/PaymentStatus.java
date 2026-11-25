package ph.quickdish.api.payment;

/**
 * Where a payment is in its life. Checkout only ever produces {@link #CREATING} and {@link #PENDING}. {@link #PAID} is written only by the
 * verified-webhook worker; nothing writes {@link #FAILED} or {@link #EXPIRED} yet (PayMongo sends no event when a
 * session expires, and the reconciliation job only leaves notes). No state in this class releases an order to the kitchen by itself.
 */
public enum PaymentStatus {
    /** Reserved. The provider has not given a session yet (the call is in flight, failed or was never made). */
    CREATING,
    /** The provider created a hosted checkout and the customer has not paid (or the payment is unconfirmed). */
    PENDING,
    /** The provider confirmed payment by a verified webhook. */
    PAID,
    /** The provider reported the payment failed. */
    FAILED,
    /** The checkout expired unpaid. */
    EXPIRED
}
