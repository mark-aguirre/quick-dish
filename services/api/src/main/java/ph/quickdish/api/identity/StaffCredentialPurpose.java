package ph.quickdish.api.identity;

/**
 * What a credential link is for. A token is only ever looked up together with its purpose, so a reset link can
 * never be presented to the invitation route or the other way round. The names match the
 * {@code staff_credential_tokens_purpose_valid} database check.
 */
public enum StaffCredentialPurpose {
    /** "Set your password and join this restaurant." Lives for days. */
    INVITE,
    /** "Choose a new password." Lives for an hour. */
    PASSWORD_RESET
}
