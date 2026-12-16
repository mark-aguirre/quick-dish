package ph.quickdish.api.ordering;

import java.time.Instant;
import java.util.UUID;

/**
 * One round as the tab feature receives it back from {@code ordering}. It is an in-process value, not a response
 * body: the tab builds the diner's view from it together with the round's own lines.
 *
 * @param netCentavos what this round contributes to the bill: its line totals less the promotions applied to it
 * @param replayed true when the same {@code clientRequestId} and content had already placed this round, so
 *        nothing was created and the caller answers {@code 200} rather than {@code 201}
 */
public record PlacedRound(UUID orderId, UUID publicId, String orderNumber, int roundSequence, OrderStatus status,
        Instant placedAt, long netCentavos, boolean replayed) {
}
