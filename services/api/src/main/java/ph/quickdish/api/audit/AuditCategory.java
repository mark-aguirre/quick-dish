package ph.quickdish.api.audit;

/**
 * Which part of the business an act belongs to. It is stored on the row rather than derived from the event name,
 * because the screen's primary filter is the category and one indexed equality beats an {@code IN} list of sixty
 * names that grows every phase; deriving it from a name prefix would also mean a rename silently re-files history.
 */
public enum AuditCategory {
    /** The catalog, its prices and its availability. */
    MENU,
    /** Anything that moved or unmade money, plus the acts that decide a discount. */
    MONEY,
    /** The restaurant's own configuration, its tables and its stations. */
    SETTINGS,
    /** Access and manager overrides. */
    STAFF,
    /** Shifts, drawers and the business day. */
    SHIFT,
    /** Retention, notices and data-subject requests. */
    PRIVACY
}
