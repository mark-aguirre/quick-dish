package ph.quickdish.api.discount;

import java.time.Instant;
import java.util.UUID;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * A member of staff rejected the evidence behind a statutory claim that was made on a share of a tab. It is
 * published inside the deciding transaction and handled synchronously, so the rejection and what it does to the
 * tab commit together or not at all.
 *
 * <p>It exists because a rejection raises the claimant's payable, and a split plan's total is frozen: the plan
 * cannot be repriced, so its unpaid shares are voided and the tab reopens for a fresh split. The tab feature owns
 * that decision and this feature must not reach into it, which an event states plainly and a direct call could not
 * without making the two features depend on each other in both directions.
 *
 * <p>A verification publishes nothing: the selector treats a pending claim like a verified one, so a verification
 * settles on exactly the numbers the plan already froze.
 */
public record StatutoryClaimRejectedEvent(TenantId tenant, UUID claimId, UUID tabShareId, Instant at) {
}
