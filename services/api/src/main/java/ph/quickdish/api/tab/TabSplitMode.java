package ph.quickdish.api.tab;

/**
 * How one bill is divided. {@link #FULL} is a single share for the whole tab, {@link #EVEN} is N equal shares,
 * {@link #ITEMS} assigns whole units of named lines to shares, and {@link #SEATS} is the same assignment derived
 * from each round's chair.
 */
public enum TabSplitMode {
    FULL,
    EVEN,
    ITEMS,
    SEATS;

    /**
     * True when a share of this mode holds whole units, which is what makes a line refund possible and what the
     * {@code tab_share_items.quantity} check requires. A {@code FULL} or {@code EVEN} share holds a portion of
     * every line, and a portion of a unit is not a unit count.
     */
    public boolean assignsWholeUnits() {
        return this == ITEMS || this == SEATS;
    }

    /** True when the plan's shares are named by an explicit assignment rather than derived from a count. */
    public boolean needsAssignments() {
        return assignsWholeUnits();
    }
}
