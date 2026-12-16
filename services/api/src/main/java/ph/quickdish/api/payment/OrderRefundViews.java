package ph.quickdish.api.payment;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import ph.quickdish.api.ordering.OrderActionReason;

/**
 * What one order's refunds look like to the rest of the process. Immutable, never an entity. The provider's refund
 * identifier is already masked here, so the helper that masks it stays inside this feature, and no credential,
 * provider payload or staff identity beyond a display name is ever carried.
 */
public final class OrderRefundViews {

    private OrderRefundViews() {
    }

    /**
     * One refund as recorded. The components say what the diner is getting back and what it is made of, so a
     * receipt can state the VAT and the statutory discount that went back and not only a total:
     * {@code amount = gross - merchantDiscount - vatExempt - statutoryDiscount}.
     *
     * @param note the staff member's own explanation, or null; it never reaches a diner or a provider
     * @param providerRefundId the provider's id, masked to its prefix and last four characters, or null until the
     *        provider answered and for a void
     * @param claimLink the link the diner claims the money with on one rail, and null for every other. It is the
     *        diner's own capability: it is shown to them and to the restaurant, and never logged
     * @param failureCode the stable code of a refusal, set only on a failed refund
     */
    public record Refund(UUID id, UUID orderId, UUID paymentId, RefundMode mode, RefundStatus status,
            OrderActionReason reasonCode, String note, long amountCentavos, long grossCentavos,
            long merchantDiscountCentavos, long vatExemptCentavos, long statutoryDiscountCentavos,
            long serviceChargeCentavos, String currency,
            List<Line> lines, String providerRefundId, String claimLink, String failureCode, UUID requestedBy,
            String requestedByName, Instant requestedAt, Instant settledAt, Instant createdAt, Instant updatedAt) {
    }

    /** The units of one order line a refund took back, named as the line was sold. */
    public record Line(UUID orderItemId, String name, int quantity, long grossCentavos, long amountCentavos) {
    }

    /**
     * One order's refund money, for an administrator.
     *
     * @param refundableCentavos what is still refundable. It overstates the remainder when
     *        {@code refundsUnavailable} is set, which is why that field exists
     * @param refundsUnavailable why the payment cannot be refunded through this product at all, or null
     */
    public record Totals(RefundState refundState, long refundedCentavos, long refundableCentavos,
            long refundPendingCentavos, RefundsUnavailableReason refundsUnavailable) {

        /** An order with no payment row has nothing to refund and nothing standing in the way of one. */
        public static Totals none() {
            return new Totals(RefundState.NONE, 0, 0, 0, null);
        }
    }

    /**
     * What the holder of an order is getting back: the diner's own money and nothing of the restaurant's. There is
     * no refundable remainder here, no refund count and no staff reason.
     *
     * @param refundPendingCentavos what is on its way back but has not landed, which is also what a claim link is
     *        worth
     */
    public record PublicRefund(RefundState state, long refundedCentavos, long refundPendingCentavos,
            String claimLink) {

        /** An order with no refunds. */
        public static PublicRefund none() {
            return new PublicRefund(RefundState.NONE, 0, 0, null);
        }
    }
}
