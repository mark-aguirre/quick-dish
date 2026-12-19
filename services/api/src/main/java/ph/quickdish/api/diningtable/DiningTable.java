package ph.quickdish.api.diningtable;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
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

/**
 * A table in a restaurant's dining room and the scene token behind its QR code. The token is never stored as text:
 * only its SHA-256 hash (for public lookup) and an AES-GCM sealed copy bound to this restaurant and table (so the QR
 * can be downloaded again). Replacing the token swaps hash and sealed copy in one write.
 */
@Entity
@Table(name = "dining_tables")
class DiningTable implements TenantScoped, Persistable<UUID> {

    @Id
    private UUID id;

    /** The id is assigned up front (it is part of the sealed token's context), so newness cannot be inferred. */
    @Transient
    private boolean newRow = true;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(nullable = false, length = TableRules.LABEL_MAX)
    private String label;

    /** A table of the dining room or the restaurant's one counter service point; fixed when the row is created. */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 12)
    private TableKind kind;

    @Column(nullable = false)
    private boolean active;

    @Column(name = "scene_token_hash")
    private byte[] sceneTokenHash;

    @Column(name = "scene_token_key_version")
    private Integer sceneTokenKeyVersion;

    @Column(name = "scene_token_nonce")
    private byte[] sceneTokenNonce;

    @Column(name = "scene_token_ciphertext")
    private byte[] sceneTokenCiphertext;

    @Column(name = "scene_token_issued_at")
    private Instant sceneTokenIssuedAt;

    @Column(name = "scene_token_expires_at")
    private Instant sceneTokenExpiresAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected DiningTable() {
    }

    private DiningTable(UUID id, UUID restaurantId, String label, TableKind kind) {
        this.id = id;
        this.restaurantId = restaurantId;
        this.label = label;
        this.kind = kind;
        this.active = true;
    }

    /** Creates an active table. Chair records own all guest-ordering tokens. */
    static DiningTable create(TenantId tenantId, UUID id, String label) {
        return new DiningTable(Objects.requireNonNull(id, "id"),
                Objects.requireNonNull(tenantId, "tenantId").value(), label, TableKind.TABLE);
    }

    /**
     * Creates the restaurant's one counter service point: active, with no chairs and no scene token, so no QR code
     * for it can exist and the scene resolver can never reach it. A partial unique index allows one per restaurant.
     */
    static DiningTable counter(TenantId tenantId, UUID id, String label) {
        return new DiningTable(Objects.requireNonNull(id, "id"),
                Objects.requireNonNull(tenantId, "tenantId").value(), label, TableKind.COUNTER);
    }

    /** Legacy constructor retained while the table-token migration remains readable in one release. */
    static DiningTable create(TenantId tenantId, UUID id, String label, SceneToken token, EncryptedValue sealed,
            Instant issuedAt, Instant expiresAt) {
        DiningTable table = new DiningTable(Objects.requireNonNull(id, "id"),
                Objects.requireNonNull(tenantId, "tenantId").value(), label, TableKind.TABLE);
        table.replaceToken(token, sealed, issuedAt, expiresAt);
        return table;
    }

    void rename(String newLabel) {
        this.label = newLabel;
    }

    void setActive(boolean active) {
        this.active = active;
    }

    /** Replaces the token. The old hash is gone as soon as this row is written, so the old token stops working. */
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

    String getLabel() {
        return label;
    }

    TableKind getKind() {
        return kind;
    }

    boolean isActive() {
        return active;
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
