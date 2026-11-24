package ph.quickdish.api.ordering;

/**
 * Where an order is in its life. A new order is {@link #AWAITING_PAYMENT}: it exists so the payment can refer to it,
 * but it is not an order the kitchen can see. Only a verified payment turns it into {@link #NEW}. The later states
 * are the kitchen workflow. The names are stored as text and constrained by the database.
 */
public enum OrderStatus {
    AWAITING_PAYMENT,
    PAYMENT_FAILED,
    NEW,
    ACCEPTED,
    PREPARING,
    READY,
    COMPLETED
}
