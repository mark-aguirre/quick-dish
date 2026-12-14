package ph.quickdish.api.payment;

import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.tenant.PaymentEnvironment;

/**
 * What the gateway needs to refund one captured payment, and nothing else. It carries no credentials (the gateway
 * looks them up for the restaurant itself), no staff note, no reason code of ours and no diner value.
 *
 * <p>Its {@code toString} prints only the refund id, the environment and the amount, so a log line about a failed
 * call can never carry the provider's payment id.
 *
 * @param refundId our own refund row, which the provider idempotency key derives from and which is sent as
 *        metadata so the safety net has an exact key instead of an amount to match on
 * @param providerPaymentId the captured payment to refund
 * @param paymentMethod the stored method, which the gateway needs to choose the refund host for one rail
 * @param amountCentavos what to send back, in whole PHP centavos
 * @param providerReason one of the provider's own four reason values
 * @param orderNumber the restaurant's own order number, which becomes the provider's note so the restaurant can
 *        match the refund in its own dashboard
 */
public record CreateRefundCommand(TenantId tenant, PaymentEnvironment environment, UUID refundId,
        String providerPaymentId, String paymentMethod, long amountCentavos, String providerReason,
        String orderNumber) {

    public CreateRefundCommand {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(environment, "environment");
        Objects.requireNonNull(refundId, "refundId");
        Objects.requireNonNull(providerPaymentId, "providerPaymentId");
        Objects.requireNonNull(providerReason, "providerReason");
        Objects.requireNonNull(orderNumber, "orderNumber");
        if (amountCentavos < RefundRules.PROVIDER_MINIMUM_CENTAVOS) {
            throw new IllegalArgumentException("A refund sent to the provider is at least its documented minimum");
        }
    }

    /** The provider idempotency key of this refund: stable across retries and traceable in the dashboard. */
    public String idempotencyKey() {
        return "quickdish:refund:" + refundId;
    }

    @Override
    public String toString() {
        return "CreateRefundCommand[refundId=%s, environment=%s, amountCentavos=%d]"
                .formatted(refundId, environment, amountCentavos);
    }
}
