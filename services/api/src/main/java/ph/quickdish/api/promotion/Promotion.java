package ph.quickdish.api.promotion;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/** Tenant-owned promotion identity and lifecycle; offer details live in versioned revisions. */
@Entity
@Table(name = "promotions")
class Promotion implements TenantScoped {

    enum Lifecycle {
        DRAFT,
        PUBLISHED,
        PAUSED,
        ARCHIVED
    }

    @Id
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(nullable = false, length = 120)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Lifecycle lifecycle;

    @Column(name = "current_revision_number")
    private Integer currentRevisionNumber;

    @Column(name = "published_revision_number")
    private Integer publishedRevisionNumber;

    @Version
    @Column(nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Promotion() {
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

    Lifecycle getLifecycle() {
        return lifecycle;
    }

    Integer getCurrentRevisionNumber() {
        return currentRevisionNumber;
    }

    Integer getPublishedRevisionNumber() {
        return publishedRevisionNumber;
    }

    long getVersion() {
        return version;
    }
}
