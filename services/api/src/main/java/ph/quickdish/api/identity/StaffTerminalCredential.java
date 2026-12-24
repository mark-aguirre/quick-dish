package ph.quickdish.api.identity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/**
 * One member's terminal re-entry code, as a digest and never as the code.
 *
 * <p>It is quick re-entry for a member the session already identifies, not a second way to sign in: it names no
 * role, carries no permission and cannot start a session of its own. There is one active code per member, so
 * setting a new one replaces this row rather than appending a second, and "the member's code" is never two values
 * at once.
 *
 * <p>The failure counter and the lockout live here rather than in memory, unlike {@link LoginThrottle}: the
 * terminal of a restaurant that cannot reach the API is exactly the one that gets restarted, and a lockout a
 * restart forgives is not a lockout.
 */
@Entity
@Table(name = "staff_terminal_credentials")
class StaffTerminalCredential implements TenantScoped {

    @Id
    @Column(updatable = false)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "staff_user_id", nullable = false, updatable = false)
    private UUID staffUserId;

    @Column(name = "code_digest", nullable = false, length = 255)
    private String codeDigest;

    @Column(name = "failed_attempts", nullable = false)
    private int failedAttempts;

    @Column(name = "locked_until")
    private Instant lockedUntil;

    /** Who set it, which is not always its owner: a manager may issue a cashier's first code. */
    @Column(name = "set_by", nullable = false)
    private UUID setBy;

    @Column(name = "set_at", nullable = false)
    private Instant setAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected StaffTerminalCredential() {
    }

    static StaffTerminalCredential issue(TenantId tenant, UUID staffUserId, String codeDigest, UUID setBy,
            Instant now) {
        StaffTerminalCredential credential = new StaffTerminalCredential();
        credential.id = UUID.randomUUID();
        credential.restaurantId = tenant.value();
        credential.staffUserId = staffUserId;
        credential.codeDigest = codeDigest;
        credential.failedAttempts = 0;
        credential.setBy = setBy;
        credential.setAt = now;
        credential.updatedAt = now;
        return credential;
    }

    /** Replaces the code. A new code clears any lockout: the person who set it is standing at the terminal. */
    void replace(String codeDigest, UUID setBy, Instant now) {
        this.codeDigest = codeDigest;
        this.failedAttempts = 0;
        this.lockedUntil = null;
        this.setBy = setBy;
        this.setAt = now;
        this.updatedAt = now;
    }

    void recordFailure(int failedAttempts, Instant lockedUntil, Instant now) {
        this.failedAttempts = failedAttempts;
        this.lockedUntil = lockedUntil;
        this.updatedAt = now;
    }

    void clearFailures(Instant now) {
        this.failedAttempts = 0;
        this.lockedUntil = null;
        this.updatedAt = now;
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    UUID getStaffUserId() {
        return staffUserId;
    }

    String getCodeDigest() {
        return codeDigest;
    }

    int getFailedAttempts() {
        return failedAttempts;
    }

    Instant getLockedUntil() {
        return lockedUntil;
    }

    UUID getSetBy() {
        return setBy;
    }

    Instant getSetAt() {
        return setAt;
    }
}
