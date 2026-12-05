package ph.quickdish.api.discount;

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

/** Immutable persisted result of one versioned order calculation. */
@Entity
@Table(name = "calculation_snapshots")
public class CalculationSnapshot implements TenantScoped {

    /**
     * Version 3.0 makes the merchant and statutory benefits alternatives on the same eligible amount, selected by
     * {@code BestEligibleDiscountSelector}.
     */
    public static final String CALCULATION_VERSION = "QUICKDISH_CALCULATION_3.0";

    @Id
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "order_id", nullable = false, updatable = false)
    private UUID orderId;

    @Column(name = "claim_id", updatable = false)
    private UUID claimId;

    @Column(name = "calculation_version", nullable = false, updatable = false)
    private String calculationVersion;

    @Column(name = "policy_version", nullable = false, updatable = false)
    private String policyVersion;

    @Column(name = "promotion_policy_version", updatable = false)
    private String promotionPolicyVersion;

    @Enumerated(EnumType.STRING)
    @Column(name = "claim_type", updatable = false)
    private StatutoryClaimType claimType;

    @Enumerated(EnumType.STRING)
    @Column(name = "claim_status", updatable = false)
    private StatutoryClaimStatus claimStatus;

    @Column(nullable = false, updatable = false)
    private boolean provisional;

    @Column(name = "gross_centavos", nullable = false, updatable = false)
    private long grossCentavos;

    @Column(name = "merchant_discount_centavos", nullable = false, updatable = false)
    private long merchantDiscountCentavos;

    @Column(name = "eligible_gross_centavos", nullable = false, updatable = false)
    private long eligibleGrossCentavos;

    @Column(name = "eligible_base_centavos", nullable = false, updatable = false)
    private long eligibleBaseCentavos;

    @Column(name = "vat_exempt_centavos", nullable = false, updatable = false)
    private long vatExemptCentavos;

    @Column(name = "discount_centavos", nullable = false, updatable = false)
    private long discountCentavos;

    @Column(name = "non_eligible_centavos", nullable = false, updatable = false)
    private long nonEligibleCentavos;

    @Column(name = "payable_centavos", nullable = false, updatable = false)
    private long payableCentavos;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected CalculationSnapshot() {
    }

    static CalculationSnapshot create(TenantId tenant, UUID orderId, UUID claimId,
            StatutoryClaimType claimType, StatutoryClaimStatus claimStatus, boolean provisional,
            String promotionPolicyVersion, StatutoryCalculation calculation, Instant now) {
        CalculationSnapshot snapshot = new CalculationSnapshot();
        snapshot.id = UUID.randomUUID();
        snapshot.restaurantId = tenant.value();
        snapshot.orderId = orderId;
        snapshot.claimId = claimId;
        snapshot.calculationVersion = CALCULATION_VERSION;
        snapshot.policyVersion = StatutoryPolicy.VERSION;
        snapshot.promotionPolicyVersion = promotionPolicyVersion;
        snapshot.claimType = claimType;
        snapshot.claimStatus = claimStatus;
        snapshot.provisional = provisional;
        snapshot.grossCentavos = calculation.grossCentavos();
        snapshot.merchantDiscountCentavos = calculation.merchantDiscountCentavos();
        snapshot.eligibleGrossCentavos = calculation.eligibleGrossCentavos();
        snapshot.eligibleBaseCentavos = calculation.eligibleBaseCentavos();
        snapshot.vatExemptCentavos = calculation.vatExemptCentavos();
        snapshot.discountCentavos = calculation.discountCentavos();
        snapshot.nonEligibleCentavos = calculation.nonEligibleCentavos();
        snapshot.payableCentavos = calculation.payableCentavos();
        snapshot.createdAt = now;
        return snapshot;
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    public UUID getId() {
        return id;
    }

    public UUID getOrderId() {
        return orderId;
    }

    public UUID getClaimId() {
        return claimId;
    }

    public String getCalculationVersion() {
        return calculationVersion;
    }

    public String getPolicyVersion() {
        return policyVersion;
    }

    /** The merchant promotion policy that produced the merchant discount, or null when there was none. */
    public String getPromotionPolicyVersion() {
        return promotionPolicyVersion;
    }

    public StatutoryClaimType getClaimType() {
        return claimType;
    }

    public StatutoryClaimStatus getClaimStatus() {
        return claimStatus;
    }

    public boolean isProvisional() {
        return provisional;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public StatutoryCalculation calculation() {
        return new StatutoryCalculation(grossCentavos, merchantDiscountCentavos,
                grossCentavos - merchantDiscountCentavos, eligibleGrossCentavos, eligibleBaseCentavos,
                vatExemptCentavos, discountCentavos, nonEligibleCentavos, payableCentavos);
    }
}
