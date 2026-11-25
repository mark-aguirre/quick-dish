package ph.quickdish.api.ordering;

import java.time.Instant;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * Raised once, inside the transaction that turns a paid order from {@link OrderStatus#AWAITING_PAYMENT} into
 * {@link OrderStatus#NEW}: the order has just entered the kitchen's queue. It is published exactly when that transition
 * happens, never for a repeat, so a listener (the kitchen's live updates) sees each order once. Listeners that must only
 * act on committed data use {@code @TransactionalEventListener}. It carries identifiers and what the kitchen shows
 * (table and number) only: no customer details, no token and no payment data.
 *
 * @param tenantId the restaurant
 * @param orderId internal id of the order
 * @param publicId the id the customer sees
 * @param orderNumber readable number such as {@code 20260323-0007}
 * @param tableLabel the table's label as the customer saw it when ordering
 * @param version the order's version after the release (the order is {@code NEW})
 * @param occurredAt when the order was released
 */
public record OrderReleasedEvent(TenantId tenantId, UUID orderId, UUID publicId, String orderNumber,
        String tableLabel, long version, Instant occurredAt) {
}
