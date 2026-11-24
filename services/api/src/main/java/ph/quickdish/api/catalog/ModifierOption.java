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

/** One choice inside a modifier group, adding a non-negative whole-centavo delta to the price. Soft-deleted. */
@Entity
@Table(name = "modifier_options")
class ModifierOption implements TenantScoped {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "group_id", nullable = false, updatable = false)
    private UUID groupId;

    @Column(nullable = false, length = CatalogRules.MODIFIER_NAME_MAX)
    private String name;

    @Column(name = "price_delta_centavos", nullable = false)
    private long priceDeltaCentavos;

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

    protected ModifierOption() {
    }

    private ModifierOption(UUID restaurantId, UUID groupId) {
        this.restaurantId = restaurantId;
        this.groupId = groupId;
    }

    static ModifierOption create(TenantId tenantId, UUID groupId, String name, long priceDeltaCentavos,
            int displayPosition, boolean available) {
        ModifierOption option = new ModifierOption(Objects.requireNonNull(tenantId, "tenantId").value(),
                Objects.requireNonNull(groupId, "groupId"));
        option.update(name, priceDeltaCentavos, displayPosition, available);
        return option;
    }

    void update(String name, long priceDeltaCentavos, int displayPosition, boolean available) {
        this.name = name;
        this.priceDeltaCentavos = priceDeltaCentavos;
        this.displayPosition = displayPosition;
        this.available = available;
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

    UUID getGroupId() {
        return groupId;
    }

    String getName() {
        return name;
    }

    long getPriceDeltaCentavos() {
        return priceDeltaCentavos;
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