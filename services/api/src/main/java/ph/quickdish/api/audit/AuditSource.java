package ph.quickdish.api.audit;

/** Where an act came from. A console act always names the member who performed it. */
public enum AuditSource {
    /** A signed-in staff member. The row always carries an actor. */
    STAFF_CONSOLE,
    /** A scheduled job of this product. */
    SYSTEM,
    /** A QuickDish operator route. */
    INTERNAL_API
}
