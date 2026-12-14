package ph.quickdish.api.ordering;

/**
 * What a staff member did to an order, as recorded in the insert-only action trail. The names are stored as text
 * and constrained by the database ({@code order_staff_actions_action_valid}).
 *
 * <p>{@link #CANCEL_UNPAID} never moves money: there was nothing to move. The other four move it, or try to: a
 * paid cancel may find no payment row at all (a zero-pay order a promotion covered completely) or a money gate in
 * its way, and then it names no refund either.
 */
public enum OrderAction {
    /** An order nobody had paid was cancelled, after the provider confirmed its checkout is closed. */
    CANCEL_UNPAID,
    /** A paid order was cancelled, which refunds the whole remaining refundable amount. */
    CANCEL_PAID,
    /** Everything still refundable was refunded. */
    REFUND_FULL,
    /** A stated amount was refunded. */
    REFUND_AMOUNT,
    /** Whole units of named lines were refunded and left the ticket. */
    REFUND_LINES
}
