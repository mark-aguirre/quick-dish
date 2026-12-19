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
 * One manager's authority for one other member to perform one overridable act.
 *
 * <p>It is the shape {@code staff_credential_tokens} already proves: 32 random bytes stored only as their SHA-256
 * digest, looked up only together with the restaurant id, single use, expiring, revocable, never logged and never
 * returned twice. What it adds is two people — the manager who approved and the member who asked — so the audit
 * row of the act it authorised names the approver, which a shared terminal PIN never could.
 *
 * <p>A grant binds a permission, not a subject: it approves one refund, not one particular order. That is stated
 * in the console's dialog copy, because it is the one thing about this mechanism a cashier could misread.
 */
@Entity
@Table(name = "staff_override_grants")
public class StaffOverrideGrant implements TenantScoped {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 40)
    private StaffPermission permission;

    @Column(name = "token_hash", nullable = false, updatable = false)
    private byte[] tokenHash;

    /** The manager who authorised it. Never the same person as {@link #requestedBy}. */
    @Column(name = "granted_by", nullable = false, updatable = false)
    private UUID grantedBy;

    /** The member who asked for it, and the only member who may spend it. */
    @Column(name = "requested_by", nullable = false, updatable = false)
    private UUID requestedBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "consumed_at")
    private Instant consumedAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    protected StaffOverrideGrant() {
    }

    private StaffOverrideGrant(UUID restaurantId, StaffPermission permission, byte[] tokenHash, UUID grantedBy,
            UUID requestedBy, Instant createdAt, Instant expiresAt) {
        this.restaurantId = restaurantId;
        this.permission = permission;
        this.tokenHash = tokenHash;
        this.grantedBy = grantedBy;
        this.requestedBy = requestedBy;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    /**
     * Mints an unspent grant that expires {@code lifetime} after {@code now}.
     *
     * @param tokenHash the SHA-256 digest of the opaque token; the plaintext is returned once and never stored
     */
    static StaffOverrideGrant mint(TenantId tenantId, StaffPermission permission, byte[] tokenHash,
            UUID grantedBy, UUID requestedBy, Instant now, Duration lifetime) {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(permission, "permission");
        Objects.requireNonNull(now, "now");
        if (Objects.requireNonNull(tokenHash, "tokenHash").length != 32) {
            throw new IllegalArgumentException("A SHA-256 digest is required");
        }
        if (Objects.requireNonNull(grantedBy, "grantedBy").equals(Objects.requireNonNull(requestedBy,
                "requestedBy"))) {
            throw new IllegalArgumentException("A grant needs two people");
        }
        if (Objects.requireNonNull(lifetime, "lifetime").isZero() || lifetime.isNegative()) {
            throw new IllegalArgumentException("A grant must expire after it is created");
        }
        return new StaffOverrideGrant(tenantId.value(), permission, tokenHash.clone(), grantedBy, requestedBy,
                now, now.plus(lifetime));
    }

    /** True when this grant may still be spent: not consumed, not revoked and not yet expired. */
    boolean isSpendable(Instant now) {
        return consumedAt == null && revokedAt == null && expiresAt.isAfter(now);
    }

    void markConsumed(Instant now) {
        this.consumedAt = now;
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    public UUID getId() {
        return id;
    }

    public StaffPermission getPermission() {
        return permission;
    }

    public UUID getGrantedBy() {
        return grantedBy;
    }

    public UUID getRequestedBy() {
        return requestedBy;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }
}
