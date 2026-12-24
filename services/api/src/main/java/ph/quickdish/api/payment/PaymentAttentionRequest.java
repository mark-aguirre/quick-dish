package ph.quickdish.api.payment;

import java.util.UUID;
import ph.quickdish.api.ordering.OrderActionReason;
import ph.quickdish.api.payment.PaymentAttentionViews.AttentionAction;

/**
 * One act on one stuck payment. Which of the optional fields is required is decided by {@code action}: a tender
 * for the cash act, a reason for the cancel, and neither for recreating the order.
 *
 * @param tenderedCentavos what the customer handed over, in whole centavos. The change is the server's
 *        arithmetic, never the client's
 */
public record PaymentAttentionRequest(UUID clientRequestId, AttentionAction action, Long tenderedCentavos,
        OrderActionReason reasonCode, String note) {

    public PaymentAttentionRequest {
        if (clientRequestId == null) {
            throw RefundRules.invalid("clientRequestId is required.");
        }
    }

    AttentionAction requireAction() {
        if (action == null) {
            throw RefundRules.invalid(
                    "action is required and must be COLLECT_CASH, CANCEL_UNPAID_ORDER or RECREATE_ORDER.");
        }
        return action;
    }

    /** The tender the cash act needs. Its bounds are {@link CashTenderCommand}'s, checked where they belong. */
    long requireTendered() {
        if (tenderedCentavos == null) {
            throw CashRules.tenderInvalid("tenderedCentavos is required for COLLECT_CASH.");
        }
        return tenderedCentavos;
    }

    /** The reason the cancel is recorded under, which the order's own trail requires. */
    OrderActionReason requireReason() {
        if (reasonCode == null) {
            throw RefundRules.invalid("reasonCode is required for CANCEL_UNPAID_ORDER.");
        }
        return reasonCode;
    }
}
