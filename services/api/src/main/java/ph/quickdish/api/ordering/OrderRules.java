package ph.quickdish.api.ordering;

import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.web.ApiProblemException;
import ph.quickdish.api.tenant.OrderingAvailability;

/**
 * The limits of an order and the client-readable failures of ordering. Messages never repeat a rejected value and
 * never say which of several possible reasons applied when that would disclose another restaurant's data.
 */
final class OrderRules {

    static final int MIN_QUANTITY = 1;
    static final int MAX_QUANTITY = 99;
    static final int NOTE_MAX = 500;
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

    /** Someone else changed the order since the caller read it. */
    static ApiProblemException orderChanged() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "The order was changed since you loaded it. Refresh the board and try again.");
    }

    /** The requested status is not the next step of the kitchen workflow for this order. */
    static ApiProblemException illegalTransition(OrderStatus from, OrderStatus to) {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "An order that is %s cannot be moved to %s.".formatted(from, to));
    }

    /**
     * The restaurant has paused new orders. One shared refusal so every enforcement point answers identically.
     *
     * @param note the restaurant's own diner-facing message, or null for the default one
     */
    static ApiProblemException orderingPaused(String note) {
        return OrderingAvailability.paused(note);
    }

    static ApiProblemException requestKeyReused() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This request key was already used for a different request.");
    }
}
