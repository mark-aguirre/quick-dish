package ph.quickdish.api.payment;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.tenant.PaymentEnvironment;

/**
 * Everything a gateway needs to open a hosted checkout for one order: whose it is, what the customer owes line by
 * line, and where the provider sends the customer afterwards. All amounts are PHP centavos fixed by the server when
 * the order was priced; the lines are checked here to add up to the total, so a request can never charge more or less
 * than the order. It contains no credentials: the gateway looks those up for {@code tenantId}.
 *
 * @param tenantId the restaurant; its credentials are the only ones used
 * @param environment which of the restaurant's credential sets to use
 * @param orderId internal order id; the provider's idempotency key derives from it
 * @param orderPublicId the id the customer sees; it is part of the return URLs
 * @param orderNumber readable order number, sent as the provider's reference number
 * @param totalCentavos what the customer owes
 * @param lines the order's lines
 * @param successUrl where the provider sends the customer after paying (a hint only, never proof of payment)
 * @param cancelUrl where the provider sends a customer who backs out
 */
public record CreateHostedCheckoutCommand(
        TenantId tenantId,
        PaymentEnvironment environment,
        UUID orderId,
        UUID orderPublicId,
        String orderNumber,
        long totalCentavos,
        List<Line> lines,
        String successUrl,
        String cancelUrl) {

    /** The provider allows at most 999 line items. */
    static final int MAX_LINES = 999;

    public CreateHostedCheckoutCommand {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(environment, "environment");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(orderPublicId, "orderPublicId");
        Objects.requireNonNull(orderNumber, "orderNumber");
        Objects.requireNonNull(successUrl, "successUrl");
        Objects.requireNonNull(cancelUrl, "cancelUrl");
        lines = List.copyOf(lines);
        if (lines.isEmpty() || lines.size() > MAX_LINES) {
            throw new IllegalArgumentException("A checkout needs between 1 and %d lines".formatted(MAX_LINES));
        }
        long sum = 0;
        for (Line line : lines) {
            sum = Math.addExact(sum, Math.multiplyExact(line.unitAmountCentavos(), (long) line.quantity()));
        }
        if (totalCentavos <= 0 || sum != totalCentavos) {
            throw new IllegalArgumentException("The checkout lines must add up to a positive order total");
        }
    }

    /**
     * One priced line.
     *
     * @param name product name as the customer saw it
     * @param description the chosen options, or null when there are none
     * @param unitAmountCentavos price of one unit including its chosen options
     * @param quantity how many
     */
    public record Line(String name, String description, long unitAmountCentavos, int quantity) {

        public Line {
            Objects.requireNonNull(name, "name");
            if (name.isBlank() || unitAmountCentavos < 0 || quantity < 1) {
                throw new IllegalArgumentException("A checkout line needs a name, a quantity and a non-negative amount");
            }
        }
    }

    /** Omits the URLs and names: a command is for the gateway, not for a log line. */
    @Override
    public String toString() {
        return "CreateHostedCheckoutCommand[orderNumber=%s, environment=%s, totalCentavos=%d, lines=%d]"
                .formatted(orderNumber, environment, totalCentavos, lines.size());
    }
}
