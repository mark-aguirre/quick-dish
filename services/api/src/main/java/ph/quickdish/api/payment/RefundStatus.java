package ph.quickdish.api.payment;

/**
 * Where one refund is. Forward only, and the last two are terminal, which the database enforces with a guard
 * trigger.
 *
 * <p>The provider's own {@code pending} and {@code processing} both map to {@link #PENDING}: they carry the same
 * instruction here (wait, then read again) and the same sentence to the diner.
 */
public enum RefundStatus {
    /** Committed here with a lease; no decision has been heard from the provider yet. */
    REQUESTED,
    /** The provider accepted it and is working on it, so the money is on its way. */
    PENDING,
    /** The money went back, or the refund was a void that moved none. */
    SUCCEEDED,
    /** The provider refused it, or it was given up on. Retrying means creating another refund. */
    FAILED;

    /** True while some worker is still responsible for this refund, which is also when it may carry a lease. */
    boolean isWaiting() {
        return this == REQUESTED || this == PENDING;
    }
}
