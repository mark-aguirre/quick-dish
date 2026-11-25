package ph.quickdish.api.ordering;

import java.util.Optional;

/**
 * Where an order is in its life. A new order is {@link #AWAITING_PAYMENT}: it exists so the payment can refer to it,
 * but it is not an order the kitchen can see. Only a verified payment turns it into {@link #NEW}. The later states
 * are the kitchen workflow, and the only legal path through them is
 * {@code NEW -> ACCEPTED -> PREPARING -> READY -> COMPLETED}: one step forward at a time, never a skip, a repeat or a
 * step back. The names are stored as text and constrained by the database.
 */
public enum OrderStatus {
    AWAITING_PAYMENT,
    PAYMENT_FAILED,
    NEW,
    ACCEPTED,
    PREPARING,
    READY,
    COMPLETED;

    /**
     * The one state the kitchen may move an order to from this one, or empty when it may not move it at all (an
     * unpaid or failed order, and a completed one).
     */
    public Optional<OrderStatus> kitchenSuccessor() {
        return switch (this) {
            case NEW -> Optional.of(ACCEPTED);
            case ACCEPTED -> Optional.of(PREPARING);
            case PREPARING -> Optional.of(READY);
            case READY -> Optional.of(COMPLETED);
            case AWAITING_PAYMENT, PAYMENT_FAILED, COMPLETED -> Optional.empty();
        };
    }

    /** True for the states the kitchen board shows: paid and not yet completed. */
    public boolean isOnKitchenBoard() {
        return this == NEW || this == ACCEPTED || this == PREPARING || this == READY;
    }
}
