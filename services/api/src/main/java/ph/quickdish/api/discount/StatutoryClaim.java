package ph.quickdish.api.discount;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;
import ph.quickdish.api.common.crypto.EncryptedValue;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/** Encrypted evidence and audit state for one order's statutory claim. */
@Entity
@Table(name = "statutory_claims")
class StatutoryClaim implements TenantScoped {

    @Id
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    /** The order this claim was made on, or null when the claimant made it on a share of a tab. */
    @Column(name = "order_id", updatable = false)
    private UUID orderId;

    /**
     * The share of a tab this claim was made on, or null when it was made on an order. Exactly one of the two is
     * always set. A claim belongs to the share the claimant pays rather than to a round several diners ate from,
     * because a round is not a person: a senior who shares a round with three others must not exempt their VAT.
     */
    @Column(name = "tab_share_id", updatable = false)
    private UUID tabShareId;

    @Enumerated(EnumType.STRING)
    @Column(name = "claim_type", nullable = false, updatable = false)
    private StatutoryClaimType claimType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private StatutoryClaimStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "customer_preference", nullable = false, updatable = false)
    private DiscountPreference customerPreference;

    @Version
    @Column(nullable = false)
    private Long version;

    @Column(name = "id_type", nullable = false, updatable = false)
    private String idType;

    @Column(name = "id_reference_masked", nullable = false, updatable = false)
    private String idReferenceMasked;

    @Column(name = "customer_name_key_version", nullable = false, updatable = false)
    private int customerNameKeyVersion;

    @Column(name = "customer_name_nonce", nullable = false, updatable = false)
    private byte[] customerNameNonce;

    @Column(name = "customer_name_ciphertext", nullable = false, updatable = false)
    private byte[] customerNameCiphertext;

    @Column(name = "id_reference_key_version", nullable = false, updatable = false)
    private int idReferenceKeyVersion;

    @Column(name = "id_reference_nonce", nullable = false, updatable = false)
    private byte[] idReferenceNonce;

    @Column(name = "id_reference_ciphertext", nullable = false, updatable = false)
    private byte[] idReferenceCiphertext;

    @Column(name = "submitted_at", nullable = false, updatable = false)
    private Instant submittedAt;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "decided_by")
    private UUID decidedBy;

    @Column(name = "rejection_reason")
    private String rejectionReason;

    protected StatutoryClaim() {
    }

    static StatutoryClaim pending(TenantId tenant, UUID id, UUID orderId, StatutoryClaimType claimType,
            DiscountPreference customerPreference, String idType, String maskedReference,
            ClaimEvidenceCipher.SealedEvidence evidence, Instant now) {
        return row(tenant, id, orderId, null, claimType, customerPreference, idType, maskedReference, evidence,
                now);
    }

    /**
     * The same pending claim with a share of a tab as its subject. One claim system, one audit trail and one
     * answer to a question about it; only the subject column differs.
     */
    static StatutoryClaim pendingForShare(TenantId tenant, UUID id, UUID tabShareId, StatutoryClaimType claimType,
            DiscountPreference customerPreference, String idType, String maskedReference,
            ClaimEvidenceCipher.SealedEvidence evidence, Instant now) {
        return row(tenant, id, null, tabShareId, claimType, customerPreference, idType, maskedReference, evidence,
                now);
    }

    private static StatutoryClaim row(TenantId tenant, UUID id, UUID orderId, UUID tabShareId,
            StatutoryClaimType claimType, DiscountPreference customerPreference, String idType,
            String maskedReference, ClaimEvidenceCipher.SealedEvidence evidence, Instant now) {
        if ((orderId == null) == (tabShareId == null)) {
            throw new IllegalArgumentException("A claim names an order or a share, never both or neither");
        }
        StatutoryClaim claim = new StatutoryClaim();
        claim.id = id;
        claim.restaurantId = tenant.value();
        claim.orderId = orderId;
        claim.tabShareId = tabShareId;
        claim.claimType = claimType;
        claim.status = StatutoryClaimStatus.PENDING;
        claim.customerPreference = customerPreference;
        claim.idType = idType;
        claim.idReferenceMasked = maskedReference;
        claim.customerNameKeyVersion = evidence.name().keyVersion();
        claim.customerNameNonce = evidence.name().nonce();
        claim.customerNameCiphertext = evidence.name().ciphertext();
        claim.idReferenceKeyVersion = evidence.idReference().keyVersion();
        claim.idReferenceNonce = evidence.idReference().nonce();
        claim.idReferenceCiphertext = evidence.idReference().ciphertext();
        claim.submittedAt = now;
        return claim;
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    UUID getId() {
        return id;
    }

    UUID getOrderId() {
        return orderId;
    }

    /** The share this claim was made on, or null when it was made on an order. */
    UUID getTabShareId() {
        return tabShareId;
    }

    StatutoryClaimType getClaimType() {
        return claimType;
    }

    StatutoryClaimStatus getStatus() {
        return status;
    }

    /** What the claimant asked the selection to do. The only authoritative source of the preference. */
    DiscountPreference getCustomerPreference() {
        return customerPreference;
    }

    long getVersion() {
        return version;
    }

    String getIdType() {
        return idType;
    }

    String getIdReferenceMasked() {
        return idReferenceMasked;
    }

    Instant getSubmittedAt() {
        return submittedAt;
    }

    Instant getDecidedAt() {
        return decidedAt;
    }

    UUID getDecidedBy() {
        return decidedBy;
    }

    String getRejectionReason() {
        return rejectionReason;
    }

    EncryptedValue sealedName() {
        return new EncryptedValue(customerNameKeyVersion, customerNameNonce, customerNameCiphertext);
    }

    EncryptedValue sealedIdReference() {
        return new EncryptedValue(idReferenceKeyVersion, idReferenceNonce, idReferenceCiphertext);
    }

    void verify(UUID actor, Instant now) {
        requirePending();
        status = StatutoryClaimStatus.VERIFIED;
        decidedBy = actor;
        decidedAt = now;
        rejectionReason = null;
    }

    void reject(UUID actor, Instant now, String reason) {
        requirePending();
        status = StatutoryClaimStatus.REJECTED;
        decidedBy = actor;
        decidedAt = now;
        rejectionReason = reason;
    }

    /**
     * The order the claim belongs to will not be paid, so there is nothing left to verify. No member of staff
     * decided this, so the claim records no decider and no rejection reason.
     */
    void cancel(Instant now) {
        requirePending();
        status = StatutoryClaimStatus.CANCELLED;
        decidedAt = now;
    }

    private void requirePending() {
        if (status != StatutoryClaimStatus.PENDING) {
            throw new IllegalStateException("Claim is already " + status);
        }
    }
}
