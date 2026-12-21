package ph.quickdish.api.catalog;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Enumerated;
import jakarta.persistence.EnumType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/**
 * A dish or drink. The price is whole PHP centavos. Soft-deleted so later order snapshots can still refer to it;
 * a deleted product has released its image.
 */
@Entity
@Table(name = "products")
class Product implements TenantScoped {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "category_id", nullable = false)
    private UUID categoryId;

    @Column(nullable = false, length = CatalogRules.PRODUCT_NAME_MAX)
    private String name;

    @Column(length = CatalogRules.DESCRIPTION_MAX)
    private String description;

    @Column(name = "price_centavos", nullable = false)
    private long priceCentavos;

    @Enumerated(EnumType.STRING)
    @Column(name = "tax_treatment", nullable = false)
    private TaxTreatment taxTreatment;

    @Column(name = "statutory_discount_eligible", nullable = false)
    private boolean statutoryDiscountEligible;

    @Column(name = "display_position", nullable = false)
    private int displayPosition;

    @Column(nullable = false)
    private boolean available;

    /** Units left, or null when this restaurant does not count this product. */
    @Column(name = "stock_quantity")
    private Integer stockQuantity;

    /** The count at or below which staff want a warning, or null for none. Only set when stock is tracked. */
    @Column(name = "low_stock_threshold")
    private Integer lowStockThreshold;

    @Column(name = "image_id")
    private UUID imageId;

    @Column(name = "chef_recommended_on")
    private LocalDate chefRecommendedOn;

    /**
     * Whether this product is routed somewhere else than its category. False, the default, inherits the category's
     * station, which is how every product behaved before routing existed.
     */
    @Column(name = "station_override", nullable = false)
    private boolean stationOverride;

    /**
     * The station this product overrides to, or null. Null with {@code stationOverride} true means the general
     * kitchen ticket, which is a different answer from inheriting the category and is why these are two columns.
     */
    @Column(name = "station_id")
    private UUID stationId;

    @Column(name = "deleted_at")
    private Instant deletedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Product() {
    }

    private Product(UUID restaurantId) {
        this.restaurantId = restaurantId;
    }

    /** Creates a product; every value must already be validated. */
    static Product create(TenantId tenantId, UUID categoryId, String name, String description, long priceCentavos,
            TaxTreatment taxTreatment, boolean statutoryDiscountEligible, int displayPosition, boolean available,
            Integer stockQuantity, Integer lowStockThreshold, UUID imageId, LocalDate chefRecommendedOn,
            boolean stationOverride, UUID stationId) {
        Product product = new Product(Objects.requireNonNull(tenantId, "tenantId").value());
        product.update(categoryId, name, description, priceCentavos, taxTreatment, statutoryDiscountEligible,
                displayPosition, available, stockQuantity, lowStockThreshold, imageId, chefRecommendedOn,
                stationOverride, stationId);
        return product;
    }

    void update(UUID categoryId, String name, String description, long priceCentavos,
            TaxTreatment taxTreatment, boolean statutoryDiscountEligible, int displayPosition,
            boolean available, Integer stockQuantity, Integer lowStockThreshold, UUID imageId,
            LocalDate chefRecommendedOn, boolean stationOverride, UUID stationId) {
        this.stationOverride = stationOverride;
        // The database says the same thing as a check: a station may only be named while the override is on.
        this.stationId = stationOverride ? stationId : null;
        this.categoryId = Objects.requireNonNull(categoryId, "categoryId");
        this.name = name;
        this.description = description;
        this.priceCentavos = priceCentavos;
        this.taxTreatment = Objects.requireNonNull(taxTreatment, "taxTreatment");
        this.statutoryDiscountEligible = statutoryDiscountEligible;
        this.displayPosition = displayPosition;
        this.available = available;
        this.stockQuantity = stockQuantity;
        this.lowStockThreshold = lowStockThreshold;
        this.imageId = imageId;
        this.chefRecommendedOn = chefRecommendedOn;
    }

    void setAvailable(boolean available) {
        this.available = available;
    }

    /**
     * Returns the product to its category's routing, which is what removing the station it overrode to leaves it
     * at. Both columns move together, so the product can never be left overriding to nothing in particular.
     */
    void clearStation() {
        this.stationOverride = false;
        this.stationId = null;
    }

    /**
     * Adds units to a tracked product. The caller has already established that stock is tracked and that the
     * result stays within {@link CatalogRules#MAX_STOCK}.
     */
    void restock(int addQuantity) {
        this.stockQuantity = Objects.requireNonNull(stockQuantity, "stockQuantity") + addQuantity;
    }

    /** Marks the product deleted and detaches its image. */
    void softDelete() {
        this.deletedAt = Instant.now();
        this.imageId = null;
        this.chefRecommendedOn = null;
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    UUID getId() {
        return id;
    }

    UUID getCategoryId() {
        return categoryId;
    }

    String getName() {
        return name;
    }

    String getDescription() {
        return description;
    }

    long getPriceCentavos() {
        return priceCentavos;
    }

    TaxTreatment getTaxTreatment() {
        return taxTreatment;
    }

    boolean isStatutoryDiscountEligible() {
        return statutoryDiscountEligible;
    }

    int getDisplayPosition() {
        return displayPosition;
    }

    boolean isAvailable() {
        return available;
    }

    Integer getStockQuantity() {
        return stockQuantity;
    }

    Integer getLowStockThreshold() {
        return lowStockThreshold;
    }

    /**
     * Whether this product has run out. Only a tracked product can be sold out: an untracked one answers false
     * forever, which is what keeps every existing menu behaving exactly as it did before stock existed.
     */
    boolean isSoldOut() {
        return stockQuantity != null && stockQuantity == 0;
    }

    /** Whether a tracked product has fallen to the warning level staff set, or below it. */
    boolean isLowStock() {
        return stockQuantity != null && lowStockThreshold != null && stockQuantity <= lowStockThreshold;
    }

    UUID getImageId() {
        return imageId;
    }

    boolean isStationOverride() {
        return stationOverride;
    }

    UUID getStationId() {
        return stationId;
    }

    boolean isChefRecommended(LocalDate date) {
        return chefRecommendedOn != null && chefRecommendedOn.equals(date);
    }

    Instant getCreatedAt() {
        return createdAt;
    }
}