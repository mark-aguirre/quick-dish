package ph.quickdish.api.ordering;

import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * The result of {@link CheckoutService#start}: a payment-pending order. This is an in-process value for the payment
 * step; it is not a response body. {@code orderId} and {@code tenantId} are internal and must never reach a browser.
 *
 * @param orderId internal id of the order
 * @param tenantId restaurant of the order
 * @param publicId the identifier the customer sees in status URLs
 * @param orderNumber readable number such as {@code 20260323-0007}
 * @param status the order's current status ({@link OrderStatus#AWAITING_PAYMENT} when new)
 * @param totalCentavos what the customer owes, in PHP centavos
 * @param orderToken the 256-bit order access token in plaintext, present only on the response that created the order;
 *        {@code null} when an earlier request already created it (the plaintext is never stored)
 * @param replayed true when this request repeated an earlier one and no new order was created
 */
public record PendingCheckout(UUID orderId, TenantId tenantId, UUID publicId, String orderNumber, OrderStatus status,
        long totalCentavos, String orderToken, boolean replayed) {

    /** Omits the token so it cannot reach a log through string formatting. */
    @Override
    public String toString() {
        return "PendingCheckout[publicId=%s, orderNumber=%s, status=%s, totalCentavos=%d, replayed=%s]"
                .formatted(publicId, orderNumber, status, totalCentavos, replayed);
    }
}
