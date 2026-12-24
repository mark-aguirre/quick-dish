package ph.quickdish.api.shift;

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
 * One movement of physical cash into or out of an open drawer that is neither a sale nor a refund: a bank deposit,
 * petty cash, a supplier paid from the till, a float top-up or a correction.
 *
 * <p>Every column is {@code updatable = false} and a trigger refuses an update or a delete outright, because a
 * drawer record the application can rewrite is not a record. A mistake is corrected by the opposite movement with
 * the reason {@code CORRECTION}, which leaves both acts and both actors in the trail.
 */
@Entity
@Table(name = "cash_movements")
class CashMovement implements TenantScoped {

    @Id
    @Column(updatable = false)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "shift_id", nullable = false, updatable = false)
    private UUID shiftId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 12)
    private CashMovementKind kind;

    /** Always positive: the kind carries the direction, which the database also checks. */
    @Column(name = "amount_centavos", nullable = false, updatable = false)
    private long amountCentavos;

    @Enumerated(EnumType.STRING)
    @Column(name = "reason_code", nullable = false, updatable = false, length = 30)
    private CashMovementReason reasonCode;

    @Column(updatable = false, length = 280)
    private String note;

    @Column(name = "actor_id", nullable = false, updatable = false)
    private UUID actorId;

    @Column(name = "client_request_id", nullable = false, updatable = false)
    private UUID clientRequestId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected CashMovement() {
    }

    static CashMovement record(TenantId tenant, UUID shiftId, CashMovementKind kind, long amountCentavos,
            CashMovementReason reasonCode, String note, UUID actorId, UUID clientRequestId, Instant now) {
        CashMovement movement = new CashMovement();
        movement.id = UUID.randomUUID();
        movement.restaurantId = tenant.value();
        movement.shiftId = shiftId;
        movement.kind = kind;
        movement.amountCentavos = amountCentavos;
        movement.reasonCode = reasonCode;
        movement.note = note;
        movement.actorId = actorId;
        movement.clientRequestId = clientRequestId;
        movement.createdAt = now;
        return movement;
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    UUID getId() {
        return id;
    }

    UUID getShiftId() {
        return shiftId;
    }

    CashMovementKind getKind() {
        return kind;
    }

    long getAmountCentavos() {
        return amountCentavos;
    }

    CashMovementReason getReasonCode() {
        return reasonCode;
    }

    String getNote() {
        return note;
    }

    UUID getActorId() {
        return actorId;
    }

    /** The key this movement was recorded under, which is also how its audit row — and its approver — is found. */
    UUID getClientRequestId() {
        return clientRequestId;
    }

    Instant getCreatedAt() {
        return createdAt;
    }
}
