package ph.quickdish.api.ordering;

import java.util.Optional;

/**
 * How far one destination's work on an order has got. It is deliberately shorter than {@link OrderStatus}: a
 * ticket only ever walks {@code NEW -> PREPARING -> COMPLETED}, which is the two taps a cook makes, and
 * {@link #CANCELLED} is what cancelling the order does to the work that was still open.
 *
 * <p>The historical {@code ACCEPTED} and {@code READY} order states have no ticket equivalent on purpose: the
 * orders that still carry them were given a ticket reading {@code PREPARING} when routing was deployed, so a cook
 * finishes them with the one tap they had left.
 */
public enum TicketStatus {
    NEW,
    PREPARING,
    COMPLETED,
    CANCELLED;

    /** The one state a cook may move this ticket to, or empty when there is nothing left to tap. */
    public Optional<TicketStatus> successor() {
        return switch (this) {
            case NEW -> Optional.of(PREPARING);
            case PREPARING -> Optional.of(COMPLETED);
            case COMPLETED, CANCELLED -> Optional.empty();
        };
    }

    /** True while the work is still a cook's to do, which is what makes a station's board non-empty. */
    public boolean isOpen() {
        return this == NEW || this == PREPARING;
    }
}
