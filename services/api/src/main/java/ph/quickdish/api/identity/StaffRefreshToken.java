package ph.quickdish.api.identity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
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
 * One refresh token of a staff session. Only the SHA-256 digest of the opaque token is stored. Tokens of
 * one login form a family: every rotation continues the family, and presenting a token that was already
 * used (or revoked) means it may have been stolen, so the whole family is revoked.
 */
@Entity
@Table(name = "staff_refresh_tokens")
public class StaffRefreshToken implements TenantScoped {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "family_id", nullable = false, updatable = false)
    private UUID familyId;

    @Column(name = "token_hash", nullable = false, updatable = false)
    private byte[] tokenHash;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "used_at")
    private Instant usedAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    protected StaffRefreshToken() {
    }

    private StaffRefreshToken(UUID restaurantId, UUID userId, UUID familyId, byte[] tokenHash, Instant createdAt,
            Instant expiresAt) {
        this.restaurantId = restaurantId;
        this.userId = userId;
        this.familyId = familyId;
        this.tokenHash = tokenHash;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    /** Creates an unused token that expires {@code lifetime} after {@code now}. */
    static StaffRefreshToken issue(TenantId tenantId, UUID userId, UUID familyId, byte[] tokenHash, Instant now,
            Duration lifetime) {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(familyId, "familyId");
        if (Objects.requireNonNull(tokenHash, "tokenHash").length != 32) {
            throw new IllegalArgumentException("A SHA-256 digest is required");
        }
        return new StaffRefreshToken(tenantId.value(), userId, familyId, tokenHash.clone(), now, now.plus(lifetime));
    }

    boolean isUsed() {
        return usedAt != null;
    }

    boolean isRevoked() {
        return revokedAt != null;
    }

    boolean isExpired(Instant now) {
        return !expiresAt.isAfter(now);
    }

    void markUsed(Instant now) {
        this.usedAt = now;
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

    public UUID getFamilyId() {
        return familyId;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }
}
