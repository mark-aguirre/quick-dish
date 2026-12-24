package ph.quickdish.api.ordering;

import java.util.UUID;
import ph.quickdish.api.discount.StatutoryClaimStatus;
import ph.quickdish.api.payment.CheckoutStart;

/**
 * The answer to a staff member who just entered an order: the server's own amounts, before any money has been
 * taken. It deliberately carries no order access token — that is the diner's secret and a shared counter terminal
 * is the wrong place to render one — and no public id, because the staff screens address an order by its id.
 */
public final class StaffOrderEntryViews {

    private StaffOrderEntryViews() {
    }

    /**
     * @param payableCentavos the food and drink payable, after promotions and any statutory benefit
     * @param serviceChargeCentavos the service charge on {@code payableCentavos}; always zero for {@code TAKEOUT}
     * @param amountDueCentavos what the customer owes, which is what the cash tender is sent as
     *        {@code expectedAmountDueCentavos}
     * @param claimStatus where the statutory claim stands, or null for an order with none. A claim a staff member
     *        entered is already decided, so the tender is never blocked waiting for an administrator
     * @param replayed true when this {@code clientRequestId} had already created the order and nothing was created
     */
    public record StaffOrderCreated(
            UUID orderId,
            String orderNumber,
            OrderStatus status,
            OrderChannel channel,
            String tableLabel,
            long payableCentavos,
            long serviceChargeCentavos,
            long amountDueCentavos,
            CheckoutStart.Calculation calculation,
            StatutoryClaimStatus claimStatus,
            boolean replayed) {
    }

    /**
     * What a correction produced: the order that was cancelled, and the one that replaces it. Both numbers are
     * named so the counter can tell the customer which one to listen for.
     *
     * @param correctedOrderId the original order, now cancelled. Its history and its number are untouched
     * @param order the successor order, priced from scratch and awaiting payment
     */
    public record StaffOrderCorrection(UUID correctedOrderId, String correctedOrderNumber,
            StaffOrderCreated order) {
    }
}
