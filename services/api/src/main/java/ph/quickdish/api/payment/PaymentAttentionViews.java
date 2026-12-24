package ph.quickdish.api.payment;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import ph.quickdish.api.payment.CashPaymentViews.SubjectKind;

/**
 * Response bodies of the Payments <em>Needs attention</em> queue: the payments somebody has to look at, and what
 * one of the three safe acts produced. Provider identifiers are never included here at all — the queue is read to
 * decide what to do next, not to trace a reference — and no checkout URL exists anywhere in it.
 */
public final class PaymentAttentionViews {

    private PaymentAttentionViews() {
    }

    /**
     * Why a payment is in the queue. The reason is on the row rather than in a log, because the cashier reading it
     * has a customer in front of them saying "it did not go through".
     */
    public enum AttentionReason {
        /** Reserved, but the provider never answered, and the wait is past the staleness window. */
        STALE_CREATING,
        /** Waiting for the customer past the staleness window. */
        STALE_PENDING,
        /** The attempt failed and nothing has settled against the subject since. */
        FAILED_UNSETTLED,
        /** The attempt closed unpaid and nothing has settled against the subject since. */
        EXPIRED_UNSETTLED
    }

    /**
     * The three safe acts. There is deliberately no "mark paid": whether a provider payment succeeded is the
     * provider's answer, and a figure this product invented would sit in the reports and on a receipt with nothing
     * to reconcile it against.
     */
    public enum AttentionAction {
        COLLECT_CASH,
        CANCEL_UNPAID_ORDER,
        RECREATE_ORDER
    }

    /**
     * One payment needing attention.
     *
     * @param subjectLabel the order number, or the tab's table and share, as the server's own rows name them;
     *        never a diner's name
     * @param method the rail the attempt was started on, or null when the provider never answered
     * @param lastFailureCode a stable code such as {@code HTTP_401} or {@code TIMEOUT}; never a provider body
     * @param reconciliationCode what the last reconciliation pass concluded, as a stable code
     * @param availableActions which of the three acts this row actually allows, decided here from the payment and
     *        its subject, so a console disables the rest rather than discovering the refusal
     */
    public record AttentionRow(UUID paymentId, AttentionReason reason, SubjectKind subjectKind, UUID subjectId,
            String subjectLabel, PaymentStatus status, long amountCentavos, String method, Instant createdAt,
            String lastFailureCode, String reconciliationCode, List<AttentionAction> availableActions) {
    }

    /** One page of payments needing attention, oldest first. */
    public record AttentionPage(List<AttentionRow> items, int page, int size, long totalElements,
            int totalPages) {
    }

    /**
     * What the act produced, so the console knows where to go next.
     *
     * @param paymentStatus the stuck payment's status once the act committed
     * @param orderId the order the act settled or cancelled, when it named one
     * @param heldCartId for {@code RECREATE_ORDER}, the cart the original lines were parked as
     * @param changeCentavos change due for {@code COLLECT_CASH}, in whole centavos; null for the other two acts
     */
    public record AttentionOutcome(UUID paymentId, AttentionAction action, PaymentStatus paymentStatus,
            UUID orderId, UUID heldCartId, Long changeCentavos) {
    }
}
