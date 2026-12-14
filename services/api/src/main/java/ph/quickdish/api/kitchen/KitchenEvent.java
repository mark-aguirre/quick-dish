package ph.quickdish.api.kitchen;

import java.time.Instant;
import java.util.UUID;
import ph.quickdish.api.ordering.OrderStatus;

/**
 * One server-sent event of the kitchen stream. The same eight fields are always present; the order fields are null
 * for {@code snapshot-required}. It carries no customer, payment, token or restaurant identifier: the stream is
 * already scoped to one restaurant, and the board itself is read again with {@code GET /kitchen/orders}.
 *
 * @param eventId unique id of this event (also the SSE {@code id:} field)
 * @param type {@code snapshot-required}, {@code order-released}, {@code order-status-changed} or
 *        {@code order-amended} (also the SSE {@code event:} field)
 * @param orderId the order concerned, or null
 * @param orderNumber readable number such as {@code 20260323-0007}, or null
 * @param tableNumber the table's label as the customer saw it when ordering, or null
 * @param status the status the order has just entered, or null
 * @param version the order's version after the change, or null
 * @param occurredAt when it happened
 */
public record KitchenEvent(String eventId, String type, UUID orderId, String orderNumber, String tableNumber,
        OrderStatus status, Long version, Instant occurredAt) {

    static final String SNAPSHOT_REQUIRED = "snapshot-required";
    static final String ORDER_RELEASED = "order-released";
    static final String ORDER_STATUS_CHANGED = "order-status-changed";
    static final String ORDER_AMENDED = "order-amended";

    /** Tells a client to read the board again: sent first on every connection. */
    static KitchenEvent snapshotRequired(Instant now) {
        return new KitchenEvent(UUID.randomUUID().toString(), SNAPSHOT_REQUIRED, null, null, null, null, null, now);
    }

    static KitchenEvent orderReleased(UUID orderId, String orderNumber, String tableNumber, OrderStatus status,
            long version, Instant occurredAt) {
        return new KitchenEvent(UUID.randomUUID().toString(), ORDER_RELEASED, orderId, orderNumber, tableNumber,
                status, version, occurredAt);
    }

    static KitchenEvent orderStatusChanged(UUID orderId, String orderNumber, String tableNumber, OrderStatus status,
            long version, Instant occurredAt) {
        return new KitchenEvent(UUID.randomUUID().toString(), ORDER_STATUS_CHANGED, orderId, orderNumber,
                tableNumber, status, version, occurredAt);
    }

    /**
     * Units left an order's ticket without its status moving. It carries no line data: the stream carries hints
     * and the board is read again, so reusing the status event with an unchanged status would update the version
     * and leave the removed dish on the ticket.
     */
    static KitchenEvent orderAmended(UUID orderId, String orderNumber, String tableNumber, long version,
            Instant occurredAt) {
        return new KitchenEvent(UUID.randomUUID().toString(), ORDER_AMENDED, orderId, orderNumber, tableNumber,
                null, version, occurredAt);
    }
}
