package ph.quickdish.api.ordering;

import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.tenant.OrderingAvailability;

/**
 * The limits of an order and the client-readable failures of ordering. Messages never repeat a rejected value and
 * never say which of several possible reasons applied when that would disclose another restaurant's data.
 */
public final class OrderRules {

    static final int MIN_QUANTITY = 1;
    static final int MAX_QUANTITY = 99;
    static final int NOTE_MAX = 500;
    /** A staff member's own note on an act, which is shorter than a line's note and goes on a trail row. */
    static final int ACTION_NOTE_MAX = 280;
    static final int MAX_LINES = 50;
    static final int MAX_OPTIONS_PER_LINE = 100;

    private OrderRules() {
    }

    static ApiProblemException invalid(String message) {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, message);
    }

    /**
     * The menu no longer matches what the customer ordered: an item or option is unknown, switched off, deleted or
     * belongs to another restaurant. All of these look the same, so a customer cannot probe another menu.
     */
    static ApiProblemException menuChanged() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "An item or option in your order is no longer available. Refresh the menu and try again.");
    }

    /** The table (or its restaurant) was switched off between the customer's scan and the order being stored. */
    static ApiProblemException tableUnavailable() {
        return new ApiProblemException(HttpStatus.NOT_FOUND, "The requested resource was not found.");
    }

    /**
     * No such order for the signed-in restaurant. An order of another restaurant and an id that does not exist look
     * exactly alike.
     */
    static ApiProblemException orderNotFound() {
        return new ApiProblemException(HttpStatus.NOT_FOUND, "The requested resource was not found.");
    }

    /**
     * Someone else changed the order since the caller read it. Public because the money side raises the same
     * order-shaped refusal from another feature package.
     */
    public static ApiProblemException orderChanged() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "The order was changed since you loaded it. Refresh the board and try again.", "order-changed");
    }

    /**
     * The order is already cancelled and owes nothing, so there is nothing left to do to it. A cancelled order
     * that still owes a refund deliberately gets past this one, so the money leg can still be finished.
     */
    public static ApiProblemException orderCancelled() {
        return new ApiProblemException(HttpStatus.CONFLICT, "This order is already cancelled.", "order-cancelled");
    }

    /**
     * The order's own state forbids a cancel: it is completed, closed unpaid, or already cancelled. A cancelled
     * order that still owes money is finished with a refund rather than with a second cancel.
     */
    public static ApiProblemException orderNotCancellable() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This order can no longer be cancelled. Refund it instead when money is still owed.",
                "order-not-cancellable");
    }

    /** The requested status is not the next step of the kitchen workflow for this order. */
    static ApiProblemException illegalTransition(OrderStatus from, OrderStatus to) {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "An order that is %s cannot be moved to %s.".formatted(from, to));
    }

    /**
     * The request named a station this order has no work at. It is a {@code 404} for the same reason an unknown
     * order is: the ticket the caller asked for does not exist.
     */
    static ApiProblemException ticketNotFound() {
        return new ApiProblemException(HttpStatus.NOT_FOUND, "The requested resource was not found.",
                "ticket-not-found");
    }

    /**
     * The order's work is split across boards and the request did not say which one it moved. The caller sends the
     * {@code stationId} of the ticket whose action was pressed and tries again.
     */
    static ApiProblemException ticketRequired() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This order is worked on more than one board. Pick the board to move and try again.",
                "ticket-required");
    }

    /**
     * The restaurant has paused new orders. One shared refusal so every enforcement point answers identically.
     *
     * @param note the restaurant's own diner-facing message, or null for the default one
     */
    static ApiProblemException orderingPaused(String note) {
        return OrderingAvailability.paused(note);
    }

    /**
     * A staff member asked for a dine-in order of its own at a restaurant whose tables are billed as tabs. The
     * detail names the path that does work there, because the cashier has a customer waiting.
     */
    static ApiProblemException staffOrderNotAvailable() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This restaurant bills a table as one tab. Add the food to the table's tab, or sell it as takeout.",
                "staff-order-not-available");
    }

    static ApiProblemException requestKeyReused() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This request key was already used for a different request.");
    }

    /**
     * The order cannot be corrected. A correction cancels the original and creates a successor, so only an order
     * that is still awaiting payment can take one: anything paid, cancelled or already on a kitchen board would
     * have history to rewrite, and {@code order_items} is immutable by database trigger precisely so nothing can.
     */
    public static ApiProblemException orderNotCorrectable() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This order can no longer be corrected. Only an unpaid counter sale can be, and a paid one is "
                        + "refunded instead.",
                "order-not-correctable");
    }

    /**
     * The order's own lines cannot be re-keyed as a cart. The detail says why, because every case is something
     * the cashier can act on: key it again from the menu, or cancel it instead.
     */
    static ApiProblemException orderNotRecreatable(String message) {
        return new ApiProblemException(HttpStatus.CONFLICT, message, "order-not-recreatable");
    }

    /**
     * The staff member's own note on an act, trimmed and printable. It never reaches a diner or a provider, and a
     * refusal names the field rather than echoing the value.
     *
     * @return the trimmed note, or null when there is none to keep
     */
    static String validatedNote(String note) {
        String trimmed = note == null ? null : note.strip();
        if (trimmed == null || trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > ACTION_NOTE_MAX) {
            throw invalid("note must be at most " + ACTION_NOTE_MAX + " characters.");
        }
        if (trimmed.chars().anyMatch(Character::isISOControl)) {
            throw invalid("note must not contain control characters.");
        }
        return trimmed;
    }
}
