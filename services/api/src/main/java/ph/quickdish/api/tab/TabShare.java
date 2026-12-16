package ph.quickdish.api.tab;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/**
 * One payer's part of a bill, which is the money object of this feature: it has an amount, an allocation of lines,
 * at most one statutory claim, one payment, its own receipt and its own refunds. There is no participant or guest
 * entity anywhere, which is deliberate: this product is anonymous by design and a durable diner identity would buy
 * no arithmetic.
 *
 * <p>The status is forward-only and {@code PAID} is terminal; a refund is money, not a status. A database trigger
 * enforces the same rule, so no writer can move a share backwards.
 */
@Entity
@Table(name = "tab_shares")
class TabShare implements TenantScoped {

    @Id
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "tab_id", nullable = false, updatable = false)
    private UUID tabId;

    @Column(name = "split_id", nullable = false, updatable = false)
    private UUID splitId;

    @Column(name = "share_index", nullable = false, updatable = false)
    private int shareIndex;

    @Column(nullable = false, updatable = false, length = 60)
    private String label;

    /** Set for a seat split, null otherwise. The chair keeps its ordering identity in every mode. */
    @Column(name = "chair_id", updatable = false)
    private UUID chairId;

    @Column(name = "chair_label", updatable = false)
    private String chairLabel;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private TabShareStatus status;

    /** What the settlement matches this share's payment against, such as {@code 7-S2}. Never a secret. */
    @Column(name = "payment_reference", nullable = false, updatable = false, length = 20)
    private String paymentReference;

    @Column(name = "gross_centavos", nullable = false, updatable = false)
    private long grossCentavos;

    @Column(name = "merchant_discount_centavos", nullable = false, updatable = false)
    private long merchantDiscountCentavos;

    @Column(name = "payable_centavos", nullable = false, updatable = false)
    private long payableCentavos;

    @Column(name = "service_charge_centavos", nullable = false, updatable = false)
    private long serviceChargeCentavos;

    @Column(name = "amount_due_centavos", nullable = false, updatable = false)
    private long amountDueCentavos;

    /**
     * The calculation this share was priced under, and the claim behind it. Both are written once, immediately
     * after the share row itself: a snapshot names its share and a share points at its snapshot, so one of the two
     * has to exist first and the pointer follows.
     */
    @Column(name = "calculation_snapshot_id")
    private UUID calculationSnapshotId;

    @Column(name = "claim_id")
    private UUID claimId;

    @Column(name = "paid_at")
    private Instant paidAt;

    @Column(name = "voided_at")
    private Instant voidedAt;

    @Version
    @Column(nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected TabShare() {
    }

    /**
     * A planned share, priced by its plan. Every amount is already decided: a share is never repriced after it is
     * written, which is what makes the plan's frozen total true.
     */
    static TabShare planned(TenantId tenant, UUID id, UUID tabId, UUID splitId, int shareIndex, String label,
            UUID chairId, String chairLabel, String paymentReference, long grossCentavos,
            long merchantDiscountCentavos, long payableCentavos, long serviceChargeCentavos,
            long amountDueCentavos, UUID calculationSnapshotId, UUID claimId, Instant now) {
        TabShare share = new TabShare();
        share.id = Objects.requireNonNull(id, "id");
        share.restaurantId = tenant.value();
        share.tabId = Objects.requireNonNull(tabId, "tabId");
        share.splitId = Objects.requireNonNull(splitId, "splitId");
        share.shareIndex = shareIndex;
        share.label = Objects.requireNonNull(label, "label");
        share.chairId = chairId;
        share.chairLabel = chairLabel;
        share.status = TabShareStatus.PLANNED;
        share.paymentReference = Objects.requireNonNull(paymentReference, "paymentReference");
        share.grossCentavos = grossCentavos;
        share.merchantDiscountCentavos = merchantDiscountCentavos;
        share.payableCentavos = payableCentavos;
        share.serviceChargeCentavos = serviceChargeCentavos;
        share.amountDueCentavos = amountDueCentavos;
        share.calculationSnapshotId = calculationSnapshotId;
        share.claimId = claimId;
        share.createdAt = now;
        share.updatedAt = now;
        return share;
    }

    /**
     * Points the share at the calculation it was priced under, and at the claim behind it when it carries one.
     * Written once, in the same transaction as the share: the two rows reference each other, so the pointer is
     * set after the row the foreign key needs.
     */
    void attachCalculation(UUID calculationSnapshotId, UUID claimId, Instant now) {
        if (this.calculationSnapshotId != null) {
            throw new IllegalStateException("A share is priced once and never repriced");
        }
        this.calculationSnapshotId = Objects.requireNonNull(calculationSnapshotId, "calculationSnapshotId");
        this.claimId = claimId;
        this.updatedAt = now;
    }

    /** A hosted checkout session exists for this share: a diner is at the provider's page. */
    void startPaying(Instant now) {
        requireMoveTo(TabShareStatus.PAYING);
        if (status == TabShareStatus.PLANNED) {
            this.status = TabShareStatus.PAYING;
            this.updatedAt = now;
        }
    }

    /** A verified webhook settled this share. Only the settlement calls it, holding the tab's row lock. */
    void markPaid(Instant now) {
        requireMoveTo(TabShareStatus.PAID);
        this.status = TabShareStatus.PAID;
        this.paidAt = now;
        this.updatedAt = now;
    }

    /** The plan was cancelled, the tab closed, or a member of staff voided this share. Never from {@code PAID}. */
    void markVoid(Instant now) {
        requireMoveTo(TabShareStatus.VOID);
        this.status = TabShareStatus.VOID;
        this.voidedAt = now;
        this.updatedAt = now;
    }

    private void requireMoveTo(TabShareStatus target) {
        if (!status.canMoveTo(target)) {
            throw new IllegalStateException("A tab share cannot move from %s to %s".formatted(status, target));
        }
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    UUID getId() {
        return id;
    }

    UUID getTabId() {
        return tabId;
    }

    UUID getSplitId() {
        return splitId;
    }

    int getShareIndex() {
        return shareIndex;
    }

    String getLabel() {
        return label;
    }

    UUID getChairId() {
        return chairId;
    }

    String getChairLabel() {
        return chairLabel;
    }

    TabShareStatus getStatus() {
        return status;
    }

    String getPaymentReference() {
        return paymentReference;
    }

    long getGrossCentavos() {
        return grossCentavos;
    }

    long getMerchantDiscountCentavos() {
        return merchantDiscountCentavos;
    }

    long getPayableCentavos() {
        return payableCentavos;
    }

    long getServiceChargeCentavos() {
        return serviceChargeCentavos;
    }

    long getAmountDueCentavos() {
        return amountDueCentavos;
    }

    UUID getCalculationSnapshotId() {
        return calculationSnapshotId;
    }

    UUID getClaimId() {
        return claimId;
    }

    Instant getPaidAt() {
        return paidAt;
    }

    long getVersion() {
        return version;
    }
}
