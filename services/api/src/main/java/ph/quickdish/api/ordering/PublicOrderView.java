package ph.quickdish.api.ordering;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import ph.quickdish.api.discount.RecordedDiscountSelection;
import ph.quickdish.api.payment.RefundState;

/**
 * What the holder of an order token may see: the order as the customer placed it and how it is progressing. It has
 * no restaurant, table, product or option identifier and no token or hash; the only identifier is the order's own
 * public id. Money is whole PHP centavos.
 *
 * @param totalCentavos what the diner owes in total, service charge included
 * @param serviceChargeCentavos the service charge inside {@code totalCentavos}, zero for a restaurant that charges
 *        none
 * @param receiptAvailable true once the payment is confirmed, which is when the receipt can be read with the same
 *        token. Order status does not decide it: an abandoned checkout is cancelled without a payment
 */
public record PublicOrderView(
        UUID id,
        String orderNumber,
        OrderStatus status,
        long totalCentavos,
        long serviceChargeCentavos,
        String currency,
        Restaurant restaurant,
        Table table,
        Chair chair,
        Instant createdAt,
        List<Item> items,
        List<TimelineEntry> timeline,
        List<Promotion> promotions,
        StatutoryClaim statutoryClaim,
        Calculation calculation,
        Refund refund,
        boolean receiptAvailable) {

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
     * @param cancelledQuantity how many units of this line the restaurant took back and will not make. It is the
     *        one refund-shaped number a diner and a cook both need, which is why it sits on the shared line
     */
    public record Item(String name, int quantity, long unitPriceCentavos, String note, long lineTotalCentavos,
            long merchantDiscountCentavos, long netLineTotalCentavos, String promotionLabel, String bundleLabel,
            List<Modifier> modifiers, int cancelledQuantity) {
    }

    /**
     * What this order's holder is getting back. It carries the diner's own money and nothing of the restaurant's:
     * no refundable remainder, no refund count and no staff reason.
     *
     * @param refundedCentavos what has landed back with the diner, counting refunds that have succeeded
     * @param refundPendingCentavos what is on its way back but has not landed, and for a claim-link refund what
     *        that link is worth
     * @param cancelledAt when the restaurant cancelled the order, or null for one it did not cancel
     * @param reason one fixed sentence about why, or null. It is never the staff member's own note
     * @param claimLink the link to claim the money with on one payment rail, and null for every other
     */
    public record Refund(RefundState state, long refundedCentavos,
            long refundPendingCentavos, String currency, Instant cancelledAt, String reason, String claimLink) {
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
            long statutoryDiscountCentavos, long payableCentavos, int serviceChargeRateBasisPoints,
            long serviceChargeCentavos, long amountDueCentavos, boolean provisional,
            RecordedDiscountSelection selection) {
    }
}
