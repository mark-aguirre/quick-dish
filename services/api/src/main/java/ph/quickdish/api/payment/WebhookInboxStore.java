package ph.quickdish.api.payment;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import ph.quickdish.api.tenant.PaymentEnvironment;

/**
 * The SQL of the webhook inbox ({@code payment_webhook_events}), in one place. Every statement that changes a row names
 * both {@code restaurant_id} and the row's id, so a row of one restaurant can never be touched through another's. The
 * only statement that reads across restaurants is {@link #claimNextDue}: a worker serves every restaurant, so it takes
 * the next due row of any of them (and then works with that row's own restaurant id).
 *
 * <p>Callers supply the transaction. {@link #claimNextDue} locks the row with {@code FOR UPDATE SKIP LOCKED} and the
 * lock lasts until that transaction ends, so two workers never hold the same row.
 */
@Component
class WebhookInboxStore {

    private final JdbcClient jdbc;

    WebhookInboxStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * A claimed row: what the settlement needs, and how many times it has been attempted before. The stored
     * {@code eventType} is what decides which settlement a claimed row goes to, so the choice is made from the row
     * rather than from the request that produced it.
     */
    record InboxEvent(UUID id, UUID restaurantId, UUID paymentId, PaymentEnvironment environment,
            String providerEventId, String eventType, String sessionId, String providerPaymentId,
            String paymentMethod, String reference, Long amountCentavos, String currency, String providerRefundId,
            String refundStatus, Long refundAmountCentavos, int attemptCount) {

        /** Identifiers only: the amount, reference and payment id stay out of any message built from this. */
        @Override
        public String toString() {
            return "InboxEvent[id=%s, attemptCount=%d]".formatted(id, attemptCount);
        }
    }

    /**
     * Stores a verified event this service acts on, unless this restaurant already has that provider event id. A
     * refund event's payment id goes in the same {@code provider_payment_id} column as a paid event's, so one row
     * names both the payment and, when there is one, the refund.
     *
     * @return true when a new row was stored; false when the event was already there (a repeat)
     */
    boolean insertIfNew(UUID restaurantId, UUID paymentId, PaymentEnvironment environment, PayMongoEvent event,
            byte[] payloadSha256, Instant now) {
        boolean refund = event.refundId() != null;
        return jdbc.sql("insert into payment_webhook_events (id, restaurant_id, payment_id, environment, "
                        + "provider_event_id, event_type, provider_session_id, provider_payment_id, payment_method, "
                        + "reference_number, amount_centavos, currency, provider_refund_id, refund_status, "
                        + "refund_amount_centavos, payload_sha256, status, attempt_count, "
                        + "next_attempt_at, received_at) values (:id, :restaurantId, :paymentId, :environment, "
                        + ":eventId, :type, :sessionId, :providerPaymentId, :paymentMethod, :reference, :amount, "
                        + ":currency, :refundId, :refundStatus, :refundAmount, "
                        + ":hash, 'PENDING', 0, :now, :now) "
                        + "on conflict (restaurant_id, provider_event_id) do nothing")
                .param("id", UUID.randomUUID())
                .param("restaurantId", restaurantId)
                .param("paymentId", paymentId)
                .param("environment", environment.name())
                .param("eventId", event.eventId())
                .param("type", event.type())
                .param("sessionId", event.sessionId())
                .param("providerPaymentId", refund ? event.refundPaymentId() : event.providerPaymentId())
                .param("paymentMethod", event.paymentMethod())
                .param("reference", event.reference())
                .param("amount", event.amountCentavos())
                .param("currency", event.currency())
                .param("refundId", event.refundId())
                .param("refundStatus", event.refundStatus())
                .param("refundAmount", event.refundAmountCentavos())
                .param("hash", payloadSha256)
                .param("now", utc(now))
                .update() == 1;
    }

    /** The oldest due row, locked; rows other workers hold are skipped, not waited for. */
    Optional<InboxEvent> claimNextDue(Instant now) {
        return jdbc.sql("select id, restaurant_id, payment_id, environment, provider_event_id, event_type, "
                        + "provider_session_id, provider_payment_id, payment_method, reference_number, "
                        + "amount_centavos, currency, provider_refund_id, refund_status, refund_amount_centavos, "
                        + "attempt_count from payment_webhook_events where status = 'PENDING' "
                        + "and next_attempt_at <= :now "
                        + "order by next_attempt_at, received_at, id limit 1 for update skip locked")
                .param("now", utc(now))
                .query((rs, row) -> new InboxEvent(
                        rs.getObject("id", UUID.class),
                        rs.getObject("restaurant_id", UUID.class),
                        rs.getObject("payment_id", UUID.class),
                        PaymentEnvironment.parse(rs.getString("environment")),
                        rs.getString("provider_event_id"),
                        rs.getString("event_type"),
                        rs.getString("provider_session_id"),
                        rs.getString("provider_payment_id"),
                        rs.getString("payment_method"),
                        rs.getString("reference_number"),
                        rs.getObject("amount_centavos", Long.class),
                        rs.getString("currency"),
                        rs.getString("provider_refund_id"),
                        rs.getString("refund_status"),
                        rs.getObject("refund_amount_centavos", Long.class),
                        rs.getInt("attempt_count")))
                .optional();
    }

    /** Records the settled outcome of a claimed row (the caller holds its lock). */
    void finish(InboxEvent event, String status, String resultCode, Instant now) {
        jdbc.sql("update payment_webhook_events set status = :status, result_code = :code, "
                        + "attempt_count = attempt_count + 1, finished_at = :now "
                        + "where restaurant_id = :restaurantId and id = :id and status = 'PENDING'")
                .param("status", status)
                .param("code", resultCode)
                .param("now", utc(now))
                .param("restaurantId", event.restaurantId())
                .param("id", event.id())
                .update();
    }

    /**
     * Records an unexpected failure of a row after its transaction rolled back: one more attempt is counted, and the
     * row either waits {@code retryAt} or, when {@code giveUp}, is kept as FAILED. The row is only updated while it is
     * still waiting and has the attempt count the failed attempt started from, so a late failure report cannot
     * overwrite another worker's result.
     */
    void recordFailure(InboxEvent event, boolean giveUp, Instant retryAt, Instant now) {
        jdbc.sql("update payment_webhook_events set attempt_count = attempt_count + 1, result_code = :code, "
                        + "status = :status, next_attempt_at = :retryAt, finished_at = :finishedAt "
                        + "where restaurant_id = :restaurantId and id = :id and status = 'PENDING' "
                        + "and attempt_count = :attempts")
                .param("code", giveUp ? "RETRIES_EXHAUSTED" : "INTERNAL_ERROR")
                .param("status", giveUp ? "FAILED" : "PENDING")
                .param("retryAt", utc(giveUp ? now : retryAt))
                .param("finishedAt", giveUp ? utc(now) : null)
                .param("restaurantId", event.restaurantId())
                .param("id", event.id())
                .param("attempts", event.attemptCount())
                .update();
    }

    /** How many events are retained as FAILED and wait for an operator. */
    long countFailed() {
        return jdbc.sql("select count(*) from payment_webhook_events where status = 'FAILED'")
                .query(Long.class).single();
    }

    long countPending() {
        return jdbc.sql("select count(*) from payment_webhook_events where status = 'PENDING'")
                .query(Long.class).single();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
