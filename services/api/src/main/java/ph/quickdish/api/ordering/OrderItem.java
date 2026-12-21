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
import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.catalog.TaxTreatment;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;
import ph.quickdish.api.kitchen.StationDestination;

/**
 * One line of an order, as sold: the product name, unit price, quantity, note and line total copied at checkout.
 * Nothing here is ever read back from the catalog and no column is updatable; the database also refuses UPDATE and
 * DELETE of these rows. The product id is kept only as provenance.
 */
@Entity
@Table(name = "order_items")
class OrderItem implements TenantScoped {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "order_id", nullable = false, updatable = false)
    private UUID orderId;

    @Column(nullable = false, updatable = false)
    private int position;

    @Column(name = "product_id", nullable = false, updatable = false)
    private UUID productId;

    @Column(name = "product_name", nullable = false, updatable = false)
    private String productName;

    @Column(name = "unit_price_centavos", nullable = false, updatable = false)
    private long unitPriceCentavos;

    @Enumerated(EnumType.STRING)
    @Column(name = "tax_treatment", nullable = false, updatable = false)
    private TaxTreatment taxTreatment;

    @Column(name = "statutory_discount_eligible", nullable = false, updatable = false)
    private boolean statutoryDiscountEligible;

    @Column(nullable = false, updatable = false)
    private int quantity;

    @Column(updatable = false)
    private String note;

    @Column(name = "line_total_centavos", nullable = false, updatable = false)
    private long lineTotalCentavos;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private OrderItemSource source;

    @Column(name = "merchant_discount_centavos", nullable = false, updatable = false)
    private long merchantDiscountCentavos;

    @Column(name = "reward_promotion_id", updatable = false)
    private UUID rewardPromotionId;

    @Column(name = "reward_promotion_name", length = 120, updatable = false)
    private String rewardPromotionName;

    @Column(name = "bundle_instance_id", updatable = false)
    private UUID bundleInstanceId;

    @Column(name = "bundle_promotion_id", updatable = false)
    private UUID bundlePromotionId;

    @Column(name = "bundle_promotion_name", length = 120, updatable = false)
    private String bundlePromotionName;

    /**
     * Where this line is prepared and acknowledged, as resolved at checkout. Like every other value here it is a
     * snapshot: a station the restaurant later reconfigures does not move a dish that is already cooking. Lines
     * written before routing existed read as the kitchen board, which is where they actually went.
     */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 20)
    private StationDestination destination = StationDestination.KITCHEN_BOARD;

    /** The station as resolved at checkout, or null for the general kitchen ticket. Kept through a station's removal. */
    @Column(name = "station_id", updatable = false)
    private UUID stationId;

    /** That station's name as it stood at checkout, so a reprint matches the ticket the line was cooked from. */
    @Column(name = "station_name", length = 40, updatable = false)
    private String stationName;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected OrderItem() {
    }

    /** A line the customer chose, with no merchant promotion on it, routed to the general kitchen ticket. */
    OrderItem(TenantId tenantId, UUID orderId, int position, UUID productId, String productName,
            long unitPriceCentavos, TaxTreatment taxTreatment, boolean statutoryDiscountEligible,
            int quantity, String note, long lineTotalCentavos, Instant now) {
        this(tenantId, orderId, position, productId, productName, unitPriceCentavos, taxTreatment,
                statutoryDiscountEligible, quantity, note, lineTotalCentavos, OrderItemSource.CUSTOMER, 0, null,
                null, now);
    }

    /** A line with no bundle provenance, routed to the general kitchen ticket. */
    OrderItem(TenantId tenantId, UUID orderId, int position, UUID productId, String productName,
            long unitPriceCentavos, TaxTreatment taxTreatment, boolean statutoryDiscountEligible,
            int quantity, String note, long lineTotalCentavos, OrderItemSource source,
            long merchantDiscountCentavos, UUID rewardPromotionId, String rewardPromotionName, Instant now) {
        this(tenantId, orderId, position, productId, productName, unitPriceCentavos, taxTreatment,
                statutoryDiscountEligible, quantity, note, lineTotalCentavos, source, merchantDiscountCentavos,
                rewardPromotionId, rewardPromotionName, null, null, null,
                StationDestination.KITCHEN_BOARD, null, null, now);
    }

    /**
     * @param source whether the customer chose the line or a merchant promotion added it as a reward
     * @param rewardPromotionId the campaign that added the line, required for a reward line and null otherwise
     * @param rewardPromotionName that campaign's published name, snapshotted like every other line value
     * @param bundleInstanceId the bundle this line belongs to, which keeps two of the same bundle in one order
     *        apart, or null when the line is not part of a bundle
     * @param bundlePromotionId the campaign that priced that bundle
     * @param bundlePromotionName that campaign's published name, snapshotted like every other line value
     * @param destination where this line is prepared and acknowledged, as resolved at checkout
     * @param stationId the station it resolved to, or null for the general kitchen ticket; a separate-board line
     *        always names one
     * @param stationName that station's name as it stood at checkout, snapshotted like every other line value
     */
    OrderItem(TenantId tenantId, UUID orderId, int position, UUID productId, String productName,
            long unitPriceCentavos, TaxTreatment taxTreatment, boolean statutoryDiscountEligible,
            int quantity, String note, long lineTotalCentavos, OrderItemSource source,
            long merchantDiscountCentavos, UUID rewardPromotionId, String rewardPromotionName,
            UUID bundleInstanceId, UUID bundlePromotionId, String bundlePromotionName,
            StationDestination destination, UUID stationId, String stationName, Instant now) {
        this.destination = Objects.requireNonNull(destination, "destination");
        this.stationId = stationId;
        this.stationName = stationName;
        this.bundleInstanceId = bundleInstanceId;
        this.bundlePromotionId = bundlePromotionId;
        this.bundlePromotionName = bundlePromotionName;
        this.source = source;
        this.merchantDiscountCentavos = merchantDiscountCentavos;
        this.rewardPromotionId = rewardPromotionId;
        this.rewardPromotionName = rewardPromotionName;
        this.restaurantId = tenantId.value();
        this.orderId = orderId;
        this.position = position;
        this.productId = productId;
        this.productName = productName;
        this.unitPriceCentavos = unitPriceCentavos;
        this.taxTreatment = taxTreatment;
        this.statutoryDiscountEligible = statutoryDiscountEligible;
        this.quantity = quantity;
        this.note = note == null || note.isEmpty() ? null : note;
        this.lineTotalCentavos = lineTotalCentavos;
        this.createdAt = now;
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    UUID getId() {
        return id;
    }

    /** The catalog product this line was priced from, which is the product whose stock it moves. */
    UUID getProductId() {
        return productId;
    }

    int getPosition() {
        return position;
    }

    String getProductName() {
        return productName;
    }

    long getUnitPriceCentavos() {
        return unitPriceCentavos;
    }

    TaxTreatment getTaxTreatment() {
        return taxTreatment;
    }

    boolean isStatutoryDiscountEligible() {
        return statutoryDiscountEligible;
    }

    int getQuantity() {
        return quantity;
    }

    String getNote() {
        return note;
    }

    long getLineTotalCentavos() {
        return lineTotalCentavos;
    }

    long getMerchantDiscountCentavos() {
        return merchantDiscountCentavos;
    }

    /** The campaign that gave this line, or null when the customer chose it. */
    String getRewardPromotionName() {
        return rewardPromotionName;
    }

    /** The bundle this line belongs to, or null when the customer chose it outside a bundle. */
    UUID getBundleInstanceId() {
        return bundleInstanceId;
    }

    /** The campaign that priced the bundle this line belongs to, or null when it belongs to none. */
    String getBundlePromotionName() {
        return bundlePromotionName;
    }

    StationDestination getDestination() {
        return destination;
    }

    /** The station this line was routed to, or null for the general kitchen ticket. */
    UUID getStationId() {
        return stationId;
    }

    /** That station's name as it stood at checkout, or null for the general kitchen ticket. */
    String getStationName() {
        return stationName;
    }

    /** What the line is worth after the merchant promotions that reduced it; the database stores the same value. */
    long getNetLineTotalCentavos() {
        return lineTotalCentavos - merchantDiscountCentavos;
    }
}
