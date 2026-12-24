package ph.quickdish.api.payment;

/**
 * Whether a bill still owes anything. {@code SETTLED} means the allocations have reached the amount due, which is
 * the only state in which the subject is released; the database states it and the settled figure as one fact, so
 * the two can never disagree.
 */
public enum SettlementStatus {

    OPEN,
    SETTLED
}
