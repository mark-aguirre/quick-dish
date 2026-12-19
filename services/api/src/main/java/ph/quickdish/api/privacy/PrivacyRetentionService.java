package ph.quickdish.api.privacy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.discount.ClaimEvidenceCustody;
import ph.quickdish.api.identity.StaffRecordCustody;
import ph.quickdish.api.tenant.PrivacyPolicyStore;
import ph.quickdish.api.tenant.PrivacyPolicyStore.RetentionPolicy;

/**
 * One restaurant's retention pass, in three bounded statements and three transactions.
 *
 * <p>It is separate from {@link PrivacyRetentionJob} for one reason: the job is a timer and a loop, and each
 * restaurant's work has to commit on its own so that a failure on one is one restaurant's failure. Spring's
 * self-invocation would ignore {@code @Transactional} on a method the loop called on itself, so the loop and the
 * transaction live in different beans.
 *
 * <p>Each write runs inside {@code TenantContext.runAs}, because the scheduler has no request to read a tenant
 * from and {@code AuditTrail} needs one bound to write the purge's own audit row against the right restaurant.
 */
@Service
public class PrivacyRetentionService {

    private final PrivacyPolicyStore policies;
    private final ClaimEvidenceCustody claims;
    private final StaffRecordCustody staff;
    private final DataSubjectRequestStore requests;

    PrivacyRetentionService(PrivacyPolicyStore policies, ClaimEvidenceCustody claims, StaffRecordCustody staff,
            DataSubjectRequestStore requests) {
        this.policies = policies;
        this.claims = claims;
        this.staff = staff;
        this.requests = requests;
    }

    /** What one restaurant's pass destroyed. */
    public record Purged(int claims, int changeEvents, int contacts) {
    }

    /** One page of restaurant ids, which is the only read in this program that names no tenant. */
    List<TenantId> tenantsAfter(UUID lastId, int limit) {
        return policies.tenantsAfter(lastId, limit);
    }

    /**
     * Runs the three statements for one restaurant. Each commits on its own, so a failure in one does not undo
     * what the others already destroyed, and nothing is held open across the pass.
     */
    public Purged purge(TenantId tenant, Instant now, int batchSize) {
        RetentionPolicy policy = policies.policyFor(tenant).orElse(null);
        if (policy == null) {
            return new Purged(0, 0, 0);
        }
        int purgedClaims = TenantContext.runAs(tenant, () -> purgeClaimEvidence(tenant, policy, now, batchSize));
        int purgedEvents = TenantContext.runAs(tenant, () -> purgeStaffChanges(tenant, policy, now, batchSize));
        int purgedContacts = TenantContext.runAs(tenant, () -> purgeContacts(tenant, policy, now, batchSize));
        return new Purged(purgedClaims, purgedEvents, purgedContacts);
    }

    /**
     * Destroys the name and the identification number of claims whose period has run, and writes one audit row per
     * claim: "which record was destroyed, when, and under which policy" is the precise question an audit asks, and
     * a per-pass summary cannot answer it.
     */
    @Transactional
    int purgeClaimEvidence(TenantId tenant, RetentionPolicy policy, Instant now, int batchSize) {
        return claims.purgeEligible(tenant, PrivacyPolicy.submittedBefore(now, policy.claimEvidenceDays()),
                PrivacyPolicy.ungrantedSubmittedBefore(now), now, batchSize).size();
    }

    /**
     * Destroys access-change history older than the restaurant's staff period. No audit row: this is a policy
     * outcome over a whole table rather than an act on a subject, and {@code audit_events} carries the same staff
     * acts under their own names.
     */
    @Transactional
    int purgeStaffChanges(TenantId tenant, RetentionPolicy policy, Instant now, int batchSize) {
        return staff.purgeChangeEvents(tenant, now.minus(Duration.ofDays(policy.staffChangeDays())), batchSize);
    }

    /**
     * Destroys the requester contact of requests closed longer ago than the register's own period, and keeps the
     * dates, the kind, the state and the outcome, which are what prove the request was handled.
     */
    @Transactional
    int purgeContacts(TenantId tenant, RetentionPolicy policy, Instant now, int batchSize) {
        return requests.purgeContacts(tenant, now.minus(Duration.ofDays(policy.dsrRecordDays())), now, batchSize);
    }
}
