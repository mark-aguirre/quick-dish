package ph.quickdish.api.payment;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import ph.quickdish.api.ordering.OrderActionReason;

/**
 * A validated request to refund one paid order. The shape rules live here, so a request that cannot mean anything
 * is a {@code 400} naming the field rather than a conflict about the order's money; the real bounds — what is left
 * to refund and what is left on a line — are the service's, because only they can state the true number.
 *
 * <p>Nothing here chooses a restaurant or an actor: both come from the verified access token.
 *
 * @param amountCentavos required for {@link RefundMode#AMOUNT} and forbidden otherwise, at least the provider's
 *        documented minimum. Its ceiling is the arithmetic guard, not a money rule
 * @param lines required for {@link RefundMode#LINES} and forbidden otherwise; whole units of the order's own
 *        lines, each line named once
 * @param paymentId which tender of the bill this refund reverses, or null for a bill settled by a single one,
 *        which is every bill nobody split. A refund has always targeted one payment through
 *        {@code order_refunds.payment_id}; naming it only became something a caller has to do when a bill could
 *        hold several tenders
 */
public record RefundRequestCommand(UUID clientRequestId, long expectedVersion, OrderActionReason reasonCode,
        String note, RefundMode mode, Long amountCentavos, List<Line> lines, String managerOverrideToken,
        UUID paymentId, UUID registerId) {

    /** The most lines one refund may name, which is also the most lines an order may have. */
    public static final int MAX_LINES = 50;
    /** The most units one line may carry, which is what the order line's own bound allows. */
    public static final int MAX_QUANTITY = 99;

    public RefundRequestCommand {
        Objects.requireNonNull(clientRequestId, "clientRequestId");
        if (expectedVersion < 0) {
            throw RefundRules.invalid("expectedVersion must be 0 or more.");
        }
        if (reasonCode == null) {
            throw RefundRules.invalid("reasonCode is required.");
        }
        if (mode == null) {
            throw RefundRules.invalid("mode is required.");
        }
        note = RefundNotes.validated(note, reasonCode);
        requireAmount(mode, amountCentavos);
        lines = requireLines(mode, lines);
        managerOverrideToken = RefundNotes.validatedOverrideToken(managerOverrideToken);
    }

    /** A refund by a member who holds the act outright, so no manager approval rides along. */
    public RefundRequestCommand(UUID clientRequestId, long expectedVersion, OrderActionReason reasonCode,
            String note, RefundMode mode, Long amountCentavos, List<Line> lines) {
        this(clientRequestId, expectedVersion, reasonCode, note, mode, amountCentavos, lines, null, null, null);
    }

    /** A refund of a bill settled by a single tender, which is the shape every caller sent before mixed tender. */
    public RefundRequestCommand(UUID clientRequestId, long expectedVersion, OrderActionReason reasonCode,
            String note, RefundMode mode, Long amountCentavos, List<Line> lines, String managerOverrideToken) {
        this(clientRequestId, expectedVersion, reasonCode, note, mode, amountCentavos, lines,
                managerOverrideToken, null, null);
    }

    /** A refund that names the tender but not the drawer, which is a terminal with one register open. */
    public RefundRequestCommand(UUID clientRequestId, long expectedVersion, OrderActionReason reasonCode,
            String note, RefundMode mode, Long amountCentavos, List<Line> lines, String managerOverrideToken,
            UUID paymentId) {
        this(clientRequestId, expectedVersion, reasonCode, note, mode, amountCentavos, lines,
                managerOverrideToken, paymentId, null);
    }

    /**
     * Whole units of one line.
     *
     * @param orderItemId the staff line identifier the order payload carries
     */
    public record Line(UUID orderItemId, int quantity) {

        public Line {
            if (orderItemId == null) {
                throw RefundRules.invalid("lines[].orderItemId is required.");
            }
            if (quantity < 1 || quantity > MAX_QUANTITY) {
                throw RefundRules.invalid("lines[].quantity must be between 1 and " + MAX_QUANTITY + ".");
            }
        }
    }

    private static void requireAmount(RefundMode mode, Long amountCentavos) {
        if (mode == RefundMode.AMOUNT) {
            if (amountCentavos == null) {
                throw RefundRules.invalid("amountCentavos is required when mode is AMOUNT.");
            }
            if (amountCentavos < RefundRules.PROVIDER_MINIMUM_CENTAVOS
                    || amountCentavos > RefundProperties.ABSOLUTE_AMOUNT_BOUND) {
                throw RefundRules.invalid("amountCentavos must be between " + RefundRules.PROVIDER_MINIMUM_CENTAVOS
                        + " and " + RefundProperties.ABSOLUTE_AMOUNT_BOUND + ".");
            }
        } else if (amountCentavos != null) {
            throw RefundRules.invalid("amountCentavos is only allowed when mode is AMOUNT.");
        }
    }

    private static List<Line> requireLines(RefundMode mode, List<Line> lines) {
        if (mode != RefundMode.LINES) {
            if (lines != null && !lines.isEmpty()) {
                throw RefundRules.invalid("lines is only allowed when mode is LINES.");
            }
            return List.of();
        }
        if (lines == null || lines.isEmpty()) {
            throw RefundRules.invalid("lines is required when mode is LINES.");
        }
        if (lines.size() > MAX_LINES) {
            throw RefundRules.invalid("lines must hold at most " + MAX_LINES + " entries.");
        }
        Set<UUID> named = new HashSet<>();
        for (Line line : lines) {
            if (!named.add(line.orderItemId())) {
                throw RefundRules.invalid("lines must name each line once.");
            }
        }
        return List.copyOf(lines);
    }
}
