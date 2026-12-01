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
import ph.quickdish.api.promotion.PromotionDefinition.TargetPurpose;

/** One include or exclude target for a promotion revision. The database requires exactly one target id. */
@Entity
@Table(name = "promotion_targets")
class PromotionTarget implements TenantScoped {

    @Id
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "promotion_id", nullable = false, updatable = false)
    private UUID promotionId;

    @Column(name = "revision_number", nullable = false, updatable = false)
    private int revisionNumber;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TargetPurpose purpose;

    @Column(name = "product_id")
    private UUID productId;

    @Column(name = "category_id")
    private UUID categoryId;

    @Column(name = "table_id")
    private UUID tableId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected PromotionTarget() {
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    UUID getId() {
        return id;
    }
}
