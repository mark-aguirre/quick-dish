package ph.quickdish.api.offline;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/**
 * One numbered copy of what a register was allowed to sell and at what price, as the server issued it.
 *
 * <p>The row keeps the digest the terminal stores beside the document and the server's own signature over it. The
 * signature is never sent to a browser and never verified by one: it is how the server recognises its own
 * snapshot when a terminal syncs. {@code retiredAt} is how a price, availability or promotion change invalidates a
 * snapshot without deleting the record that it was issued, so an act priced against a retired version is refused
 * rather than silently applied at a figure nobody can reconstruct.
 */
@Entity
@Table(name = "catalog_snapshots")
class CatalogSnapshot implements TenantScoped {

    @Id
    @Column(updatable = false)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(nullable = false, updatable = false)
    private long version;

    @Column(nullable = false, length = 64, updatable = false)
    private String digest;

    @Column(nullable = false, length = 128, updatable = false)
    private String signature;

    @Column(name = "issued_at", nullable = false, updatable = false)
    private Instant issuedAt;

    @Column(name = "retired_at")
    private Instant retiredAt;

    protected CatalogSnapshot() {
    }

    /** The row one issue writes. The version is the restaurant's own count, not a global one. */
    static CatalogSnapshot issued(TenantId tenant, long version, String digest, String signature, Instant now) {
        CatalogSnapshot snapshot = new CatalogSnapshot();
        snapshot.id = UUID.randomUUID();
        snapshot.restaurantId = tenant.value();
        snapshot.version = version;
        snapshot.digest = digest;
        snapshot.signature = signature;
        snapshot.issuedAt = now;
        return snapshot;
    }

    /** Marks this version stale, which a newer issue does to the one it replaces. */
    void retire(Instant now) {
        this.retiredAt = now;
    }

    boolean live() {
        return retiredAt == null;
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    UUID getId() {
        return id;
    }

    long getVersion() {
        return version;
    }

    String getDigest() {
        return digest;
    }

    String getSignature() {
        return signature;
    }

    Instant getIssuedAt() {
        return issuedAt;
    }

    Instant getRetiredAt() {
        return retiredAt;
    }
}
