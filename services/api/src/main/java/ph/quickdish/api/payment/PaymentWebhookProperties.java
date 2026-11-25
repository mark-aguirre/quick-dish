package ph.quickdish.api.payment;

import java.time.Duration;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of the webhook worker and the reconciliation job ({@code quickdish.payment.webhook.*}). Every value has a
 * safe default and is validated at start-up, so a bad value stops the boot instead of failing the first event.
 *
 * @param worker how the inbox worker retries
 * @param reconciliation when the reconciliation job notes a payment as waiting too long
 */
@ConfigurationProperties("quickdish.payment.webhook")
public record PaymentWebhookProperties(
        @DefaultValue Worker worker,
        @DefaultValue Reconciliation reconciliation) {

    public PaymentWebhookProperties {
        Objects.requireNonNull(worker, "worker");
        Objects.requireNonNull(reconciliation, "reconciliation");
    }

    /**
     * An event that fails unexpectedly is retried after {@code initialBackoff}, then twice as long each time, never
     * longer than {@code maxBackoff}, and is given up on (kept as FAILED for an operator) after {@code maxAttempts}
     * attempts in total. Business mismatches are not retried: repeating them cannot change the answer.
     *
     * @param batchSize the most events one pass handles
     * @param maxAttempts the most attempts in total, between 1 and 50
     * @param initialBackoff the wait after the first failed attempt
     * @param maxBackoff the longest wait between attempts
     */
    public record Worker(
            @DefaultValue("20") int batchSize,
            @DefaultValue("8") int maxAttempts,
            @DefaultValue("5s") Duration initialBackoff,
            @DefaultValue("5m") Duration maxBackoff) {

        public Worker {
            if (batchSize < 1 || batchSize > 1_000) {
                throw new IllegalArgumentException("quickdish.payment.webhook.worker.batch-size must be 1-1000");
            }
            if (maxAttempts < 1 || maxAttempts > 50) {
                throw new IllegalArgumentException("quickdish.payment.webhook.worker.max-attempts must be 1-50");
            }
            requirePositive(initialBackoff, "quickdish.payment.webhook.worker.initial-backoff");
            requirePositive(maxBackoff, "quickdish.payment.webhook.worker.max-backoff");
            if (maxBackoff.compareTo(initialBackoff) < 0) {
                throw new IllegalArgumentException(
                        "quickdish.payment.webhook.worker.max-backoff must not be shorter than initial-backoff");
            }
        }

        /** How long to wait before attempt number {@code failedAttempts + 1}: doubling, capped at the maximum. */
        Duration backoffAfter(int failedAttempts) {
            Duration delay = initialBackoff;
            for (int i = 1; i < failedAttempts && delay.compareTo(maxBackoff) < 0; i++) {
                delay = delay.multipliedBy(2);
            }
            return delay.compareTo(maxBackoff) > 0 ? maxBackoff : delay;
        }
    }

    /**
     * PayMongo never expires a checkout session by itself and sends no event when one is abandoned. The reconciliation
     * job therefore only leaves a note on a payment that has waited too long; it never changes a payment's status,
     * never marks anything paid and never touches the order.
     *
     * @param batchSize the most payments one pass notes in each category
     * @param abandonedAfter a payment whose provider call never produced a session, idle this long, is noted
     * @param staleAfter a payment waiting for the customer this long is noted
     */
    public record Reconciliation(
            @DefaultValue("100") int batchSize,
            @DefaultValue("1h") Duration abandonedAfter,
            @DefaultValue("24h") Duration staleAfter) {

        public Reconciliation {
            if (batchSize < 1 || batchSize > 10_000) {
                throw new IllegalArgumentException(
                        "quickdish.payment.webhook.reconciliation.batch-size must be 1-10000");
            }
            requirePositive(abandonedAfter, "quickdish.payment.webhook.reconciliation.abandoned-after");
            requirePositive(staleAfter, "quickdish.payment.webhook.reconciliation.stale-after");
        }
    }

    private static void requirePositive(Duration value, String property) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(property + " must be a positive duration");
        }
    }
}
