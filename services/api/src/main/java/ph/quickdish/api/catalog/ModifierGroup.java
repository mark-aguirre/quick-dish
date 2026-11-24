package ph.quickdish.api.catalog;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/**
 * A set of choices offered with one product, with explicit selection limits: {@code min = 0} makes it optional,
 * {@code min >= 1} required; {@code max = 1} is single choice, {@code max > 1} multiple choice. Soft-deleted.
 */
@Entity
@Table(name = "modifier_groups")
class ModifierGroup implements TenantScoped {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "product_id", nullable = false, updatable = false)
    private UUID productId;

    @Column(nullable = false, length = CatalogRules.MODIFIER_NAME_MAX)
    private String name;

    @Column(name = "min_selections", nullable = false)
    private int minSelections;

    @Column(name = "max_selections", nullable = false)
    private int maxSelections;

    @Column(name = "display_position", nullable = false)
    private int displayPosition;

    @Column(name = "deleted_at")
    private Instant deletedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected ModifierGroup() {
    }

    private ModifierGroup(UUID restaurantId, UUID productId) {
        this.restaurantId = restaurantId;
        this.productId = productId;
    }

    static ModifierGroup create(TenantId tenantId, UUID productId, String name, int minSelections,
            int maxSelections, int displayPosition) {
        ModifierGroup group = new ModifierGroup(Objects.requireNonNull(tenantId, "tenantId").value(),
                Objects.requireNonNull(productId, "productId"));
        group.update(name, minSelections, maxSelections, displayPosition);
        return group;
    }

    void update(String name, int minSelections, int maxSelections, int displayPosition) {
        this.name = name;
        this.minSelections = minSelections;
        this.maxSelections = maxSelections;
        this.displayPosition = displayPosition;
    }

    void softDelete() {
        if (deletedAt == null) {
            deletedAt = Instant.now();
        }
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

    UUID getProductId() {
        return productId;
    }

    String getName() {
        return name;
    }

    int getMinSelections() {
        return minSelections;
    }

    int getMaxSelections() {
        return maxSelections;
    }

    int getDisplayPosition() {
        return displayPosition;
    }

    Instant getCreatedAt() {
        return createdAt;
    }
}