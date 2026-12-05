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

/**
 * Immutable persisted record of which benefit one calculation snapshot granted, what the other option would have
 * cost, and why the selection was made. One row per snapshot of a claimed order.
 */
@Entity
@Table(name = "order_discount_selections")
public class OrderDiscountSelection implements TenantScoped {

    @Id
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "order_id", nullable = false, updatable = false)
    private UUID orderId;

    @Column(name = "snapshot_id", nullable = false, updatable = false)
    private UUID snapshotId;

    @Column(name = "claim_id", nullable = false, updatable = false)
    private UUID claimId;

    @Column(name = "selection_version", nullable = false, updatable = false)
    private String selectionVersion;

    @Enumerated(EnumType.STRING)
    @Column(name = "selected_option", nullable = false, updatable = false)
    private DiscountSelectionOption selectedOption;

    @Enumerated(EnumType.STRING)
    @Column(name = "selection_reason", nullable = false, updatable = false)
    private DiscountSelectionReason selectionReason;

    @Enumerated(EnumType.STRING)
    @Column(name = "customer_preference", updatable = false)
    private DiscountPreference customerPreference;

    @Column(name = "merchant_payable_centavos", nullable = false, updatable = false)
    private long merchantPayableCentavos;

    @Column(name = "statutory_payable_centavos", nullable = false, updatable = false)
    private long statutoryPayableCentavos;

    @Column(name = "merchant_discount_forgone_centavos", nullable = false, updatable = false)
    private long merchantDiscountForgoneCentavos;

    @Column(name = "statutory_benefit_forgone_centavos", nullable = false, updatable = false)
    private long statutoryBenefitForgoneCentavos;

    @Column(name = "kept_merchant_discount_centavos", nullable = false, updatable = false)
    private long keptMerchantDiscountCentavos;

    @Column(name = "excluded_reward_line_count", nullable = false, updatable = false)
    private int excludedRewardLineCount;

    @Column(nullable = false, updatable = false)
    private boolean provisional;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected OrderDiscountSelection() {
    }

    /**
     * @param selection the response-side record of the same decision, so the stored row and every response that
     *        publishes it come from one mapping
     * @param keptMerchantDiscountCentavos the merchant discount the selected candidate keeps, which no response
     *        carries
     */
    static OrderDiscountSelection create(TenantId tenant, UUID orderId, UUID snapshotId, UUID claimId,
            RecordedDiscountSelection selection, long keptMerchantDiscountCentavos, Instant now) {
        OrderDiscountSelection row = new OrderDiscountSelection();
        row.id = UUID.randomUUID();
        row.restaurantId = tenant.value();
        row.orderId = orderId;
        row.snapshotId = snapshotId;
        row.claimId = claimId;
        row.selectionVersion = selection.selectionVersion();
        row.selectedOption = selection.selectedOption();
        row.selectionReason = selection.reason();
        row.customerPreference = selection.customerPreference();
        row.merchantPayableCentavos = selection.merchantPayableCentavos();
        row.statutoryPayableCentavos = selection.statutoryPayableCentavos();
        row.merchantDiscountForgoneCentavos = selection.merchantDiscountForgoneCentavos();
        row.statutoryBenefitForgoneCentavos = selection.statutoryBenefitForgoneCentavos();
        row.keptMerchantDiscountCentavos = keptMerchantDiscountCentavos;
        row.excludedRewardLineCount = selection.excludedRewardLineCount();
        row.provisional = selection.provisional();
        row.createdAt = now;
        return row;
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

    public UUID getSnapshotId() {
        return snapshotId;
    }

    public UUID getClaimId() {
        return claimId;
    }

    /** The merchant discount the selected candidate kept, which is not what the order was sold with. */
    public long getKeptMerchantDiscountCentavos() {
        return keptMerchantDiscountCentavos;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    /** The stored decision in the one shape that leaves this package on a response path. */
    public RecordedDiscountSelection selection() {
        return new RecordedDiscountSelection(selectionVersion, selectedOption, selectionReason,
                merchantPayableCentavos, statutoryPayableCentavos, merchantDiscountForgoneCentavos,
                statutoryBenefitForgoneCentavos, excludedRewardLineCount, provisional, customerPreference);
    }
}
