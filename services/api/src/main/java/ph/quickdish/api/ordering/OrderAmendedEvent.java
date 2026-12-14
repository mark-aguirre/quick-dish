package ph.quickdish.api.ordering;

import java.time.Instant;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * Raised inside the transaction in which units left an order's ticket without its status moving. A listener that
 * must only act on committed data uses {@code @TransactionalEventListener}; if the transaction rolls back, it is
 * never delivered.
 *
 * <p>It carries no line data on purpose: the kitchen stream carries hints and the board is read again with
 * {@code GET /kitchen/orders}, so an amended ticket is refetched rather than patched from an event.
 *
 * @param tenantId the restaurant
 * @param orderId internal id of the order
 * @param orderNumber readable number such as {@code 20260323-0007}
 * @param tableLabel the table's label as the customer saw it when ordering
 * @param version the order's version after this change
 * @param occurredAt when the order was amended
 */
public record OrderAmendedEvent(TenantId tenantId, UUID orderId, String orderNumber, String tableLabel,
        long version, Instant occurredAt) {
}
