package ph.quickdish.api.promotion;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;
import ph.quickdish.api.promotion.PromotionDefinition.ActivationMode;
import ph.quickdish.api.promotion.PromotionDefinition.PermitRequirement;
import ph.quickdish.api.promotion.PromotionDefinition.PromotionType;
import ph.quickdish.api.promotion.PromotionDefinition.StackingPolicy;

/** A promotion definition revision. Once published, database triggers make it immutable. */
@Entity
@Table(name = "promotion_revisions")
class PromotionRevision implements TenantScoped {

    @Id
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "promotion_id", nullable = false, updatable = false)
    private UUID promotionId;

    @Column(name = "revision_number", nullable = false, updatable = false)
    private int revisionNumber;

    @Column(nullable = false, length = 120)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "promotion_type", nullable = false)
    private PromotionType promotionType;

    @Enumerated(EnumType.STRING)
    @Column(name = "activation_mode", nullable = false)
    private ActivationMode activationMode;

    @Enumerated(EnumType.STRING)
    @Column(name = "stacking_policy", nullable = false)
    private StackingPolicy stackingPolicy;

    @Column(nullable = false)
    private int priority;

    @Column(name = "starts_at", nullable = false)
    private Instant startsAt;

    @Column(name = "ends_at", nullable = false)
    private Instant endsAt;

    @Column(name = "minimum_spend_centavos", nullable = false)
    private long minimumSpendCentavos;

    @Column(name = "maximum_discount_centavos")
    private Long maximumDiscountCentavos;

    @Column(name = "percentage_basis_points")
    private Integer percentageBasisPoints;

    @Column(name = "fixed_discount_centavos")
    private Long fixedDiscountCentavos;

    @Column(name = "include_add_ons", nullable = false)
    private boolean includeAddOns;

    @Column(name = "maximum_redemptions")
    private Long maximumRedemptions;

    @Column(name = "maximum_budget_centavos")
    private Long maximumBudgetCentavos;

    @Enumerated(EnumType.STRING)
    @Column(name = "permit_requirement", nullable = false)
    private PermitRequirement permitRequirement;

    @Column(name = "permit_agency", length = 80)
    private String permitAgency;

    @Column(name = "permit_number", length = 120)
    private String permitNumber;

    @Column(name = "permit_valid_from")
    private LocalDate permitValidFrom;

    @Column(name = "permit_valid_until")
    private LocalDate permitValidUntil;

    @Column(name = "published_at")
    private Instant publishedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected PromotionRevision() {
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

    int getRevisionNumber() {
        return revisionNumber;
    }

    Instant getPublishedAt() {
        return publishedAt;
    }
}
