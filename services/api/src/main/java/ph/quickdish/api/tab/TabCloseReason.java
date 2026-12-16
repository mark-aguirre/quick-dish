package ph.quickdish.api.tab;

/**
 * Why a tab closed. Only {@link #PAID} is reached automatically, when the paid shares sum to the amount due;
 * every other reason names a decision a member of staff made. {@link #WALKOUT} and {@link #SETTLED_OFFLINE} leave
 * an unpaid amount that the reports state rather than hide.
 */
public enum TabCloseReason {
    PAID,
    STAFF_CLOSED,
    WALKOUT,
    SETTLED_OFFLINE,
    VOIDED;

    /** True for the four reasons a member of staff may name; {@code PAID} is never one of them. */
    public boolean isStaffReason() {
        return this != PAID;
    }
}
