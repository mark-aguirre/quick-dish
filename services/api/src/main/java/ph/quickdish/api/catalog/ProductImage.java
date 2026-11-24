package ph.quickdish.api.catalog;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.springframework.data.domain.Persistable;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/**
 * An uploaded product image. The object key is internal: it is built from the authenticated restaurant and this row's
 * id, and it is never part of any response.
 */
@Entity
@Table(name = "product_images")
class ProductImage implements TenantScoped, Persistable<UUID> {
    @Id
    private UUID id;

    /** The id is assigned up front (it is part of the object key), so Spring Data cannot infer newness from it. */
    @Transient
    private boolean newRow = true;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "object_key", nullable = false, updatable = false, length = 200)
    private String objectKey;

    @Column(name = "content_type", nullable = false, updatable = false, length = 20)
    private String contentType;

    @Column(name = "size_bytes", nullable = false, updatable = false)
    private long sizeBytes;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected ProductImage() {
    }

    private ProductImage(UUID id, UUID restaurantId, String objectKey, String contentType, long sizeBytes) {
        this.id = id;
        this.restaurantId = restaurantId;
        this.objectKey = objectKey;
        this.contentType = contentType;
        this.sizeBytes = sizeBytes;
    }

    /** The one object-key format: {@code restaurants/{restaurantId}/products/{imageId}.{ext}}. */
    static String objectKeyFor(TenantId tenantId, UUID imageId, ImageType type) {
        return "restaurants/%s/products/%s.%s".formatted(tenantId.value(), imageId, type.extension());
    }

    /** The prefix every object of this restaurant lives under. */
    static String keyPrefixFor(TenantId tenantId) {
        return "restaurants/%s/products/".formatted(tenantId.value());
    }

    static ProductImage create(TenantId tenantId, ImageType type, long sizeBytes) {
        UUID id = UUID.randomUUID();
        return new ProductImage(id, Objects.requireNonNull(tenantId, "tenantId").value(),
                objectKeyFor(tenantId, id, type), type.contentType(), sizeBytes);
    }

    @PrePersist
    void onCreate() {
        createdAt = Instant.now();
    }

    @PostPersist
    @PostLoad
    void markPersisted() {
        newRow = false;
    }

    @Override
    public boolean isNew() {
        return newRow;
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    @Override
    public UUID getId() {
        return id;
    }

    String getObjectKey() {
        return objectKey;
    }

    String getContentType() {
        return contentType;
    }

    long getSizeBytes() {
        return sizeBytes;
    }
}