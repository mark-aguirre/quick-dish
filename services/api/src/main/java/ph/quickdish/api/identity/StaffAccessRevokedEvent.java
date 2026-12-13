package ph.quickdish.api.identity;

import java.util.Objects;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * One staff member lost access or had their roles changed. Published inside the transaction that made the change
 * and consumed only after it commits, so nothing reacts to a change that rolled back.
 *
 * <p>It exists so a deactivation takes effect on the member's next request rather than when their fifteen-minute
 * access token expires: the kitchen closes that member's live streams when it sees this, and the per-request state
 * check refuses the token they are still holding.
 */
public record StaffAccessRevokedEvent(TenantId tenantId, UUID userId) {

    public StaffAccessRevokedEvent {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(userId, "userId");
    }
}
