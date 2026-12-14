package ph.quickdish.api.payment;

/**
 * How much of an order a refund takes back. Stored as {@code order_refunds.kind} and constrained by the database.
 *
 * <p>An order uses either {@link #AMOUNT} or {@link #LINES}, never both: the two carry different definitions of
 * "what remains", and reconciling them would mean inventing fractional line quantities. {@link #FULL} is outside
 * that quarrel — it needs no definition of which units, so it is allowed in both and establishes neither.
 */
public enum RefundMode {
    /** Everything still refundable, which drives the remainder to zero. */
    FULL,
    /** A stated amount, which reduces the remainder proportionally. */
    AMOUNT,
    /** Whole units of named lines, which recomputes the remainder from the quantities that are left. */
    LINES
}
