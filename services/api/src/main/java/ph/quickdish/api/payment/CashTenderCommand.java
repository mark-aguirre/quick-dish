package ph.quickdish.api.payment;

import java.util.Objects;
import java.util.UUID;

/**
 * A validated tender at the counter. It names no price, discount, VAT figure or change amount: the server reads the
 * amount due from the stored calculation and computes the change from the tender.
 *
 * <p>The shape rules live here so a request that cannot mean anything is a {@code 400} naming the field. Whether
 * the tender covers the amount due is not a shape rule, because only the stored calculation knows that amount; it
 * is {@link CashChange}'s.
 *
 * @param expectedAmountDueCentavos the amount the screen showed when the cashier was handed the money. A
 *        disagreement with the stored amount collects nothing, so money is never taken against a figure nobody saw
 */
public record CashTenderCommand(UUID clientRequestId, long tenderedCentavos, long expectedAmountDueCentavos) {

    /** The largest tender one sale may carry, which is PHP 1,000,000: above it, a figure was mistyped. */
    public static final long MAX_TENDER_CENTAVOS = 100_000_000L;

    public CashTenderCommand {
        Objects.requireNonNull(clientRequestId, "clientRequestId");
        if (tenderedCentavos < 1 || tenderedCentavos > MAX_TENDER_CENTAVOS) {
            throw CashRules.tenderInvalid(
                    "tenderedCentavos must be between 1 and " + MAX_TENDER_CENTAVOS + ".");
        }
        if (expectedAmountDueCentavos < 1) {
            throw CashRules.tenderInvalid("expectedAmountDueCentavos must be 1 or more.");
        }
    }
}
