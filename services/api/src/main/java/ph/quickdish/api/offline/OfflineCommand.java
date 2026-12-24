package ph.quickdish.api.offline;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/**
 * One cash act a terminal performed while it could not reach the API, waiting to be replayed.
 *
 * <p>The id is the client's, not the server's: the terminal generates it when the cashier confirms the act and
 * keeps it through every retry, so the primary key is what makes applying the same act twice impossible however
 * many times a flaky connection resends the batch.
 *
 * <p>Every figure in {@code payload} is a claim by a terminal. The server re-prices and re-checks before it writes
 * anything, so an amount here is never an amount this product has accepted; money becomes money on the
 * {@code payments} and {@code cash_movements} rows the apply writes.
 */
@Entity
@Table(name = "offline_commands")
class OfflineCommand implements TenantScoped {

    @Id
    @Column(updatable = false)
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "register_id", nullable = false, updatable = false)
    private UUID registerId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24, updatable = false)
    private OfflineCommandKind kind;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, updatable = false)
    private String payload;

    @Column(name = "snapshot_version", nullable = false, updatable = false)
    private long snapshotVersion;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 8)
    private OfflineCommandState state;

    @Enumerated(EnumType.STRING)
    @Column(name = "conflict_code", length = 32)
    private OfflineConflictCode conflictCode;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "applied_at")
    private Instant appliedAt;

    protected OfflineCommand() {
    }

    /** The row one queued act writes, with the id the terminal chose for it. */
    static OfflineCommand queued(TenantId tenant, UUID clientKey, UUID registerId, OfflineCommandKind kind,
            String payload, long snapshotVersion, Instant now) {
        OfflineCommand command = new OfflineCommand();
        command.id = clientKey;
        command.restaurantId = tenant.value();
        command.registerId = registerId;
        command.kind = kind;
        command.payload = payload;
        command.snapshotVersion = snapshotVersion;
        command.state = OfflineCommandState.QUEUED;
        command.createdAt = now;
        return command;
    }

    /** The act was replayed and written. It can never be applied again: its id is the key. */
    void apply(Instant now) {
        this.state = OfflineCommandState.APPLIED;
        this.conflictCode = null;
        this.appliedAt = now;
    }

    /** The act was refused. It took no money and wrote nothing; the code is why. */
    void reject(OfflineConflictCode conflictCode) {
        this.state = OfflineCommandState.REJECTED;
        this.conflictCode = conflictCode;
        this.appliedAt = null;
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    UUID getId() {
        return id;
    }

    UUID getRegisterId() {
        return registerId;
    }

    OfflineCommandKind getKind() {
        return kind;
    }

    String getPayload() {
        return payload;
    }

    long getSnapshotVersion() {
        return snapshotVersion;
    }

    OfflineCommandState getState() {
        return state;
    }

    OfflineConflictCode getConflictCode() {
        return conflictCode;
    }

    Instant getCreatedAt() {
        return createdAt;
    }

    Instant getAppliedAt() {
        return appliedAt;
    }
}
