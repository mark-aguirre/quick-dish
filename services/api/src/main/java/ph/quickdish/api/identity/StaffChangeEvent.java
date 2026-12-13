package ph.quickdish.api.identity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/**
 * One record of who changed whose access, written in the same transaction as the change itself, so it can never
 * disagree with what happened. It answers the question a restaurant actually asks later ("who removed Ana's
 * access, and when?") from SQL; it is not a general audit log and has no screen in this release.
 *
 * <p>Append-only: there are no setters and the repository exposes no update or delete.
 */
@Entity
@Table(name = "staff_change_events")
public class StaffChangeEvent implements TenantScoped {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    /** Null when the subject acted for themselves: accepting an invitation, or asking for and completing a reset. */
    @Column(name = "actor_user_id", updatable = false)
    private UUID actorUserId;

    @Column(name = "subject_user_id", nullable = false, updatable = false)
    private UUID subjectUserId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 32)
    private StaffChangeAction action;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "previous_roles", updatable = false, columnDefinition = "text[]")
    private String[] previousRoles;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "new_roles", updatable = false, columnDefinition = "text[]")
    private String[] newRoles;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected StaffChangeEvent() {
    }

    private StaffChangeEvent(UUID restaurantId, UUID actorUserId, UUID subjectUserId, StaffChangeAction action,
            String[] previousRoles, String[] newRoles) {
        this.restaurantId = restaurantId;
        this.actorUserId = actorUserId;
        this.subjectUserId = subjectUserId;
        this.action = action;
        this.previousRoles = previousRoles;
        this.newRoles = newRoles;
    }

    /** A change an administrator made to someone's access, with no role sets to record. */
    static StaffChangeEvent by(TenantId tenantId, UUID actorUserId, UUID subjectUserId, StaffChangeAction action) {
        return of(tenantId, actorUserId, subjectUserId, action, null, null);
    }

    /** A change the subject made themselves: accepting an invitation, asking for or completing a reset. */
    static StaffChangeEvent bySelf(TenantId tenantId, UUID subjectUserId, StaffChangeAction action) {
        return of(tenantId, null, subjectUserId, action, null, null);
    }

    /** A role change, with both sets so the record says what was taken away as well as what was granted. */
    static StaffChangeEvent roleChange(TenantId tenantId, UUID actorUserId, UUID subjectUserId,
            String[] previousRoles, String[] newRoles) {
        return of(tenantId, actorUserId, subjectUserId, StaffChangeAction.ROLES_CHANGED, previousRoles, newRoles);
    }

    private static StaffChangeEvent of(TenantId tenantId, UUID actorUserId, UUID subjectUserId,
            StaffChangeAction action, String[] previousRoles, String[] newRoles) {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(subjectUserId, "subjectUserId");
        Objects.requireNonNull(action, "action");
        return new StaffChangeEvent(tenantId.value(), actorUserId, subjectUserId, action,
                previousRoles == null ? null : previousRoles.clone(),
                newRoles == null ? null : newRoles.clone());
    }

    @PrePersist
    void onCreate() {
        createdAt = Instant.now();
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    public UUID getId() {
        return id;
    }

    public StaffChangeAction getAction() {
        return action;
    }

    public UUID getSubjectUserId() {
        return subjectUserId;
    }

    public UUID getActorUserId() {
        return actorUserId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
