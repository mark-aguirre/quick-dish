package ph.quickdish.api.ordering;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/** One step of an order's timeline: the status it entered and when. Numbered from 1 in the order they happened. */
@Entity
@Table(name = "order_status_events")
class OrderStatusEvent implements TenantScoped {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "order_id", nullable = false, updatable = false)
    private UUID orderId;

    @Column(nullable = false, updatable = false)
    private int sequence;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private OrderStatus status;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    protected OrderStatusEvent() {
    }

    OrderStatusEvent(TenantId tenantId, UUID orderId, int sequence, OrderStatus status, Instant occurredAt) {
        this.restaurantId = tenantId.value();
        this.orderId = orderId;
        this.sequence = sequence;
        this.status = status;
        this.occurredAt = occurredAt;
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    int getSequence() {
        return sequence;
    }

    OrderStatus getStatus() {
        return status;
    }

    Instant getOccurredAt() {
        return occurredAt;
    }
}
