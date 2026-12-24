package ph.quickdish.api.offline;

/**
 * Why an offline act could not be applied, as a stable code the conflict screen branches on rather than reading
 * prose. The same list is a CHECK on the column, so a code this enum does not name cannot be stored.
 */
public enum OfflineConflictCode {

    /** The stock the sale reserved is no longer there. */
    STOCK_UNAVAILABLE,
    /** The promotion it priced against has ended, been paused, or run out of budget. */
    PROMOTION_LAPSED,
    /** A Senior Citizen or PWD claim still needs somebody to verify the ID card. */
    CLAIM_NEEDS_VERIFICATION,
    /** A receipt for that subject was already issued, so a second document would restate a handed-over one. */
    RECEIPT_ALREADY_ISSUED,
    /** The drawer was counted and closed on another terminal while this one was offline. */
    SHIFT_CLOSED_ELSEWHERE,
    /** The snapshot the act priced against was never issued by this server. */
    SNAPSHOT_UNKNOWN,
    /** It was issued, but a catalog change has retired it since. */
    SNAPSHOT_RETIRED,
    /** The bill had already been paid, by another terminal or online. */
    SUBJECT_ALREADY_SETTLED
}
