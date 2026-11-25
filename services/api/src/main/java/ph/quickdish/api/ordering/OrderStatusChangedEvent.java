package ph.quickdish.api.ordering;

import java.time.Instant;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * Raised inside the transaction in which the kitchen moved an order one step along its workflow (see
 * {@link OrderStatus#kitchenSuccessor()}). It describes the state that was just written, including the order's new
 * version, so a listener never has to read the order again. A listener that must only act on committed data uses
 * {@code @TransactionalEventListener}; if the transaction rolls back, it is never delivered. It carries no customer
 * detail, token or payment data.
 *
 * @param tenantId the restaurant
 * @param orderId internal id of the order
 * @param orderNumber readable number such as {@code 20260323-0007}
 * @param tableLabel the table's label as the customer saw it when ordering
 * @param status the status the order has just entered
 * @param version the order's version after this change
 * @param occurredAt when the order entered {@code status}
 */
public record OrderStatusChangedEvent(TenantId tenantId, UUID orderId, String orderNumber, String tableLabel,
        OrderStatus status, long version, Instant occurredAt) {
}
