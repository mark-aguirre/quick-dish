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
import ph.quickdish.api.ordering.OrderActionReason;

/**
 * One act a member of staff performed on a tab: opening or joining it, adding a round to it, preparing its split,
 * closing it, moving it, voiding a share or refunding one. It is its own table rather than a row of
 * {@code order_staff_actions}, whose {@code order_id} is {@code NOT NULL} and whose subject would be wrong: a tab
 * close names no order, and recording it against an arbitrary round would be an audit row that names the wrong
 * thing.
 *
 * <p>The rows are append-only, which a database trigger enforces, and the {@code client_request_id} is unique per
 * restaurant, so a replayed act blocks on the key and then reads the committed state rather than racing it.
 */
@Entity
@Table(name = "tab_staff_actions")
class TabStaffAction implements TenantScoped {

    /** What a member of staff did. The database accepts exactly these seven. */
    enum Action {
        OPEN_TAB,
        ADD_ROUND,
        CREATE_SPLIT,
        CLOSE_TAB,
        MOVE_TAB,
        VOID_SHARE,
        REFUND_SHARE;

        /** True for the two acts whose subject is one share rather than the whole tab. */
        boolean namesAShare() {
            return this == VOID_SHARE || this == REFUND_SHARE;
        }
    }

    @Id
    private UUID id;

    @Column(name = "restaurant_id", nullable = false, updatable = false)
    private UUID restaurantId;

    @Column(name = "tab_id", nullable = false, updatable = false)
    private UUID tabId;

    @Column(name = "share_id", updatable = false)
    private UUID shareId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 20)
    private Action action;

    @Column(name = "reason_code", updatable = false, length = 30)
    private String reasonCode;

    @Column(updatable = false, length = 500)
    private String note;

    @Column(name = "actor_id", nullable = false, updatable = false)
    private UUID actorId;

    @Column(name = "refund_id", updatable = false)
    private UUID refundId;

    @Column(name = "client_request_id", nullable = false, updatable = false)
    private UUID clientRequestId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected TabStaffAction() {
    }

    /**
     * @param reasonCode the close reason, or the refund's own {@link OrderActionReason}; null when the act names
     *        none
     * @param refundId set only by a share refund, which is the one act that moves money
     */
    static TabStaffAction record(TenantId tenant, UUID tabId, UUID shareId, Action action, String reasonCode,
            String note, UUID actorId, UUID refundId, UUID clientRequestId, Instant now) {
        if (action.namesAShare() != (shareId != null)) {
            throw new IllegalArgumentException("An act about a share names one, and only an act about a share does");
        }
        TabStaffAction recorded = new TabStaffAction();
        recorded.id = UUID.randomUUID();
        recorded.restaurantId = tenant.value();
        recorded.tabId = Objects.requireNonNull(tabId, "tabId");
        recorded.shareId = shareId;
        recorded.action = action;
        recorded.reasonCode = reasonCode;
        recorded.note = note;
        recorded.actorId = Objects.requireNonNull(actorId, "actorId");
        recorded.refundId = refundId;
        recorded.clientRequestId = Objects.requireNonNull(clientRequestId, "clientRequestId");
        recorded.createdAt = now;
        return recorded;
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

    UUID getShareId() {
        return shareId;
    }

    Action getAction() {
        return action;
    }

    String getReasonCode() {
        return reasonCode;
    }

    String getNote() {
        return note;
    }

    UUID getRefundId() {
        return refundId;
    }
}
