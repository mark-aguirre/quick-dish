package ph.quickdish.api.payment;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import ph.quickdish.api.tenant.PaymentEnvironment;

/**
 * Response bodies of the staff payment API. Immutable. A payment never shows its checkout URL, a credential, a
 * webhook secret or any provider payload. Provider identifiers are masked to their prefix and last four characters.
 */
public final class StaffPaymentViews {

    private StaffPaymentViews() {
    }

    /**
     * One safe payment row with the immutable subject context staff need to identify it.
     *
     * @param orderId the order this payment is for, or null when the money was paid against a share of a tab,
     *        which names no order
     * @param orderNumber the order's number, or null for a share. A share is identified by its table and its own
     *        label instead, which are what {@code tableNumber} and {@code chairNumber} carry for it
     * @param refundState where this payment stands between nothing refunded and fully refunded, derived from its
     *        amount and its two counters so it cannot disagree with them
     * @param refundableCentavos what is still refundable, counting this product's own refunds. A payment noted as
     *        refunded outside QuickDish overstates it, which is what the reconciliation code says
     * @param refundCount how many refunds this payment has, of any status
     * @param tenderedCentavos what the customer handed over, for a cash payment; null for a provider payment
     * @param changeCentavos what was given back, for a cash payment; null for a provider payment
     * @param collectedBy the staff member who took the cash, for a cash payment; null for a provider payment
     */
    public record PaymentView(UUID id, UUID orderId, String orderNumber, String tableNumber, String chairNumber,
            String restaurantName,
            String provider, PaymentEnvironment environment, PaymentStatus status, long amountCentavos,
            String currency, String paymentMethod, String providerSessionId, String providerPaymentId, Instant paidAt,
            String reconciliationCode, String lastFailureCode, Instant createdAt, Instant updatedAt,
            RefundState refundState, long refundedCentavos, long refundPendingCentavos, long refundableCentavos,
            long refundCount, Long tenderedCentavos, Long changeCentavos, CashCollector collectedBy) {
    }

    /**
     * The staff member who took money at the counter, by the name the console shows. No email, no role and no
     * other account detail: the question a payments screen answers is who opened the drawer, not who they are.
     */
    public record CashCollector(UUID id, String displayName) {
    }

    /**
     * Totals across the selected date and search scope, before an outcome-group filter is applied.
     *
     * @param refundedCentavos what went back to diners in this window
     * @param netCollectedCentavos collected less refunded. It can be negative: a refund of an earlier window's
     *        payment is counted here, where the money moved
     */
    public record PaymentSummary(long totalCount, long successfulCount, long collectedCentavos, long pendingCount,
            long pendingCentavos, long failedCount, long refundedCentavos, long netCollectedCentavos) {
    }

    /** One page of payments, newest first (created time, then id). */
    public record PaymentPage(List<PaymentView> items, int page, int size, long totalElements, int totalPages,
            PaymentSummary summary) {
    }
}
