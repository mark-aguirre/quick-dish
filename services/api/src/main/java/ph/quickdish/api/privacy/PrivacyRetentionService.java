package ph.quickdish.api.privacy;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import ph.quickdish.api.common.tenant.TenantContext;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.tenant.PrivacyPolicyStore;
import ph.quickdish.api.tenant.PrivacyPolicyStore.RetentionPolicy;

/**
 * One restaurant's retention pass, in three bounded statements and three transactions.
 *
 * <p>It is separate from {@link PrivacyRetentionJob} for one reason: the job is a timer and a loop, and each
 * restaurant's work has to commit on its own so that a failure on one is one restaurant's failure. The three
 * statements themselves live in {@link PrivacyRetentionWriter} for exactly the same reason — a {@code @Transactional}
 * method a bean calls on itself runs with no transaction — so the chain is timer, then policy, then write, each
 * across a proxy boundary.
 *
 * <p>Each write runs inside {@code TenantContext.runAs}, because the scheduler has no request to read a tenant
 * from and {@code AuditTrail} needs one bound to write the purge's own audit row against the right restaurant.
 */
@Service
public class PrivacyRetentionService {

    private final PrivacyPolicyStore policies;
    private final PrivacyRetentionWriter writer;

    PrivacyRetentionService(PrivacyPolicyStore policies, PrivacyRetentionWriter writer) {
        this.policies = policies;
        this.writer = writer;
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
        int purgedClaims = TenantContext.runAs(tenant,
                () -> writer.purgeClaimEvidence(tenant, policy, now, batchSize));
        int purgedEvents = TenantContext.runAs(tenant,
                () -> writer.purgeStaffChanges(tenant, policy, now, batchSize));
        int purgedContacts = TenantContext.runAs(tenant,
                () -> writer.purgeContacts(tenant, policy, now, batchSize));
        return new Purged(purgedClaims, purgedEvents, purgedContacts);
    }
}
