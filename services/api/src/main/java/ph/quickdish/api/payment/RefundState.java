package ph.quickdish.api.payment;

/**
 * Where an order or a payment stands between nothing refunded and fully refunded. It is derived in the view layer
 * from the payment's amount and its two refund counters and is never stored, so it cannot disagree with them.
 */
public enum RefundState {
    NONE,
    PENDING,
    PARTIALLY_REFUNDED,
    FULLY_REFUNDED;

    /**
     * @param amountCentavos what the payment took
     * @param refundedCentavos the total of its succeeded refunds
     * @param pendingCentavos the total of its requested and pending refunds
     */
    static RefundState of(long amountCentavos, long refundedCentavos, long pendingCentavos) {
        if (refundedCentavos >= amountCentavos && amountCentavos > 0) {
            return FULLY_REFUNDED;
        }
        if (pendingCentavos > 0) {
            return PENDING;
        }
        if (refundedCentavos > 0) {
            return PARTIALLY_REFUNDED;
        }
        return NONE;
    }
}
