package ph.quickdish.api.payment;

import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.tenant.PaymentEnvironment;

/**
 * Everything a gateway needs to close one unpaid hosted checkout session: whose it is, which credential set to use,
 * and which session to close. It carries no amount, because closing a session charges nothing, and no credentials:
 * the gateway looks those up for {@code tenantId}.
 *
 * @param tenantId the restaurant whose session it is; its credentials are the only ones used
 * @param environment which of the restaurant's credential sets to use
 * @param orderId the order the session belongs to; the provider's idempotency key derives from it
 * @param providerSessionId the session the provider created for that order
 */
public record ExpireHostedCheckoutCommand(
        TenantId tenantId,
        PaymentEnvironment environment,
        UUID orderId,
        String providerSessionId) {

    public ExpireHostedCheckoutCommand {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(environment, "environment");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(providerSessionId, "providerSessionId");
        if (providerSessionId.isBlank()) {
            throw new IllegalArgumentException("A session id is required to expire a hosted checkout");
        }
    }
}
