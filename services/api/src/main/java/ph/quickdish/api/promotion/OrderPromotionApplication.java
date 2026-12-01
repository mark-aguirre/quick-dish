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
import ph.quickdish.api.promotion.PromotionDefinition.ActivationMode;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionType;
import ph.quickdish.api.promotion.PromotionEvaluation.AppliedPromotion;

/**
 * One merchant promotion as it was applied to one order: the name, type and activation of the published revision
 * that decided it, and the discount it produced. Nothing here is ever read back from the campaign, and no column is
 * updatable; the database also refuses UPDATE and DELETE of these rows, so a later edit, pause or archive leaves a
 * placed order exactly as it was sold.
 */
@Entity
@Table(name = "order_promotion_applications")
class OrderPromotionApplication implements TenantScoped {

    @Id
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "order_id", nullable = false, updatable = false)
    private UUID orderId;

    @Column(nullable = false, updatable = false)
    private int position;

    @Column(name = "promotion_id", nullable = false, updatable = false)
    private UUID promotionId;

    @Column(name = "revision_number", nullable = false, updatable = false)
    private int revisionNumber;

    @Column(nullable = false, updatable = false)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "promotion_type", nullable = false, updatable = false)
    private PromotionType promotionType;

    @Enumerated(EnumType.STRING)
    @Column(name = "activation_mode", nullable = false, updatable = false)
    private ActivationMode activationMode;

    @Column(name = "promo_code", updatable = false)
    private String promoCode;

    @Column(name = "discount_centavos", nullable = false, updatable = false)
    private long discountCentavos;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected OrderPromotionApplication() {
    }

    OrderPromotionApplication(TenantId tenantId, UUID orderId, int position, AppliedPromotion applied,
            String promoCode, Instant now) {
        this.id = UUID.randomUUID();
        this.restaurantId = tenantId.value();
        this.orderId = orderId;
        this.position = position;
        this.promotionId = applied.promotionId();
        this.revisionNumber = applied.revisionNumber();
        this.name = applied.name();
        this.promotionType = applied.type();
        this.activationMode = applied.activationMode();
        this.promoCode = applied.activationMode() == ActivationMode.PROMO_CODE ? promoCode : null;
        this.discountCentavos = applied.discountCentavos();
        this.createdAt = now;
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    UUID getId() {
        return id;
    }

    UUID getPromotionId() {
        return promotionId;
    }

    String getName() {
        return name;
    }

    PromotionType getPromotionType() {
        return promotionType;
    }

    ActivationMode getActivationMode() {
        return activationMode;
    }

    long getDiscountCentavos() {
        return discountCentavos;
    }
}
