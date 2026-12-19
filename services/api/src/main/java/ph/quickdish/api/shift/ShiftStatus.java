package ph.quickdish.api.shift;

/**
 * Where a drawer stands. There is no reopen: a closed shift is a counted drawer, and a correction is a drawer
 * movement with a reason and an actor, not an edit to a count somebody already made.
 */
public enum ShiftStatus {

    /** Trading. Cash may be taken against it, returned out of it and moved in or out of it. */
    OPEN,

    /** Counted. Its count, its expected amount and their difference are recorded for ever. */
    CLOSED
}
