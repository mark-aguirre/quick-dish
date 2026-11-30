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

    @Column(name = "image_id")
    private UUID imageId;

    @Column(name = "chef_recommended_on")
    private LocalDate chefRecommendedOn;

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
            UUID imageId, LocalDate chefRecommendedOn) {
        Product product = new Product(Objects.requireNonNull(tenantId, "tenantId").value());
        product.update(categoryId, name, description, priceCentavos, taxTreatment, statutoryDiscountEligible,
                displayPosition, available, imageId, chefRecommendedOn);
        return product;
    }

    void update(UUID categoryId, String name, String description, long priceCentavos,
            TaxTreatment taxTreatment, boolean statutoryDiscountEligible, int displayPosition,
            boolean available, UUID imageId, LocalDate chefRecommendedOn) {
        this.categoryId = Objects.requireNonNull(categoryId, "categoryId");
        this.name = name;
        this.description = description;
        this.priceCentavos = priceCentavos;
        this.taxTreatment = Objects.requireNonNull(taxTreatment, "taxTreatment");
        this.statutoryDiscountEligible = statutoryDiscountEligible;
        this.displayPosition = displayPosition;
        this.available = available;
        this.imageId = imageId;
        this.chefRecommendedOn = chefRecommendedOn;
    }

    void setAvailable(boolean available) {
        this.available = available;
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

    UUID getImageId() {
        return imageId;
    }

    boolean isChefRecommended(LocalDate date) {
        return chefRecommendedOn != null && chefRecommendedOn.equals(date);
    }

    Instant getCreatedAt() {
        return createdAt;
    }
}