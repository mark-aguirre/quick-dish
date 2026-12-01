package ph.quickdish.api.payment;

/**
 * What a provider says became of a hosted checkout session the deployment asked it to close. Only {@link #EXPIRED}
 * is a confirmation that the session can never be paid; everything else means the customer may still be paying, so
 * whatever the order holds must be kept.
 */
public enum HostedCheckoutExpiry {
    /** The provider confirmed the session is closed unpaid. */
    EXPIRED,
    /** The session was already paid; the verified webhook decides what that payment does. */
    PAID,
    /** The session is still payable or the provider would not say; nothing may be given up. */
    ONGOING
}
