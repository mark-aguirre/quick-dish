package ph.quickdish.api.privacy;

import java.time.Duration;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.discount.ClaimEvidenceCustody;
import ph.quickdish.api.identity.StaffRecordCustody;
import ph.quickdish.api.tenant.PrivacyPolicyStore.RetentionPolicy;

/**
 * The three statements one restaurant's retention pass performs, each in its own transaction.
 *
 * <p>They are a bean of their own for the same reason the job and {@link PrivacyRetentionService} are two beans:
 * Spring's {@code @Transactional} is applied by a proxy, so a method one bean calls on <em>itself</em> runs with no
 * transaction at all. The ports these three write through are {@code MANDATORY} — a purge that commits outside a
 * transaction is not something they will do — so a self-invoked step did not quietly skip its transaction, it threw,
 * the job caught it per restaurant as designed, and the whole program destroyed nothing while reporting nothing
 * wrong. The split is what makes the three transactions real.
 *
 * <p>Each commits on its own, so a failure in one does not undo what the others already destroyed, and nothing is
 * held open across the pass.
 */
@Service
class PrivacyRetentionWriter {

    private final ClaimEvidenceCustody claims;
    private final StaffRecordCustody staff;
    private final DataSubjectRequestStore requests;

    PrivacyRetentionWriter(ClaimEvidenceCustody claims, StaffRecordCustody staff,
            DataSubjectRequestStore requests) {
        this.claims = claims;
        this.staff = staff;
        this.requests = requests;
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
