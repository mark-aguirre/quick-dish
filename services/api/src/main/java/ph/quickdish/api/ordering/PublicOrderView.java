package ph.quickdish.api.ordering;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import ph.quickdish.api.discount.RecordedDiscountSelection;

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
        List<Promotion> promotions,
        StatutoryClaim statutoryClaim,
        Calculation calculation) {

    public record Restaurant(String name) {
    }

    public record Table(String label) {
    }

    public record Chair(String label) {
    }

    /**
     * One line as sold.
     *
     * @param lineTotalCentavos the catalog amount of the line
     * @param merchantDiscountCentavos what the restaurant's promotions took off it
     * @param netLineTotalCentavos what remained, which is what the statutory rules worked from
     * @param promotionLabel the campaign that gave the line, when a promotion added it, and null otherwise
     * @param bundleLabel the bundle this line was part of, when the customer chose it inside one, and null
     *        otherwise; it is the campaign's published name as it stood at checkout
     */
    public record Item(String name, int quantity, long unitPriceCentavos, String note, long lineTotalCentavos,
            long merchantDiscountCentavos, long netLineTotalCentavos, String promotionLabel, String bundleLabel,
            List<Modifier> modifiers) {
    }

    public record Modifier(String group, String name, long priceDeltaCentavos) {
    }

    public record TimelineEntry(OrderStatus status, Instant at) {
    }

    /**
     * One merchant promotion the order received, named as the restaurant published it.
     *
     * @param granted false when the statutory benefit was selected instead, so this deal was not applied
     */
    public record Promotion(String name, String type, String activation, long discountCentavos,
            boolean granted) {
    }

    /** Safe claim metadata; customer name and full identification reference are intentionally absent. */
    public record StatutoryClaim(String type, String status, String maskedIdReference, String rejectionReason) {
    }

    /**
     * Stored calculation snapshot; never recomputed from current catalog or policy data. It reads in the order the
     * layers ran: {@code payable = gross - merchantDiscount - vatExempt - statutoryDiscount}.
     *
     * @param selection which of the two alternative benefits this snapshot granted, or null when the order carries
     *        no claim or its snapshot predates the selection
     */
    public record Calculation(String version, long grossCentavos, long merchantDiscountCentavos,
            long postPromotionGrossCentavos, long eligibleBaseCentavos, long vatExemptCentavos,
            long statutoryDiscountCentavos, long payableCentavos, boolean provisional,
            RecordedDiscountSelection selection) {
    }
}
