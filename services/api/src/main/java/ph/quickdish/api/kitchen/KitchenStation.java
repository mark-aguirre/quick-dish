package ph.quickdish.api.kitchen;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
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
 * A place in the kitchen a ticket is routed to, such as "Bar" or "Grill". Soft-deleted, because a category may
 * still point at it when it is removed: the removal clears those references in the same transaction, and every
 * read of a station joins {@code deleted_at is null}, so a stale reference reads as the default station rather
 * than as a station that is gone.
 */
@Entity
@Table(name = "kitchen_stations")
class KitchenStation implements TenantScoped {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(nullable = false, length = KitchenStationRules.NAME_MAX)
    private String name;

    @Column(name = "display_position", nullable = false)
    private int displayPosition;

    /**
     * Where this station's work is acknowledged. It defaults to the kitchen board, which is what every station
     * created before this field existed meant, so a deploy changes no restaurant's routing until an administrator
     * edits a station.
     */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private StationDestination destination = StationDestination.KITCHEN_BOARD;

    @Column(name = "deleted_at")
    private Instant deletedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected KitchenStation() {
    }

    private KitchenStation(UUID restaurantId, String name, int displayPosition,
            StationDestination destination) {
        this.restaurantId = restaurantId;
        this.name = name;
        this.displayPosition = displayPosition;
        this.destination = destination;
    }

    /** Creates a station; the name and destination must already be validated and trimmed. */
    static KitchenStation create(TenantId tenantId, String name, int displayPosition,
            StationDestination destination) {
        return new KitchenStation(Objects.requireNonNull(tenantId, "tenantId").value(), name, displayPosition,
                Objects.requireNonNull(destination, "destination"));
    }

    void update(String name, int displayPosition, StationDestination destination) {
        this.name = name;
        this.displayPosition = displayPosition;
        this.destination = Objects.requireNonNull(destination, "destination");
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

    StationDestination getDestination() {
        return destination;
    }
}
