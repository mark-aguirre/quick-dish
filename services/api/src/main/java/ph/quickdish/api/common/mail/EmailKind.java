package ph.quickdish.api.common.mail;

/**
 * What a message is for. It is the only dimension of the email counters and the only part of a message that is
 * ever logged, so the set stays small and carries nothing about a recipient.
 */
public enum EmailKind {
    STAFF_INVITE,
    STAFF_PASSWORD_RESET
}
