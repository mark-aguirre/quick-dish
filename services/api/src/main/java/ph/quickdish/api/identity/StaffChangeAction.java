package ph.quickdish.api.identity;

/**
 * What happened to a staff member's access. The names match the {@code staff_change_events_action_valid}
 * database check, so a value this enum can hold is a value the table accepts.
 */
public enum StaffChangeAction {
    INVITED,
    INVITE_RESENT,
    INVITE_ACCEPTED,
    ROLES_CHANGED,
    DEACTIVATED,
    REACTIVATED,
    PASSWORD_RESET_REQUESTED,
    PASSWORD_RESET_SENT,
    PASSWORD_RESET_COMPLETED
}
