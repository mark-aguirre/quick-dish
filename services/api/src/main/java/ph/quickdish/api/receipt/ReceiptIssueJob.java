package ph.quickdish.api.receipt;

import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Issues a receipt for a settled sale nobody opened, so no completed sale is left without one, which is what an
 * audit asks about. On-demand issue alone would leave a sale no diner and no administrator ever looked at with no
 * receipt at all, and a settled tab share is exactly that sale: its receipt is issued when somebody opens it.
 *
 * <p>Each pass is bounded by {@code sweep-batch-size}, takes the oldest payments first so the numbers stay close to
 * the order the sales were made in, and issues one sale per transaction, so a single failing sale rolls back alone
 * and is retried next pass. Nothing here ever throws into the timer. The query and the dispatch are
 * {@link ReceiptIssuance}'s, which a Z-read binds too, so the sweep and the day close can never disagree about
 * which sales are missing a document.
 *
 * <p>It is a plain scheduled job with no leader election, which is correct only under the one-API-replica
 * deployment this product documents: a second replica would corrupt nothing, because one receipt per sale is a
 * unique key, but both would sweep the same batch and the conflict counter would rise.
 */
@Component
@ConditionalOnProperty(name = "quickdish.receipts.issue-sweep-enabled", havingValue = "true",
        matchIfMissing = true)
class ReceiptIssueJob {

    private static final Logger LOG = LoggerFactory.getLogger(ReceiptIssueJob.class);

    private final ReceiptIssuance issuance;
    private final ReceiptProperties properties;
    private final Clock clock;

    ReceiptIssueJob(ReceiptIssuance issuance, ReceiptProperties properties, Clock clock) {
        this.issuance = issuance;
        this.properties = properties;
        this.clock = clock;
    }

    /** The timer. Never throws, so the timer keeps running. */
    @Scheduled(fixedDelayString = "${quickdish.receipts.sweep-interval:PT5M}",
            initialDelayString = "${quickdish.receipts.sweep-initial-delay:PT1M}")
    void run() {
        try {
            sweep(clock.instant());
        } catch (RuntimeException e) {
            LOG.error("The receipt sweep failed errorType={}", e.getClass().getSimpleName());
        }
    }

    /**
     * One bounded pass as of {@code now}.
     *
     * @return how many receipts this pass issued
     */
    int sweep(Instant now) {
        return issuance.issueSettledBefore(now.minus(properties.issueDelay()), properties.sweepBatchSize());
    }
}
