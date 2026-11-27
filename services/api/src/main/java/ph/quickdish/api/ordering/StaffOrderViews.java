package ph.quickdish.api.ordering;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Response bodies of the staff order API. Immutable, never an entity. They carry no customer access token or hash, no
 * public id, no restaurant id and no payment detail; money is whole PHP centavos.
 */
public final class StaffOrderViews {

    private StaffOrderViews() {
    }

    /**
     * One row of the order list.
     *
     * @param id the order's id
     * @param orderNumber readable number such as {@code 20260323-0007}
     * @param tableNumber the table's label as the customer saw it when ordering
     * @param status where the order is
     * @param version optimistic-lock version
     * @param totalCentavos the order total
     * @param currency always {@code PHP}
     * @param createdAt when the order was placed
     * @param updatedAt when the order last changed
     */
    public record OrderSummary(UUID id, String orderNumber, String tableNumber, String chairNumber,
            OrderStatus status, long version,
            long totalCentavos, String currency, Instant createdAt, Instant updatedAt) {
    }

    /** One order with its lines (as sold) and its status timeline, oldest first. */
    public record OrderDetail(UUID id, String orderNumber, String tableNumber, String chairNumber,
            OrderStatus status, long version,
            long totalCentavos, String currency, Instant createdAt, Instant updatedAt,
            List<PublicOrderView.Item> items, List<PublicOrderView.TimelineEntry> timeline) {
    }

    /** One page of orders, newest first (created time, then id). */
    public record OrderPage(List<OrderSummary> items, int page, int size, long totalElements, int totalPages) {
    }
}
