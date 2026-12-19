package ph.quickdish.api.privacy;

/**
 * The small closed vocabularies of the register, each one also a check constraint in {@code V37}. They live in one
 * file because each is three to six names with no behaviour, and reading them together is how the workflow in the
 * runbook is read.
 */
public final class DataSubjectRequestEnums {

    private DataSubjectRequestEnums() {
    }

    /** Whether the request is about a diner who claimed a statutory discount, or about a member of the team. */
    public enum SubjectKind {
        DINER,
        STAFF
    }

    /** What the data subject asked for. */
    public enum RequestKind {
        ACCESS,
        CORRECTION,
        DELETION
    }

    /** How the request arrived at the restaurant. There is no diner-facing portal, by design. */
    public enum RequestChannel {
        IN_PERSON,
        EMAIL,
        PHONE,
        LETTER
    }

    /**
     * How the requester was identified: a card shown at the counter, a card matched against the claim's own sealed
     * evidence, or a staff member signed in to their own account.
     */
    public enum VerificationMethod {
        ID_PRESENTED,
        ID_ON_FILE_MATCHED,
        STAFF_ACCOUNT_AUTHENTICATED
    }

    /**
     * Why a request was closed without being fulfilled. {@code STATUTORY_RETENTION} is the lawful refusal of a
     * deletion the tax law still requires the records for, and it always comes with the date they go automatically;
     * {@code WITHDRAWN_BY_REQUESTER} accompanies the {@code WITHDRAWN} state, because the audit catalog is frozen
     * and already carries "closed without fulfilling".
     */
    public enum ReasonCode {
        STATUTORY_RETENTION,
        IDENTITY_UNVERIFIED,
        WITHDRAWN_BY_REQUESTER,
        NOT_THE_DATA_SUBJECT,
        NO_RECORDS_HELD,
        MANIFESTLY_UNFOUNDED
    }

    /**
     * What was done to answer the request. {@code DINER_ID_REFERENCE_ANNOTATION} records a corrected number
     * against the claim instead of rewriting it: the number is the evidence that the discount was lawfully
     * granted, so a wrong one means a wrongly granted claim, which is a refund or a void rather than a spelling
     * fix.
     */
    public enum FulfilmentAction {
        DINER_ACCESS_PACK,
        DINER_NAME_CORRECTION,
        DINER_ID_REFERENCE_ANNOTATION,
        DINER_EVIDENCE_PURGE,
        STAFF_ACCESS_PACK,
        STAFF_ERASURE;

        /** Whether this action is about a diner's claim records rather than a member of the team. */
        public boolean isDiner() {
            return this != STAFF_ACCESS_PACK && this != STAFF_ERASURE;
        }
    }

    /** The outcome a closure names. A withdrawal needs no reason code, because withdrawal is the reason. */
    public enum ClosureOutcome {
        REFUSED,
        WITHDRAWN
    }
}
