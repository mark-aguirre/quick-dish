package ph.quickdish.api.ordering;

import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.web.ApiProblemException;

/**
 * The refusals of a parked cart, each with the stable problem code a client branches on. Nothing here moves money:
 * a held cart never charged anybody, so no refusal below is about a payment.
 */
final class HeldCartRules {

    /**
     * How many carts one restaurant may hold at once. A counter that has parked twenty carts has a different
     * problem from the one this feature solves, and an unbounded list is a table that only grows.
     */
    static final int MAX_HELD_CARTS = 20;

    private HeldCartRules() {
    }

    /**
     * No such cart for the signed-in restaurant. Another restaurant's cart, an id that never existed and a cart
     * already discarded all look exactly alike, so nothing is revealed about which applied.
     */
    static ApiProblemException notFound() {
        return new ApiProblemException(HttpStatus.NOT_FOUND, "The requested resource was not found.");
    }

    /** Another terminal picked this cart up, so this one is not the terminal working it. */
    static ApiProblemException alreadyRecalled() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "Another terminal already picked this cart up.", "held-cart-recalled");
    }

    /** The restaurant is holding as many carts as it may. One has to be placed or thrown away first. */
    static ApiProblemException limitReached() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This restaurant is already holding %d carts. Place or discard one before holding another."
                        .formatted(MAX_HELD_CARTS),
                "held-cart-limit-reached");
    }

    /** The request key already did something else, so it cannot answer for this cart. */
    static ApiProblemException requestKeyReused() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "This request key was already used for a different request.", "request-key-reused");
    }
}
