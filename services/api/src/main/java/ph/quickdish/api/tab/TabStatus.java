package ph.quickdish.api.tab;

/**
 * Where a table's running bill is in its life. {@link #OPEN} takes rounds and may be split; {@link #SETTLING} has a
 * live split plan, so it takes no further rounds until the plan is paid or cancelled; {@link #CLOSED} is terminal
 * and ordering at that table again opens a new tab.
 */
public enum TabStatus {
    OPEN,
    SETTLING,
    CLOSED;

    /** True while the tab still holds a table, which is what the one-live-tab-per-table index is about. */
    public boolean isLive() {
        return this != CLOSED;
    }
}
