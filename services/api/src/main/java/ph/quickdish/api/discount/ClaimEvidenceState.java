package ph.quickdish.api.discount;

/**
 * What the reader of a claim may see of its evidence. It is an explicit state rather than something a client infers
 * from an absent name, because a client that has to guess will eventually print a sentinel string onto a document
 * a diner is handed.
 */
public enum ClaimEvidenceState {

    /** The full name is in this payload, for a caller holding {@code CLAIM_EVIDENCE_READ}. */
    AVAILABLE,

    /** The name is rendered as a first name and an initial, the way the identification number is masked. */
    MASKED,

    /**
     * The name and the full identification number were destroyed under the retention policy and the name is null.
     * Everything the register needs — the type, the mask, the decision, the actor and every centavo — is still on
     * the claim.
     */
    PURGED
}
