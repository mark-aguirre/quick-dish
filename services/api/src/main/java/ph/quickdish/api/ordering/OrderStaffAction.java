package ph.quickdish.api.ordering;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/**
 * One staff act on one order: a cancel or a refund, who did it, why, and the refund it created when it created
 * one. The table is insert-only by database trigger, because it is the provenance of every money move the
 * restaurant made, so there is no setter here and no update path.
 *
 * <p>It is reached only through {@link OrderAmendment}: the two classes that write and count its rows live in the
 * payment feature, and a trail of acts on an order belongs to this one.
 */
@Entity
@Table(name = "order_staff_actions")
class OrderStaffAction implements TenantScoped {

    @Id
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "order_id", nullable = false, updatable = false)
    private UUID orderId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 30)
    private OrderAction action;

    @Enumerated(EnumType.STRING)
    @Column(name = "reason_code", nullable = false, updatable = false, length = 30)
    private OrderActionReason reasonCode;

    @Column(updatable = false, length = 280)
    private String note;

    @Column(name = "actor_id", nullable = false, updatable = false)
    private UUID actorId;

    /** The refund this act created, or null for an act that moved no money. */
    @Column(name = "refund_id", updatable = false)
    private UUID refundId;

    /** The caller's own key, so a double-tapped confirm is a replay. Null for the passes, which have no caller. */
    @Column(name = "client_request_id", updatable = false)
    private UUID clientRequestId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected OrderStaffAction() {
    }

    OrderStaffAction(TenantId tenantId, UUID orderId, OrderAction action, OrderActionReason reasonCode, String note,
            UUID actorId, UUID refundId, UUID clientRequestId, Instant createdAt) {
        this.id = UUID.randomUUID();
        this.restaurantId = tenantId.value();
        this.orderId = orderId;
        this.action = action;
        this.reasonCode = reasonCode;
        this.note = note;
        this.actorId = actorId;
        this.refundId = refundId;
        this.clientRequestId = clientRequestId;
        this.createdAt = createdAt;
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

    OrderAction getAction() {
        return action;
    }

    OrderActionReason getReasonCode() {
        return reasonCode;
    }

    String getNote() {
        return note;
    }

    UUID getActorId() {
        return actorId;
    }

    UUID getRefundId() {
        return refundId;
    }

    Instant getCreatedAt() {
        return createdAt;
    }
}
