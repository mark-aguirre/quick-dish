package ph.quickdish.api.payment;

import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ph.quickdish.api.common.observability.QuickDishMetrics;
import ph.quickdish.api.payment.PaymentSettlement.Outcome;
import ph.quickdish.api.payment.WebhookInboxStore.InboxEvent;

/**
 * Turns stored, verified webhook events into released orders and settled refunds, one event per transaction.
 *
 * <p>Each step claims the oldest due event with {@code FOR UPDATE SKIP LOCKED} (so any number of workers, on one or
 * several instances, take different rows and never wait for each other), settles it with {@link PaymentSettlement}
 * or {@link RefundSettlement} according to its stored event type, and records the outcome, all in one transaction. A business outcome (released, already paid, or a mismatch kept
 * for an operator) is final and committed. An unexpected exception rolls the whole transaction back, so nothing is
 * half-applied, and a second short transaction then counts the attempt and schedules a retry: after the initial
 * backoff, doubling up to the cap, until the attempts are used up and the event is kept as {@code FAILED}
 * ({@code RETRIES_EXHAUSTED}). Only an error class is logged, never the exception message (it can contain values).
 *
 * <p>{@link #run} is the timer; {@link #drain} and {@link #processNext} are what tests and operators call.
 */
@Component
class PaymentWebhookWorker {

    private static final Logger LOG = LoggerFactory.getLogger(PaymentWebhookWorker.class);

    private final WebhookInboxStore store;
    private final PaymentSettlement settlement;
    private final RefundSettlement refundSettlement;
    private final TransactionTemplate transaction;
    private final PaymentWebhookProperties.Worker settings;
    private final Clock clock;
    private final QuickDishMetrics metrics;

    @Autowired
    PaymentWebhookWorker(WebhookInboxStore store, PaymentSettlement settlement, RefundSettlement refundSettlement,
            PlatformTransactionManager transactionManager, PaymentWebhookProperties properties, Clock clock,
            QuickDishMetrics metrics) {
        this.store = store;
        this.settlement = settlement;
        this.refundSettlement = refundSettlement;
        this.transaction = new TransactionTemplate(transactionManager);
        this.settings = properties.worker();
        this.clock = clock;
        this.metrics = metrics;
    }

    PaymentWebhookWorker(WebhookInboxStore store, PaymentSettlement settlement, RefundSettlement refundSettlement,
            PlatformTransactionManager transactionManager, PaymentWebhookProperties properties, Clock clock) {
        this(store, settlement, refundSettlement, transactionManager, properties, clock,
                new QuickDishMetrics(new io.micrometer.core.instrument.simple.SimpleMeterRegistry()));
    }

    /** The timer: handles whatever is due, bounded by the batch size. Never throws, so the timer keeps running. */
    @Scheduled(fixedDelayString = "${quickdish.payment.webhook.worker.poll-interval:PT2S}",
            initialDelayString = "${quickdish.payment.webhook.worker.initial-delay:PT5S}")
    void run() {
        try {
            drain();
        } catch (RuntimeException e) {
            LOG.error("Webhook worker pass failed errorType={}", e.getClass().getSimpleName());
        }
    }

    /** Handles due events until none is left or the batch size is reached. @return how many events were handled */
    int drain() {
        int handled = 0;
        try {
            while (handled < settings.batchSize() && processNext()) {
                handled++;
            }
            return handled;
        } finally {
            metrics.webhookBacklog(store.countPending(), store.countFailed());
        }
    }

    /** Claims and settles the next due event. @return false when nothing was due (or all due rows are being worked) */
    boolean processNext() {
        AtomicReference<InboxEvent> claimed = new AtomicReference<>();
        Instant now = clock.instant();
        try {
            Boolean handled = transaction.execute(status -> {
                InboxEvent event = store.claimNextDue(now).orElse(null);
                if (event == null) {
                    return Boolean.FALSE;
                }
                claimed.set(event);
                Outcome outcome = dispatch(event);
                store.finish(event, outcome.processed() ? "PROCESSED" : "FAILED", outcome.code(), now);
                log(event, outcome);
                return Boolean.TRUE;
            });
            return Boolean.TRUE.equals(handled);
        } catch (RuntimeException e) {
            InboxEvent event = claimed.get();
            if (event == null) {
                throw e;
            }
            LOG.warn("Webhook event failed and will be retried or given up eventId={} attempt={} errorType={}",
                    event.providerEventId(), event.attemptCount() + 1, e.getClass().getSimpleName());
            recordFailure(event, now);
            return true;
        }
    }

    /**
     * Which settlement a claimed row goes to, decided by its <em>stored</em> event type: the row is the record of
     * what was verified, so the choice cannot depend on the request that produced it.
     */
    private Outcome dispatch(InboxEvent event) {
        return switch (event.eventType() == null ? "" : event.eventType()) {
            case PayMongoEvent.PAID_TYPE -> settlement.settle(event);
            case PayMongoEvent.REFUNDED_TYPE, PayMongoEvent.REFUND_UPDATED_TYPE -> refundSettlement.settle(event);
            default -> Outcome.failed("EVENT_TYPE_NOT_ACTED_ON");
        };
    }

    private void recordFailure(InboxEvent event, Instant now) {
        int attempts = event.attemptCount() + 1;
        boolean giveUp = attempts >= settings.maxAttempts();
        Instant retryAt = now.plus(settings.backoffAfter(attempts));
        transaction.executeWithoutResult(status -> store.recordFailure(event, giveUp, retryAt, now));
        if (giveUp) {
            LOG.error("Webhook event given up after {} attempts eventId={}", attempts, event.providerEventId());
        }
    }

    private static void log(InboxEvent event, Outcome outcome) {
        if (outcome.processed()) {
            LOG.info("Webhook event settled eventId={} result={}", event.providerEventId(), outcome.code());
        } else {
            LOG.warn("Webhook event kept for an operator eventId={} result={}", event.providerEventId(),
                    outcome.code());
        }
    }
}
