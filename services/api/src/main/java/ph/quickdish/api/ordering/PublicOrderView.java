package ph.quickdish.api.ordering;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * What the holder of an order token may see: the order as the customer placed it and how it is progressing. It has
 * no restaurant, table, product or option identifier and no token or hash; the only identifier is the order's own
 * public id. Money is whole PHP centavos.
 */
public record PublicOrderView(
        UUID id,
        String orderNumber,
        OrderStatus status,
        long totalCentavos,
        String currency,
        Restaurant restaurant,
        Table table,
        Chair chair,
        Instant createdAt,
        List<Item> items,
        List<TimelineEntry> timeline,
        StatutoryClaim statutoryClaim,
        Calculation calculation) {

    public record Restaurant(String name) {
    }

    public record Table(String label) {
    }

    public record Chair(String label) {
    }

    public record Item(String name, int quantity, long unitPriceCentavos, String note, long lineTotalCentavos,
            List<Modifier> modifiers) {
    }

    public record Modifier(String group, String name, long priceDeltaCentavos) {
    }

    public record TimelineEntry(OrderStatus status, Instant at) {
    }

    /** Safe claim metadata; customer name and full identification reference are intentionally absent. */
    public record StatutoryClaim(String type, String status, String maskedIdReference, String rejectionReason) {
    }

    /** Stored calculation snapshot; never recomputed from current catalog or policy data. */
    public record Calculation(String version, long grossCentavos, long eligibleBaseCentavos,
            long vatExemptCentavos, long statutoryDiscountCentavos, long payableCentavos, boolean provisional) {
    }
}
