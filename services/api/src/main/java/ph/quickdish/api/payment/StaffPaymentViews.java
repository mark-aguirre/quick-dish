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

    /** One safe payment row with the immutable order context staff need to identify it. */
    public record PaymentView(UUID id, UUID orderId, String orderNumber, String tableNumber, String chairNumber,
            String restaurantName,
            String provider, PaymentEnvironment environment, PaymentStatus status, long amountCentavos,
            String currency, String paymentMethod, String providerSessionId, String providerPaymentId, Instant paidAt,
            String reconciliationCode, String lastFailureCode, Instant createdAt, Instant updatedAt) {
    }

    /** Totals across the selected date and search scope, before an outcome-group filter is applied. */
    public record PaymentSummary(long totalCount, long successfulCount, long collectedCentavos, long pendingCount,
            long pendingCentavos, long failedCount) {
    }

    /** One page of payments, newest first (created time, then id). */
    public record PaymentPage(List<PaymentView> items, int page, int size, long totalElements, int totalPages,
            PaymentSummary summary) {
    }
}
