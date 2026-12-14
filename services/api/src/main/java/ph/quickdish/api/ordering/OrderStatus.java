package ph.quickdish.api.ordering;

import java.util.Optional;

/**
 * Where an order is in its life. A new order is {@link #AWAITING_PAYMENT}: it exists so the payment can refer to it,
 * but it is not an order the kitchen can see. Only a verified payment turns it into {@link #NEW}. The later states
 * are the kitchen workflow. New orders follow {@code NEW -> PREPARING -> COMPLETED}. The historical
 * {@link #ACCEPTED} and {@link #READY} states remain readable and may move directly to {@link #COMPLETED}, so orders
 * active during deployment are not stranded. The names are stored as text and constrained by the database.
 *
 * <p>{@link #CANCELLED} is the restaurant's own ending: an administrator decided the order will not be served. It
 * answers "will the kitchen make this?" and says nothing about money, which the order's refunds answer instead.
 */
public enum OrderStatus {
    AWAITING_PAYMENT,
    PAYMENT_FAILED,
    NEW,
    ACCEPTED,
    PREPARING,
    READY,
    COMPLETED,
    CANCELLED;

    /**
     * The one state the kitchen may move an order to from this one, or empty when it may not move it at all (an
     * unpaid, failed or cancelled order, and a completed one).
     */
    public Optional<OrderStatus> kitchenSuccessor() {
        return switch (this) {
            case NEW -> Optional.of(PREPARING);
            case ACCEPTED, PREPARING, READY -> Optional.of(COMPLETED);
            case AWAITING_PAYMENT, PAYMENT_FAILED, COMPLETED, CANCELLED -> Optional.empty();
        };
    }

    /** True for the states the kitchen board shows: paid and not yet completed. */
    public boolean isOnKitchenBoard() {
        return this == NEW || this == ACCEPTED || this == PREPARING || this == READY;
    }

    /**
     * True for the states a staff cancel may act on. A completed order is not one of them: the food was handed
     * over, and saying otherwise in the data would be a lie. Refunding it is still allowed.
     */
    public boolean isCancellable() {
        return this == AWAITING_PAYMENT || this == NEW || this == ACCEPTED || this == PREPARING || this == READY;
    }
}
