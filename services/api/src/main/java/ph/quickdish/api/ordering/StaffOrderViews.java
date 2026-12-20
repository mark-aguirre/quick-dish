package ph.quickdish.api.ordering;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import ph.quickdish.api.payment.OrderPaymentMethod;
import ph.quickdish.api.payment.OrderRefundViews;
import ph.quickdish.api.payment.RefundState;
import ph.quickdish.api.payment.RefundsUnavailableReason;

/**
 * Response bodies of the staff order API. Immutable, never an entity. They carry no customer access token or hash, no
 * public id, no restaurant id and no payment detail; money is whole PHP centavos.
 *
 * <p>What a kitchen caller sees is a server rule, not a console one: a kitchen token may call these operations
 * directly, so the refund money and the staff action trail are <em>omitted</em> for it rather than merely nulled.
 * Omitted and null are two different answers, which is why those fields carry {@link JsonInclude.Include#NON_NULL}
 * and the fields every caller receives — when the order was cancelled, which units will not be made, and the
 * restaurant's own line identifier — do not.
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
     * @param totalCentavos the order total the diner was charged, service charge included
     * @param currency always {@code PHP}
     * @param createdAt when the order was placed
     * @param updatedAt when the order last changed
     * @param channel where the order came from, which every caller receives, a kitchen one included: a takeout
     *        sale is packed rather than plated
     * @param cancelledAt when the restaurant cancelled the order, or null for one it did not cancel
     * @param refundState where the order stands between nothing refunded and fully refunded; omitted for a
     *        kitchen caller
     * @param refundedCentavos what has already gone back to the diner; omitted for a kitchen caller
     */
    public record OrderSummary(UUID id, String orderNumber, String tableNumber, String chairNumber,
            OrderChannel channel, OrderStatus status, long version,
            long totalCentavos, String currency, Instant createdAt, Instant updatedAt, Instant cancelledAt,
            @JsonInclude(JsonInclude.Include.NON_NULL) RefundState refundState,
            @JsonInclude(JsonInclude.Include.NON_NULL) Long refundedCentavos) {
    }

    /**
     * One order with its lines (as sold) and its status timeline, oldest first.
     *
     * @param refunds this order's refunds, newest first; empty for an order with none and for a kitchen caller
     * @param refundableCentavos what is still refundable. It overstates the remainder when
     *        {@code refundsUnavailable} is set, which is why that field exists. Omitted for a kitchen caller
     * @param refundPendingCentavos what is on its way back but has not landed; omitted for a kitchen caller
     * @param refundsUnavailable why the payment cannot be refunded through this product at all, as opposed to how
     *        much is left; null in every ordinary case and omitted for a kitchen caller
     * @param lastAction the most recent staff act on this order, null when there has been none, and omitted for a
     *        kitchen caller
     * @param totalCentavos the order total the diner was charged, service charge included
     * @param serviceChargeCentavos the service charge inside {@code totalCentavos}, zero for a restaurant that
     *        charges none. It goes to every caller, a kitchen token included: it is the order's own money, not a
     *        refund detail, and a staff member reading the ticket needs the same total the diner was shown
     * @param receiptNumber the order's receipt number, or null until the receipt is issued, which the first read
     *        of it does
     * @param paymentMethod whether this order's money was taken at the counter or through a provider, which tells
     *        the console which act a refund of it is and so which approval to ask a manager for; null for an order
     *        with no payment row and omitted for a kitchen caller
     */
    public record OrderDetail(UUID id, String orderNumber, String tableNumber, String chairNumber,
            OrderChannel channel, OrderStatus status, long version,
            long totalCentavos, long serviceChargeCentavos, String currency, Instant createdAt, Instant updatedAt,
            List<Item> items, List<PublicOrderView.TimelineEntry> timeline, Instant cancelledAt,
            String receiptNumber,
            List<OrderRefundViews.Refund> refunds,
            @JsonInclude(JsonInclude.Include.NON_NULL) RefundState refundState,
            @JsonInclude(JsonInclude.Include.NON_NULL) Long refundedCentavos,
            @JsonInclude(JsonInclude.Include.NON_NULL) Long refundableCentavos,
            @JsonInclude(JsonInclude.Include.NON_NULL) Long refundPendingCentavos,
            @JsonInclude(JsonInclude.Include.NON_NULL) RefundsUnavailableReason refundsUnavailable,
            @JsonInclude(JsonInclude.Include.NON_NULL) LastAction lastAction,
            @JsonInclude(JsonInclude.Include.NON_NULL) OrderPaymentMethod paymentMethod) {
    }

    /**
     * One line of a staff order: the line as it was sold, plus the two values the restaurant needs for its own
     * order. Both go to every caller, a kitchen token included: the kitchen has to know which units not to make,
     * and the line identifier is the restaurant's own key, not money and not a token.
     *
     * @param cancelledQuantity units a refund has taken off the ticket, counting refunds that failed, because the
     *        cook stopped making them the moment the ticket changed
     * @param orderItemId the stored line a refund names
     * @param refundableQuantity units of this line still refundable. It differs from
     *        {@code quantity - cancelledQuantity} by the units of refunds that failed, which left the ticket but
     *        moved no money
     */
    public record Item(String name, int quantity, long unitPriceCentavos, String note, long lineTotalCentavos,
            long merchantDiscountCentavos, long netLineTotalCentavos, String promotionLabel, String bundleLabel,
            List<PublicOrderView.Modifier> modifiers, int cancelledQuantity, UUID orderItemId,
            int refundableQuantity) {
    }

    /**
     * The most recent staff act on an order, from the insert-only trail of acts.
     *
     * @param note the staff member's own explanation, or null; the diner never sees it
     * @param actorName the staff member who did it, by display name
     */
    public record LastAction(OrderAction action, OrderActionReason reasonCode, String note, String actorName,
            Instant at) {
    }

    /** One page of orders, newest first (created time, then id). */
    public record OrderPage(List<OrderSummary> items, int page, int size, long totalElements, int totalPages) {
    }
}
