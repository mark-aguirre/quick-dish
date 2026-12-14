package ph.quickdish.api.payment;

import java.util.Objects;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.tenant.PaymentEnvironment;

/**
 * What the gateway needs to read every refund the provider holds for one payment. It is the safety net's only
 * tool: a read moves no money, so it can be repeated for a refund whose first answer was lost, which resending
 * could not.
 *
 * <p>Its {@code toString} prints no identifier at all, because the only ones it carries are the provider's.
 *
 * @param limit how many entries to ask for; the provider's own default is smaller than this product's per-order
 *        cap, so it is always stated explicitly
 * @param after the provider's cursor from the previous page, or null for the first page
 */
public record ListRefundsCommand(TenantId tenant, PaymentEnvironment environment, String providerPaymentId,
        int limit, String after) {

    public ListRefundsCommand {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(environment, "environment");
        Objects.requireNonNull(providerPaymentId, "providerPaymentId");
        if (limit < 1 || limit > 100) {
            throw new IllegalArgumentException("A refund listing asks for between 1 and 100 entries");
        }
    }

    @Override
    public String toString() {
        return "ListRefundsCommand[environment=%s, limit=%d]".formatted(environment, limit);
    }
}
