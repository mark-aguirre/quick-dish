package ph.quickdish.api.receipt;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ph.quickdish.api.common.tenant.TenantId;
import ph.quickdish.api.payment.OrderPaymentQuery;

/**
 * Issues a receipt for a paid order nobody opened, so no completed sale is left without one, which is what an audit
 * asks about. On-demand issue alone would leave an order no diner and no administrator ever looked at with no
 * receipt at all.
 *
 * <p>Each pass is bounded by {@code sweep-batch-size}, takes the oldest payments first so the numbers stay close to
 * the order the sales were made in, and issues one order per transaction, so a single failing order rolls back
 * alone and is retried next pass. Nothing here ever throws into the timer.
 *
 * <p>It is a plain scheduled job with no leader election, which is correct only under the one-API-replica
 * deployment this product documents: a second replica would corrupt nothing, because one receipt per order is a
 * unique key, but both would sweep the same batch and the conflict counter would rise.
 */
@Component
@ConditionalOnProperty(name = "quickdish.receipts.issue-sweep-enabled", havingValue = "true",
        matchIfMissing = true)
class ReceiptIssueJob {

    private static final Logger LOG = LoggerFactory.getLogger(ReceiptIssueJob.class);

    private final JdbcClient jdbc;
    private final ReceiptIssuer issuer;
    private final ReceiptProperties properties;
    private final Clock clock;

    ReceiptIssueJob(JdbcClient jdbc, ReceiptIssuer issuer, ReceiptProperties properties, Clock clock) {
        this.jdbc = jdbc;
        this.issuer = issuer;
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
        List<PaidOrder> due = due(now.minus(properties.issueDelay()));
        int issued = 0;
        for (PaidOrder order : due) {
            try {
                issuer.issue(order.tenant(), order.orderId(), order.paymentMethod());
                issued++;
            } catch (RuntimeException e) {
                // One order that cannot be issued must not stop the batch: it is retried next pass, and a
                // persistent failure shows up as a warning on every pass.
                LOG.warn("The receipt sweep could not issue one order order={} errorType={}", order.orderId(),
                        e.getClass().getSimpleName());
            }
        }
        if (!due.isEmpty()) {
            LOG.info("Receipt sweep examined={} issued={}", due.size(), issued);
        }
        return issued;
    }

    /**
     * Paid orders with no receipt, oldest payment first. The paid predicate is the payment feature's own, bound
     * here rather than restated, so every path that asks whether a sale happened asks the same question.
     *
     * <p>An order with no frozen charge snapshot is excluded, because {@code ReceiptIssuer.issue} refuses one
     * ({@code predatesReceipts}) without marking it: left in the predicate, every pre-{@code V16} paid order
     * would be re-selected on every pass, and as many of them as the batch size would occupy the whole batch and
     * starve newer orders for ever. The on-demand path still answers such a read with the same 409.
     */
    private List<PaidOrder> due(Instant paidBefore) {
        return jdbc.sql("""
                select p.restaurant_id, p.order_id, p.payment_method
                  from payments p
                 where %s
                   and p.paid_at <= :paidBefore
                   and exists (select 1 from orders o
                                where o.restaurant_id = p.restaurant_id and o.id = p.order_id
                                  and o.frozen_calculation_snapshot_id is not null)
                   and not exists (select 1 from receipts r
                                    where r.restaurant_id = p.restaurant_id and r.order_id = p.order_id)
                 order by p.paid_at, p.order_id
                 limit :batchSize
                """.formatted(OrderPaymentQuery.PAID_PREDICATE))
                .param("paidBefore", OffsetDateTime.ofInstant(paidBefore, ZoneOffset.UTC))
                .param("batchSize", properties.sweepBatchSize())
                .query((rs, row) -> new PaidOrder(new TenantId(rs.getObject("restaurant_id", UUID.class)),
                        rs.getObject("order_id", UUID.class), rs.getString("payment_method")))
                .list();
    }

    /** One paid order waiting for its receipt. */
    private record PaidOrder(TenantId tenant, UUID orderId, String paymentMethod) {
    }
}
