package ph.quickdish.api.promotion;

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
import ph.quickdish.api.promotion.PromotionEvaluation.ComponentType;

/**
 * Where one promotion application's discount landed: the exact centavos taken off one component of one order line.
 * The rows of an application add up to its discount, and the rows of a line add up to that line's merchant
 * discount; the database checks both when the checkout transaction commits. Like the applications, the rows are
 * append-only.
 */
@Entity
@Table(name = "order_promotion_adjustments")
class OrderPromotionAdjustment implements TenantScoped {

    @Id
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "order_id", nullable = false, updatable = false)
    private UUID orderId;

    @Column(name = "application_id", nullable = false, updatable = false)
    private UUID applicationId;

    @Column(name = "order_item_id", nullable = false, updatable = false)
    private UUID orderItemId;

    @Enumerated(EnumType.STRING)
    @Column(name = "component_type", nullable = false, updatable = false)
    private ComponentType componentType;

    @Column(name = "component_id", nullable = false, updatable = false)
    private UUID componentId;

    @Column(name = "discount_centavos", nullable = false, updatable = false)
    private long discountCentavos;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected OrderPromotionAdjustment() {
    }

    OrderPromotionAdjustment(TenantId tenantId, UUID orderId, UUID applicationId, UUID orderItemId,
            ComponentType componentType, UUID componentId, long discountCentavos, Instant now) {
        this.id = UUID.randomUUID();
        this.restaurantId = tenantId.value();
        this.orderId = orderId;
        this.applicationId = applicationId;
        this.orderItemId = orderItemId;
        this.componentType = componentType;
        this.componentId = componentId;
        this.discountCentavos = discountCentavos;
        this.createdAt = now;
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    UUID getId() {
        return id;
    }
}
