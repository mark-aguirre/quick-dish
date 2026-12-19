package ph.quickdish.api.tab;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.audit.AuditDetails;
import ph.quickdish.api.audit.AuditEvent;
import ph.quickdish.api.audit.AuditTrail;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * The tab's audit trail, as the money side reaches it. Refunding a share is a staff act about a tab, so it is
 * recorded here rather than in {@code order_staff_actions}, whose order is mandatory and whose subject would be
 * wrong: a share refund names no single round, and recording it against an arbitrary one would be an audit row
 * that points at the wrong thing.
 *
 * <p>It is the mirror of {@code OrderAmendment}'s trail methods, and it exists for the same reason: the money side
 * owns the refunds and this feature owns the trail, so neither names the other's tables.
 */
@Service
public class TabActions {

    private final TabStaffActionRepository actions;
    private final AuditTrail audit;

    TabActions(TabStaffActionRepository actions, AuditTrail audit) {
        this.actions = actions;
        this.audit = audit;
    }

    /** The act a caller key already wrote, so a repeated refund request is a replay rather than a second refund. */
    public record ShareActionRef(UUID id, UUID tabId, UUID shareId, UUID refundId) {
    }

    /**
     * Appends the act of refunding one share. It must run inside the caller's transaction: the refund row and the
     * act that created it are one decision, and a trail row written on its own could outlive a refund that rolled
     * back.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID recordRefund(TenantId tenant, UUID tabId, UUID shareId, String reasonCode, String note,
            UUID actorId, UUID refundId, UUID clientRequestId, Instant at, long amountCentavos,
            UUID overrideGrantId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(tabId, "tabId");
        Objects.requireNonNull(shareId, "shareId");
        UUID id = actions.saveAndFlush(TabStaffAction.record(tenant, tabId, shareId,
                TabStaffAction.Action.REFUND_SHARE, reasonCode, note, actorId, refundId, clientRequestId, at))
                .getId();
        audit.record(AuditEvent.TAB_SHARE_REFUNDED, shareId, null,
                AuditDetails.of(AuditEvent.TAB_SHARE_REFUNDED)
                        .text("reasonCode", reasonCode)
                        .centavos("amountCentavos", amountCentavos)
                        .build(),
                clientRequestId, overrideGrantId);
        return id;
    }

    /**
     * The refund act this caller key already wrote for this restaurant, if any. A key that named a different kind
     * of act, or one on another share, is a reused key.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<ShareActionRef> findRefundByClientRequestId(TenantId tenant, UUID clientRequestId) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(clientRequestId, "clientRequestId");
        return actions.findByRestaurantIdAndClientRequestId(tenant.value(), clientRequestId)
                .filter(action -> action.getAction() == TabStaffAction.Action.REFUND_SHARE)
                .map(action -> new ShareActionRef(action.getId(), action.getTabId(), action.getShareId(),
                        action.getRefundId()));
    }
}
