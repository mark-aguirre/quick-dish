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
import ph.quickdish.api.tenant.VatRegistration;

/** Immutable persisted result of one versioned order calculation. */
@Entity
@Table(name = "calculation_snapshots")
public class CalculationSnapshot implements TenantScoped {

    /**
     * Version 3.0 makes the merchant and statutory benefits alternatives on the same eligible amount, selected by
     * {@code BestEligibleDiscountSelector}.
     */
    public static final String CALCULATION_VERSION = "QUICKDISH_CALCULATION_3.0";

    /** Which question one snapshot answers: what the order was charged, or what it owes after a refund. */
    public enum Kind {
        CHARGE,
        REFUND_REMAINDER
    }

    @Id
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, updatable = false)
    private Kind kind;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    /** The order this calculation prices, or null when its subject is a share of a tab. */
    @Column(name = "order_id", updatable = false)
    private UUID orderId;

    /**
     * The share of a tab this calculation prices, or null when its subject is an order. Exactly one of the two is
     * always set, which the database checks: a snapshot that named both, or neither, would leave every money
     * reader guessing what it priced.
     */
    @Column(name = "tab_share_id", updatable = false)
    private UUID tabShareId;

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

    /**
     * The registration in force when the order was priced, frozen with the money. Null on every row written before
     * tax settings existed, which means VAT-registered: that is how those orders were charged, and no row is
     * rewritten.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "vat_registration", updatable = false)
    private VatRegistration vatRegistration;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected CalculationSnapshot() {
    }

    static CalculationSnapshot create(TenantId tenant, UUID orderId, UUID claimId,
            StatutoryClaimType claimType, StatutoryClaimStatus claimStatus, boolean provisional,
            String promotionPolicyVersion, StatutoryCalculation calculation, VatRegistration vatRegistration,
            Instant now) {
        return row(Kind.CHARGE, tenant, orderId, null, claimId, claimType, claimStatus, provisional,
                promotionPolicyVersion, CALCULATION_VERSION, StatutoryPolicy.VERSION, calculation,
                vatRegistration, now);
    }

    /**
     * The same charge calculation with a share of a tab as its subject. The arithmetic is identical — a share's
     * allocated line amounts are the same shape an order's are — so only the subject column differs.
     */
    static CalculationSnapshot createForShare(TenantId tenant, UUID tabShareId, UUID claimId,
            StatutoryClaimType claimType, StatutoryClaimStatus claimStatus, boolean provisional,
            String promotionPolicyVersion, StatutoryCalculation calculation, VatRegistration vatRegistration,
            Instant now) {
        return row(Kind.CHARGE, tenant, null, tabShareId, claimId, claimType, claimStatus, provisional,
                promotionPolicyVersion, CALCULATION_VERSION, StatutoryPolicy.VERSION, calculation,
                vatRegistration, now);
    }

    /** What one share still owes after a refund of it, which is an ordinary remainder row of that share. */
    static CalculationSnapshot refundRemainderForShare(TenantId tenant, UUID tabShareId, UUID claimId,
            StatutoryClaimType claimType, StatutoryClaimStatus claimStatus, String promotionPolicyVersion,
            String calculationVersion, String policyVersion, StatutoryCalculation calculation,
            VatRegistration vatRegistration, Instant now) {
        return row(Kind.REFUND_REMAINDER, tenant, null, tabShareId, claimId, claimType, claimStatus, false,
                promotionPolicyVersion, calculationVersion, policyVersion, calculation, vatRegistration, now);
    }

    /**
     * What one order still owes after a refund. It is an ordinary snapshot row of the same order, and the order's
     * own frozen snapshot is never touched: what was charged is history.
     *
     * @param calculationVersion the previous snapshot's own version, copied rather than read from the constant
     * @param policyVersion the previous snapshot's own statutory policy version, copied for the same reason: the
     *        refund calculator proves it reproduced the charged amounts under these two labels before this row is
     *        written, so a remainder row names the policy that really priced it
     */
    static CalculationSnapshot refundRemainder(TenantId tenant, UUID orderId, UUID claimId,
            StatutoryClaimType claimType, StatutoryClaimStatus claimStatus, String promotionPolicyVersion,
            String calculationVersion, String policyVersion, StatutoryCalculation calculation,
            VatRegistration vatRegistration, Instant now) {
        return row(Kind.REFUND_REMAINDER, tenant, orderId, null, claimId, claimType, claimStatus, false,
                promotionPolicyVersion, calculationVersion, policyVersion, calculation, vatRegistration, now);
    }

    private static CalculationSnapshot row(Kind kind, TenantId tenant, UUID orderId, UUID tabShareId, UUID claimId,
            StatutoryClaimType claimType, StatutoryClaimStatus claimStatus, boolean provisional,
            String promotionPolicyVersion, String calculationVersion, String policyVersion,
            StatutoryCalculation calculation, VatRegistration vatRegistration, Instant now) {
        if ((orderId == null) == (tabShareId == null)) {
            throw new IllegalArgumentException("A calculation prices an order or a share, never both or neither");
        }
        CalculationSnapshot snapshot = new CalculationSnapshot();
        snapshot.id = UUID.randomUUID();
        snapshot.kind = kind;
        snapshot.restaurantId = tenant.value();
        snapshot.orderId = orderId;
        snapshot.tabShareId = tabShareId;
        snapshot.claimId = claimId;
        snapshot.calculationVersion = calculationVersion;
        snapshot.policyVersion = policyVersion;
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
        snapshot.vatRegistration = vatRegistration;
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

    /** Which question this snapshot answers. */
    public Kind getKind() {
        return kind;
    }

    /** The order this calculation priced, or null when its subject is a share. */
    public UUID getOrderId() {
        return orderId;
    }

    /** The share this calculation priced, or null when its subject is an order. */
    public UUID getTabShareId() {
        return tabShareId;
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

    /** The registration this order was charged under; a historical row with none was charged VAT-inclusive. */
    public VatRegistration getVatRegistration() {
        return vatRegistration == null ? VatRegistration.VAT_REGISTERED : vatRegistration;
    }

    public StatutoryCalculation calculation() {
        return new StatutoryCalculation(grossCentavos, merchantDiscountCentavos,
                grossCentavos - merchantDiscountCentavos, eligibleGrossCentavos, eligibleBaseCentavos,
                vatExemptCentavos, discountCentavos, nonEligibleCentavos, payableCentavos);
    }
}
