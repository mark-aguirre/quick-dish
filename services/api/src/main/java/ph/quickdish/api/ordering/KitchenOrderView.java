package ph.quickdish.api.ordering;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * An order as the kitchen works it: where it is, what to cook and what was paid. It has no customer, payment or
 * restaurant identifier, no token and no unit prices; {@code id} is the order's internal id, which the kitchen uses to
 * address a transition. {@code version} is the value the next transition must send as {@code expectedVersion}.
 * {@code totalCentavos} is the amount the customer paid, in whole PHP centavos.
 *
 * @param id the order's id
 * @param orderNumber readable number such as {@code 20260323-0007}
 * @param tableNumber the table's label as the customer saw it when ordering
 * @param roundLabel which round of a table's tab this ticket is, such as {@code Round 2}, and null for an ordinary
 *        order. A cook reads it beside the table and chair labels so a repeat visit is visible on the ticket
 * @param channel where the order came from. A {@code TAKEOUT} ticket is packed rather than plated, which is why
 *        the board and the printed ticket show it; it changes nothing about the two-tap workflow
 * @param status where the order is in the kitchen workflow
 * @param version optimistic-lock version of the order
 * @param totalCentavos what was paid
 * @param currency always {@code PHP}
 * @param releasedAt when the paid order reached the kitchen (entered {@code NEW}); the board is ordered by it
 * @param statusChangedAt when the order entered its current status
 * @param items what to prepare, in the order the customer chose it
 */
public record KitchenOrderView(
        UUID id,
        String orderNumber,
        String tableNumber,
        String chairNumber,
        String roundLabel,
        OrderChannel channel,
        OrderStatus status,
        long version,
        long totalCentavos,
        String currency,
        Instant releasedAt,
        Instant statusChangedAt,
        List<Item> items) {

    /**
     * One line: the product, how many, the customer's note (or null) and the chosen options.
     *
     * @param promotionLabel the campaign that gave the line when a promotion added it, so the kitchen sees the
     *        item belongs on the order; it is null for every line the customer chose and drives no behaviour
     * @param bundleLabel the bundle the customer chose this line inside, so the lines of one meal deal are
     *        prepared together; it is null for every other line and drives no behaviour either
     * @param cancelledQuantity how many of these units the restaurant took back and the kitchen must not make. It
     *        keeps counting a refund that failed: the cook stopped the moment the ticket changed, and a provider
     *        timeout does not put the dish back
     * @param stationId where this line is prepared, through its product's category, or null for the restaurant's
     *        default station. It follows today's configuration rather than being frozen on the order, so moving a
     *        section to another station changes the next ticket
     * @param stationName the station's name, or null for the default station
     */
    public record Item(String name, int quantity, String note, String promotionLabel, String bundleLabel,
            List<Modifier> modifiers, int cancelledQuantity, UUID stationId, String stationName) {
    }

    /** One chosen option, with the group it belongs to. */
    public record Modifier(String group, String name) {
    }
}
