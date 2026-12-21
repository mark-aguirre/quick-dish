package ph.quickdish.api.ordering;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import ph.quickdish.api.kitchen.StationDestination;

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
 * @param tickets the order's work, one entry per destination its lines belong to: one entry naming no station for
 *        every line that routes to the kitchen board, one per separate-board station with lines, and none for a
 *        line that needs no ticket. {@code status} is the aggregate of these entries, a cancelled one is never
 *        carried, and an order released before routing existed carries none at all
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
        List<Item> items,
        List<Ticket> tickets) {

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
     * @param destination where this line is prepared and acknowledged, as resolved when the order was placed. A
     *        board shows only the lines whose destination belongs to it, and never one that needs no ticket
     * @param stationId where this line is prepared, from its product's own override or else its section, or null
     *        for the general kitchen ticket. It is frozen on the order at checkout, so a later configuration
     *        change never moves a dish already being cooked
     * @param stationName the station's name as it stood at checkout, or null for the general kitchen ticket, so a
     *        reprint matches the ticket the line was cooked from
     */
    public record Item(String name, int quantity, String note, String promotionLabel, String bundleLabel,
            List<Modifier> modifiers, int cancelledQuantity, StationDestination destination, UUID stationId,
            String stationName) {
    }

    /**
     * One destination's work on the order, which is what a cook taps.
     *
     * @param stationId the station whose own board works it, or null for the kitchen board. It is what a
     *        transition sends to say which ticket it moves
     * @param stationName that station's name as it stood when the order was released, or null for the kitchen
     *        board
     * @param status how far this destination has got; never {@code CANCELLED}, which is not carried at all
     */
    public record Ticket(UUID stationId, String stationName, TicketStatus status) {
    }

    /** One chosen option, with the group it belongs to. */
    public record Modifier(String group, String name) {
    }
}
