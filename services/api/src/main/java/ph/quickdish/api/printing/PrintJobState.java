package ph.quickdish.api.printing;

/**
 * What happened to one attempt. {@code OFFLINE} is kept apart from {@code FAILED} on purpose: a register with no
 * reachable printer has a document that is still printable once the device returns, while a device that answered
 * an error has one that needs somebody to look at it.
 */
public enum PrintJobState {

    QUEUED,
    PRINTED,
    FAILED,
    OFFLINE;

    /** Whether the attempt is finished. Only a printed job is: a failure and an offline register may be retried. */
    public boolean isSettled() {
        return this == PRINTED;
    }
}
