package ph.quickdish.api.tab;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.catalog.TaxTreatment;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/**
 * The frozen allocation that makes one share re-priceable: which part of which round's line this share pays for.
 * A row is already the shape of a statutory calculation line — a gross amount, a tax treatment and an eligibility
 * flag — so the audited arithmetic needs no change to price a share.
 *
 * <p>{@code quantity} is the whole unit count for an items or seats split and null for a whole-bill or even
 * portion row, where the money columns carry the portion and a unit count would be a fraction. That is also what
 * confines a line refund to the two modes in which one dish belongs to one payer.
 */
@Entity
@Table(name = "tab_share_items")
class TabShareItem implements TenantScoped {

    @Id
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "share_id", nullable = false, updatable = false)
    private UUID shareId;

    @Column(name = "order_id", nullable = false, updatable = false)
    private UUID orderId;

    @Column(name = "order_item_id", nullable = false, updatable = false)
    private UUID orderItemId;

    /** Denormalised from the plan so the quantity rule is a local check rather than a join. */
    @Enumerated(EnumType.STRING)
    @Column(name = "split_mode", nullable = false, updatable = false, length = 10)
    private TabSplitMode splitMode;

    @Column(updatable = false)
    private Integer quantity;

    @Column(name = "gross_centavos", nullable = false, updatable = false)
    private long grossCentavos;

    @Column(name = "merchant_discount_centavos", nullable = false, updatable = false)
    private long merchantDiscountCentavos;

    @Enumerated(EnumType.STRING)
    @Column(name = "tax_treatment", nullable = false, updatable = false, length = 20)
    private TaxTreatment taxTreatment;

    @Column(name = "statutory_discount_eligible", nullable = false, updatable = false)
    private boolean statutoryDiscountEligible;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected TabShareItem() {
    }

    /**
     * @param quantity whole units for an items or seats split; null for a whole-bill or even portion row
     * @param grossCentavos what this share pays of that line's catalog amount
     * @param merchantDiscountCentavos this share's part of the promotion the round received on that line
     */
    static TabShareItem allocate(TenantId tenant, UUID shareId, UUID orderId, UUID orderItemId,
            TabSplitMode splitMode, Integer quantity, long grossCentavos, long merchantDiscountCentavos,
            TaxTreatment taxTreatment, boolean statutoryDiscountEligible, Instant now) {
        if (splitMode.assignsWholeUnits() != (quantity != null)) {
            throw new IllegalArgumentException("A portion of a line is not a unit count");
        }
        TabShareItem item = new TabShareItem();
        item.id = UUID.randomUUID();
        item.restaurantId = tenant.value();
        item.shareId = Objects.requireNonNull(shareId, "shareId");
        item.orderId = Objects.requireNonNull(orderId, "orderId");
        item.orderItemId = Objects.requireNonNull(orderItemId, "orderItemId");
        item.splitMode = splitMode;
        item.quantity = quantity;
        item.grossCentavos = grossCentavos;
        item.merchantDiscountCentavos = merchantDiscountCentavos;
        item.taxTreatment = Objects.requireNonNull(taxTreatment, "taxTreatment");
        item.statutoryDiscountEligible = statutoryDiscountEligible;
        item.createdAt = now;
        return item;
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    UUID getOrderId() {
        return orderId;
    }

    UUID getOrderItemId() {
        return orderItemId;
    }

    Integer getQuantity() {
        return quantity;
    }

    long getGrossCentavos() {
        return grossCentavos;
    }

    long getMerchantDiscountCentavos() {
        return merchantDiscountCentavos;
    }

    TaxTreatment getTaxTreatment() {
        return taxTreatment;
    }

    boolean isStatutoryDiscountEligible() {
        return statutoryDiscountEligible;
    }
}
