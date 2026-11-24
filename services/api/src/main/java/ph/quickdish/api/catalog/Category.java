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

/** A menu section such as "Mains". Soft-deleted so products that still point at it stay valid. */
@Entity
@Table(name = "categories")
class Category implements TenantScoped {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(nullable = false, length = CatalogRules.CATEGORY_NAME_MAX)
    private String name;

    @Column(name = "display_position", nullable = false)
    private int displayPosition;

    @Column(nullable = false)
    private boolean available;

    @Column(name = "deleted_at")
    private Instant deletedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Category() {
    }

    private Category(UUID restaurantId, String name, int displayPosition, boolean available) {
        this.restaurantId = restaurantId;
        this.name = name;
        this.displayPosition = displayPosition;
        this.available = available;
    }

    /** Creates a category; the name must already be validated and trimmed. */
    static Category create(TenantId tenantId, String name, int displayPosition, boolean available) {
        return new Category(Objects.requireNonNull(tenantId, "tenantId").value(), name, displayPosition, available);
    }

    void update(String name, int displayPosition, boolean available) {
        this.name = name;
        this.displayPosition = displayPosition;
        this.available = available;
    }

    void softDelete() {
        this.deletedAt = Instant.now();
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

    String getName() {
        return name;
    }

    int getDisplayPosition() {
        return displayPosition;
    }

    boolean isAvailable() {
        return available;
    }

    Instant getCreatedAt() {
        return createdAt;
    }
}