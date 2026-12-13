package ph.quickdish.api.identity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/**
 * One invitation or password-reset link. Only the SHA-256 digest of the opaque token is stored, exactly as for
 * refresh tokens, so a stolen database row cannot be turned back into a working link.
 *
 * <p>A link is single use ({@code consumedAt}), revocable ({@code revokedAt}), short-lived
 * ({@code expiresAt}) and tenant-scoped: the digest is only ever looked up together with the restaurant id, so a
 * link cannot be matched, consumed or revoked across tenants. Issuing a new link for a member and purpose revokes
 * the previous one, and a partial unique index in the database makes a second live one unrepresentable.
 */
@Entity
@Table(name = "staff_credential_tokens")
public class StaffCredentialToken implements TenantScoped {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 16)
    private StaffCredentialPurpose purpose;

    @Column(name = "token_hash", nullable = false, updatable = false)
    private byte[] tokenHash;

    /** The administrator who issued it, or null for a self-service reset request. */
    @Column(name = "created_by", updatable = false)
    private UUID createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "consumed_at")
    private Instant consumedAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    protected StaffCredentialToken() {
    }

    private StaffCredentialToken(UUID restaurantId, UUID userId, StaffCredentialPurpose purpose, byte[] tokenHash,
            UUID createdBy, Instant createdAt, Instant expiresAt) {
        this.restaurantId = restaurantId;
        this.userId = userId;
        this.purpose = purpose;
        this.tokenHash = tokenHash;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    /**
     * Creates an unused link that expires {@code lifetime} after {@code now}.
     *
     * @param tokenHash the SHA-256 digest of the opaque token; the plaintext is never stored
     * @param createdBy the administrator who issued it, or null when the member asked for it themselves
     */
    static StaffCredentialToken issue(TenantId tenantId, UUID userId, StaffCredentialPurpose purpose,
            byte[] tokenHash, UUID createdBy, Instant now, Duration lifetime) {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(purpose, "purpose");
        Objects.requireNonNull(now, "now");
        if (Objects.requireNonNull(tokenHash, "tokenHash").length != 32) {
            throw new IllegalArgumentException("A SHA-256 digest is required");
        }
        if (Objects.requireNonNull(lifetime, "lifetime").isZero() || lifetime.isNegative()) {
            throw new IllegalArgumentException("A link must expire after it is created");
        }
        return new StaffCredentialToken(tenantId.value(), userId, purpose, tokenHash.clone(), createdBy, now,
                now.plus(lifetime));
    }

    /** True when this link may still be used: not consumed, not revoked and not yet expired. */
    boolean isUsable(Instant now) {
        return consumedAt == null && revokedAt == null && expiresAt.isAfter(now);
    }

    void markConsumed(Instant now) {
        this.consumedAt = now;
    }

    void markRevoked(Instant now) {
        this.revokedAt = now;
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    public UUID getId() {
        return id;
    }

    public UUID getUserId() {
        return userId;
    }

    public StaffCredentialPurpose getPurpose() {
        return purpose;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }
}
