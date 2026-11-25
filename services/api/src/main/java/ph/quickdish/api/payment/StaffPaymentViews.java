package ph.quickdish.api.payment;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import ph.quickdish.api.tenant.PaymentEnvironment;

/**
 * Response bodies of the staff payment API. Immutable. A payment never shows its checkout URL (its fragment opens the
 * hosted page), a credential, a webhook secret or any provider payload, and the provider's identifiers are masked: the
 * prefix and the last four characters are enough for support to match a payment with the provider's dashboard.
 */
public final class StaffPaymentViews {

    private StaffPaymentViews() {
    }

    /**
     * @param id the payment's id
     * @param orderId the order it pays for
     * @param provider {@code PAYMONGO} (or {@code FAKE} in test setups)
     * @param environment the credential set it belongs to
     * @param status where the payment is
     * @param amountCentavos the amount in whole PHP centavos
     * @param currency always {@code PHP}
     * @param providerSessionId the provider's checkout session id, masked, such as {@code cs_****1a2b}
     * @param providerPaymentId the provider's payment id, masked, or null until it is paid
     * @param paidAt when the provider confirmed payment, or null
     * @param reconciliationCode a note left by the reconciliation job, or null
     * @param lastFailureCode stable code of the last failed attempt to create the checkout, or null
     * @param createdAt when the payment was reserved
     * @param updatedAt when it last changed
     */
    public record PaymentView(UUID id, UUID orderId, String provider, PaymentEnvironment environment,
            PaymentStatus status, long amountCentavos, String currency, String providerSessionId,
            String providerPaymentId, Instant paidAt, String reconciliationCode, String lastFailureCode,
            Instant createdAt, Instant updatedAt) {
    }

    /** One page of payments, newest first (created time, then id). */
    public record PaymentPage(List<PaymentView> items, int page, int size, long totalElements, int totalPages) {
    }
}
