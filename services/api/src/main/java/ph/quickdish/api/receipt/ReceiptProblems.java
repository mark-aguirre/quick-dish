package ph.quickdish.api.receipt;

import org.springframework.http.HttpStatus;
import ph.quickdish.api.common.web.ApiProblemException;

/** The two client-facing refusals of this feature, worded once so every path answers the same way. */
final class ReceiptProblems {

    /** The stable slug a client branches on: the order is not one a receipt can be issued for. */
    static final String NOT_AVAILABLE = "receipt-not-available";

    private static final String NOT_FOUND_DETAIL = "The requested resource was not found.";

    private ReceiptProblems() {
    }

    /** The order has no confirmed payment, so there is no sale to state. */
    static ApiProblemException notAvailable() {
        return new ApiProblemException(HttpStatus.CONFLICT,
                "Your receipt is ready once the payment is confirmed.", NOT_AVAILABLE);
    }

    /** The order was paid before QuickDish froze calculations, so its amounts cannot be stated. */
    static ApiProblemException predatesReceipts() {
        return new ApiProblemException(HttpStatus.CONFLICT, "This order predates receipt records.",
                NOT_AVAILABLE);
    }

    /**
     * Every way of not holding the order: no token, a malformed or wrong one, another order's token, another
     * tenant's order and an unknown id all answer this, so the response never says whether an order exists.
     */
    static ApiProblemException notFound() {
        return new ApiProblemException(HttpStatus.NOT_FOUND, NOT_FOUND_DETAIL);
    }
}
