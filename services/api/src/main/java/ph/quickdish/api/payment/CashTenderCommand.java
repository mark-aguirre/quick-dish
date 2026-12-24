package ph.quickdish.api.payment;

import java.util.Objects;
import java.util.UUID;

/**
 * A validated tender at the counter. It names no price, discount, VAT figure or change amount: the server reads the
 * amount due from the stored calculation and computes the change from the tender.
 *
 * <p>The shape rules live here so a request that cannot mean anything is a {@code 400} naming the field. Whether
 * the tender covers what it is settling is not a shape rule, because only the stored calculation knows that
 * amount; it is {@link CashChange}'s.
 *
 * @param expectedAmountDueCentavos what the screen showed as still owed when the cashier was handed the money. A
 *        disagreement with the bill's remaining balance collects nothing, so money is never taken against a figure
 *        nobody saw. On an undivided sale, which is every sale until somebody splits one, it is the whole amount
 *        due
 * @param amountCentavos how much of the bill this tender settles, or null for the whole remaining balance. Null is
 *        what the single-tender route always sends, which is why nothing about an undivided sale changes
 * @param registerId the drawer this terminal is bound to, which is the till the notes physically went into. The
 *        terminal owns the drawer rather than the person, because a terminal may be handed to a second member by
 *        PIN without the money changing hands. Null is allowed and means "the one drawer that is open", which is
 *        every restaurant with a single register; with several open, a request that names none is refused rather
 *        than attributed to a guess
 */
public record CashTenderCommand(UUID clientRequestId, long tenderedCentavos, long expectedAmountDueCentavos,
        Long amountCentavos, UUID registerId) {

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
        if (amountCentavos != null && (amountCentavos < 1 || amountCentavos > MAX_TENDER_CENTAVOS)) {
            throw CashRules.tenderInvalid(
                    "amountCentavos must be between 1 and " + MAX_TENDER_CENTAVOS + ".");
        }
    }

    /** The whole of what is still owed, which is what every single-tender request means. */
    public CashTenderCommand(UUID clientRequestId, long tenderedCentavos, long expectedAmountDueCentavos) {
        this(clientRequestId, tenderedCentavos, expectedAmountDueCentavos, null, null);
    }

    /** Part of a bill, from a terminal that names no drawer, which is the shape the split route first took. */
    public CashTenderCommand(UUID clientRequestId, long tenderedCentavos, long expectedAmountDueCentavos,
            Long amountCentavos) {
        this(clientRequestId, tenderedCentavos, expectedAmountDueCentavos, amountCentavos, null);
    }

    /** How much of the bill this tender settles, given what the bill still owes. */
    long allocatedCentavos(long remainingCentavos) {
        return amountCentavos == null ? remainingCentavos : amountCentavos;
    }
}
