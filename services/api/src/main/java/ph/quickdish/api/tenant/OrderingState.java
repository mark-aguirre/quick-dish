package ph.quickdish.api.tenant;

import java.time.Instant;

/**
 * Whether one restaurant is taking new orders, and what to tell a diner if it is not.
 *
 * @param acceptingOrders false while the restaurant has paused new orders
 * @param pausedAt when ordering was paused, or null while it is open
 * @param note the restaurant's own diner-facing message, or null for the default one
 * @param updatedAt when the restaurant row last changed
 */
public record OrderingState(boolean acceptingOrders, Instant pausedAt, String note, Instant updatedAt) {

    /** The state of a restaurant that is taking orders, used when there is nothing stored to say otherwise. */
    static OrderingState accepting(Instant updatedAt) {
        return new OrderingState(true, null, null, updatedAt);
    }
}
