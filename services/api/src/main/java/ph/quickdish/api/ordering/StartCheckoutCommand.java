package ph.quickdish.api.ordering;

import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.diningtable.TableResolution;

/**
 * A request to place a payment-pending order.
 *
 * @param table the table the customer's scene token resolved to; it alone decides the restaurant
 * @param clientRequestId the customer's idempotency key for this order attempt, a UUID; repeating it with the same
 *        content returns the same order and the same order token
 * @param items what the customer asked for
 */
public record StartCheckoutCommand(TableResolution table, UUID clientRequestId, CheckoutItems items) {

    public StartCheckoutCommand {
        Objects.requireNonNull(table, "table");
        Objects.requireNonNull(items, "items");
    }
}
