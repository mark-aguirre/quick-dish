package ph.quickdish.api.tab;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.common.tenant.TenantScoped;

/**
 * One live plan that turns a tab's amount due into shares. The plan prices every share at once and freezes the
 * tab's total, because the service charge is computed on that total and a statutory claim on one share moves it:
 * share amounts are only well defined relative to each other.
 *
 * <p>A partial unique index keeps at most one live plan per tab, and a deferred constraint trigger proves that the
 * plan's shares sum to its amount due when the transaction commits.
 */
@Entity
@Table(name = "tab_splits")
class TabSplit implements TenantScoped {

    @Id
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "tab_id", nullable = false, updatable = false)
    private UUID tabId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 10)
    private TabSplitMode mode;

    @Column(name = "share_count", nullable = false, updatable = false)
    private int shareCount;

    @Column(name = "amount_due_centavos", nullable = false, updatable = false)
    private long amountDueCentavos;

    /** The diner's own key for this one plan, so a double-tapped confirm replays it. */
    @Column(name = "client_request_id", nullable = false, updatable = false)
    private UUID clientRequestId;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected TabSplit() {
    }

    static TabSplit create(TenantId tenant, UUID id, UUID tabId, TabSplitMode mode, int shareCount,
            long amountDueCentavos, UUID clientRequestId, Instant now) {
        TabSplit split = new TabSplit();
        split.id = Objects.requireNonNull(id, "id");
        split.restaurantId = tenant.value();
        split.tabId = Objects.requireNonNull(tabId, "tabId");
        split.mode = Objects.requireNonNull(mode, "mode");
        split.shareCount = shareCount;
        split.amountDueCentavos = amountDueCentavos;
        split.clientRequestId = Objects.requireNonNull(clientRequestId, "clientRequestId");
        split.createdAt = now;
        return split;
    }

    /** The plan is no longer live. A cancelled plan is exempt from the shares-sum trigger. */
    void cancel(Instant now) {
        if (cancelledAt == null) {
            this.cancelledAt = now;
        }
    }

    boolean isLive() {
        return cancelledAt == null;
    }

    @Override
    public TenantId tenantId() {
        return new TenantId(restaurantId);
    }

    UUID getId() {
        return id;
    }

    UUID getTabId() {
        return tabId;
    }

    TabSplitMode getMode() {
        return mode;
    }

    int getShareCount() {
        return shareCount;
    }

    long getAmountDueCentavos() {
        return amountDueCentavos;
    }

    UUID getClientRequestId() {
        return clientRequestId;
    }

    Instant getCancelledAt() {
        return cancelledAt;
    }

    Instant getCreatedAt() {
        return createdAt;
    }
}
