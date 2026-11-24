package ph.quickdish.api.ordering;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.diningtable.TableResolution;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * The body of a checkout request: the customer's idempotency key and what they want, and nothing else. There is no
 * price, total, restaurant or table field; the table comes from the scene token and every amount from the catalog.
 *
 * <p>{@code clientRequestId} is a UUID the client generates once per order attempt and repeats on every retry of it.
 * It is read in canonical lowercase form only (see {@link CanonicalUuidDeserializer}), so a short or hand-made key
 * cannot be sent, and it is a {@link UUID} from here to the database. Unknown properties are rejected by the Jackson
 * configuration. Required fields are boxed or nullable so an absent value is a {@code 400}, not a default.
 *
 * @param clientRequestId the idempotency key
 * @param items the lines of the order
 */
public record CheckoutRequest(
        @JsonDeserialize(using = CanonicalUuidDeserializer.class) UUID clientRequestId,
        List<ItemRequest> items) {

    /**
     * One line of the request.
     *
     * @param productId the product
     * @param quantity 1 to 99
     * @param note optional note for the kitchen, at most 500 characters
     * @param modifierOptionIds the chosen options, each at most once; absent means none
     */
    public record ItemRequest(UUID productId, Integer quantity, String note, List<UUID> modifierOptionIds) {
    }

    /**
     * @param table the table the scene token resolved to
     * @throws ph.quickdish.api.common.web.ApiProblemException {@code 400} when the request is incomplete or breaks an
     *         order limit
     */
    public StartCheckoutCommand toCommand(TableResolution table) {
        Objects.requireNonNull(table, "table");
        if (items == null) {
            throw OrderRules.invalid("An order needs between 1 and %d items.".formatted(OrderRules.MAX_LINES));
        }
        List<CheckoutItems.Line> lines = items.stream().map(item -> {
            if (item == null || item.quantity() == null) {
                throw OrderRules.invalid("Every item needs a product and a quantity.");
            }
            return new CheckoutItems.Line(item.productId(), item.quantity(), item.note(), item.modifierOptionIds());
        }).toList();
        return new StartCheckoutCommand(table, clientRequestId, new CheckoutItems(lines));
    }
}
