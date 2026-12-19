package ph.quickdish.api.payment;

import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.ordering.OrderActionReason;

/**
 * A validated request to cancel one order. No amount can be named: a paid order is refunded for its whole
 * remaining refundable amount, because keeping a diner's money for food the restaurant has decided not to serve is
 * the one outcome this feature must not make easy.
 *
 * <p>Nothing here chooses a restaurant or an actor: both come from the verified access token.
 *
 * @param clientRequestId the console's own key for this one act, so a double-tapped confirm replays it
 * @param expectedVersion the order version the caller last read
 * @param note the staff member's own explanation; required when the reason is {@code OTHER}, where it is the only
 *        explanation there is, and never shown to the diner
 */
public record CancelOrderCommand(UUID clientRequestId, long expectedVersion, OrderActionReason reasonCode,
        String note, String managerOverrideToken) {

    public CancelOrderCommand {
        Objects.requireNonNull(clientRequestId, "clientRequestId");
        if (expectedVersion < 0) {
            throw RefundRules.invalid("expectedVersion must be 0 or more.");
        }
        if (reasonCode == null) {
            throw RefundRules.invalid("reasonCode is required.");
        }
        note = RefundNotes.validated(note, reasonCode);
        managerOverrideToken = RefundNotes.validatedOverrideToken(managerOverrideToken);
    }

    /** A cancel by a member who holds the act outright, so no manager approval rides along. */
    public CancelOrderCommand(UUID clientRequestId, long expectedVersion, OrderActionReason reasonCode,
            String note) {
        this(clientRequestId, expectedVersion, reasonCode, note, null);
    }
}
