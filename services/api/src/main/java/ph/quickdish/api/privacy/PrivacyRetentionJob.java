package ph.quickdish.api.privacy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ph.quickdish.api.common.tenant.TenantId;

/**
 * Destroys what the retention policy says is no longer held: the name and identification number on claims whose
 * period has run, the record of who changed whose access once it is older than the restaurant's staff period, and
 * the requester contact of requests closed longer ago than the register's own period.
 *
 * <p>It is the enforcement half of a retention policy, and a policy nothing enforces is a sentence in a document.
 *
 * <p><strong>It never throws into the timer and commits one restaurant at a time.</strong> A timer that dies on one
 * bad tenant stops retention for every tenant, and the failure would be invisible until somebody asked why nothing
 * had been purged for a month; so a failure on one restaurant is logged with its id and the exception type, and the
 * pass continues with the next. Each pass is bounded per restaurant, so a tenant with years of eligible history is
 * worked through over several passes instead of in one long write transaction over a table the checkout path writes
 * to.
 *
 * <p>Nothing here deletes a receipt, a payment, a refund, an order, a calculation snapshot or an audit row, and
 * nothing here <em>can</em>: the ports it writes through expose no such method. {@code audit_events} is not purged
 * at all — it is the first thing an examination reads, and a purge path for it is a deliberate, audited migration
 * rather than a timer.
 *
 * <p>It is a plain scheduled job with no leader election, which is correct under the one-API-replica deployment
 * this product documents: a second replica would duplicate the read and purge nothing twice, because every
 * selection excludes what the other replica committed.
 */
@Component
@ConditionalOnProperty(name = "quickdish.privacy.retention-enabled", havingValue = "true", matchIfMissing = true)
class PrivacyRetentionJob {

    private static final Logger LOG = LoggerFactory.getLogger(PrivacyRetentionJob.class);

    private final PrivacyRetentionService retention;
    private final PrivacyProperties properties;
    private final Clock clock;

    PrivacyRetentionJob(PrivacyRetentionService retention, PrivacyProperties properties, Clock clock) {
        this.retention = retention;
        this.properties = properties;
        this.clock = clock;
    }

    /** The timer. Never throws, so the timer keeps running. */
    @Scheduled(fixedDelayString = "${quickdish.privacy.retention-interval:PT6H}",
            initialDelayString = "${quickdish.privacy.retention-initial-delay:PT5M}")
    void run() {
        try {
            sweep(clock.instant());
        } catch (RuntimeException e) {
            LOG.error("The retention pass failed errorType={}", e.getClass().getSimpleName());
        }
    }

    /**
     * One bounded pass over every active restaurant, as of {@code now}.
     *
     * @return what this pass destroyed, summed over every restaurant it reached
     */
    Swept sweep(Instant now) {
        int claims = 0;
        int changeEvents = 0;
        int contacts = 0;
        int restaurants = 0;
        int failures = 0;
        UUID lastId = null;
        while (true) {
            List<TenantId> page = retention.tenantsAfter(lastId, properties.tenantPageSize());
            if (page.isEmpty()) {
                break;
            }
            for (TenantId tenant : page) {
                lastId = tenant.value();
                restaurants++;
                try {
                    PrivacyRetentionService.Purged purged = retention.purge(tenant, now, properties.batchSize());
                    claims += purged.claims();
                    changeEvents += purged.changeEvents();
                    contacts += purged.contacts();
                } catch (RuntimeException e) {
                    // The tenant id and the exception type, and nothing of what the failure was about: a retention
                    // failure must not be the thing that writes personal data into a log.
                    failures++;
                    LOG.error("A restaurant's retention pass failed restaurantId={} errorType={}", tenant.value(),
                            e.getClass().getSimpleName());
                }
            }
        }
        if (claims > 0 || changeEvents > 0 || contacts > 0 || failures > 0) {
            LOG.info("Retention pass complete restaurants={} failed={} claimEvidencePurged={} "
                    + "staffChangeEventsDeleted={} requesterContactsPurged={}", restaurants, failures, claims,
                    changeEvents, contacts);
        }
        return new Swept(restaurants, claims, changeEvents, contacts, failures);
    }

    /**
     * What one pass destroyed. Counts only: a summary of a destruction names no record.
     *
     * <p>{@code failures} is here because the loop deliberately swallows a bad tenant so the timer survives it,
     * and without a count a pass in which <em>every</em> restaurant failed is indistinguishable from a pass with
     * nothing to purge — which is exactly how a program that destroyed nothing can look healthy for a month.
     */
    record Swept(int restaurants, int claims, int changeEvents, int contacts, int failures) {
    }

    /** The interval this job actually runs on, for a start-up log line and for a test to assert against. */
    Duration interval() {
        return properties.retentionInterval();
    }
}
