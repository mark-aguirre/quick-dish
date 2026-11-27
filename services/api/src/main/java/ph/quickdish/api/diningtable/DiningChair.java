package ph.quickdish.api.diningtable;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.springframework.data.domain.Persistable;
import ph.quickdish.api.common.crypto.EncryptedValue;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/** One physical chair belonging to exactly one table, including its independent ordering QR identity. */
@Entity
@Table(name = "dining_chairs")
class DiningChair implements TenantScoped, Persistable<UUID> {

    @Id
    private UUID id;

    @Transient
    private boolean newRow = true;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "table_id", nullable = false, updatable = false)
    private UUID tableId;

    @Column(nullable = false, length = ChairRules.LABEL_MAX)
    private String label;

    @Column(name = "display_order", nullable = false)
    private int displayOrder;

    @Column(name = "ordering_enabled", nullable = false)
    private boolean orderingEnabled;

    @Column(name = "internal_note", length = ChairRules.NOTE_MAX)
    private String internalNote;

    @Column(name = "archived_at")
    private Instant archivedAt;

    @Column(name = "scene_token_hash", nullable = false)
    private byte[] sceneTokenHash;

    @Column(name = "scene_token_key_version", nullable = false)
    private int sceneTokenKeyVersion;

    @Column(name = "scene_token_nonce", nullable = false)
    private byte[] sceneTokenNonce;

    @Column(name = "scene_token_ciphertext", nullable = false)
    private byte[] sceneTokenCiphertext;

    @Column(name = "scene_token_issued_at", nullable = false)
    private Instant sceneTokenIssuedAt;

    @Column(name = "scene_token_expires_at")
    private Instant sceneTokenExpiresAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected DiningChair() {
    }

    static DiningChair create(TenantId tenant, UUID id, UUID tableId, String label, int displayOrder,
            boolean orderingEnabled, String internalNote, SceneToken token, EncryptedValue sealed,
            Instant issuedAt, Instant expiresAt) {
        DiningChair chair = new DiningChair();
        chair.id = Objects.requireNonNull(id, "id");
        chair.restaurantId = Objects.requireNonNull(tenant, "tenant").value();
        chair.tableId = Objects.requireNonNull(tableId, "tableId");
        chair.label = Objects.requireNonNull(label, "label");
        chair.displayOrder = displayOrder;
        chair.orderingEnabled = orderingEnabled;
        chair.internalNote = internalNote;
        chair.replaceToken(token, sealed, issuedAt, expiresAt);
        return chair;
    }

    void update(String label, boolean orderingEnabled, String internalNote) {
        this.label = label;
        this.orderingEnabled = orderingEnabled;
        this.internalNote = internalNote;
    }

    void reorder(int displayOrder) {
        this.displayOrder = displayOrder;
    }

    void archive(Instant archivedAt) {
        this.archivedAt = Objects.requireNonNull(archivedAt, "archivedAt");
        this.orderingEnabled = false;
    }

    void replaceToken(SceneToken token, EncryptedValue sealed, Instant issuedAt, Instant expiresAt) {
        this.sceneTokenHash = token.hash();
        this.sceneTokenKeyVersion = sealed.keyVersion();
        this.sceneTokenNonce = sealed.nonce();
        this.sceneTokenCiphertext = sealed.ciphertext();
        this.sceneTokenIssuedAt = issuedAt;
        this.sceneTokenExpiresAt = expiresAt;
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

    @PostPersist
    @PostLoad
    void markPersisted() {
        newRow = false;
    }

    @Override
    public UUID getId() {
        return id;
    }

    @Override
    public boolean isNew() {
        return newRow;
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    UUID getTableId() {
        return tableId;
    }

    String getLabel() {
        return label;
    }

    int getDisplayOrder() {
        return displayOrder;
    }

    boolean isOrderingEnabled() {
        return orderingEnabled;
    }

    String getInternalNote() {
        return internalNote;
    }

    Instant getArchivedAt() {
        return archivedAt;
    }

    boolean isArchived() {
        return archivedAt != null;
    }

    EncryptedValue sealedToken() {
        return new EncryptedValue(sceneTokenKeyVersion, sceneTokenNonce, sceneTokenCiphertext);
    }

    Instant getSceneTokenIssuedAt() {
        return sceneTokenIssuedAt;
    }

    Instant getSceneTokenExpiresAt() {
        return sceneTokenExpiresAt;
    }

    Instant getCreatedAt() {
        return createdAt;
    }
}
