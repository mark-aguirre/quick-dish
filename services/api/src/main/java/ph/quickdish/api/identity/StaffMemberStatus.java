package ph.quickdish.api.identity;

/**
 * Whether a staff member may sign in, and why not when they may not. The names match the
 * {@code staff_users_status_valid} database check and the contract's {@code StaffMemberStatus} enum.
 *
 * <p>An invited person is not a disabled person: they have no password yet, must not be able to sign in, and
 * belong in the staff list as waiting. That is the whole reason this replaced a boolean.
 */
public enum StaffMemberStatus {
    /** Invited, has no password yet, cannot sign in. */
    INVITED,
    /** Can sign in. Always has a password; the database enforces that. */
    ACTIVE,
    /** Cannot sign in. Every session and credential link of theirs is already revoked. */
    DEACTIVATED
}
