package ph.quickdish.api.payment;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Notices payments that have waited too long, and events that need an operator. It leaves notes; it never decides.
 *
 * <p>PayMongo does not expire a hosted checkout session by itself and sends no event when a customer abandons one, so
 * a payment can stay unpaid indefinitely. Closing it here would be wrong: a customer who comes back later can still pay
 * that session, and that payment (money the restaurant has received) must still release the order. So this job
 * <strong>never changes a payment's status, never marks anything paid and never touches an order</strong>. It records
 * on the payment row (in {@code reconciliation_code} and {@code reconciled_at}):
 * <ul>
 *   <li>{@code STALE_UNPAID}: a payment waiting for the customer for longer than {@code stale-after} (default 24
 *       hours);</li>
 *   <li>{@code ABANDONED_CREATING}: a payment whose provider call never produced a session, idle for longer than
 *       {@code abandoned-after} (default 1 hour) with no live reservation.</li>
 * </ul>
 * Until a verified webhook says otherwise such an order stays {@code AWAITING_PAYMENT}, so it is not in the kitchen's
 * queue; a later verified payment clears the note and releases it normally. Closing a session at PayMongo (its Expire
 * endpoint) is a separate, deliberate step that is not part of V1.
 *
 * <p>Each pass is bounded (a batch of payments per category), idempotent (a payment is noted once) and safe to run on
 * several instances at once ({@code FOR UPDATE SKIP LOCKED}). It also logs how many events are kept as {@code FAILED}
 * so a growing number is visible, without naming any of them. This job reads across restaurants because it serves all of
 * them; every row it writes is addressed by its own restaurant id and id.
 */
@Component
class PaymentReconciliationJob {

    private static final Logger LOG = LoggerFactory.getLogger(PaymentReconciliationJob.class);
    static final String STALE_UNPAID = "STALE_UNPAID";
    static final String ABANDONED_CREATING = "ABANDONED_CREATING";

    /** What one pass did. */
    record Summary(int staleNoted, int abandonedNoted, long failedEvents) {
    }

    private final JdbcClient jdbc;
    private final WebhookInboxStore inbox;
    private final PaymentWebhookProperties.Reconciliation settings;
    private final Clock clock;

    PaymentReconciliationJob(JdbcClient jdbc, WebhookInboxStore inbox, PaymentWebhookProperties properties,
            Clock clock) {
        this.jdbc = jdbc;
        this.inbox = inbox;
        this.settings = properties.reconciliation();
        this.clock = clock;
    }

    /** The timer. Never throws, so the timer keeps running. */
    @Scheduled(fixedDelayString = "${quickdish.payment.webhook.reconciliation.interval:PT5M}",
            initialDelayString = "${quickdish.payment.webhook.reconciliation.initial-delay:PT1M}")
    void run() {
        try {
            reconcile(clock.instant());
        } catch (RuntimeException e) {
            LOG.error("Payment reconciliation failed errorType={}", e.getClass().getSimpleName());
        }
    }

    /** One bounded pass as of {@code now}. */
    Summary reconcile(Instant now) {
        int stale = noteStale(now);
        int abandoned = noteAbandoned(now);
        long failed = inbox.countFailed();
        if (stale > 0 || abandoned > 0) {
            LOG.warn("Payments waiting too long were noted stale={} abandoned={}", stale, abandoned);
        }
        if (failed > 0) {
            LOG.warn("Webhook events kept for an operator count={}", failed);
        }
        return new Summary(stale, abandoned, failed);
    }

    /** Payments waiting for the customer past the stale limit and not yet noted. */
    private int noteStale(Instant now) {
        return jdbc.sql("update payments set reconciliation_code = :code, reconciled_at = :now "
                        + "where (restaurant_id, id) in (select restaurant_id, id from payments "
                        + "where status = 'PENDING' and reconciliation_code is null and updated_at < :cutoff "
                        + "order by updated_at limit :batch for update skip locked)")
                .param("code", STALE_UNPAID)
                .param("now", utc(now))
                .param("cutoff", utc(now.minus(settings.staleAfter())))
                .param("batch", settings.batchSize())
                .update();
    }

    /** Payments that never got a session, idle past the limit with no live reservation, and not yet noted. */
    private int noteAbandoned(Instant now) {
        return jdbc.sql("update payments set reconciliation_code = :code, reconciled_at = :now "
                        + "where (restaurant_id, id) in (select restaurant_id, id from payments "
                        + "where status = 'CREATING' and reconciliation_code is null and updated_at < :cutoff "
                        + "and (lease_expires_at is null or lease_expires_at < :now) "
                        + "order by updated_at limit :batch for update skip locked)")
                .param("code", ABANDONED_CREATING)
                .param("now", utc(now))
                .param("cutoff", utc(now.minus(settings.abandonedAfter())))
                .param("batch", settings.batchSize())
                .update();
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
