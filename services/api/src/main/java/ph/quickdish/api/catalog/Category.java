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

    /** The kitchen station this section's items are prepared at; null is the restaurant's default station. */
    @Column(name = "station_id")
    private UUID stationId;

    @Column(name = "deleted_at")
    private Instant deletedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Category() {
    }

    private Category(UUID restaurantId, String name, int displayPosition, boolean available, UUID stationId) {
        this.restaurantId = restaurantId;
        this.name = name;
        this.displayPosition = displayPosition;
        this.available = available;
        this.stationId = stationId;
    }

    /** Creates a category; the name must already be validated and trimmed, and the station already checked. */
    static Category create(TenantId tenantId, String name, int displayPosition, boolean available, UUID stationId) {
        return new Category(Objects.requireNonNull(tenantId, "tenantId").value(), name, displayPosition, available,
                stationId);
    }

    /** A whole-document replace: a station this does not name is cleared, like every other field. */
    void update(String name, int displayPosition, boolean available, UUID stationId) {
        this.name = name;
        this.displayPosition = displayPosition;
        this.available = available;
        this.stationId = stationId;
    }

    /** Returns this category to the default station, which is what removing its station leaves behind. */
    void clearStation() {
        this.stationId = null;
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

    UUID getStationId() {
        return stationId;
    }

    Instant getCreatedAt() {
        return createdAt;
    }
}